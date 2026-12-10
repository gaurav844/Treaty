package app.tether.wear.notify

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import app.tether.ancs.Ancs
import app.tether.ancs.AncsCategory
import app.tether.wear.R
import app.tether.wear.calls.CallHistory
import app.tether.wear.ble.PhoneNotification
import app.tether.wear.log.TetherLog
import app.tether.wear.service.TetherService
import app.tether.wear.status.LinkIndicator
import app.tether.wear.ui.IncomingCallActivity

/**
 * Mirrors iPhone notifications as ordinary Wear OS notifications (notification list, vibration, swipe away), and
 * incoming calls as a full-screen call notification. Called on the BLE thread.
 */
@SuppressLint("MissingPermission") // POST_NOTIFICATIONS is granted with the Bluetooth permissions
class NotificationPresenter(
    private val context: Context,
    private val prefs: SharedPreferences,
    private val handler: android.os.Handler,
) {

    private val nm = context.getSystemService(NotificationManager::class.java)
    private val systemCalls = SystemCalls(context)
    private val vibration = CallVibration(context)
    /** The ringing call whose vibration Tether plays (both for its own call screen and for the system's). */
    private var vibratingUid: Long? = null

    init {
        nm.createNotificationChannel(
            NotificationChannel(CH_PHONE, "iPhone notifications", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Notifications from your iPhone"
                enableVibration(true)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_CALLS, "iPhone calls", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Incoming calls on your iPhone"
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 800, 600, 800, 600)
                setSound(null, null) // the iPhone rings; the watch vibrates
            },
        )
    }

    /** Remembered so notifications that arrive while the link is down can be told apart after reconnecting. */
    fun onLinkLost(nowMs: Long = System.currentTimeMillis()) {
        prefs.edit().putLong(KEY_LAST_LOSS, nowMs).apply()
        // A call can't be answered from the watch without the link.
        IncomingCalls.current?.let { endCall(it.uid) }
    }

    fun show(n: PhoneNotification) {
        if (n.category == AncsCategory.IncomingCall) return onIncomingCall(n)
        if (n.category == AncsCategory.MissedCall && !n.replayed) lastMissedCallMs = System.currentTimeMillis()
        if (n.event.categoryId == ANCS_ACTIVE_CALL && n.appId == APPLE_PHONE) {
            // iOS's undocumented "call in progress" notification (category 12), sent for every incoming and outgoing
            // call. Samsung's call screen already shows the call when the phone stack has it; otherwise show it quietly.
            if (systemCalls.inCall()) return TetherLog.i("active-call notification uid=${n.uid}: skipped, Samsung's call screen shows it")
            return post(n, silent = true)
        }
        if (n.replayed) {
            val date = NotificationRules.parseAncsDate(n.date)
            if (!NotificationRules.shouldPostReplayed(date, prefs.getLong(KEY_LAST_LOSS, 0))) return
            post(n, silent = true) // missed while away: shown, but no burst of vibrations
            return
        }
        post(n, silent = n.event.isSilent || n.event.eventId == Ancs.EVENT_MODIFIED)
    }

    fun remove(uid: Long) {
        pendingCalls.remove(uid)
        stopVibration(uid)
        nm.cancel(TAG_NOTIF, NotificationRules.notificationId(uid))
        endCall(uid)
    }

    /** After a reconnect: drop what was cleared on the iPhone meanwhile, and say which uids still need fetching. */
    fun reconcile(onIphone: Set<Long>): Set<Long> {
        val shown = shownUids()
        val stale = NotificationRules.stale(onIphone, shown)
        stale.forEach { nm.cancel(TAG_NOTIF, NotificationRules.notificationId(it)) }
        if (stale.isNotEmpty()) TetherLog.i("notifications: removed ${stale.size} cleared on the iPhone while away")
        IncomingCalls.current?.let { if (it.uid !in onIphone) endCall(it.uid) }
        return NotificationRules.toFetch(onIphone, shown)
    }

    private fun shownUids(): Set<Long> =
        nm.activeNotifications.filter { it.tag == TAG_NOTIF }.mapNotNull { it.notification.extras.getLong(EXTRA_UID, -1).takeIf { u -> u >= 0 } }.toSet()

    private fun post(n: PhoneNotification, silent: Boolean) {
        val app = n.appName ?: n.appId.substringAfterLast('.')
        val text = listOf(n.subtitle, n.message).filter { it.isNotEmpty() }.joinToString("\n")
        val b = NotificationCompat.Builder(context, CH_PHONE)
            .setSmallIcon(R.drawable.ic_stat_tether)
            .setColor(context.getColor(R.color.tether_watch))
            .setContentTitle(n.title.ifEmpty { app })
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSubText(app)
            .setCategory(androidCategory(n.category))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setSilent(silent)
            .setOnlyAlertOnce(n.event.eventId == Ancs.EVENT_MODIFIED)
            .addExtras(Bundle().apply { putLong(EXTRA_UID, n.uid) })
        NotificationRules.parseAncsDate(n.date)?.let { b.setWhen(it).setShowWhen(true) }
        nm.notify(TAG_NOTIF, NotificationRules.notificationId(n.uid), b.build())
        TetherLog.i("notification posted uid=${n.uid} app=${n.appId} silent=$silent")
    }

    /**
     * With the hands-free link up, the iPhone's ring also reaches the watch's phone stack, and Samsung's call screen
     * shows it. That can lag ANCS by a few seconds (Samsung's hands-free service may be cold: 2.4 s on 2026-12-10), so
     * while hands-free is up Tether polls for up to [HANDS_FREE_WAIT_MS] before showing its own screen, and still
     * withdraws its screen if the system call turns up later (see [withdrawIfSystemTakesOver]). Without hands-free,
     * Tether shows its screen after [SYSTEM_CALL_GRACE_MS]. Tether vibrates (see [CallVibration]) only while its own
     * screen is the one ringing: with hands-free up it stays quiet and lets Samsung's ring do it (user, 2026-12-10: no
     * second, different vibration before the system one).
     */
    private fun onIncomingCall(n: PhoneNotification) {
        pendingCalls += n.uid
        if (systemCalls.handsFreeConnected() != true) startVibration(n.uid)
        val started = SystemClock.elapsedRealtime()
        val decide = object : Runnable {
            override fun run() {
                if (n.uid !in pendingCalls) return // ended meanwhile
                val hfp = systemCalls.handsFreeConnected()
                val inCall = systemCalls.inCall()
                val waited = SystemClock.elapsedRealtime() - started
                when {
                    hfp == true && inCall -> {
                        pendingCalls.remove(n.uid)
                        stopVibration(n.uid)
                        TetherLog.i("incoming call uid=${n.uid}: Samsung's call screen has it after ${waited} ms")
                    }
                    hfp == true && waited < HANDS_FREE_WAIT_MS -> handler.postDelayed(this, POLL_MS)
                    else -> {
                        pendingCalls.remove(n.uid)
                        TetherLog.i("incoming call uid=${n.uid}: Tether call screen (hands-free=$hfp, system in call=$inCall, ${waited} ms)")
                        if (vibratingUid != n.uid) startVibration(n.uid)
                        showCall(n)
                        ancsOnlyCalls[n.uid] = AncsOnlyCall(n, System.currentTimeMillis())
                        if (hfp == true) withdrawIfSystemTakesOver(n.uid, started)
                    }
                }
            }
        }
        handler.postDelayed(decide, SYSTEM_CALL_GRACE_MS)
    }

    /** Hands-free up but the system was slow: drop Tether's call screen and vibration once the system has the call. */
    private fun withdrawIfSystemTakesOver(uid: Long, started: Long) {
        handler.postDelayed(object : Runnable {
            override fun run() {
                if (IncomingCalls.current?.uid != uid) return
                if (systemCalls.inCall()) {
                    TetherLog.i("incoming call uid=$uid: Samsung's call screen took over, withdrawing Tether's")
                    stopVibration(uid)
                    ancsOnlyCalls.remove(uid) // the phone stack records it (CallRecorderService)
                    nm.cancel(TAG_CALL, NotificationRules.notificationId(uid))
                    IncomingCalls.ended(uid)
                } else if (SystemClock.elapsedRealtime() - started < MAX_RING_MS) {
                    handler.postDelayed(this, POLL_MS)
                }
            }
        }, POLL_MS)
    }

    /** Polled by the link watchdog: logs hands-free link changes and shows them on Tether's status. */
    fun checkHandsFree() {
        val up = systemCalls.handsFreeConnected() ?: return
        if (up == handsFree) return
        handsFree = up
        TetherLog.i(
            if (up) "hands-free link up: calls use Samsung's call screen"
            else "hands-free link down: calls fall back to Tether's screen until the watch is tapped in iPhone Settings > Bluetooth",
        )
        LinkIndicator.setCallsReady(context, up)
    }

    private var handsFree: Boolean? = null

    private fun startVibration(uid: Long) {
        vibratingUid = uid
        vibration.start()
        handler.postDelayed(ringTimeout, MAX_RING_MS) // never buzz forever if the REMOVED event is lost
    }

    private fun stopVibration(uid: Long?) {
        if (uid != null && uid != vibratingUid) return
        vibratingUid = null
        handler.removeCallbacks(ringTimeout)
        vibration.stop()
    }

    private val ringTimeout = Runnable { stopVibration(null) }

    private val pendingCalls = HashSet<Long>()

    /**
     * Tether's own incoming-call screen: an ongoing, insistent high-priority notification with a full-screen intent to
     * [IncomingCallActivity]. Not CallStyle: Wear OS's notification stream fails to adapt CallStyle notifications from
     * apps (NPE in WearServices NotifToStreamItem, seen 2026-12-02), so they never show and the full-screen intent
     * never fires. [callStyle] is kept for the debug trigger, to re-check on later Wear OS builds.
     */
    private fun showCall(n: PhoneNotification, callStyle: Boolean = false) {
        val app = n.appName ?: "Phone"
        val call = IncomingCalls.Call(
            uid = n.uid,
            caller = n.title.ifEmpty { "Unknown caller" },
            appName = app,
            canAnswer = n.event.hasPositiveAction,
            canDecline = n.event.hasNegativeAction,
        )
        IncomingCalls.ringing(call)
        val id = NotificationRules.notificationId(n.uid)
        val decline = actionIntent(n.uid, Ancs.ACTION_NEGATIVE)
        val answer = actionIntent(n.uid, Ancs.ACTION_POSITIVE)
        val screen = Intent(context, IncomingCallActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
        val fullScreen = PendingIntent.getActivity(
            // CANCEL_CURRENT: an existing PendingIntent keeps its old options, which would drop the opt-in below.
            context, id, screen, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT, creatorMayStartActivity(),
        )
        val b = NotificationCompat.Builder(context, CH_CALLS)
            .setSmallIcon(R.drawable.ic_call_answer)
            .setColor(context.getColor(R.color.tether_watch))
            .setContentTitle(call.caller)
            .setContentText("Incoming $app call")
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOngoing(true)
            .setFullScreenIntent(fullScreen, true)
            .setContentIntent(fullScreen)
        if (callStyle) {
            val person = Person.Builder().setName(call.caller).setImportant(true).build()
            b.addPerson(person).setStyle(NotificationCompat.CallStyle.forIncomingCall(person, decline, answer))
        } else {
            if (call.canDecline) b.addAction(R.drawable.ic_call_decline, n.negativeLabel.ifEmpty { "Decline" }, decline)
            if (call.canAnswer) b.addAction(R.drawable.ic_call_answer, n.positiveLabel.ifEmpty { "Answer" }, answer)
        }
        nm.notify(TAG_CALL, id, b.build().apply { flags = flags or Notification.FLAG_INSISTENT })
        // The watch UI alerts (vibrates) and then fires the full-screen intent; Android 16 lets that background launch
        // through only because Tether may start activities ("Display over other apps") and opted the intent in.
        // Starting the screen ourselves would suppress the alert (seen 2026-12-02), so that's only a fallback.
        if (!Settings.canDrawOverlays(context)) {
            TetherLog.w("call screen needs 'Display over other apps' (tools/watch-setup.sh grants it); notification only")
        }
        TetherLog.i("incoming call shown uid=${n.uid} app=${n.appId} answer=${call.canAnswer} decline=${call.canDecline} callStyle=$callStyle")
    }

    /** Lets the full-screen PendingIntent use Tether's own background-start permission (opt-in since Android 15). */
    private fun creatorMayStartActivity(): Bundle? {
        if (Build.VERSION.SDK_INT < 34) return null
        val mode = if (Build.VERSION.SDK_INT >= 36) ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS
        else @Suppress("DEPRECATION") ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
        return ActivityOptions.makeBasic().setPendingIntentCreatorBackgroundActivityStartMode(mode).toBundle()
    }

    /** Debug builds only (adb trigger): a fake incoming call, to test the call UI without phoning the iPhone. */
    fun debugCall(callStyle: Boolean, force: Boolean) {
        if (!force && systemCalls.inCall()) return TetherLog.i("debug call skipped: system call active")
        startVibration(DEBUG_UID)
        val ev = app.tether.ancs.NotificationSourceEvent(
            Ancs.EVENT_ADDED, Ancs.FLAG_IMPORTANT or Ancs.FLAG_POSITIVE_ACTION or Ancs.FLAG_NEGATIVE_ACTION,
            AncsCategory.IncomingCall.id, 1, DEBUG_UID,
        )
        showCall(
            PhoneNotification(ev, "com.apple.mobilephone", "Phone", "Test caller", "", "Incoming Call", "", "Accept", "Decline", replayed = false),
            callStyle,
        )
    }

    fun debugEndCall() = remove(DEBUG_UID)

    /** Stops the ringing on the watch (call answered, declined, ended, or link lost). */
    fun endCall(uid: Long) {
        stopVibration(uid)
        nm.cancel(TAG_CALL, NotificationRules.notificationId(uid))
        IncomingCalls.ended(uid)
        ancsOnlyCalls.remove(uid)?.let { c -> handler.postDelayed({ recordAncsOnly(c) }, MISSED_CALL_WAIT_MS) }
    }

    /** Answer/Decline pressed on Tether's call screen: remembered for the call history. */
    fun onCallAction(uid: Long, actionId: Int) {
        ancsOnlyCalls[uid]?.action = actionId
    }

    /**
     * Call history for a call only ANCS saw (hands-free down, so the watch's phone stack never had it). ANCS doesn't
     * say how it ended: Tether's own buttons tell answered/declined; otherwise the iPhone's "Missed Call" notification
     * (arriving within [MISSED_CALL_WAIT_MS]) means missed, and no such notification means it was answered on the iPhone.
     */
    private fun recordAncsOnly(c: AncsOnlyCall) {
        if (CallHistory.lastSystemCallEndMs >= c.startMs) return // the phone stack had it after all
        val kind = when {
            c.action == Ancs.ACTION_NEGATIVE -> CallHistory.Kind.REJECTED
            c.action == Ancs.ACTION_POSITIVE -> CallHistory.Kind.INCOMING
            lastMissedCallMs >= c.startMs -> CallHistory.Kind.MISSED
            else -> CallHistory.Kind.INCOMING
        }
        val caller = c.n.title.trim()
        val isNumber = caller.isNotEmpty() && caller.all { it.isDigit() || it in "+-() " }
        CallHistory.record(
            context, kind,
            number = if (isNumber) caller.filter { it.isDigit() || it == '+' } else "",
            name = caller.takeIf { !isNumber && it.isNotEmpty() },
            startMs = c.startMs, durationSec = 0, source = "ANCS",
        )
    }

    private class AncsOnlyCall(val n: PhoneNotification, val startMs: Long, var action: Int? = null)

    private val ancsOnlyCalls = HashMap<Long, AncsOnlyCall>()
    @Volatile private var lastMissedCallMs = 0L

    private fun actionIntent(uid: Long, actionId: Int): PendingIntent = PendingIntent.getService(
        context,
        NotificationRules.notificationId(uid) * 2 + actionId,
        TetherService.ancsActionIntent(context, uid, actionId),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun androidCategory(c: AncsCategory?): String? = when (c) {
        AncsCategory.MissedCall -> NotificationCompat.CATEGORY_MISSED_CALL
        AncsCategory.Social -> NotificationCompat.CATEGORY_MESSAGE
        AncsCategory.Schedule -> NotificationCompat.CATEGORY_EVENT
        AncsCategory.Email -> NotificationCompat.CATEGORY_EMAIL
        AncsCategory.News -> NotificationCompat.CATEGORY_RECOMMENDATION
        AncsCategory.HealthAndFitness -> NotificationCompat.CATEGORY_WORKOUT
        AncsCategory.Location -> NotificationCompat.CATEGORY_NAVIGATION
        else -> null
    }

    private companion object {
        const val CH_PHONE = "iphone_notifications"
        const val CH_CALLS = "iphone_calls"
        const val TAG_NOTIF = "ancs"
        const val TAG_CALL = "call"
        const val EXTRA_UID = "app.tether.ancs_uid"
        const val KEY_LAST_LOSS = "last_link_loss_ms"
        const val DEBUG_UID = 0x7FFF_0000L
        const val SYSTEM_CALL_GRACE_MS = 1_500L
        const val HANDS_FREE_WAIT_MS = 6_000L
        const val POLL_MS = 500L
        const val MISSED_CALL_WAIT_MS = 5_000L
        const val ANCS_ACTIVE_CALL = 12
        const val APPLE_PHONE = "com.apple.mobilephone"
        const val MAX_RING_MS = 60_000L
    }
}
