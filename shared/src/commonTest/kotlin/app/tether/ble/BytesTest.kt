package app.tether.ble

import app.tether.bytes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class BytesTest {

    @Test
    fun readsLittleEndian() {
        val r = ByteReader(bytes(0xFF, 0x34, 0x12, 0x78, 0x56, 0x34, 0x12, 0x80))
        assertEquals(255, r.u8())
        assertEquals(0x1234, r.u16())
        assertEquals(0x12345678L, r.u32())
        assertEquals(-128, r.s8())
        assertEquals(0, r.remaining)
    }

    @Test
    fun shortPacketFailsWithoutMovingOn() {
        val r = ByteReader(bytes(1, 2, 3))
        assertFailsWith<IllegalArgumentException> { r.u32() }
        assertEquals(0, r.position)
    }

    @Test
    fun writerRejectsValuesThatWouldTruncate() {
        assertFailsWith<IllegalArgumentException> { ByteWriter().u8(256) }
        assertFailsWith<IllegalArgumentException> { ByteWriter().u16(-1) }
        assertFailsWith<IllegalArgumentException> { ByteWriter().u32(0x1_0000_0000L) }
    }

    @Test
    fun u64RoundTripsIncludingTheTopBit() {
        for (v in listOf(0L, 1L, Long.MAX_VALUE, -1L, Long.MIN_VALUE)) {
            assertEquals(v, ByteReader(ByteWriter().u64(v).toByteArray()).u64())
        }
    }

    @Test
    fun readsNulTerminatedStrings() {
        val r = ByteReader(bytes('a'.code, 'b'.code, 0, 7))
        assertEquals("ab", r.nulTerminatedUtf8OrNull())
        assertEquals(7, r.u8())
        assertNull(ByteReader(bytes('a'.code)).nulTerminatedUtf8OrNull())
    }

    @Test
    fun formatsHexAndUuids() {
        assertEquals("00 7f ff", bytes(0, 0x7F, 0xFF).toHex())
        assertEquals("00002a2b-0000-1000-8000-00805f9b34fb", BleUuids.CTS_CURRENT_TIME)
        assertEquals("7b370003-ef2c-4062-9356-81a06ec80dc8", BleUuids.TETHER_CONTROL_POINT)
        assertContentEquals(bytes(0x34, 0x12), ByteWriter().u16(0x1234).toByteArray())
    }
}
