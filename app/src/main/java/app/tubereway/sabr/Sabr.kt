package app.tubereway.sabr

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/** One format offered over SABR: what the server needs to name it, and its size. */
data class SabrFormat(
    val itag: Int,
    val lastModified: Long,
    val xtags: String?,
    val isVideo: Boolean,
    val height: Int,
    val mime: String,
    val codecs: String,
    val bitrate: Int,
    val contentLength: Long,
)

/** One finished piece of a format as the server sent it; [byteStart] is its position in the original file. */
data class SabrSegment(val itag: Int, val isInit: Boolean, val number: Int, val byteStart: Long, val startMs: Long, val durationMs: Long, val data: ByteArray)

/** What one SABR answer carried. */
class SabrAnswer(
    val segments: List<SabrSegment>,
    val protection: Int?,
    val backoffMs: Long,
)

class SabrException(message: String, val attestation: Boolean = false, val reload: Boolean = false) : IOException(message)

/** How a SABR request is sent: POST [body] to [url], answer status and body. */
fun interface SabrTransport {
    fun post(url: String, body: ByteArray): Pair<Int, ByteArray>
}

/**
 * The state one video's playback shares between its picture and its sound: the streaming address
 * (the server may move it), its cookie and contexts, the proof-of-origin token, and each format's
 * initialization bytes once they have arrived.
 *
 * ⛔ YouTube's web client now gets ONLY this protocol for its streams (measured 2026-11-30: WEB and
 * MWEB answer `serverAbrStreamingUrl` and no per-format URLs). It needs a valid token: without one
 * the server answers «stream protection status 2/3» and stops after ~16 MB of picture / ~1 MB of sound.
 */
class SabrSession(
    url: String,
    private val ustreamerConfig: ByteArray,
    private val clientVersion: String,
    private val poToken: ByteArray,
    val videoId: String,
    val formats: List<SabrFormat>,
    private val transport: SabrTransport,
) {
    @Volatile var url: String = url; private set
    private var cookie: ByteArray? = null
    private val contexts = LinkedHashMap<Int, ByteArray>()
    private val activeContexts = HashSet<Int>()
    private val rn = AtomicInteger(0)
    private val inits = HashMap<Int, ByteArray>()
    private val sidxs = HashMap<Int, Sidx?>()

    fun format(itag: Int): SabrFormat = formats.first { it.itag == itag }

    @Synchronized fun init(itag: Int): ByteArray? = inits[itag]
    @Synchronized fun sidx(itag: Int): Sidx? = sidxs[itag]
    @Synchronized internal fun putInit(itag: Int, b: ByteArray) {
        if (inits.containsKey(itag)) return
        inits[itag] = b
        sidxs[itag] = Sidx.find(b)
    }

    /** One request for [f] at [playerTimeMs], telling the server what this reader already holds. */
    fun fetch(f: SabrFormat, playerTimeMs: Long, held: BufferedRange?): SabrAnswer {
        val body = synchronized(this) { requestBody(f, playerTimeMs, held) }
        val target = url + (if ('?' in url) "&" else "?") + "rn=" + rn.getAndIncrement()
        val (code, bytes) = transport.post(target, body)
        if (code != 200) throw SabrException("HTTP $code")
        return synchronized(this) { readAnswer(bytes) }
    }

    data class BufferedRange(val startMs: Long, val durationMs: Long, val firstSegment: Int, val lastSegment: Int)

    private fun formatId(f: SabrFormat): PbWriter {
        val w = PbWriter().int(1, f.itag).int(2, f.lastModified)
        f.xtags?.takeIf { it.isNotEmpty() }?.let { w.string(3, it) }
        return w
    }

    internal fun requestBody(f: SabrFormat, playerTimeMs: Long, held: BufferedRange?): ByteArray {
        val abr = PbWriter()
            .int(28, playerTimeMs)          // player_time_ms
            .int(40, if (f.isVideo) 2 else 1) // enabled_track_types_bitfield: 1 = sound only, 2 = picture only
            .int(34, 2)                     // visibility
            .bool(22, false)                // client_viewport_is_flexible
            .int(29, 0).int(36, 0).int(39, 0)
            .bool(71, true)                 // enable_sabr_host_fallback
        if (f.isVideo && f.height > 0) abr.int(21, f.height) // sticky_resolution
        val w = PbWriter().msg(1, abr)
        if (inits.containsKey(f.itag)) w.msg(2, formatId(f)) // initialization_format_ids: no need to resend it
        held?.let { r ->
            w.msg(3, PbWriter().msg(1, formatId(f)).int(2, r.startMs).int(3, r.durationMs)
                .int(4, r.firstSegment).int(5, r.lastSegment)
                .msg(6, PbWriter().int(1, r.startMs).int(2, r.durationMs).int(3, 1000)))
        }
        w.bytes(5, ustreamerConfig)
        if (f.isVideo) w.msg(17, formatId(f)) else w.msg(16, formatId(f))
        val sc = PbWriter().msg(1, PbWriter().int(16, 1).string(17, clientVersion)).bytes(2, poToken)
        cookie?.let { sc.bytes(3, it) }
        for ((type, value) in contexts) {
            if (type in activeContexts) sc.msg(5, PbWriter().int(1, type).bytes(2, value)) else sc.int(6, type)
        }
        w.msg(19, sc)
        return w.toByteArray()
    }

    internal fun readAnswer(body: ByteArray): SabrAnswer {
        class Open(val itag: Int, val isInit: Boolean, val number: Int, val byteStart: Long, val startMs: Long, val durationMs: Long) {
            val data = ByteArrayOutputStream()
        }
        val open = HashMap<Int, Open>()
        val done = ArrayList<SabrSegment>()
        var protection: Int? = null
        var backoff = 0L
        for (p in Ump.parse(body)) when (p.type) {
            Ump.MEDIA_HEADER -> {
                val m = Pb.parse(p.data)
                val id = m.int(1) ?: 0
                val itag = m.int(3) ?: m.msg(13)?.int(1) ?: 0
                open[id] = Open(itag, (m.long(8) ?: 0L) != 0L, m.int(9) ?: 0, m.long(6) ?: -1L, m.long(11) ?: 0L, m.long(12) ?: 0L)
            }
            Ump.MEDIA -> if (p.data.isNotEmpty()) open[p.data[0].toInt() and 0xff]?.data?.write(p.data, 1, p.data.size - 1)
            Ump.MEDIA_END -> if (p.data.isNotEmpty()) open.remove(p.data[0].toInt() and 0xff)?.let { o ->
                val seg = SabrSegment(o.itag, o.isInit, o.number, o.byteStart, o.startMs, o.durationMs, o.data.toByteArray())
                if (seg.isInit) putInit(seg.itag, seg.data)
                done += seg
            }
            Ump.NEXT_REQUEST_POLICY -> {
                val m = Pb.parse(p.data)
                m.bytes(7)?.let { cookie = it }
                backoff = m.long(4) ?: 0L
            }
            Ump.SABR_REDIRECT -> Pb.parse(p.data).string(1)?.takeIf { it.startsWith("https://") }?.let { url = it }
            Ump.SABR_ERROR -> { val m = Pb.parse(p.data); throw SabrException("SABR ${m.string(1)} ${m.int(2)}") }
            Ump.RELOAD_PLAYER_RESPONSE -> throw SabrException("reload asked", reload = true)
            Ump.STREAM_PROTECTION_STATUS -> {
                protection = Pb.parse(p.data).int(1)
                if (protection == 3) throw SabrException("stream protection 3", attestation = true)
            }
            Ump.SABR_CONTEXT_UPDATE -> {
                val m = Pb.parse(p.data)
                val type = m.int(1); val value = m.bytes(3)
                if (type != null && value != null && value.isNotEmpty() && !(m.int(5) == 2 && contexts.containsKey(type))) {
                    contexts[type] = value
                    if ((m.long(4) ?: 0L) != 0L) activeContexts += type
                }
            }
            Ump.SABR_CONTEXT_SENDING_POLICY -> {
                val m = Pb.parse(p.data)
                m.all(1).forEach { (it as? Long)?.let { t -> activeContexts += t.toInt() } }
                m.all(2).forEach { (it as? Long)?.let { t -> activeContexts -= t.toInt() } }
                m.all(3).forEach { (it as? Long)?.let { t -> contexts.remove(t.toInt()) } }
            }
        }
        return SabrAnswer(done, protection, backoff)
    }
}

/**
 * One format of a [SabrSession] read as a plain file: bytes from any position, in order.
 * The player asks by byte position (a seek lands on a segment start it read from the sidx); this
 * turns the position into a time, asks SABR for that time, and hands back the original file's bytes.
 */
class SabrReader(private val s: SabrSession, private val f: SabrFormat) {
    companion object { private const val MAX_EMPTY = 5 }

    private var buf: ByteArray = ByteArray(0)
    private var bufPos = 0
    private var nextByte = 0L       // file position of the byte after what has been queued
    private var nextSegment = 1     // SABR numbers media segments from 1
    private var cursorMs = 0L
    private var held: SabrSession.BufferedRange? = null
    private val waiting = HashMap<Int, SabrSegment>()
    private var remaining = -1L
    internal var sleeper: (Long) -> Unit = { Thread.sleep(it) }

    /** Starts at file byte [pos]; answers how many bytes remain (-1 unknown). */
    fun open(pos: Long, length: Long = -1L): Long {
        waiting.clear(); held = null
        if (s.init(f.itag) == null) loadInit()
        val init = s.init(f.itag) ?: throw SabrException("no initialization for ${f.itag}")
        if (pos < init.size) {
            buf = init; bufPos = pos.toInt(); nextByte = init.size.toLong(); nextSegment = 1; cursorMs = 0
        } else {
            val sidx = s.sidx(f.itag) ?: throw SabrException("format ${f.itag} has no index; cannot start at $pos")
            val k = sidx.indexAt(pos)
            buf = ByteArray(0); bufPos = 0
            if (k < 0) nextSegment = Int.MAX_VALUE
            else { nextByte = pos; nextSegment = k + 1; cursorMs = sidx.timeMs(k) }
        }
        remaining = if (f.contentLength > 0) maxOf(0, f.contentLength - pos) else -1L
        if (length >= 0) remaining = if (remaining < 0) length else minOf(remaining, length)
        return remaining
    }

    /** The first answer at time 0 carries the initialization segment (and the first media ones, kept). */
    private fun loadInit() {
        repeat(3) {
            val a = s.fetch(f, 0, null)
            for (seg in a.segments) if (seg.itag == f.itag && !seg.isInit) waiting[seg.number] = seg
            if (s.init(f.itag) != null) return
            sleeper(if (a.backoffMs > 0) minOf(a.backoffMs, 3000) else 200)
        }
    }

    private fun lastSegment(): Int = s.sidx(f.itag)?.count ?: Int.MAX_VALUE

    /** Up to [length] bytes into [buffer], or -1 at the end. */
    fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return -1
        var empty = 0
        while (bufPos >= buf.size) {
            if (nextSegment > lastSegment()) return -1
            if (!fill()) {
                if (++empty >= MAX_EMPTY) throw SabrException("no data for segment $nextSegment of ${f.itag}")
            } else empty = 0
        }
        var n = minOf(length, buf.size - bufPos)
        if (remaining >= 0) n = minOf(n.toLong(), remaining).toInt()
        System.arraycopy(buf, bufPos, buffer, offset, n)
        bufPos += n
        if (remaining >= 0) remaining -= n
        return n
    }

    /** One request (unless the segment already came); queues every segment now in order. False when nothing usable came. */
    private fun fill(): Boolean {
        if (!waiting.containsKey(nextSegment)) {
            val a = s.fetch(f, cursorMs, held)
            for (seg in a.segments) if (seg.itag == f.itag && !seg.isInit && seg.number >= nextSegment) waiting[seg.number] = seg
            if (!waiting.containsKey(nextSegment)) {
                // A gap (the server went past this segment) or nothing yet: ask again from its start.
                s.sidx(f.itag)?.let { if (nextSegment - 1 < it.count) cursorMs = it.timeMs(nextSegment - 1) }
                held = null
                waiting.keys.removeAll { it < nextSegment }
                sleeper(if (a.backoffMs > 0) minOf(a.backoffMs, 3000) else 200)
                return false
            }
        }
        val out = ByteArrayOutputStream()
        val sidx = s.sidx(f.itag)
        while (true) {
            val seg = waiting.remove(nextSegment) ?: break
            val start = if (seg.byteStart >= 0) seg.byteStart else sidx?.starts?.getOrNull(nextSegment - 1) ?: nextByte
            if (start > nextByte) throw SabrException("segment ${seg.number} starts at $start, expected $nextByte")
            val skip = nextByte - start
            if (skip < seg.data.size) out.write(seg.data, skip.toInt(), seg.data.size - skip.toInt())
            nextByte = maxOf(nextByte, start + seg.data.size)
            val segStart = sidx?.takeIf { nextSegment - 1 < it.count }?.timeMs(nextSegment - 1) ?: seg.startMs
            val segEnd = sidx?.takeIf { nextSegment - 1 < it.count }?.endMs(nextSegment - 1) ?: (seg.startMs + seg.durationMs)
            held = held?.let { it.copy(durationMs = segEnd - it.startMs, lastSegment = seg.number) }
                ?: SabrSession.BufferedRange(segStart, segEnd - segStart, seg.number, seg.number)
            cursorMs = segEnd
            nextSegment++
        }
        buf = out.toByteArray(); bufPos = 0
        // Keep only what can still be used, so a long session does not grow without bound.
        waiting.keys.removeAll { it < nextSegment || it > nextSegment + 40 }
        return buf.isNotEmpty()
    }
}

/** [SabrReader] as a Media3 source. Uri: `sabr://<itag>`. */
@UnstableApi
class SabrDataSource(private val s: SabrSession) : BaseDataSource(true) {

    class Factory(private val s: SabrSession) : DataSource.Factory {
        override fun createDataSource(): DataSource = SabrDataSource(s)
    }

    companion object {
        fun uri(itag: Int): Uri = Uri.parse("sabr://$itag")
    }

    private var uri: Uri? = null
    private var reader: SabrReader? = null

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        val itag = dataSpec.uri.host?.toIntOrNull() ?: throw SabrException("bad uri ${dataSpec.uri}")
        transferInitializing(dataSpec)
        val r = SabrReader(s, s.format(itag))
        val len = r.open(dataSpec.position, if (dataSpec.length == C.LENGTH_UNSET.toLong()) -1L else dataSpec.length)
        reader = r
        transferStarted(dataSpec)
        return if (len < 0) C.LENGTH_UNSET.toLong() else len
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val n = reader?.read(buffer, offset, length) ?: return C.RESULT_END_OF_INPUT
        if (n < 0) return C.RESULT_END_OF_INPUT
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        if (reader != null) { reader = null; transferEnded() }
    }
}
