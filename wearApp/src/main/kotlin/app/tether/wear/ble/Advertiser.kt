package app.tether.wear.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.os.Build
import android.os.Handler
import android.os.ParcelUuid
import app.tether.wear.log.TetherLog

/**
 * Connectable advertising of the Tether service (with an ANCS solicitation in the scan response) while the link is
 * down. Starts fast; after [FAST_MS] drops to balanced if [slowDownAllowed] (i.e. an iPhone has been bonded before,
 * so a first pairing stays quick to discover).
 */
@SuppressLint("MissingPermission")
class Advertiser(
    private val adapter: () -> BluetoothAdapter?,
    private val handler: Handler,
    private val slowDownAllowed: () -> Boolean,
) {
    private var mode: Int? = null // null = not advertising

    val isAdvertising: Boolean get() = mode != null

    fun start(fast: Boolean = true) {
        val adv = adapter()?.bluetoothLeAdvertiser ?: run { TetherLog.w("no LE advertiser (Bluetooth off?)"); return }
        stop()
        val m = if (fast) AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY else AdvertiseSettings.ADVERTISE_MODE_BALANCED
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(m)
            .setConnectable(true)
            .setTimeout(0)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .build()
        // Legacy advertising has 31 bytes per packet: no device name ("Galaxy Watch4 (XXXX)" would overflow).
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addServiceUuid(ParcelUuid(GattUuids.TETHER_SERVICE))
            .build()
        val scanResponse = AdvertiseData.Builder().setIncludeDeviceName(false).apply {
            if (Build.VERSION.SDK_INT >= 31) addServiceSolicitationUuid(ParcelUuid(GattUuids.ANCS_SERVICE))
        }.build()
        adv.startAdvertising(settings, data, scanResponse, callback)
        mode = m
        TetherLog.i("advertising ${if (fast) "fast" else "balanced"}")
        if (fast) handler.postDelayed(slowDown, FAST_MS)
    }

    fun stop() {
        handler.removeCallbacks(slowDown)
        if (mode != null) {
            runCatching { adapter()?.bluetoothLeAdvertiser?.stopAdvertising(callback) }
            mode = null
        }
    }

    private val slowDown = Runnable {
        if (mode == AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY && slowDownAllowed()) start(fast = false)
    }

    private val callback = object : AdvertiseCallback() {
        override fun onStartFailure(errorCode: Int) {
            handler.post {
                if (errorCode == ADVERTISE_FAILED_ALREADY_STARTED) return@post
                TetherLog.w("advertising failed code=$errorCode (watchdog will retry)")
                mode = null
            }
        }
    }

    private companion object {
        const val FAST_MS = 30_000L
    }
}
