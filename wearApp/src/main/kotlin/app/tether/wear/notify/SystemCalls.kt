package app.tether.wear.notify

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.telecom.TelecomManager
import app.tether.wear.log.TetherLog

/**
 * The watch's own phone stack. When the watch is connected to the iPhone as a Bluetooth hands-free device (HFP:
 * iOS connects it after tapping the watch in iPhone Settings > Bluetooth, found 2026-12-02), every iPhone call
 * (incoming and outgoing) runs through Samsung's call screen with audio on the watch, and Tether must not cover it.
 * The HFP connection state itself is privileged, so ask Telecom instead (needs READ_PHONE_STATE): while HFP is up,
 * Samsung registers an extra calling account served by its HfpClientConnectionService.
 */
class SystemCalls(private val context: Context) {
    private val telecom = context.getSystemService(TelecomManager::class.java)

    private fun permitted(): Boolean =
        context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED

    /** True/false when known; null without READ_PHONE_STATE. */
    @SuppressLint("MissingPermission")
    fun handsFreeConnected(): Boolean? {
        if (!permitted()) return null
        return runCatching { telecom.callCapablePhoneAccounts.any { it.componentName.className.endsWith(HFP_SERVICE) } }
            .onFailure { TetherLog.w("Telecom accounts unreadable", it) }
            .getOrNull()
    }

    /** A call is ringing, dialing, active or held in the watch's phone stack. */
    @SuppressLint("MissingPermission")
    fun inCall(): Boolean {
        if (!permitted()) return false
        return runCatching { telecom.isInCall }
            .onFailure { TetherLog.w("Telecom state unreadable", it) }
            .getOrDefault(false)
    }

    private companion object {
        const val HFP_SERVICE = ".hfp.HfpClientConnectionService"
    }
}
