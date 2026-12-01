package app.tether.cts

import app.tether.bytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CtsCodecTest {

    @Test
    fun decodesCurrentTime() {
        val t = CurrentTime.decode(bytes(0xEA, 0x07, 11, 23, 19, 30, 5, 1, 128, 0x01))
        assertEquals(2026, t.year)
        assertEquals(11, t.month)
        assertEquals(23, t.day)
        assertEquals(1, t.dayOfWeek)
        assertTrue(t.manuallyAdjusted)
        assertEquals("2026-11-23 19:30:05 dow=1 frac=128/256 adjust=0x01", t.toString())
    }

    @Test
    fun rejectsShortCurrentTime() {
        assertFailsWith<IllegalArgumentException> { CurrentTime.decode(bytes(0xEA, 0x07, 11)) }
    }

    @Test
    fun decodesLocalTimeInfo() {
        val ist = LocalTimeInfo.decode(bytes(22, 0)) // UTC+5:30, no DST
        assertEquals(330, ist.utcOffsetMinutes)

        val westWithDst = LocalTimeInfo.decode(bytes(-32 and 0xFF, 4)) // UTC−8 + 1 h DST
        assertEquals(-32, westWithDst.timeZoneQuarterHours)
        assertEquals(-420, westWithDst.utcOffsetMinutes)
    }

    @Test
    fun unknownLocalTimeFieldsAreNull() {
        val unknown = LocalTimeInfo.decode(bytes(0x80, 255))
        assertNull(unknown.timeZoneQuarterHours)
        assertNull(unknown.dstOffsetMinutes)
        assertNull(unknown.utcOffsetMinutes)
    }
}
