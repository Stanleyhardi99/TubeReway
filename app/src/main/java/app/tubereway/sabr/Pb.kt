package app.tubereway.sabr

import java.io.ByteArrayOutputStream

/** The few protobuf pieces SABR needs: write varint and length-delimited fields, read them back. */
class PbWriter {
    private val out = ByteArrayOutputStream()

    private fun varint(v: Long) {
        var n = v
        while (true) {
            if (n and 0x7fL.inv() == 0L) { out.write(n.toInt()); return }
            out.write(((n and 0x7f) or 0x80).toInt())
            n = n ushr 7
        }
    }

    fun int(field: Int, v: Long): PbWriter { varint((field.toLong() shl 3) or 0); varint(v); return this }
    fun int(field: Int, v: Int): PbWriter = int(field, v.toLong())
    fun bool(field: Int, v: Boolean): PbWriter = int(field, if (v) 1L else 0L)
    fun bytes(field: Int, b: ByteArray): PbWriter { varint((field.toLong() shl 3) or 2); varint(b.size.toLong()); out.write(b); return this }
    fun string(field: Int, s: String): PbWriter = bytes(field, s.toByteArray())
    fun msg(field: Int, m: PbWriter): PbWriter = bytes(field, m.toByteArray())
    fun toByteArray(): ByteArray = out.toByteArray()
}

/** Fields of one message: number → values in order (Long for varints, ByteArray for length-delimited). */
class PbMessage(private val fields: Map<Int, List<Any>>) {
    fun long(f: Int): Long? = fields[f]?.firstOrNull() as? Long
    fun int(f: Int): Int? = long(f)?.toInt()
    fun bytes(f: Int): ByteArray? = fields[f]?.firstOrNull() as? ByteArray
    fun string(f: Int): String? = bytes(f)?.toString(Charsets.UTF_8)
    fun msg(f: Int): PbMessage? = bytes(f)?.let { Pb.parse(it) }
    fun all(f: Int): List<Any> = fields[f].orEmpty()

    companion object
}

object Pb {
    class PbError(m: String) : Exception(m)

    fun parse(b: ByteArray): PbMessage {
        val m = HashMap<Int, MutableList<Any>>()
        var i = 0
        fun varint(): Long {
            var r = 0L; var s = 0
            while (true) {
                if (i >= b.size) throw PbError("truncated varint")
                val c = b[i++].toInt() and 0xff
                r = r or ((c and 0x7f).toLong() shl s)
                if (c < 0x80) return r
                s += 7
                if (s > 63) throw PbError("varint too long")
            }
        }
        while (i < b.size) {
            val key = varint()
            val field = (key ushr 3).toInt()
            val v: Any = when ((key and 7).toInt()) {
                0 -> varint()
                1 -> { if (i + 8 > b.size) throw PbError("truncated"); b.copyOfRange(i, i + 8).also { i += 8 } }
                2 -> {
                    val len = varint().toInt()
                    if (len < 0 || i + len > b.size) throw PbError("truncated field $field")
                    b.copyOfRange(i, i + len).also { i += len }
                }
                5 -> { if (i + 4 > b.size) throw PbError("truncated"); b.copyOfRange(i, i + 4).also { i += 4 } }
                else -> throw PbError("wire type ${key and 7}")
            }
            m.getOrPut(field) { mutableListOf() }.add(v)
        }
        return PbMessage(m)
    }
}
