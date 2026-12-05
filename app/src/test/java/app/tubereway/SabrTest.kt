package app.tubereway

import app.tubereway.sabr.Pb
import app.tubereway.sabr.PbWriter
import app.tubereway.sabr.SabrException
import app.tubereway.sabr.SabrFormat
import app.tubereway.sabr.SabrReader
import app.tubereway.sabr.SabrSession
import app.tubereway.sabr.SabrTransport
import app.tubereway.sabr.Sidx
import app.tubereway.sabr.Ump
import app.tubereway.yt.WebYt
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * A fake SABR server over a fake fragmented MP4: init = ftyp + moov + sidx, then [SEGS] media
 * segments of [SEG_MS] each. It answers like the real one measured 2026-11-30: the init segment
 * unless the request lists the format as initialized, then the segments from the one holding the
 * requested time, [PER_ANSWER] at a time.
 */
private class FakeServer(val itag: Int = 136, val segs: Int = 12, val segBytes: (Int) -> Int = { 1000 + it * 37 }) {
    val segMs = 5000L
    val init: ByteArray
    val file: ByteArray
    val starts = LongArray(segs)
    var requests = 0
    var lastBody: ByteArray? = null
    val times = mutableListOf<Long>()
    var protection = 1
    var skipFirstOf = -1 // when ≥ 0: the first answer that would contain this segment leaves it out

    init {
        val ftyp = box("ftyp", ByteArray(16))
        val moov = box("moov", ByteArray(40))
        val sidxBody = ByteArrayOutputStream().apply {
            write(byteArrayOf(0, 0, 0, 0)); write(u32(1)); write(u32(1000)); write(u32(0)); write(u32(0))
            write(byteArrayOf(0, 0)); write(byteArrayOf((segs shr 8).toByte(), segs.toByte()))
            for (k in 0 until segs) { write(u32(segBytes(k).toLong())); write(u32(segMs)); write(u32(0x90000000L)) }
        }.toByteArray()
        init = ftyp + moov + box("sidx", sidxBody)
        val f = ByteArrayOutputStream(); f.write(init)
        for (k in 0 until segs) { starts[k] = f.size().toLong(); f.write(ByteArray(segBytes(k)) { ((k * 31 + it) % 251).toByte() }) }
        file = f.toByteArray()
    }

    val format get() = SabrFormat(itag, 1700000000000000L, null, true, 720, "video/mp4", "avc1.4d401f", 2_000_000, file.size.toLong())

    val transport = SabrTransport { _, body ->
        requests++; lastBody = body
        val req = Pb.parse(body)
        val time = req.msg(1)!!.long(28)!!
        times += time
        val initialized = req.all(2).isNotEmpty()
        val out = ByteArrayOutputStream()
        fun part(type: Int, data: ByteArray) { out.write(Ump.writeInt(type.toLong())); out.write(Ump.writeInt(data.size.toLong())); out.write(data) }
        part(Ump.STREAM_PROTECTION_STATUS, PbWriter().int(1, protection).toByteArray())
        var hid = 0
        fun seg(isInit: Boolean, n: Int, start: Long, data: ByteArray, startMs: Long) {
            part(Ump.MEDIA_HEADER, PbWriter().int(1, hid).int(3, itag).bool(8, isInit).int(9, n).int(6, start).int(11, startMs).int(12, if (isInit) 0 else segMs).toByteArray())
            // split the payload in two MEDIA parts, as the server does for big segments
            val h = data.size / 2
            part(Ump.MEDIA, byteArrayOf(hid.toByte()) + data.copyOfRange(0, h))
            part(Ump.MEDIA, byteArrayOf(hid.toByte()) + data.copyOfRange(h, data.size))
            part(Ump.MEDIA_END, byteArrayOf(hid.toByte()))
            hid++
        }
        if (!initialized) seg(true, 0, 0, init, 0)
        val first = (time / segMs).toInt().coerceAtMost(segs - 1)
        for (k in first until minOf(segs, first + PER_ANSWER)) {
            if (k == skipFirstOf) { skipFirstOf = -1; continue }
            val end = if (k + 1 < segs) starts[k + 1].toInt() else file.size
            seg(false, k + 1, starts[k], file.copyOfRange(starts[k].toInt(), end), k * segMs)
        }
        part(Ump.NEXT_REQUEST_POLICY, PbWriter().bytes(7, "cookie-$requests".toByteArray()).toByteArray())
        200 to out.toByteArray()
    }

    fun session() = SabrSession("https://rr1---sn-x.googlevideo.com/videoplayback?a=1", byteArrayOf(9, 9), "2.20261125.00.00",
        byteArrayOf(1, 2, 3), "aqz-KE-bpKQ", listOf(format), transport)

    companion object {
        const val PER_ANSWER = 4
        fun u32(v: Long) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
        fun box(type: String, body: ByteArray) = u32(8L + body.size) + type.toByteArray() + body
    }
}

private fun readAll(r: SabrReader): ByteArray {
    val out = ByteArrayOutputStream(); val b = ByteArray(777)
    while (true) { val n = r.read(b, 0, b.size); if (n < 0) break; out.write(b, 0, n) }
    return out.toByteArray()
}

class SabrTest {
    @Test fun `UMP integers round-trip at every length boundary`() {
        for (v in listOf(0L, 1, 127, 128, 16383, 16384, 2097151, 2097152, 268435455, 268435456, 4294967295L)) {
            val b = Ump.writeInt(v)
            assertEquals(v, Ump.readInt(b, 0)!!.first)
            assertEquals(b.size, Ump.readInt(b, 0)!!.second)
        }
        assertNull(Ump.readInt(byteArrayOf(0xc0.toByte(), 1), 0)) // cut inside a 3-byte number
    }

    @Test fun `protobuf fields round-trip`() {
        val m = Pb.parse(PbWriter().int(28, 300000L).string(17, "2.2026").msg(1, PbWriter().int(1, 136)).int(2, 1700000000000000L).toByteArray())
        assertEquals(300000L, m.long(28)); assertEquals("2.2026", m.string(17)); assertEquals(136, m.msg(1)!!.int(1)); assertEquals(1700000000000000L, m.long(2))
    }

    @Test fun `sidx maps byte positions to segments and times`() {
        val f = FakeServer()
        val sidx = Sidx.find(f.init)!!
        assertEquals(12, sidx.count)
        assertEquals(f.init.size.toLong(), sidx.starts[0])
        for (k in 0 until 12) { assertEquals(f.starts[k], sidx.starts[k]); assertEquals(k * 5000L, sidx.timeMs(k)); assertEquals(k, sidx.indexAt(f.starts[k] + 3)) }
        assertEquals(-1, sidx.indexAt(5)); assertEquals(-1, sidx.indexAt(f.file.size.toLong()))
    }

    @Test fun `reading from 0 gives the whole file byte for byte`() {
        val f = FakeServer(); val s = f.session()
        val r = SabrReader(s, f.format).also { it.sleeper = {} }
        assertEquals(f.file.size.toLong(), r.open(0))
        assertArrayEquals(f.file, readAll(r))
    }

    @Test fun `a seek to a segment start asks for that time and gives the rest of the file`() {
        val f = FakeServer(); val s = f.session()
        SabrReader(s, f.format).also { it.sleeper = {} }.open(0) // init now known, as after the first load
        val r = SabrReader(s, f.format).also { it.sleeper = {} }
        val pos = f.starts[7]
        assertEquals(f.file.size - pos, r.open(pos))
        val before = f.requests
        assertArrayEquals(f.file.copyOfRange(pos.toInt(), f.file.size), readAll(r))
        assertEquals(35000L, f.times[before]) // segment 8 (index 7) starts at 35 s
    }

    @Test fun `a position inside a segment skips to that byte`() {
        val f = FakeServer(); val s = f.session()
        val r = SabrReader(s, f.format).also { it.sleeper = {} }
        val pos = f.starts[5] + 123
        r.open(pos)
        assertArrayEquals(f.file.copyOfRange(pos.toInt(), f.file.size), readAll(r))
    }

    @Test fun `a segment the server skipped is asked for again`() {
        val f = FakeServer(); f.skipFirstOf = 6; val s = f.session()
        val r = SabrReader(s, f.format).also { it.sleeper = {} }
        r.open(0)
        assertArrayEquals(f.file, readAll(r))
    }

    @Test fun `the request carries the token, the format, the cookie and what is held`() {
        val f = FakeServer(); val s = f.session()
        val r = SabrReader(s, f.format).also { it.sleeper = {} }
        r.open(0); val b = ByteArray(f.init.size + 10); r.read(b, 0, b.size); r.read(b, 0, b.size)
        // force one more request after the first answer's segments
        readAll(r)
        val req = Pb.parse(f.lastBody!!)
        val sc = req.msg(19)!!
        assertArrayEquals(byteArrayOf(1, 2, 3), sc.bytes(2))
        assertTrue(sc.string(3)!!.startsWith("cookie-"))
        assertEquals("2.20261125.00.00", sc.msg(1)!!.string(17)); assertEquals(1, sc.msg(1)!!.int(16))
        assertEquals(136, req.msg(17)!!.int(1)); assertEquals(1700000000000000L, req.msg(17)!!.long(2))
        assertEquals(2, req.msg(1)!!.int(40)) // picture only
        assertNotNull(req.msg(3)) // buffered range
        assertEquals(1, req.msg(3)!!.int(4))
        assertArrayEquals(byteArrayOf(9, 9), req.bytes(5))
    }

    @Test fun `protection status 3 is an attestation failure`() {
        val f = FakeServer(); f.protection = 3; val s = f.session()
        try { SabrReader(s, f.format).also { it.sleeper = {} }.open(0); fail() } catch (e: SabrException) { assertTrue(e.attestation) }
    }

    @Test fun `a redirect moves every later request`() {
        val f = FakeServer(); val s = f.session()
        val body = ByteArrayOutputStream().apply {
            val d = PbWriter().string(1, "https://rr5---sn-y.googlevideo.com/videoplayback?b=2").toByteArray()
            write(Ump.writeInt(43)); write(Ump.writeInt(d.size.toLong())); write(d)
        }.toByteArray()
        s.readAnswer(body)
        assertEquals("https://rr5---sn-y.googlevideo.com/videoplayback?b=2", s.url)
    }

    @Test fun `page parsing finds the client, visitor data, player and BotGuard challenge`() {
        val r = """{"bgChallenge":{"program":"PRG","globalName":"trayride","interpreterUrl":{"privateDoNotAccessOrElseTrustedResourceUrlWrappedValue":"//www.google.com/js/th/abc.js"}}}"""
        val esc = r.map { if (it == '"' || it == '{' || it == '}') "\\x%02x".format(it.code) else it.toString() }.joinToString("")
        val html = """<script>ytcfg.set({"INNERTUBE_CLIENT_VERSION":"2.20261125.00.00","PLAYER_JS_URL":"/s/player/b485e332/player_ias.vflset/en_US/base.js"});</script>""" +
            """<script>ytcfg.set({"VISITOR_DATA":"Cgt1%3D%3D"});</script><script>window.ytAtN({'R': '$esc'});</script>"""
        val p = WebYt.parsePage(html)
        assertEquals("2.20261125.00.00", p.clientVersion)
        assertEquals("Cgt1==", p.visitorData)
        assertEquals("b485e332", p.playerId)
        assertEquals("PRG", p.challenge.program); assertEquals("trayride", p.challenge.globalName)
        assertEquals("https://www.google.com/js/th/abc.js", p.challenge.interpreterUrl)
    }

    @Test fun `JS string escapes decode`() {
        assertEquals("{\"a\":'b'}\n\\", WebYt.jsUnescape("\\x7b\\x22a\\x22:\\'b\\'\\x7d\\n\\\\"))
        assertEquals("é", WebYt.jsUnescape("\\u00e9"))
    }

    @Test fun `signature timestamp is read from the player`() {
        assertEquals(20779, WebYt.signatureTimestamp("var x={signatureTimestamp:20779,foo:1}"))
        assertEquals(20779, WebYt.signatureTimestamp("a.sts:20779,"))
    }

    @Test fun `web formats choose H264 at 30 fps and AAC`() {
        val sd = JSONObject("""{"adaptiveFormats":[
          {"itag":298,"mimeType":"video/mp4; codecs=\"avc1.4d4020\"","height":720,"bitrate":4000000,"lastModified":"1","contentLength":"100"},
          {"itag":136,"mimeType":"video/mp4; codecs=\"avc1.4d401f\"","height":720,"bitrate":2000000,"lastModified":"2","contentLength":"90"},
          {"itag":247,"mimeType":"video/webm; codecs=\"vp9\"","height":720,"bitrate":1500000,"lastModified":"3","contentLength":"80"},
          {"itag":137,"mimeType":"video/mp4; codecs=\"avc1.640028\"","height":1080,"bitrate":4500000,"lastModified":"4","contentLength":"200"},
          {"itag":140,"mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","bitrate":130000,"lastModified":"5","contentLength":"10"},
          {"itag":251,"mimeType":"audio/webm; codecs=\"opus\"","bitrate":140000,"lastModified":"6","contentLength":"11"}]}""")
        val fs = WebYt.formats(sd)
        val s = SabrSession("https://x/", ByteArray(0), "v", ByteArray(0), "id", fs) { _, _ -> 500 to ByteArray(0) }
        val (v, a) = WebYt.choose(s, 720)!!
        assertEquals(136, v.itag); assertEquals(140, a.itag); assertEquals(2L, v.lastModified)
        assertEquals(137, WebYt.choose(s, 1080)!!.first.itag)
        assertEquals(listOf(1080, 720), WebYt.heights(s))
    }
}
