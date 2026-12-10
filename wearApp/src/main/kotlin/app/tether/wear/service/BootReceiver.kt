package app.tether.wear.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.tether.wear.log.TetherLog
import app.tether.wear.ui.StatusActivity

/** Restarts the link service after reboot or an app update (always connected, PLAN.md §1.4). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        TetherLog.init(context)
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (!StatusActivity.hasBluetoothPermissions(context)) {
            TetherLog.w("boot: Bluetooth permissions missing, not starting")
            return
        }
        TetherLog.i("boot/update: starting service (${intent.action})")
        TetherService.start(context)
    }
}
