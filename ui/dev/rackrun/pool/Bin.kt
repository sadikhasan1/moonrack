package dev.rackrun.pool

// Reading and writing replays byte by byte, in exactly the layout Java's DataOutputStream uses
// (big-endian numbers, strings as a two-byte length then modified UTF-8), so files saved by
// earlier versions of the app still open, and the phone and the browser share one format.

/** Writes numbers and strings into bytes. */
class DataOut {
    private var buf = ByteArray(256)
    private var n = 0

    private fun room(k: Int) {
        if (n + k <= buf.size) return
        buf = buf.copyOf(maxOf(buf.size * 2, n + k))
    }

    fun writeByte(v: Int) { room(1); buf[n++] = v.toByte() }
    fun writeBoolean(v: Boolean) = writeByte(if (v) 1 else 0)
    fun writeShort(v: Int) { room(2); buf[n++] = (v shr 8).toByte(); buf[n++] = v.toByte() }
    fun writeInt(v: Int) { room(4); for (s in intArrayOf(24, 16, 8, 0)) buf[n++] = (v shr s).toByte() }
    fun writeFloat(v: Float) = writeInt(v.toRawBits())
    fun write(b: ByteArray) { room(b.size); b.copyInto(buf, n); n += b.size }

    fun writeUTF(s: String) {
        val body = DataOut()
        for (c in s) {
            val k = c.code
            when {
                k in 1..0x7F -> body.writeByte(k)
                k <= 0x7FF -> { body.writeByte(0xC0 or (k shr 6)); body.writeByte(0x80 or (k and 0x3F)) }
                else -> { body.writeByte(0xE0 or (k shr 12)); body.writeByte(0x80 or ((k shr 6) and 0x3F)); body.writeByte(0x80 or (k and 0x3F)) }
            }
        }
        writeShort(body.n)
        write(body.toByteArray())
    }

    fun toByteArray(): ByteArray = buf.copyOf(n)
}

/** Reads what [DataOut] (or Java's DataOutputStream) wrote. Reading past the end throws. */
class DataIn(private val b: ByteArray) {
    var pos = 0
        private set

    fun hasRemaining() = pos < b.size

    /** Jumps to the end, as ByteBuffer's position(limit()) did: nothing more is read. */
    fun skipToEnd() { pos = b.size }

    private fun u8(): Int {
        if (pos >= b.size) throw IndexOutOfBoundsException("end of data")
        return b[pos++].toInt() and 0xFF
    }

    fun readByte(): Byte = u8().toByte()
    fun readBoolean() = u8() != 0
    fun readShort(): Short = ((u8() shl 8) or u8()).toShort()
    fun readInt(): Int = (u8() shl 24) or (u8() shl 16) or (u8() shl 8) or u8()
    fun readFloat(): Float = Float.fromBits(readInt())
    fun readFully(out: ByteArray) { for (i in out.indices) out[i] = readByte() }

    fun readUTF(): String {
        val len = ((u8() shl 8) or u8())
        val end = pos + len
        val sb = StringBuilder()
        while (pos < end) {
            val a = u8()
            when {
                a < 0x80 -> sb.append(a.toChar())
                a shr 5 == 0x6 -> sb.append((((a and 0x1F) shl 6) or (u8() and 0x3F)).toChar())
                else -> sb.append((((a and 0x0F) shl 12) or ((u8() and 0x3F) shl 6) or (u8() and 0x3F)).toChar())
            }
        }
        return sb.toString()
    }

    // the names ByteBuffer gave these, for the replay track
    val int: Int get() = readInt()
    val short: Short get() = readShort()
    fun get(): Byte = readByte()
}
