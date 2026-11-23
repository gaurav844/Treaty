package com.example.treaty.wear.spike

import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

const val TAG = "TetherSpike"

object BleUuids {
    private fun sig(short: Int): UUID = UUID.fromString("%08x-0000-1000-8000-00805f9b34fb".format(short))

    // Tether custom service (PLAN.md §4). Base 7b37xxxx-ef2c-4062-9356-81a06ec80dc8
    val TETHER_SERVICE: UUID = UUID.fromString("7b370001-ef2c-4062-9356-81a06ec80dc8")
    val TETHER_INFO: UUID = UUID.fromString("7b370002-ef2c-4062-9356-81a06ec80dc8")

    // Apple Notification Center Service
    val ANCS_SERVICE: UUID = UUID.fromString("7905F431-B5CE-4E99-A40F-4B1E122D00D0")
    val ANCS_NOTIFICATION_SOURCE: UUID = UUID.fromString("9FBF120D-6301-42D9-8C58-25E699A21DBD")
    val ANCS_CONTROL_POINT: UUID = UUID.fromString("69D1D8F3-45E1-49A8-9821-9BBDFDAAD9D9")
    val ANCS_DATA_SOURCE: UUID = UUID.fromString("22EAC6E9-24D6-4BB5-BE44-B36ACE7C7BFB")

    // Apple Media Service (only checked for presence in Phase 0)
    val AMS_SERVICE: UUID = UUID.fromString("89D3502B-0F36-433A-8EF4-C502AD55F8DC")

    // Current Time Service
    val CTS_SERVICE: UUID = sig(0x1805)
    val CTS_CURRENT_TIME: UUID = sig(0x2A2B)

    val CCCD: UUID = sig(0x2902)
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
