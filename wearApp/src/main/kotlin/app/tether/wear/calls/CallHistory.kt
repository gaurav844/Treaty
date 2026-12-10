package app.tether.wear.calls

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CallLog
import app.tether.wear.log.TetherLog

/**
 * Writes iPhone calls into the watch's call history (Samsung's Phone app reads it). Samsung's own stack doesn't: it
 * marks calls over the iPhone hands-free link "UNLOGGABLE" (seen 2026-12-10), because on Galaxy phones the history
 * is synced from the phone instead, and the iPhone offers no way to read its history over Bluetooth. So only calls the
 * watch sees while connected are recorded.
 *
 * WRITE_CALL_LOG is a restricted permission: granted by tools/watch-setup.sh.
 */
object CallHistory {
    enum class Kind(val type: Int) {
        INCOMING(CallLog.Calls.INCOMING_TYPE),
        OUTGOING(CallLog.Calls.OUTGOING_TYPE),
        MISSED(CallLog.Calls.MISSED_TYPE),
        REJECTED(CallLog.Calls.REJECTED_TYPE),
    }

    /** Wall time of the last call written from the watch's phone stack, so the ANCS fallback doesn't log it twice. */
    @Volatile var lastSystemCallEndMs = 0L

    /** [number] may be empty when only a contact name is known (ANCS-only calls). Never logs the number or name. */
    fun record(context: Context, kind: Kind, number: String, name: String?, startMs: Long, durationSec: Long, source: String) {
        if (context.checkSelfPermission(Manifest.permission.WRITE_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
            TetherLog.w("call history: WRITE_CALL_LOG not granted (run tools/watch-setup.sh)")
            return
        }
        val values = ContentValues().apply {
            put(CallLog.Calls.NUMBER, number)
            put(CallLog.Calls.TYPE, kind.type)
            put(CallLog.Calls.DATE, startMs)
            put(CallLog.Calls.DURATION, durationSec)
            put(CallLog.Calls.NUMBER_PRESENTATION, if (number.isEmpty() && name.isNullOrEmpty()) CallLog.Calls.PRESENTATION_UNKNOWN else CallLog.Calls.PRESENTATION_ALLOWED)
            if (!name.isNullOrEmpty()) put(CallLog.Calls.CACHED_NAME, name)
            put(CallLog.Calls.NEW, if (kind == Kind.MISSED) 1 else 0)
            put(CallLog.Calls.IS_READ, if (kind == Kind.MISSED) 0 else 1)
        }
        runCatching { context.contentResolver.insert(CallLog.Calls.CONTENT_URI, values) }
            .onSuccess { TetherLog.i("call history: recorded $kind (${durationSec}s, from $source, number=${number.isNotEmpty()})") }
            .onFailure { TetherLog.w("call history: insert failed", it) }
    }
}
