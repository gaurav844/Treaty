package app.tether.wear.calls

import android.telecom.Call
import android.telecom.DisconnectCause
import android.telecom.InCallService
import app.tether.wear.log.TetherLog

/**
 * A non-UI in-call service: Telecom binds it next to Samsung's call screen and reports every call of the watch's phone
 * stack, which with the iPhone hands-free link up means every iPhone call, incoming and outgoing. Used only to fill
 * [CallHistory]; Samsung's screen stays the UI. Telecom binds non-UI services only for apps allowed to manage ongoing
 * calls (the MANAGE_ONGOING_CALLS app-op, set by tools/watch-setup.sh).
 */
class CallRecorderService : InCallService() {
    private class Tracked(val startMs: Long, var activeAtMs: Long? = null)

    private val tracked = HashMap<Call, Tracked>()

    override fun onCreate() {
        super.onCreate()
        TetherLog.init(this)
    }

    override fun onCallAdded(call: Call) {
        tracked[call] = Tracked(System.currentTimeMillis())
        @Suppress("DEPRECATION") // Details.state is API 31; the watch is 36 but minSdk is 30
        if (call.state == Call.STATE_ACTIVE) tracked[call]?.activeAtMs = System.currentTimeMillis()
        call.registerCallback(callback)
        TetherLog.i("system call added: ${direction(call)}")
    }

    override fun onCallRemoved(call: Call) {
        call.unregisterCallback(callback)
        finish(call) // no-op when the DISCONNECTED state already recorded it
    }

    private val callback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            when (state) {
                Call.STATE_ACTIVE -> tracked[call]?.let { if (it.activeAtMs == null) it.activeAtMs = System.currentTimeMillis() }
                Call.STATE_DISCONNECTED -> finish(call)
            }
        }
    }

    private fun finish(call: Call) {
        val t = tracked.remove(call) ?: return
        val d = call.details
        val now = System.currentTimeMillis()
        val outgoing = d.callDirection == Call.Details.DIRECTION_OUTGOING
        val kind = when {
            outgoing -> CallHistory.Kind.OUTGOING
            t.activeAtMs != null -> CallHistory.Kind.INCOMING
            d.disconnectCause?.code == DisconnectCause.REJECTED -> CallHistory.Kind.REJECTED
            else -> CallHistory.Kind.MISSED
        }
        val duration = t.activeAtMs?.let { (now - it) / 1000 } ?: 0
        val number = d.handle?.schemeSpecificPart.orEmpty()
        val name = d.contactDisplayName?.takeIf { it.isNotBlank() } ?: d.callerDisplayName?.takeIf { it.isNotBlank() }
        TetherLog.i("system call ended: $kind cause=${d.disconnectCause?.code}")
        CallHistory.lastSystemCallEndMs = now
        CallHistory.record(this, kind, number, name, t.startMs, duration, "phone stack")
    }

    private fun direction(call: Call) =
        if (call.details.callDirection == Call.Details.DIRECTION_OUTGOING) "outgoing" else "incoming"
}
