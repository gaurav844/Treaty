package app.tether.wear.service

import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import app.tether.wear.link.LinkManager
import app.tether.wear.log.TetherLog
import app.tether.wear.notify.NotificationPresenter
import app.tether.wear.status.LinkIndicator

/**
 * Foreground service (connectedDevice) that keeps the iPhone link alive: owns the BLE thread and the [LinkManager],
 * and feeds it Bluetooth on/off and bond events. Shows the link state as an ongoing activity. Started from the
 * app, on boot and after an update; sticky.
 */
class TetherService : Service() {

    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private lateinit var link: LinkManager
    private lateinit var presenter: NotificationPresenter

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        TetherLog.init(this)
        startForeground(
            LinkIndicator.NOTIF_ID, LinkIndicator.notification(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
        thread = HandlerThread("TetherBle").apply { start() }
        handler = Handler(thread.looper)
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        presenter = NotificationPresenter(this, prefs, handler)
        link = LinkManager(this, handler, getSystemService(BluetoothManager::class.java), prefs, presenter)

        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(btReceiver, filter, null, handler, RECEIVER_NOT_EXPORTED)
        else registerReceiver(btReceiver, filter, null, handler)

        TetherLog.i("service created (${BuildInfo.describe()})")
        handler.post { link.start() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_ANCS) {
            val uid = intent.getLongExtra(EXTRA_UID, -1)
            val actionId = intent.getIntExtra(EXTRA_ACTION, -1)
            if (uid >= 0 && actionId >= 0) handler.post {
                presenter.onCallAction(uid, actionId)
                link.performAction(uid, actionId)
            }
        } else if (isDebuggable()) {
            when (intent?.action) {
                ACTION_DEBUG_CALL -> handler.post { presenter.debugCall(intent.getBooleanExtra("callStyle", false), intent.getBooleanExtra("force", false)) }
                ACTION_DEBUG_END_CALL -> handler.post { presenter.debugEndCall() }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        TetherLog.i("service destroyed")
        unregisterReceiver(btReceiver)
        handler.removeCallbacksAndMessages(null)
        handler.post { link.shutdown() }
        thread.quitSafely()
        super.onDestroy()
    }

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                    BluetoothAdapter.STATE_ON -> link.onBluetoothOn()
                    BluetoothAdapter.STATE_TURNING_OFF -> link.onBluetoothOff()
                }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    val d = deviceExtra(intent) ?: return
                    link.onBondStateChanged(
                        d,
                        intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, -1),
                        intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1),
                    )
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

    private fun isDebuggable() = applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0

    private object BuildInfo {
        fun describe() = "SDK ${Build.VERSION.SDK_INT}, ${Build.MODEL}"
    }

    companion object {
        private const val PREFS = "tether"
        private const val ACTION_ANCS = "app.tether.wear.ANCS_ACTION"
        private const val EXTRA_UID = "uid"
        private const val EXTRA_ACTION = "action"
        const val ACTION_DEBUG_CALL = "app.tether.wear.DEBUG_CALL"
        const val ACTION_DEBUG_END_CALL = "app.tether.wear.DEBUG_END_CALL"

        fun start(context: Context) {
            context.startForegroundService(Intent(context, TetherService::class.java))
        }

        /** Intent for a notification button: perform ANCS action [actionId] on notification [uid]. */
        fun ancsActionIntent(context: Context, uid: Long, actionId: Int): Intent =
            Intent(context, TetherService::class.java)
                .setAction(ACTION_ANCS)
                .putExtra(EXTRA_UID, uid)
                .putExtra(EXTRA_ACTION, actionId)
    }
}
