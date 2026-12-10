package app.tether.wear.status

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.annotation.DrawableRes
import androidx.core.app.NotificationCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import app.tether.wear.R
import app.tether.wear.log.TetherLog
import app.tether.wear.ui.StatusActivity

/**
 * Tether's own "is the iPhone connected" indicator. The system's phone icon only tracks the Wear OS
 * companion (still the old Android phone), so it always says disconnected. This state drives:
 *  - the foreground-service notification, published as an [OngoingActivity] (icon on the watch face), and
 *  - [LinkComplicationService] (a watch-face complication).
 */
enum class LinkState(
    /** Complication short text: at most 7 characters. */
    val short: String,
    val long: String,
    @param:DrawableRes val icon: Int,
) {
    OFF("BT off", "Bluetooth is off", R.drawable.ic_stat_tether_off),
    SEARCHING("Away", "Waiting for iPhone", R.drawable.ic_stat_tether_off),
    CONNECTING("…", "Connecting to iPhone", R.drawable.ic_stat_tether_off),
    LINKED("Linked", "iPhone linked", R.drawable.ic_stat_tether),
    NOT_PAIRED("Pair", "Pair from iPhone Settings > Bluetooth", R.drawable.ic_stat_tether_off),
    REPAIR("Re-pair", "Re-pair: forget the watch on the iPhone, then pair again", R.drawable.ic_stat_tether_off),
}

object LinkIndicator {
    const val NOTIF_ID = 1
    private const val CHANNEL_ID = "tether_link"

    /** In memory on purpose: if the process died, the link is gone too, and a fresh process starts at OFF. */
    @Volatile var state: LinkState = LinkState.OFF
        private set

    /** Hands-free (HFP) link to the iPhone, which Samsung's call screen needs; null = unknown. */
    @Volatile var callsReady: Boolean? = null
        private set

    /** Status line for the ongoing activity and the status screen. */
    fun describe(): String =
        if (state == LinkState.LINKED && callsReady == false) "${state.long} · calls: tap watch in iPhone Bluetooth"
        else state.long

    /** Safe to call from any thread; no-op when the state doesn't change. */
    fun set(context: Context, new: LinkState) {
        if (new == state) return
        state = new
        TetherLog.i("indicator: ${new.long}")
        refresh(context)
    }

    fun setCallsReady(context: Context, ready: Boolean) {
        if (ready == callsReady) return
        callsReady = ready
        refresh(context)
    }

    private fun refresh(context: Context) {
        val app = context.applicationContext
        app.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(app))
        ComplicationDataSourceUpdateRequester
            .create(app, ComponentName(app, LinkComplicationService::class.java))
            .requestUpdateAll()
    }

    /** The foreground notification for the current [state], with the ongoing activity applied. */
    fun notification(context: Context): Notification {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Tether link", NotificationManager.IMPORTANCE_LOW))
        val s = state
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(s.icon)
            .setColor(context.getColor(R.color.tether_watch))
            .setContentTitle("Tether")
            .setContentText(describe())
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp(context))
        OngoingActivity.Builder(context, NOTIF_ID, builder)
            .setStaticIcon(s.icon)
            .setTouchIntent(openApp(context))
            .setStatus(Status.Builder().addTemplate(describe()).build())
            .build()
            .apply(context)
        return builder.build()
    }

    fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 0,
        Intent(context, StatusActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}
