package app.tether.ble

/** Little-endian reader (Bluetooth byte order). Throws [IllegalArgumentException] on a short packet. */
internal class ByteReader(private val bytes: ByteArray, start: Int = 0) {
    var position: Int = start
        private set

    val remaining: Int get() = bytes.size - position

    fun u8(): Int = take(1) { bytes[it].toInt() and 0xFF }

    fun s8(): Int = take(1) { bytes[it].toInt() }

    fun u16(): Int = take(2) { bytes.u16At(it) }

    fun u32(): Long = take(4) { bytes.u32At(it) }

    /** Unsigned on the wire; values above [Long.MAX_VALUE] wrap negative, which no Tether counter reaches. */
    fun u64(): Long = take(8) { bytes.u32At(it) or (bytes.u32At(it + 4) shl 32) }

    fun bytes(n: Int): ByteArray = take(n) { bytes.copyOfRange(it, it + n) }

    fun utf8(n: Int): String = take(n) { bytes.decodeToString(it, it + n) }

    /** Reads up to (not including) the next NUL and skips it; null if there is no NUL yet. */
    fun nulTerminatedUtf8OrNull(): String? {
        val nul = (position until bytes.size).firstOrNull { bytes[it] == 0.toByte() } ?: return null
        val s = bytes.decodeToString(position, nul)
        position = nul + 1
        return s
    }

    fun rest(): ByteArray = bytes(remaining)

    private inline fun <T> take(n: Int, read: (Int) -> T): T {
        require(n >= 0 && remaining >= n) { "packet too short: need $n more bytes at offset $position, have $remaining" }
        val v = read(position)
        position += n
        return v
    }
}

/** Little-endian writer. Range checks catch values that would silently truncate on the wire. */
internal class ByteWriter(capacity: Int = 32) {
    private var buf = ByteArray(capacity)
    var size: Int = 0
        private set

    fun u8(v: Int) = apply {
        require(v in 0..0xFF) { "u8 out of range: $v" }
        put(v.toByte())
    }

    fun s8(v: Int) = apply {
        require(v in -128..127) { "s8 out of range: $v" }
        put(v.toByte())
    }

    fun u16(v: Int) = apply {
        require(v in 0..0xFFFF) { "u16 out of range: $v" }
        put(v.toByte()); put((v shr 8).toByte())
    }

    fun u32(v: Long) = apply {
        require(v in 0..0xFFFF_FFFFL) { "u32 out of range: $v" }
        for (s in 0 until 4) put((v shr (8 * s)).toByte())
    }

    fun u64(v: Long) = apply {
        for (s in 0 until 8) put((v shr (8 * s)).toByte())
    }

    fun bytes(b: ByteArray) = apply { b.forEach(::put) }

    fun utf8(s: String) = bytes(s.encodeToByteArray())

    fun toByteArray(): ByteArray = buf.copyOf(size)

    private fun put(b: Byte) {
        if (size == buf.size) buf = buf.copyOf(maxOf(16, buf.size * 2))
        buf[size++] = b
    }
}

internal fun ByteArray.u8At(i: Int): Int = this[i].toInt() and 0xFF

internal fun ByteArray.u16At(i: Int): Int = u8At(i) or (u8At(i + 1) shl 8)

internal fun ByteArray.u32At(i: Int): Long =
    u8At(i).toLong() or (u8At(i + 1).toLong() shl 8) or (u8At(i + 2).toLong() shl 16) or (u8At(i + 3).toLong() shl 24)

fun ByteArray.toHex(): String = joinToString(" ") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
