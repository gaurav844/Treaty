package com.example.treaty.wear.spike

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Restarts the link service after reboot or app update (always-connected, PLAN.md §1.4). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (!SpikeActivity.hasBluetoothPermissions(context)) {
            SpikeStatus.warn("boot: Bluetooth permissions missing, not starting")
            return
        }
        SpikeStatus.log("boot/update: starting service (${intent.action})")
        SpikeService.start(context)
    }
}
