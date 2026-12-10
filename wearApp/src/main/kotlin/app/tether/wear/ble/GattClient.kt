package app.tether.wear.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import android.os.Handler
import app.tether.wear.log.TetherLog
import app.tether.wear.status.LinkInfo
import java.util.UUID

/**
 * The watch's GATT client connection to the iPhone (ANCS/AMS/CTS live on the iPhone's GATT server).
 * Android allows one outstanding GATT operation per connection, so every op goes through a serialized queue with a
 * timeout. All state is confined to [handler]'s thread; binder callbacks are re-posted onto it.
 */
@SuppressLint("MissingPermission") // the service only starts once Bluetooth permissions are granted
class GattClient(
    private val context: Context,
    private val handler: Handler,
    private val listener: Listener,
) {
    interface Listener {
        fun onClientConnected(device: BluetoothDevice)
        fun onClientDisconnected(status: Int)

        /** Services discovered; called again after a GATT cache refresh, so subscriptions must (re)start here. */
        fun onServicesReady()
        fun onCharacteristicChanged(uuid: UUID, value: ByteArray)
    }

    private class Op(
        val name: String,
        val start: (BluetoothGatt) -> Boolean,
        val done: (status: Int, value: ByteArray?) -> Unit,
    )

    private var gatt: BluetoothGatt? = null
    private val ops = ArrayDeque<Op>()
    private var current: Op? = null
    private var cacheRefreshed = false

    var device: BluetoothDevice? = null
        private set

    /** True once this client's own connect callback arrived (see LinkManager for why that can be missing). */
    var connected = false
        private set

    val isActive: Boolean get() = gatt != null

    private val opTimeout = Runnable {
        val op = current ?: return@Runnable
        TetherLog.w("GATT op '${op.name}' timed out")
        current = null
        op.done(STATUS_TIMEOUT, null)
        next()
    }

    /** [autoConnect] = background connect that completes whenever the iPhone comes in range. */
    fun connect(d: BluetoothDevice, autoConnect: Boolean) {
        if (gatt != null) return
        device = d
        TetherLog.i("client: connectGatt to ${d.address} bond=${bondName(d.bondState)} autoConnect=$autoConnect")
        gatt = d.connectGatt(context, autoConnect, callback, BluetoothDevice.TRANSPORT_LE)
        if (gatt == null) TetherLog.w("connectGatt returned null")
    }

    fun close() {
        handler.removeCallbacks(opTimeout)
        ops.clear()
        current = null
        cacheRefreshed = false
        connected = false
        gatt?.close()
        gatt = null
        device = null
    }

    fun characteristic(service: UUID, characteristic: UUID): BluetoothGattCharacteristic? =
        gatt?.getService(service)?.getCharacteristic(characteristic)

    fun hasService(service: UUID): Boolean = gatt?.getService(service) != null

    fun read(c: BluetoothGattCharacteristic, name: String, done: (status: Int, value: ByteArray?) -> Unit) =
        enqueue(Op(name, { it.readCharacteristic(c) }, done))

    fun enableNotifications(c: BluetoothGattCharacteristic, name: String, done: (status: Int) -> Unit) =
        enqueue(
            Op(
                name,
                { g ->
                    g.setCharacteristicNotification(c, true)
                    val d = c.getDescriptor(GattUuids.CCCD)
                    d != null && writeDescriptor(g, d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                },
                { status, _ -> done(status) },
            ),
        )

    /** Write with response (ANCS and AMS control points require it). */
    fun write(c: BluetoothGattCharacteristic, value: ByteArray, name: String, done: (status: Int) -> Unit) =
        enqueue(Op(name, { writeCharacteristic(it, c, value) }, { status, _ -> done(status) }))

    // ---- queue -------------------------------------------------------------------------------------------

    private fun enqueue(op: Op) {
        ops.addLast(op)
        next()
    }

    private fun next() {
        if (current != null) return
        val g = gatt ?: return
        val op = ops.removeFirstOrNull() ?: return
        current = op
        val started = try { op.start(g) } catch (t: Throwable) { TetherLog.w("GATT op '${op.name}' threw", t); false }
        if (!started) {
            TetherLog.w("GATT op '${op.name}' failed to start")
            current = null
            op.done(STATUS_NOT_STARTED, null)
            handler.post { next() }
            return
        }
        handler.postDelayed(opTimeout, OP_TIMEOUT_MS)
    }

    private fun complete(status: Int, value: ByteArray? = null) {
        val op = current ?: return
        handler.removeCallbacks(opTimeout)
        current = null
        if (status == GATT_INVALID_HANDLE && refreshCache(op.name)) return
        op.done(status, value)
        next()
    }

    /**
     * Status 1 (invalid handle) right after a cached discovery means the iPhone's GATT table changed since the watch
     * cached it (seen 2026-12-01). Drop the cache and discover again, once per connection; pending ops are dropped
     * because [Listener.onServicesReady] restarts everything.
     */
    private fun refreshCache(what: String): Boolean {
        val g = gatt ?: return false
        if (cacheRefreshed) return false
        cacheRefreshed = true
        ops.clear()
        // BluetoothGatt.refresh() is hidden; reflection is acceptable for this personal-use app.
        val ok = runCatching { g.javaClass.getMethod("refresh").invoke(g) as Boolean }.getOrElse { false }
        TetherLog.i("client: $what -> invalid handle, GATT cache refresh=$ok, discovering again")
        enqueueDiscovery("discoverServices (fresh)")
        return true
    }

    private fun onConnected() {
        enqueue(Op("requestMtu", { it.requestMtu(MTU) }, { _, _ -> }))
        enqueueDiscovery("discoverServices")
    }

    private fun enqueueDiscovery(name: String) = enqueue(
        Op(name, { it.discoverServices() }) { status, _ ->
            if (status == BluetoothGatt.GATT_SUCCESS) listener.onServicesReady()
            else TetherLog.w("service discovery failed status=$status")
        },
    )

    // ---- callbacks (binder thread -> handler thread) -----------------------------------------------------

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            handler.post {
                if (g != gatt) return@post
                when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        TetherLog.i("client: connected (status=$status)")
                        connected = true
                        listener.onClientConnected(g.device)
                        onConnected()
                    }
                    BluetoothProfile.STATE_DISCONNECTED -> {
                        TetherLog.i("client: disconnected (status=$status)")
                        close()
                        listener.onClientDisconnected(status)
                    }
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            handler.post {
                if (g != gatt) return@post
                LinkInfo.mtu = mtu
                TetherLog.i("client: MTU=$mtu (status=$status)")
                complete(status)
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            handler.post { if (g == gatt) complete(status) }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            handler.post { if (g == gatt) complete(status) }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            handler.post { if (g == gatt) complete(status) }
        }

        // API 33+ variant (doesn't call super, so the deprecated one below isn't invoked twice)
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            val v = value.copyOf()
            handler.post { if (g == gatt) complete(status, v) }
        }

        @Deprecated("API < 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            val v = c.value?.copyOf()
            handler.post { if (g == gatt) complete(status, v) }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            val v = value.copyOf()
            handler.post { if (g == gatt) listener.onCharacteristicChanged(c.uuid, v) }
        }

        @Deprecated("API < 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            val v = c.value?.copyOf() ?: ByteArray(0)
            handler.post { if (g == gatt) listener.onCharacteristicChanged(c.uuid, v) }
        }
    }

    private fun writeDescriptor(g: BluetoothGatt, d: BluetoothGattDescriptor, v: ByteArray): Boolean =
        if (Build.VERSION.SDK_INT >= 33) {
            g.writeDescriptor(d, v) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            run { d.value = v; g.writeDescriptor(d) }
        }

    private fun writeCharacteristic(g: BluetoothGatt, c: BluetoothGattCharacteristic, v: ByteArray): Boolean {
        val type = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        return if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(c, v, type) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            run { c.writeType = type; c.value = v; g.writeCharacteristic(c) }
        }
    }

    companion object {
        const val STATUS_TIMEOUT = -1
        const val STATUS_NOT_STARTED = -2
        private const val GATT_INVALID_HANDLE = 1
        private const val OP_TIMEOUT_MS = 10_000L
        private const val MTU = 517

        /** 5 insufficient authentication, 8 insufficient authorization, 15 insufficient encryption, 137 auth fail. */
        val AUTH_FAILURES = setOf(5, 8, 15, 137)

        fun bondName(s: Int) = when (s) {
            BluetoothDevice.BOND_NONE -> "none"
            BluetoothDevice.BOND_BONDING -> "bonding"
            BluetoothDevice.BOND_BONDED -> "bonded"
            else -> "?($s)"
        }
    }
}
