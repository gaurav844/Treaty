package app.tether.proto

/** CRC-32 (IEEE 802.3, the zlib/PNG one: reflected, poly 0xEDB88320). BATCH_END carries it over a batch's frames. */
class Crc32 {
    private var crc = 0xFFFF_FFFFL

    fun update(bytes: ByteArray): Crc32 = apply {
        for (b in bytes) {
            crc = TABLE[((crc xor (b.toLong() and 0xFF)) and 0xFF).toInt()] xor (crc ushr 8)
        }
    }

    val value: Long get() = crc xor 0xFFFF_FFFFL

    companion object {
        private val TABLE = LongArray(256) { n ->
            var c = n.toLong()
            repeat(8) { c = if (c and 1L != 0L) 0xEDB8_8320L xor (c ushr 1) else c ushr 1 }
            c
        }

        fun of(vararg chunks: ByteArray): Long = Crc32().apply { chunks.forEach { update(it) } }.value

        fun of(chunks: Iterable<ByteArray>): Long = Crc32().apply { chunks.forEach { update(it) } }.value
    }
}
