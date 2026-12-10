package app.tether.wear.log

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Logcat under [TAG], an in-memory ring for the status screen, and a small rotating file on the watch
 * (`files/tether.log` + `.1`, [FILE_MAX] each) so intermittent problems can be diagnosed after adb was disconnected:
 * `adb shell run-as app.tether.wear cat files/tether.log`.
 * Never log notification titles or message text here: these logs end up in saved test logs.
 */
object TetherLog {
    const val TAG = "Tether"
    private const val RING = 40
    private const val FILE_MAX = 512 * 1024L

    private val lines = ArrayDeque<String>()
    private val time = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val stamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    @Volatile private var file: File? = null

    /** Enables the file log; call from every entry point (service, activity, receivers). */
    fun init(context: Context) {
        if (file == null) file = File(context.applicationContext.filesDir, "tether.log")
    }

    fun i(msg: String) {
        Log.i(TAG, msg)
        remember(msg)
        append("I", msg)
    }

    fun w(msg: String, t: Throwable? = null) {
        Log.w(TAG, msg, t)
        val line = "$msg${t?.let { ": ${it.javaClass.simpleName}: ${it.message}" } ?: ""}"
        remember("WARN $line")
        append("W", line)
    }

    fun recent(): List<String> = synchronized(lines) { lines.toList() }

    private fun remember(msg: String) = synchronized(lines) {
        lines.addFirst("${time.format(Date())} $msg")
        while (lines.size > RING) lines.removeLast()
    }

    private fun append(level: String, msg: String) {
        val f = file ?: return
        synchronized(this) {
            runCatching {
                if (f.length() > FILE_MAX) f.renameTo(File(f.path + ".1"))
                f.appendText("${stamp.format(Date())} $level $msg\n")
            }
        }
    }
}
