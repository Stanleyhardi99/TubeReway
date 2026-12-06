package app.tubereway.sabr

/**
 * The segment index (`sidx` box) at the end of a format's initialization bytes. It maps a byte
 * position in the file to the segment holding it and that segment's start time — what a seek needs,
 * because the player seeks by byte position and SABR answers by time.
 *
 * Measured 2026-11-30: SABR's initialization segment for itags 136/140 is ftyp + moov + sidx
 * (2,248 bytes for 136 = its initRange + indexRange), and media segment N starts at the byte the
 * sidx gives for reference N-1 (segment 1 at 2,248).
 */
class Sidx(val firstOffset: Long, val timescale: Long, val starts: LongArray, val sizes: LongArray, val times: LongArray, val durations: LongArray) {
    val count get() = starts.size

    /** 0-based reference holding byte [pos], or -1 before the first / past the last. */
    fun indexAt(pos: Long): Int {
        if (count == 0 || pos < starts[0]) return -1
        var lo = 0; var hi = count - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (starts[mid] <= pos) lo = mid else hi = mid - 1
        }
        return if (pos < starts[lo] + sizes[lo]) lo else -1
    }

    fun timeMs(i: Int): Long = times[i] * 1000 / timescale
    fun endMs(i: Int): Long = (times[i] + durations[i]) * 1000 / timescale

    companion object {
        /** Finds and reads the sidx box in [init] (the bytes from the start of the file). */
        fun find(init: ByteArray): Sidx? {
            var i = 0
            while (i + 8 <= init.size) {
                var size = u32(init, i)
                val type = String(init, i + 4, 4, Charsets.ISO_8859_1)
                var header = 8
                if (size == 1L) { if (i + 16 > init.size) return null; size = u64(init, i + 8); header = 16 }
                if (size < header) return null
                if (type == "sidx") return parse(init, i, size.toInt(), header)
                i += size.toInt()
            }
            return null
        }

        private fun parse(b: ByteArray, boxStart: Int, boxSize: Int, header: Int): Sidx? {
            if (boxStart + boxSize > b.size) return null
            var p = boxStart + header
            val version = b[p].toInt() and 0xff
            p += 4 // version + flags
            p += 4 // reference_ID
            val timescale = u32(b, p); p += 4
            val earliest: Long; val firstOffset: Long
            if (version == 0) { earliest = u32(b, p); firstOffset = u32(b, p + 4); p += 8 }
            else { earliest = u64(b, p); firstOffset = u64(b, p + 8); p += 16 }
            p += 2 // reserved
            val n = ((b[p].toInt() and 0xff) shl 8) or (b[p + 1].toInt() and 0xff); p += 2
            val starts = LongArray(n); val sizes = LongArray(n); val times = LongArray(n); val durs = LongArray(n)
            var off = boxStart.toLong() + boxSize + firstOffset
            var t = earliest
            for (k in 0 until n) {
                if (p + 12 > b.size) return null
                val ref = u32(b, p)
                sizes[k] = ref and 0x7fffffffL
                durs[k] = u32(b, p + 4)
                starts[k] = off; times[k] = t
                off += sizes[k]; t += durs[k]
                p += 12
            }
            return Sidx(boxStart.toLong() + boxSize + firstOffset, timescale, starts, sizes, times, durs)
        }

        private fun u32(b: ByteArray, p: Int): Long =
            ((b[p].toLong() and 0xff) shl 24) or ((b[p + 1].toLong() and 0xff) shl 16) or ((b[p + 2].toLong() and 0xff) shl 8) or (b[p + 3].toLong() and 0xff)

        private fun u64(b: ByteArray, p: Int): Long = (u32(b, p) shl 32) or u32(b, p + 4)
    }
}
