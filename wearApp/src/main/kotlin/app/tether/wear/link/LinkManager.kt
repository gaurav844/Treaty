package app.tether.wear.link

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import app.tether.proto.Info
import app.tether.proto.TetherProto
import app.tether.wear.ble.Advertiser
import app.tether.wear.ble.AncsClient
import app.tether.wear.ble.CtsClient
import app.tether.wear.ble.GattClient
import app.tether.wear.ble.PhoneNotification
import app.tether.wear.ble.TetherGattServer
import app.tether.wear.log.TetherLog
import app.tether.wear.notify.NotificationPresenter
import app.tether.wear.status.LinkIndicator
import app.tether.wear.status.LinkInfo
import app.tether.wear.status.LinkState
import java.security.SecureRandom
import java.util.UUID

/**
 * The always-connected link to the iPhone (PLAN.md §1.3/§1.4). The watch is GATT server (Tether service, advertised
 * while the link is down) and GATT client to the iPhone's ANCS/CTS on the same LE link.
 *
 * Both sides reconnect: while the link is down the watch advertises AND keeps a background LE connect (autoConnect)
 * pending to the bonded iPhone, which works with no iOS app installed. Liveness: disconnect callbacks, a CTS read
 * every [HEARTBEAT_MS] (catches an LE link that died silently), and a [WATCHDOG_MS] watchdog.
 *
 * Every method runs on [handler]'s thread.
 */
@SuppressLint("MissingPermission")
class LinkManager(
    private val context: Context,
    private val handler: Handler,
    private val btManager: BluetoothManager,
    private val prefs: SharedPreferences,
    private val presenter: NotificationPresenter,
) {
    private val adapter: BluetoothAdapter? get() = btManager.adapter
    private val locator = PhoneLocator(prefs) { adapter }
    private val advertiser = Advertiser({ adapter }, handler) { prefs.getBoolean(KEY_EVER_BONDED, false) }
    private val server = TetherGattServer(context, btManager, handler, ::infoValue, ServerListener())
    private val client = GattClient(context, handler, ClientListener())
    private val ancs = AncsClient(client, handler, AncsListener())
    private val cts = CtsClient(client)

    /** The device on the current LE link, null while the link is down. */
    private var linkDevice: BluetoothDevice? = null
    private var repairNeeded = false
    private var heartbeatFailures = 0

    // ---- lifecycle ---------------------------------------------------------------------------------------

    fun start() {
        handler.removeCallbacks(watchdog)
        handler.postDelayed(watchdog, WATCHDOG_MS)
        if (adapter?.isEnabled != true) {
            setState(LinkState.OFF, "Bluetooth off")
            return
        }
        if (locator.find() != null) prefs.edit().putBoolean(KEY_EVER_BONDED, true).apply()
        server.open() // searching starts in onServiceReady
    }

    fun stop(why: String) {
        TetherLog.i("link: stopping ($why)")
        stopHeartbeat()
        advertiser.stop()
        if (linkDevice != null) presenter.onLinkLost()
        client.close()
        ancs.reset()
        linkDevice = null
        server.close()
        setState(LinkState.OFF, why)
    }

    fun shutdown() {
        handler.removeCallbacks(watchdog)
        stop("service stopped")
    }

    fun onBluetoothOn() {
        TetherLog.i("bluetooth on")
        start()
    }

    fun onBluetoothOff() = stop("Bluetooth off")

    fun onBondStateChanged(d: BluetoothDevice, prev: Int, state: Int) {
        TetherLog.i("bond ${d.address}: ${GattClient.bondName(prev)} -> ${GattClient.bondName(state)}")
        val isLink = linkDevice != null && (d == linkDevice || locator.isPhone(d))
        if (state == BluetoothDevice.BOND_BONDED && (isLink || locator.isPhone(d))) {
            prefs.edit().putBoolean(KEY_EVER_BONDED, true).apply()
            locator.remember(d)
            repairNeeded = false
            // The iPhone finished pairing while we're linked: ANCS can be subscribed now.
            if (linkDevice != null && !ancs.subscribed) ancs.subscribe()
        } else if (state == BluetoothDevice.BOND_NONE && locator.isPhone(d)) {
            TetherLog.i("iPhone bond removed; pair again from iPhone Settings > Bluetooth")
            if (linkDevice == null) setState(LinkState.NOT_PAIRED, "not paired")
        }
    }

    /** ANCS positive/negative action (call answer/decline), from a notification button. */
    fun performAction(uid: Long, actionId: Int) {
        presenter.endCall(uid)
        ancs.performAction(uid, actionId)
    }

    // ---- link transitions --------------------------------------------------------------------------------

    private fun onLinkUp(device: BluetoothDevice) {
        if (linkDevice != null) return
        linkDevice = device
        advertiser.stop()
        TetherLog.i("link up from ${device.address} bond=${GattClient.bondName(device.bondState)}")
        setState(LinkState.CONNECTING, "connected ${device.address}")
        if (device.bondState == BluetoothDevice.BOND_BONDED) {
            locator.remember(device)
            prefs.edit().putBoolean(KEY_EVER_BONDED, true).apply()
        }
        if (client.isActive && !client.connected) {
            // The iPhone connected first while our background connect was pending. Android 16 marks that pending
            // client connected in the stack but never calls back (seen 2026-12-01), so swap it for a direct connect.
            TetherLog.i("reconnect: iPhone connected first, replacing the pending background connect")
            client.close()
        }
        client.connect(device, autoConnect = false)
    }

    private fun onLinkLost(reason: String) {
        if (linkDevice == null && advertiser.isAdvertising) return
        TetherLog.i("link lost: $reason")
        stopHeartbeat()
        if (linkDevice != null) presenter.onLinkLost()
        client.close()
        ancs.reset()
        linkDevice = null
        if (adapter?.isEnabled == true && server.isOpen) startSearching()
    }

    private fun startSearching() {
        val phone = locator.find()
        when {
            phone == null -> setState(LinkState.NOT_PAIRED, "not paired: pair from iPhone Settings > Bluetooth")
            repairNeeded -> setState(LinkState.REPAIR, "re-pair needed")
            else -> setState(LinkState.SEARCHING, "waiting for iPhone")
        }
        advertiser.start(fast = true)
        armReconnect()
    }

    /**
     * Keep a background LE connect (autoConnect) pending to the bonded iPhone while the link is down. The stack
     * scans at a low duty cycle and connects when the iPhone is in range (no iOS app needed).
     */
    private fun armReconnect() {
        if (linkDevice != null || client.isActive || adapter?.isEnabled != true) return
        val phone = locator.find() ?: run { TetherLog.i("reconnect: no bonded iPhone, advertising only"); return }
        TetherLog.i("reconnect: background connect pending to ${phone.address}")
        client.connect(phone, autoConnect = true)
    }

    // ---- heartbeat + watchdog ----------------------------------------------------------------------------

    private val heartbeat = Runnable {
        if (linkDevice == null || !ancs.subscribed) return@Runnable
        if (!cts.isAvailable) {
            // No CTS to ping: fall back to the stack's view of the link.
            if (btManager.getConnectedDevices(BluetoothProfile.GATT).isEmpty()) onLinkLost("heartbeat: no GATT link")
            else scheduleHeartbeat(HEARTBEAT_MS)
            return@Runnable
        }
        cts.read("heartbeat") { ok ->
            if (linkDevice == null) return@read
            if (ok) {
                heartbeatFailures = 0
                scheduleHeartbeat(HEARTBEAT_MS)
            } else if (++heartbeatFailures < 2) {
                TetherLog.w("heartbeat failed, retrying")
                scheduleHeartbeat(HEARTBEAT_RETRY_MS)
            } else {
                onLinkLost("heartbeat: iPhone not answering")
            }
        }
    }

    private fun scheduleHeartbeat(delay: Long) {
        handler.removeCallbacks(heartbeat)
        handler.postDelayed(heartbeat, delay)
    }

    private fun stopHeartbeat() {
        handler.removeCallbacks(heartbeat)
        heartbeatFailures = 0
    }

    private val watchdog = object : Runnable {
        override fun run() {
            try {
                check()
            } catch (t: Throwable) {
                TetherLog.w("watchdog error", t)
            }
            handler.postDelayed(this, WATCHDOG_MS)
        }

        private fun check() {
            presenter.checkHandsFree()
            if (adapter?.isEnabled != true) return
            val peers = server.connectedPeers()
            when {
                !server.isOpen -> { TetherLog.i("watchdog: restarting BLE"); start() }
                linkDevice != null && peers.isEmpty() && btManager.getConnectedDevices(BluetoothProfile.GATT).isEmpty() ->
                    onLinkLost("watchdog: no connected devices")
                linkDevice == null && peers.isNotEmpty() -> {
                    // e.g. after a heartbeat teardown while the iPhone's server link stayed up.
                    TetherLog.i("watchdog: iPhone is connected to the server, re-attaching")
                    onLinkUp(peers.first())
                }
                linkDevice == null && !advertiser.isAdvertising -> {
                    TetherLog.i("watchdog: not advertising, restarting")
                    startSearching()
                }
                linkDevice == null && !client.isActive -> armReconnect()
            }
        }
    }

    // ---- state -------------------------------------------------------------------------------------------

    private fun setState(s: LinkState, detail: String) {
        LinkInfo.detail = detail
        LinkIndicator.set(context, s)
    }

    private fun infoValue(): ByteArray = Info(
        protoVersion = TetherProto.PROTO_VERSION,
        minCompatVersion = TetherProto.MIN_COMPAT_VERSION,
        capabilities = 0, // fitness sync arrives in M6
        watchId = watchId(),
        watchClockMs = Info.watchClockOf(System.currentTimeMillis()),
    ).encode()

    private fun watchId(): Long {
        prefs.getLong(KEY_WATCH_ID, 0L).takeIf { it != 0L }?.let { return it }
        var id = 0L
        while (id == 0L) id = SecureRandom().nextLong()
        prefs.edit().putLong(KEY_WATCH_ID, id).apply()
        return id
    }

    // ---- listeners ---------------------------------------------------------------------------------------

    private inner class ServerListener : TetherGattServer.Listener {
        override fun onServiceReady() {
            // The bonded iPhone can connect before this callback arrives; don't advertise over a live link.
            if (linkDevice == null) startSearching()
        }

        override fun onPeerConnected(device: BluetoothDevice) = onLinkUp(device)
        override fun onAllPeersDisconnected(status: Int) = onLinkLost("server disconnected status=$status")
    }

    private inner class ClientListener : GattClient.Listener {
        override fun onClientConnected(device: BluetoothDevice) = onLinkUp(device) // no-op if the server saw it first
        override fun onClientDisconnected(status: Int) {
            ancs.reset()
            onLinkLost("client disconnected status=$status")
        }

        override fun onServicesReady() {
            ancs.subscribe()
        }

        override fun onCharacteristicChanged(uuid: UUID, value: ByteArray) = ancs.onCharacteristicChanged(uuid, value)
    }

    private inner class AncsListener : AncsClient.Listener {
        override fun onSubscribed() {
            repairNeeded = false
            presenter.checkHandsFree()
            setState(LinkState.LINKED, "linked ${linkDevice?.address}")
            cts.read("link up") { }
            scheduleHeartbeat(HEARTBEAT_MS)
        }

        override fun onAuthRequired(bonded: Boolean) {
            if (bonded) {
                // The bond on one side is stale (e.g. the iPhone forgot the watch): PLAN.md R11.
                repairNeeded = true
                setState(LinkState.REPAIR, "re-pair needed: forget the watch on the iPhone, unpair the iPhone here")
            } else {
                setState(LinkState.NOT_PAIRED, "not paired: pair from iPhone Settings > Bluetooth")
            }
        }

        override fun onNotification(n: PhoneNotification) = presenter.show(n)
        override fun onRemoved(uid: Long) = presenter.remove(uid)
        override fun onSnapshot(uids: Set<Long>): Collection<Long> = presenter.reconcile(uids)
    }

    private companion object {
        const val WATCHDOG_MS = 60_000L
        const val HEARTBEAT_MS = 5 * 60_000L
        const val HEARTBEAT_RETRY_MS = 5_000L
        const val KEY_EVER_BONDED = "ever_bonded"
        const val KEY_WATCH_ID = "watch_id"
    }
}
