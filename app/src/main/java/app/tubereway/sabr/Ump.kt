package app.tubereway.sabr

/**
 * YouTube's "UMP" framing (the body of a SABR answer): a stream of parts, each `type`, `size`,
 * `size` bytes. Its integers are NOT protobuf varints: the first byte's leading 1-bits give the
 * length (0xxxxxxx → 1 byte, 10 → 2, 110 → 3, 1110 → 4, 1111 → 4 more bytes, little-endian).
 */
object Ump {
    class UmpError(m: String) : Exception(m)

    data class Part(val type: Int, val data: ByteArray)

    /** (value, next offset), or null when [b] ends inside the number. */
    internal fun readInt(b: ByteArray, at: Int): Pair<Long, Int>? {
        if (at >= b.size) return null
        val f = b[at].toInt() and 0xff
        val n = when { f < 128 -> 1; f < 192 -> 2; f < 224 -> 3; f < 240 -> 4; else -> 5 }
        if (at + n > b.size) return null
        fun u(k: Int): Long = (b[at + k].toLong() and 0xff)
        val v = when (n) {
            1 -> f.toLong()
            2 -> (f and 0x3f).toLong() or (u(1) shl 6)
            3 -> (f and 0x1f).toLong() or (u(1) shl 5) or (u(2) shl 13)
            4 -> (f and 0x0f).toLong() or (u(1) shl 4) or (u(2) shl 12) or (u(3) shl 20)
            else -> u(1) or (u(2) shl 8) or (u(3) shl 16) or (u(4) shl 24)
        }
        return v to at + n
    }

    /** Encodes [v] the way [readInt] reads it (tests and fakes). */
    internal fun writeInt(v: Long): ByteArray = when {
        v < 128 -> byteArrayOf(v.toByte())
        v < 16384 -> byteArrayOf((0x80 or (v and 0x3f).toInt()).toByte(), (v shr 6).toByte())
        v < 2097152 -> byteArrayOf((0xc0 or (v and 0x1f).toInt()).toByte(), (v shr 5).toByte(), (v shr 13).toByte())
        v < 268435456 -> byteArrayOf((0xe0 or (v and 0x0f).toInt()).toByte(), (v shr 4).toByte(), (v shr 12).toByte(), (v shr 20).toByte())
        else -> byteArrayOf(0xf0.toByte(), v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
    }

    fun parse(b: ByteArray): List<Part> {
        val out = ArrayList<Part>()
        var i = 0
        while (i < b.size) {
            val (type, a) = readInt(b, i) ?: throw UmpError("cut inside a part type")
            val (size, c) = readInt(b, a) ?: throw UmpError("cut inside a part size")
            if (size < 0 || c + size > b.size) throw UmpError("part $type cut short")
            out += Part(type.toInt(), b.copyOfRange(c, c + size.toInt()))
            i = c + size.toInt()
        }
        return out
    }

    const val MEDIA_HEADER = 20
    const val MEDIA = 21
    const val MEDIA_END = 22
    const val NEXT_REQUEST_POLICY = 35
    const val FORMAT_INITIALIZATION_METADATA = 42
    const val SABR_REDIRECT = 43
    const val SABR_ERROR = 44
    const val RELOAD_PLAYER_RESPONSE = 46
    const val SABR_CONTEXT_UPDATE = 57
    const val STREAM_PROTECTION_STATUS = 58
    const val SABR_CONTEXT_SENDING_POLICY = 59
}
