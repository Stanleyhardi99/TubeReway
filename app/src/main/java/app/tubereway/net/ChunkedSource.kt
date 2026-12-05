package app.tubereway.net

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener

/**
 * Reads a googlevideo stream in bounded pieces.
 *
 * ⛔ An open-ended range is refused. Measured 2026-11-30 from Iran on an IOS-client stream:
 * `Range: bytes=0-99999` → 206, `Range: bytes=0-` → 403, for every format tried (135, 298, 399).
 * Media3 asks for `bytes=N-` when it plays from N, so this source asks for [CHUNK] bytes at a time
 * and moves to the next piece itself when one runs out; the player sees one continuous stream.
 */
@UnstableApi
class ChunkedSource(private val inner: HttpDataSource) : DataSource {

    companion object {
        /** Measured: an audio stream (itag 140) gave 206 for 1 MiB and 403 for 4 MiB; video took 4 MiB. */
        const val CHUNK = 1L * 1024 * 1024
        private val TOTAL = Regex("""/(\d+)\s*$""")

        /** The resource's full length from `Content-Range: bytes a-b/total`, or null. */
        internal fun totalFrom(contentRange: String?): Long? = contentRange?.let { TOTAL.find(it)?.groupValues?.get(1)?.toLongOrNull() }
    }

    class Factory(private val inner: HttpDataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = ChunkedSource(inner.createDataSource())
    }

    private var spec: DataSpec? = null
    private var pos = 0L
    private var end = C.LENGTH_UNSET.toLong() // exclusive; unset until the first answer says
    private var chunkLeft = 0L
    private var open = false

    override fun addTransferListener(transferListener: TransferListener) = inner.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        spec = dataSpec
        pos = dataSpec.position
        // ⛔ A range past the end is refused with 403, not 416 (measured on an audio stream shorter
        // than one piece), so the stream's own `clen` bounds every request from the start.
        val clen = dataSpec.uri.getQueryParameter("clen")?.toLongOrNull()
        end = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() -> pos + dataSpec.length
            clen != null -> clen
            else -> C.LENGTH_UNSET.toLong()
        }
        if (end != C.LENGTH_UNSET.toLong() && pos >= end) return 0
        openChunk()
        return if (end == C.LENGTH_UNSET.toLong()) C.LENGTH_UNSET.toLong() else end - dataSpec.position
    }

    private fun openChunk() {
        val want = if (end == C.LENGTH_UNSET.toLong()) CHUNK else minOf(CHUNK, end - pos)
        val got = inner.open(spec!!.subrange(pos - spec!!.position, want))
        open = true
        chunkLeft = if (got == C.LENGTH_UNSET.toLong()) want else got
        if (end == C.LENGTH_UNSET.toLong()) {
            val total = totalFrom(inner.responseHeaders["Content-Range"]?.firstOrNull() ?: inner.responseHeaders["content-range"]?.firstOrNull())
            if (total != null) end = total
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        while (true) {
            if (end != C.LENGTH_UNSET.toLong() && pos >= end) return C.RESULT_END_OF_INPUT
            val n = if (chunkLeft > 0) inner.read(buffer, offset, minOf(length.toLong(), chunkLeft).toInt()) else C.RESULT_END_OF_INPUT
            if (n != C.RESULT_END_OF_INPUT) {
                pos += n; chunkLeft -= n
                return n
            }
            // This piece is done: the next one, unless the whole stream is.
            inner.close(); open = false
            if (end == C.LENGTH_UNSET.toLong() || pos >= end) return C.RESULT_END_OF_INPUT
            openChunk()
        }
    }

    override fun getUri(): Uri? = inner.uri

    override fun getResponseHeaders(): Map<String, List<String>> = inner.responseHeaders

    override fun close() {
        if (open) { inner.close(); open = false }
    }
}
