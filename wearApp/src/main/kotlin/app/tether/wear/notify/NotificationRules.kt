package app.tether.wear.notify

import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Pure decisions for mirroring iPhone notifications (JVM unit-tested). */
object NotificationRules {
    private val ANCS_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")

    /** Notifications replayed after a reconnect are posted if dated at most this long before the link was lost. */
    const val LOSS_SLACK_MS = 60_000L

    /** ANCS Date attribute (`yyyyMMdd'T'HHmmSS`, the iPhone's local time) to epoch ms; null if absent or malformed. */
    fun parseAncsDate(s: String, zone: ZoneId = ZoneId.systemDefault()): Long? =
        runCatching { LocalDateTime.parse(s, ANCS_DATE).atZone(zone).toInstant().toEpochMilli() }.getOrNull()

    /** Android notification id for an ANCS uid (uids are u32; ids are Int). */
    fun notificationId(uid: Long): Int = (uid and 0x7FFF_FFFFL).toInt()

    /**
     * Whether a notification that iOS replayed as PreExisting after (re)subscribing should appear on the watch: only
     * if it arrived while the link was down, i.e. dated after the last link loss. Never on the very first link
     * ([lastLossMs] = 0), which would flood the watch with the whole iPhone history.
     */
    fun shouldPostReplayed(dateMs: Long?, lastLossMs: Long): Boolean =
        lastLossMs > 0 && dateMs != null && dateMs >= lastLossMs - LOSS_SLACK_MS

    /** Of the uids iOS currently has, those to fetch: everything the watch doesn't already show. */
    fun toFetch(onIphone: Set<Long>, shownOnWatch: Set<Long>): Set<Long> = onIphone - shownOnWatch

    /** Watch notifications to remove after a reconnect: cleared on the iPhone while the link was down. */
    fun stale(onIphone: Set<Long>, shownOnWatch: Set<Long>): Set<Long> = shownOnWatch - onIphone
}
