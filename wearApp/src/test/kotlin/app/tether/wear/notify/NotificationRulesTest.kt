package app.tether.wear.notify

import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NotificationRulesTest {
    private val zone = ZoneId.of("Asia/Kolkata")

    private fun ms(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int) =
        LocalDateTime.of(y, mo, d, h, mi, s).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun parsesAncsDateInLocalTime() {
        assertEquals(ms(2026, 12, 2, 14, 5, 9), NotificationRules.parseAncsDate("20261202T140509", zone))
    }

    @Test
    fun malformedOrEmptyDateIsNull() {
        assertNull(NotificationRules.parseAncsDate("", zone))
        assertNull(NotificationRules.parseAncsDate("2026-12-02 14:05", zone))
        assertNull(NotificationRules.parseAncsDate("20261302T140509", zone))
    }

    @Test
    fun notificationIdIsNonNegativeAndStable() {
        assertEquals(42, NotificationRules.notificationId(42))
        assertEquals(0x7FFF_FFFF, NotificationRules.notificationId(0xFFFF_FFFFL))
        assertTrue(NotificationRules.notificationId(0x8000_0000L) >= 0)
    }

    @Test
    fun replayedNotificationPostedOnlyIfItArrivedWhileAway() {
        val lost = ms(2026, 12, 2, 10, 0, 0)
        assertTrue(NotificationRules.shouldPostReplayed(ms(2026, 12, 2, 10, 3, 0), lost))
        assertTrue(NotificationRules.shouldPostReplayed(lost - 30_000, lost)) // within slack
        assertFalse(NotificationRules.shouldPostReplayed(ms(2026, 12, 2, 9, 0, 0), lost))
        assertFalse(NotificationRules.shouldPostReplayed(null, lost))
    }

    @Test
    fun firstLinkNeverReplaysHistory() {
        assertFalse(NotificationRules.shouldPostReplayed(ms(2026, 12, 2, 10, 0, 0), lastLossMs = 0))
    }

    @Test
    fun reconcileSets() {
        val onIphone = setOf(1L, 2L, 3L)
        val shown = setOf(2L, 9L)
        assertEquals(setOf(1L, 3L), NotificationRules.toFetch(onIphone, shown))
        assertEquals(setOf(9L), NotificationRules.stale(onIphone, shown))
    }
}
