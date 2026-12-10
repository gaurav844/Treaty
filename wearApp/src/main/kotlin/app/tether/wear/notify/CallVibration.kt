package app.tether.wear.notify

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Ring vibration for an iPhone call. The watch's own paths are unreliable (2026-12-02): the system UI doesn't play a
 * full-screen notification's alert, and NOTIFICATION/RINGTONE vibrations, including Telecom's own ring for
 * hands-free calls, are intermittently muted by an audio restriction (Vibrate mode with the ring stream muted).
 * ALARM usage isn't, so ring with it, but only when Do Not Disturb would let a call through anyway.
 */
class CallVibration(private val context: Context) {
    private val vibrator: Vibrator by lazy {
        if (Build.VERSION.SDK_INT >= 31) context.getSystemService(VibratorManager::class.java).defaultVibrator
        else @Suppress("DEPRECATION") context.getSystemService(Vibrator::class.java)
    }

    @Volatile var ringing = false
        private set

    fun start() {
        if (ringing || !callsAllowed()) return
        ringing = true
        val effect = VibrationEffect.createWaveform(longArrayOf(0, 900, 700), 0)
        if (Build.VERSION.SDK_INT >= 33) {
            vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
        }
    }

    fun stop() {
        if (!ringing) return
        ringing = false
        vibrator.cancel()
    }

    private fun callsAllowed(): Boolean {
        val nm = context.getSystemService(NotificationManager::class.java)
        return when (nm.currentInterruptionFilter) {
            NotificationManager.INTERRUPTION_FILTER_ALL, NotificationManager.INTERRUPTION_FILTER_UNKNOWN -> true
            NotificationManager.INTERRUPTION_FILTER_PRIORITY ->
                nm.notificationPolicy.priorityCategories and NotificationManager.Policy.PRIORITY_CATEGORY_CALLS != 0
            else -> false
        }
    }
}
