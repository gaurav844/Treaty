package com.example.treaty.wear.spike

import android.annotation.SuppressLint
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.ParcelUuid

/**
 * Foreground service that owns the BLE link (PLAN.md §1.3/§1.4):
 * GATT server + advertising (watch is the link-layer peripheral) and the ANCS client on the same link.
 * Always-connected behaviour: whenever the link is down, both sides can reconnect: the watch advertises (for the
 * iOS app) and keeps a background LE connect pending to the bonded iPhone (works without the iOS app, Phase 0
 * finding 2026-12-01). Watchdog every 60 s, restart on Bluetooth on/off, started on boot.
 */
@SuppressLint("MissingPermission") // SpikeActivity / BootReceiver only start us once permissions are granted
class SpikeService : Service() {

    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private lateinit var btManager: BluetoothManager
    private lateinit var client: AncsSpikeClient

    private var server: BluetoothGattServer? = null
    private var advertisingMode: Int? = null // null = not advertising
    private var linkDevice: BluetoothDevice? = null
    private val prefs by lazy { getSharedPreferences("spike", MODE_PRIVATE) }

    private val adapter: BluetoothAdapter? get() = btManager.adapter

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startInForeground()
        thread = HandlerThread("TetherBle").apply { start() }
        handler = Handler(thread.looper)
        btManager = getSystemService(BluetoothManager::class.java)
        client = AncsSpikeClient(this, handler, onLinkUp = ::onLinkUp, onLinkLost = ::onLinkLost)

        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(btReceiver, filter, null, handler, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(btReceiver, filter, null, handler)
        }

        SpikeStatus.log("service created (SDK ${Build.VERSION.SDK_INT}, ${Build.MODEL})")
        handler.post { if (adapter?.isEnabled == true) startBle() else { SpikeStatus.link = "bluetooth off"; LinkIndicator.set(this, LinkState.OFF) } }
        handler.postDelayed(watchdog, WATCHDOG_MS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        SpikeStatus.log("service destroyed")
        unregisterReceiver(btReceiver)
        handler.removeCallbacksAndMessages(null)
        handler.post { stopBle() }
        thread.quitSafely()
        super.onDestroy()
    }

    // ---- BLE lifecycle -------------------------------------------------------------------------

    private fun startBle() {
        if (server != null) return
        val s = btManager.openGattServer(this, serverCallback)
        if (s == null) { SpikeStatus.warn("openGattServer returned null"); return }
        server = s
        val svc = BluetoothGattService(BleUuids.TETHER_SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        svc.addCharacteristic(
            BluetoothGattCharacteristic(
                BleUuids.TETHER_INFO,
                BluetoothGattCharacteristic.PROPERTY_READ,
                // Encrypted read: the iPhone's first read forces pairing (SMP)
                BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED,
            ),
        )
        if (!s.addService(svc)) SpikeStatus.warn("addService failed")
        // advertising starts in onServiceAdded
    }

    private fun stopBle() {
        stopAdvertising()
        client.close()
        linkDevice = null
        server?.close()
        server = null
        SpikeStatus.link = "stopped"
        LinkIndicator.set(this, LinkState.OFF)
    }

    private fun startAdvertising(fast: Boolean) {
        val adv = adapter?.bluetoothLeAdvertiser ?: run { SpikeStatus.warn("no LE advertiser (BT off?)"); return }
        stopAdvertising()
        val mode = if (fast) AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY else AdvertiseSettings.ADVERTISE_MODE_BALANCED
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(mode)
            .setConnectable(true)
            .setTimeout(0)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .build()
        // Legacy advertising has 31 bytes per packet, so no device name ("Galaxy Watch4 (XXXX)" would overflow).
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addServiceUuid(ParcelUuid(BleUuids.TETHER_SERVICE))
            .build()
        val scanResponse = AdvertiseData.Builder().setIncludeDeviceName(false).apply {
            if (Build.VERSION.SDK_INT >= 31) addServiceSolicitationUuid(ParcelUuid(BleUuids.ANCS_SERVICE))
            else SpikeStatus.warn("API < 31: cannot add ANCS solicitation")
        }.build()
        adv.startAdvertising(settings, data, scanResponse, advertiseCallback)
        advertisingMode = mode
        SpikeStatus.link = "advertising (${if (fast) "fast" else "balanced"})"
        LinkIndicator.set(this, LinkState.SEARCHING)
        SpikeStatus.log("advertising ${if (fast) "LOW_LATENCY" else "BALANCED"}")
        handler.removeCallbacks(slowDown)
        if (fast) handler.postDelayed(slowDown, FAST_ADV_MS)
    }

    private fun stopAdvertising() {
        handler.removeCallbacks(slowDown)
        if (advertisingMode != null) {
            runCatching { adapter?.bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback) }
            advertisingMode = null
        }
    }

    /** After 30 s of fast advertising, drop to balanced, but only once we've bonded at least once. */
    private val slowDown = Runnable {
        if (linkDevice == null && advertisingMode == AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY &&
            prefs.getBoolean(KEY_EVER_BONDED, false)
        ) startAdvertising(fast = false)
    }

    private fun onLinkUp(device: BluetoothDevice) {
        if (linkDevice != null) return
        linkDevice = device
        stopAdvertising()
        SpikeStatus.link = "connected ${device.address}"
        LinkIndicator.set(this, LinkState.CONNECTING)
        SpikeStatus.bond = AncsSpikeClient.bondName(device.bondState)
        SpikeStatus.log("link up from ${device.address} bond=${SpikeStatus.bond}")
        if (device.bondState == BluetoothDevice.BOND_BONDED) prefs.edit().putString(KEY_PHONE, device.address).apply()
        if (client.isActive && !client.connected) {
            // The iPhone connected first while our background connect was pending. Android 16 marks that pending
            // client connected in the stack but never calls back (seen 2026-12-01), so swap it for a direct connect.
            SpikeStatus.log("reconnect: iPhone connected first, replacing the pending background connect")
            client.close()
        }
        client.connect(device)
    }

    private fun onLinkLost(reason: String) {
        if (linkDevice == null && advertisingMode != null) return
        SpikeStatus.log("link lost: $reason")
        client.close()
        linkDevice = null
        if (adapter?.isEnabled == true && server != null) {
            startAdvertising(fast = true)
            armReconnect()
        }
    }

    /**
     * Keep a background LE connect (autoConnect) pending to the bonded iPhone while the link is down. The stack
     * scans at a low duty cycle and connects when the iPhone is in range; if the iPhone connects to us first, the
     * same pending client attaches to that link. Measured: link ~16 s after the request with the iPhone nearby.
     */
    private fun armReconnect() {
        if (linkDevice != null || client.isActive || adapter?.isEnabled != true) return
        val phone = phoneDevice() ?: run { SpikeStatus.log("reconnect: no bonded iPhone known yet, advertising only"); return }
        SpikeStatus.log("reconnect: background connect pending to ${phone.address}")
        client.connect(phone, BluetoothDevice.TRANSPORT_LE, autoConnect = true)
    }

    /** The saved iPhone if it's still bonded; otherwise the one bonded device with Apple's iAP2 record. */
    private fun phoneDevice(): BluetoothDevice? {
        val bonded = adapter?.bondedDevices.orEmpty()
        prefs.getString(KEY_PHONE, null)?.let { a -> bonded.firstOrNull { it.address == a }?.let { return it } }
        return bonded.singleOrNull { d -> d.uuids?.contains(IAP2_UUID) == true }
            ?.also { prefs.edit().putString(KEY_PHONE, it.address).apply() }
    }

    private val watchdog = object : Runnable {
        override fun run() {
            try {
                if (adapter?.isEnabled == true) {
                    when {
                        server == null -> { SpikeStatus.log("watchdog: restarting BLE"); startBle() }
                        linkDevice != null && btManager.getConnectedDevices(BluetoothProfile.GATT_SERVER).isEmpty() &&
                            btManager.getConnectedDevices(BluetoothProfile.GATT).isEmpty() ->
                            onLinkLost("watchdog: no connected devices")
                        linkDevice == null && advertisingMode == null -> {
                            SpikeStatus.log("watchdog: not advertising, restarting")
                            startAdvertising(fast = true)
                            armReconnect()
                        }
                        linkDevice == null && !client.isActive -> armReconnect()
                    }
                }
            } catch (t: Throwable) {
                SpikeStatus.warn("watchdog error", t)
            }
            handler.postDelayed(this, WATCHDOG_MS)
        }
    }

    // ---- callbacks -----------------------------------------------------------------------------

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartFailure(errorCode: Int) {
            handler.post {
                if (errorCode == ADVERTISE_FAILED_ALREADY_STARTED) return@post
                SpikeStatus.warn("advertising failed code=$errorCode (watchdog will retry)")
                advertisingMode = null
            }
        }
    }

    private val serverCallback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            handler.post {
                SpikeStatus.log("GATT server: service added status=$status")
                // The bonded iPhone can connect before this callback arrives; don't advertise over a live link.
                if (status == BluetoothGatt.GATT_SUCCESS && linkDevice == null) {
                    startAdvertising(fast = true)
                    armReconnect()
                }
            }
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            handler.post {
                SpikeStatus.log("GATT server: ${device.address} state=$newState status=$status")
                when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> onLinkUp(device)
                    BluetoothProfile.STATE_DISCONNECTED ->
                        // RPA vs identity address can differ, so with one phone: lost when nothing is connected.
                        if (btManager.getConnectedDevices(BluetoothProfile.GATT_SERVER).isEmpty()) {
                            onLinkLost("server disconnected status=$status")
                        }
                }
            }
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice, requestId: Int, offset: Int, c: BluetoothGattCharacteristic,
        ) {
            handler.post {
                val value = if (c.uuid == BleUuids.TETHER_INFO) INFO_VALUE else ByteArray(0)
                val slice = if (offset < value.size) value.copyOfRange(offset, value.size) else ByteArray(0)
                SpikeStatus.log("GATT server: read ${c.uuid} by ${device.address}")
                server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, slice)
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            handler.post { SpikeStatus.log("GATT server: MTU=$mtu") }
        }
    }

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                        BluetoothAdapter.STATE_ON -> { SpikeStatus.log("bluetooth on"); startBle() }
                        BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                            SpikeStatus.log("bluetooth off"); stopBle(); SpikeStatus.link = "bluetooth off"
                        }
                    }
                }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    val d = deviceExtra(intent) ?: return
                    val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1)
                    val prev = intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, -1)
                    SpikeStatus.log(
                        "bond ${d.address}: ${AncsSpikeClient.bondName(prev)} -> ${AncsSpikeClient.bondName(state)}",
                    )
                    SpikeStatus.bond = AncsSpikeClient.bondName(state)
                    if (state == BluetoothDevice.BOND_BONDED) prefs.edit().putBoolean(KEY_EVER_BONDED, true).apply()
                    client.onBondStateChanged(d, state)
                }
            }
        }
    }

    private fun deviceExtra(intent: Intent): BluetoothDevice? =
        if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION") intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }

    // ---- foreground notification ---------------------------------------------------------------

    private fun startInForeground() {
        startForeground(
            LinkIndicator.NOTIF_ID, LinkIndicator.notification(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
    }

    companion object {
        private const val WATCHDOG_MS = 60_000L
        private const val FAST_ADV_MS = 30_000L
        private const val KEY_EVER_BONDED = "ever_bonded"
        private const val KEY_PHONE = "phone_address"
        /** Apple's iAP2 SDP record: picks out the bonded iPhone before Tether has saved its address. */
        private val IAP2_UUID = ParcelUuid.fromString("00000000-deca-fade-deca-deafdecacafe")
        private val INFO_VALUE = byteArrayOf(1) // protoVersion; full Info layout comes in M6

        fun start(context: Context) {
            context.startForegroundService(Intent(context, SpikeService::class.java))
        }
    }
}
