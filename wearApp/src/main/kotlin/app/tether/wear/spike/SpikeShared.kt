package app.tether.wear.spike

import android.util.Log
import app.tether.ble.BleUuids
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

const val TAG = "TetherSpike"

/** [BleUuids] (shared, strings) as platform UUIDs. */
object GattUuids {
    private fun u(s: String): UUID = UUID.fromString(s)

    val TETHER_SERVICE: UUID = u(BleUuids.TETHER_SERVICE)
    val TETHER_INFO: UUID = u(BleUuids.TETHER_INFO)
    val ANCS_SERVICE: UUID = u(BleUuids.ANCS_SERVICE)
    val ANCS_NOTIFICATION_SOURCE: UUID = u(BleUuids.ANCS_NOTIFICATION_SOURCE)
    val ANCS_CONTROL_POINT: UUID = u(BleUuids.ANCS_CONTROL_POINT)
    val ANCS_DATA_SOURCE: UUID = u(BleUuids.ANCS_DATA_SOURCE)
    val AMS_SERVICE: UUID = u(BleUuids.AMS_SERVICE)
    val CTS_SERVICE: UUID = u(BleUuids.CTS_SERVICE)
    val CTS_CURRENT_TIME: UUID = u(BleUuids.CTS_CURRENT_TIME)
    val CCCD: UUID = u(BleUuids.CCCD)
}

/** Process-wide log + status for the spike UI. Every line also goes to logcat under [TAG]. */
object SpikeStatus {
    @Volatile var link: String = "service not started"
    @Volatile var bond: String = "-"
    @Volatile var mtu: Int = 23
    @Volatile var ancs: String = "-"

    private val lines = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun log(msg: String) {
        Log.i(TAG, msg)
        synchronized(lines) {
            lines.addFirst("${fmt.format(Date())} $msg")
            while (lines.size > 40) lines.removeLast()
        }
    }

    fun warn(msg: String, t: Throwable? = null) {
        Log.w(TAG, msg, t)
        log("WARN $msg${t?.let { ": ${it.message}" } ?: ""}")
    }

    fun render(): String = buildString {
        appendLine("Tether spike")
        appendLine("link: $link")
        appendLine("bond: $bond   mtu: $mtu")
        appendLine("ancs: $ancs")
        appendLine()
        synchronized(lines) { lines.forEach { appendLine(it) } }
    }
}
