package app.tether.wear.ble

import app.tether.ble.toHex
import app.tether.cts.CurrentTime
import app.tether.wear.log.TetherLog
import app.tether.wear.status.LinkInfo
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/**
 * Reads the iPhone's Current Time. Used once per link and as the link heartbeat: a GATT read is a real round trip
 * over LE, so it fails or times out when the LE link is dead even if the stack never reported a disconnect
 * (Phase 0: LE died while Classic stayed up and nothing noticed for 8 minutes).
 */
class CtsClient(private val gatt: GattClient) {

    val isAvailable: Boolean get() = gatt.characteristic(GattUuids.CTS_SERVICE, GattUuids.CTS_CURRENT_TIME) != null

    /** [done] gets true when the iPhone answered. */
    fun read(why: String, done: (ok: Boolean) -> Unit) {
        val c = gatt.characteristic(GattUuids.CTS_SERVICE, GattUuids.CTS_CURRENT_TIME)
        if (c == null) {
            TetherLog.w("CTS not exposed by the iPhone ($why)")
            done(false)
            return
        }
        gatt.read(c, "read CTS ($why)") { status, value ->
            if (status != 0 || value == null) {
                TetherLog.w("CTS read ($why) failed status=$status")
                done(false)
                return@read
            }
            val watch = LocalDateTime.now().withNano(0)
            val t = runCatching { CurrentTime.decode(value) }.getOrNull()
            if (t == null) {
                TetherLog.w("CTS ($why): undecodable ${value.toHex()}")
            } else {
                val phone = LocalDateTime.of(t.year, t.month, t.day, t.hours, t.minutes, t.seconds)
                val drift = ChronoUnit.SECONDS.between(phone, watch)
                LinkInfo.driftSeconds = drift
                TetherLog.i("CTS ($why): iPhone $t, watch-iPhone drift ${drift}s")
            }
            LinkInfo.lastHeartbeat = watch.toLocalTime().toString()
            done(true)
        }
    }
}
