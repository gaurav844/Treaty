package app.tether.wear.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Handler
import app.tether.wear.log.TetherLog

/**
 * The watch's GATT server with the Tether service. In M2 it carries only the Info characteristic (encrypted read:
 * the iPhone's first read forces pairing); the sync characteristics arrive with the iOS app in M6.
 */
@SuppressLint("MissingPermission")
class TetherGattServer(
    private val context: Context,
    private val btManager: BluetoothManager,
    private val handler: Handler,
    private val info: () -> ByteArray,
    private val listener: Listener,
) {
    interface Listener {
        fun onServiceReady()
        fun onPeerConnected(device: BluetoothDevice)

        /** No device is connected to the server any more. */
        fun onAllPeersDisconnected(status: Int)
    }

    private var server: BluetoothGattServer? = null

    val isOpen: Boolean get() = server != null

    fun open(): Boolean {
        if (server != null) return true
        val s = btManager.openGattServer(context, callback) ?: run { TetherLog.w("openGattServer returned null"); return false }
        server = s
        val svc = BluetoothGattService(GattUuids.TETHER_SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        svc.addCharacteristic(
            BluetoothGattCharacteristic(
                GattUuids.TETHER_INFO,
                BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED,
            ),
        )
        if (!s.addService(svc)) TetherLog.w("addService failed")
        return true
    }

    fun close() {
        server?.close()
        server = null
    }

    fun connectedPeers(): List<BluetoothDevice> = btManager.getConnectedDevices(BluetoothProfile.GATT_SERVER)

    private val callback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            handler.post {
                TetherLog.i("GATT server: service added status=$status")
                if (status == BluetoothGatt.GATT_SUCCESS) listener.onServiceReady()
            }
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            handler.post {
                TetherLog.i("GATT server: ${device.address} state=$newState status=$status")
                when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> listener.onPeerConnected(device)
                    // RPA vs identity address can differ, so with one phone: lost when nothing is connected.
                    BluetoothProfile.STATE_DISCONNECTED -> if (connectedPeers().isEmpty()) listener.onAllPeersDisconnected(status)
                }
            }
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice, requestId: Int, offset: Int, c: BluetoothGattCharacteristic,
        ) {
            handler.post {
                val value = if (c.uuid == GattUuids.TETHER_INFO) info() else ByteArray(0)
                val slice = if (offset < value.size) value.copyOfRange(offset, value.size) else ByteArray(0)
                TetherLog.i("GATT server: read ${c.uuid} by ${device.address}")
                server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, slice)
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            handler.post { TetherLog.i("GATT server: MTU=$mtu") }
        }
    }
}
