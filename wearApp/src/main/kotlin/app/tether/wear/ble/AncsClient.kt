package app.tether.wear.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.os.Handler
import app.tether.ancs.Ancs
import app.tether.ancs.AncsCategory
import app.tether.ancs.AncsCommands
import app.tether.ancs.AncsResponse
import app.tether.ancs.AttrRequest
import app.tether.ancs.DataSourceReassembler
import app.tether.ancs.NotificationSourceEvent
import app.tether.ble.toHex
import app.tether.wear.log.TetherLog
import java.util.UUID

/** One iPhone notification with its attributes, as delivered by [AncsClient]. */
data class PhoneNotification(
    val event: NotificationSourceEvent,
    val appId: String,
    /** Display name from GetAppAttributes when known, else null. */
    val appName: String?,
    val title: String,
    val subtitle: String,
    val message: String,
    /** ANCS date attribute, `yyyyMMdd'T'HHmmSS` in the iPhone's local time. */
    val date: String,
    val positiveLabel: String,
    val negativeLabel: String,
    /** Part of the replay iOS sends right after subscribing (it already existed on the iPhone). */
    val replayed: Boolean,
) {
    val uid: Long get() = event.uid
    val category: AncsCategory? get() = event.category

    /** Log line without any content (privacy: titles and messages never go to logcat). */
    override fun toString() = "$event app=$appId"
}

/**
 * ANCS consumer on top of [GattClient]: subscribes (Data Source first, so no attribute response can be missed),
 * runs the Control Point request pump (one request in flight), reassembles Data Source responses and caches app
 * display names. On (re)subscription iOS replays every current notification. It is supposed to flag them PreExisting,
 * but iOS 27 often doesn't (2026-12-02: ~180 of ~190 replayed without the flag), so every event in the burst right
 * after subscribing counts as replayed. [Listener.onSnapshot] reports that set once the burst has gone quiet, and
 * only the newest [MAX_PRE_EXISTING_FETCH] of the uids the listener wants are fetched.
 */
@SuppressLint("MissingPermission") // the service only starts once Bluetooth permissions are granted
class AncsClient(
    private val gatt: GattClient,
    private val handler: Handler,
    private val listener: Listener,
) {
    interface Listener {
        fun onSubscribed()
        fun onAuthRequired(bonded: Boolean)
        fun onNotification(n: PhoneNotification)
        fun onRemoved(uid: Long)

        /**
         * The PreExisting replay after subscribing is complete: [uids] are all notifications currently on the iPhone.
         * Return the uids worth fetching (the listener knows which ones the watch already shows).
         */
        fun onSnapshot(uids: Set<Long>): Collection<Long>
    }

    private sealed interface Request {
        data class Notification(val uid: Long) : Request
        data class App(val appId: String) : Request
        data class Action(val uid: Long, val actionId: Int) : Request
    }

    private val reassembler = DataSourceReassembler()
    private val requests = ArrayDeque<Request>()
    private var inFlight: Request? = null
    private val events = HashMap<Long, NotificationSourceEvent>()
    private val appNames = HashMap<String, String>()
    private val preExisting = LinkedHashSet<Long>()
    private val replayed = HashSet<Long>()
    private var snapshotDone = false

    var subscribed = false
        private set

    private val requestTimeout = Runnable {
        TetherLog.w("ANCS request $inFlight got no complete Data Source response")
        inFlight = null
        reassembler.reset()
        pump()
    }

    private val snapshot = Runnable { finishSnapshot() }

    fun reset() {
        handler.removeCallbacks(requestTimeout)
        handler.removeCallbacks(snapshot)
        requests.clear()
        inFlight = null
        reassembler.reset()
        events.clear()
        preExisting.clear()
        replayed.clear()
        snapshotDone = false
        subscribed = false
        // appNames survive: display names don't change between connections
    }

    /** Called from [GattClient.Listener.onServicesReady] (also after a cache refresh). */
    fun subscribe() {
        reset()
        val ds = gatt.characteristic(GattUuids.ANCS_SERVICE, GattUuids.ANCS_DATA_SOURCE)
        val ns = gatt.characteristic(GattUuids.ANCS_SERVICE, GattUuids.ANCS_NOTIFICATION_SOURCE)
        if (ds == null || ns == null) {
            TetherLog.w("ANCS not exposed. Is 'Share System Notifications' on for this watch in iPhone Bluetooth settings?")
            return
        }
        gatt.enableNotifications(ds, "CCCD DataSource") { status ->
            if (status != 0) onSubscribeFailed("DataSource", status)
            else TetherLog.i("subscribed to ANCS DataSource")
        }
        gatt.enableNotifications(ns, "CCCD NotificationSource") { status ->
            if (status != 0) return@enableNotifications onSubscribeFailed("NotificationSource", status)
            TetherLog.i("subscribed to ANCS NotificationSource")
            subscribed = true
            // If the iPhone has no notifications, no replay arrives; report an empty snapshot after a short wait.
            handler.postDelayed(snapshot, SNAPSHOT_QUIET_MS)
            listener.onSubscribed()
        }
    }

    private fun onSubscribeFailed(which: String, status: Int) {
        if (status in GattClient.AUTH_FAILURES) {
            val bonded = gatt.device?.bondState == BluetoothDevice.BOND_BONDED
            TetherLog.w("CCCD $which -> auth required (status=$status, bonded=$bonded)")
            listener.onAuthRequired(bonded)
        } else {
            TetherLog.w("CCCD $which write failed status=$status")
        }
    }

    /** Positive (accept) or negative (decline / dismiss) action on the iPhone, e.g. for incoming calls. */
    fun performAction(uid: Long, actionId: Int) {
        if (!subscribed) {
            TetherLog.w("ANCS action for uid=$uid dropped: not subscribed")
            return
        }
        queue(Request.Action(uid, actionId), front = true)
    }

    fun onCharacteristicChanged(uuid: UUID, value: ByteArray) {
        when (uuid) {
            GattUuids.ANCS_NOTIFICATION_SOURCE -> onNotificationSource(value)
            GattUuids.ANCS_DATA_SOURCE -> onDataSource(value)
        }
    }

    // ---- request pump ------------------------------------------------------------------------------------

    private fun queue(r: Request, front: Boolean = false) {
        if (r == inFlight || r in requests) return
        if (front) requests.addFirst(r) else requests.addLast(r)
        pump()
    }

    private fun pump() {
        if (inFlight != null) return
        val cp = gatt.characteristic(GattUuids.ANCS_SERVICE, GattUuids.ANCS_CONTROL_POINT) ?: return
        val r = requests.removeFirstOrNull() ?: return
        inFlight = r
        val payload = when (r) {
            is Request.Notification -> {
                reassembler.expect(NOTIFICATION_ATTRS.size)
                AncsCommands.getNotificationAttributes(r.uid, NOTIFICATION_ATTRS)
            }
            is Request.App -> {
                reassembler.expect(1)
                AncsCommands.getAppAttributes(r.appId, listOf(Ancs.APP_ATTR_DISPLAY_NAME))
            }
            is Request.Action -> AncsCommands.performNotificationAction(r.uid, r.actionId)
        }
        if (r !is Request.Action) handler.postDelayed(requestTimeout, REQUEST_TIMEOUT_MS)
        gatt.write(cp, payload, "ControlPoint $r") { status ->
            if (status != 0) {
                TetherLog.w("ANCS Control Point error ${Ancs.errorName(status)} for $r")
                handler.removeCallbacks(requestTimeout)
                inFlight = null
                reassembler.reset()
                pump()
            } else if (r is Request.Action) {
                TetherLog.i("ANCS action ${if (r.actionId == Ancs.ACTION_POSITIVE) "positive" else "negative"} uid=${r.uid} sent")
                inFlight = null // actions get no Data Source response
                pump()
            }
        }
    }

    private fun onNotificationSource(value: ByteArray) {
        val ev = try { NotificationSourceEvent.decode(value) } catch (t: Throwable) {
            TetherLog.w("bad Notification Source ${value.toHex()}", t); return
        }
        when (ev.eventId) {
            Ancs.EVENT_ADDED, Ancs.EVENT_MODIFIED -> {
                events[ev.uid] = ev
                if (!snapshotDone) {
                    // Replay burst after subscribing (flagged PreExisting or not): collect, fetch once it goes quiet.
                    preExisting += ev.uid
                    handler.removeCallbacks(snapshot)
                    handler.postDelayed(snapshot, SNAPSHOT_QUIET_MS)
                } else {
                    TetherLog.i("NS $ev")
                    queue(Request.Notification(ev.uid))
                }
            }
            Ancs.EVENT_REMOVED -> {
                TetherLog.i("NS $ev")
                events.remove(ev.uid)
                preExisting.remove(ev.uid)
                requests.remove(Request.Notification(ev.uid))
                listener.onRemoved(ev.uid)
            }
        }
    }

    private fun finishSnapshot() {
        if (snapshotDone || !subscribed) return
        snapshotDone = true
        val wanted = listener.onSnapshot(preExisting.toSet())
        // uids grow over time, so the highest are the newest.
        val fetch = wanted.sortedDescending().take(MAX_PRE_EXISTING_FETCH)
        replayed += fetch
        TetherLog.i("ANCS snapshot: ${preExisting.size} on iPhone, fetching ${fetch.size}")
        fetch.forEach { queue(Request.Notification(it)) }
    }

    private fun onDataSource(value: ByteArray) {
        val res = try { reassembler.feed(value) } catch (t: Throwable) {
            TetherLog.w("bad Data Source fragment ${value.toHex()}", t)
            handler.removeCallbacks(requestTimeout); inFlight = null; pump()
            return
        } ?: return
        handler.removeCallbacks(requestTimeout)
        inFlight = null
        when (res) {
            is AncsResponse.NotificationAttributes -> deliver(res)
            is AncsResponse.AppAttributes -> {
                val name = res.attrs[Ancs.APP_ATTR_DISPLAY_NAME].orEmpty()
                appNames[res.appId] = name
                TetherLog.i("app ${res.appId} = \"$name\"")
            }
        }
        pump()
    }

    private fun deliver(res: AncsResponse.NotificationAttributes) {
        val ev = events[res.uid] ?: return // removed meanwhile
        val a = res.attrs
        val appId = a[Ancs.ATTR_APP_IDENTIFIER].orEmpty()
        if (appId.isNotEmpty() && appId !in appNames) {
            // Fetch the display name first, then deliver this notification with it.
            queue(Request.App(appId), front = true)
            queue(Request.Notification(res.uid))
            return
        }
        val n = PhoneNotification(
            event = ev,
            appId = appId,
            appName = appNames[appId]?.takeIf { it.isNotEmpty() },
            title = a[Ancs.ATTR_TITLE].orEmpty(),
            subtitle = a[Ancs.ATTR_SUBTITLE].orEmpty(),
            message = a[Ancs.ATTR_MESSAGE].orEmpty(),
            date = a[Ancs.ATTR_DATE].orEmpty(),
            positiveLabel = a[Ancs.ATTR_POSITIVE_ACTION_LABEL].orEmpty(),
            negativeLabel = a[Ancs.ATTR_NEGATIVE_ACTION_LABEL].orEmpty(),
            replayed = res.uid in replayed || ev.isPreExisting,
        )
        TetherLog.i("ANCS ${Ancs.eventName(ev.eventId)} $n")
        listener.onNotification(n)
    }

    companion object {
        private const val MAX_PRE_EXISTING_FETCH = 20
        private const val SNAPSHOT_QUIET_MS = 1_500L
        private const val REQUEST_TIMEOUT_MS = 5_000L

        val NOTIFICATION_ATTRS = listOf(
            AttrRequest(Ancs.ATTR_APP_IDENTIFIER),
            AttrRequest(Ancs.ATTR_TITLE, 64),
            AttrRequest(Ancs.ATTR_SUBTITLE, 64),
            AttrRequest(Ancs.ATTR_MESSAGE, 256),
            AttrRequest(Ancs.ATTR_DATE),
            AttrRequest(Ancs.ATTR_POSITIVE_ACTION_LABEL),
            AttrRequest(Ancs.ATTR_NEGATIVE_ACTION_LABEL),
        )
    }
}
