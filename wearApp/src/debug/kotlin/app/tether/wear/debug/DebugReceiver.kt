package app.tether.wear.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.tether.wear.service.TetherService

/** Debug builds only: forwards adb test broadcasts (fake incoming call) to the running [TetherService]. */
class DebugReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TetherService.ACTION_DEBUG_CALL && intent.action != TetherService.ACTION_DEBUG_END_CALL) return
        context.startService(Intent(intent).setClass(context, TetherService::class.java))
    }
}
