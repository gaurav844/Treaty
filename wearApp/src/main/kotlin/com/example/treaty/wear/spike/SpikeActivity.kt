package com.example.treaty.wear.spike

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.widget.ScrollView
import android.widget.TextView
import com.example.treaty.wear.R

/** Minimal status screen: requests permissions, starts [SpikeService], shows the live log. */
class SpikeActivity : Activity() {

    private lateinit var text: TextView
    private val ui = Handler(Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() {
            text.text = SpikeStatus.render()
            ui.postDelayed(this, 1_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (resources.displayMetrics.widthPixels * 0.12).toInt() // round screen inset
        text = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(getColor(R.color.tether_line))
            setLinkTextColor(getColor(R.color.tether_watch))
            setPadding(pad, pad, pad, pad)
            gravity = Gravity.START
        }
        val content = ScrollView(this).apply {
            setBackgroundColor(getColor(R.color.tether_bg))
            addView(text)
        }
        setContentView(content)
        if (Build.VERSION.SDK_INT >= 31) holdSplashUntilAnimated(content)

        val missing = requiredPermissions().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) startService() else requestPermissions(missing.toTypedArray(), REQ)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (hasBluetoothPermissions(this)) startService()
        else SpikeStatus.warn("Bluetooth permissions denied; grant them via tools/watch-setup.sh")
    }

    override fun onResume() { super.onResume(); ui.post(refresh) }
    override fun onPause() { ui.removeCallbacks(refresh); super.onPause() }

    private fun startService() = SpikeService.start(this)

    /**
     * The platform dismisses the splash at the first frame, which would cut the 850 ms icon animation short.
     * Hold the first frame until the animation has played, then fade the splash out.
     */
    @android.annotation.TargetApi(31)
    private fun holdSplashUntilAnimated(content: View) {
        val shownAt = SystemClock.uptimeMillis()
        content.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                val ready = SystemClock.uptimeMillis() - shownAt >= SPLASH_MIN_MS
                if (ready) content.viewTreeObserver.removeOnPreDrawListener(this)
                else content.postInvalidateDelayed(50)
                return ready
            }
        })
        splashScreen.setOnExitAnimationListener { splash ->
            splash.animate()
                .alpha(0f)
                .scaleX(1.08f)
                .scaleY(1.08f)
                .setDuration(220)
                .withEndAction { splash.remove() }
                .start()
        }
    }

    companion object {
        private const val REQ = 1
        private const val SPLASH_MIN_MS = 900L

        fun requiredPermissions(): List<String> = buildList {
            if (Build.VERSION.SDK_INT >= 31) {
                add(Manifest.permission.BLUETOOTH_CONNECT)
                add(Manifest.permission.BLUETOOTH_ADVERTISE)
            }
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }

        fun hasBluetoothPermissions(ctx: Context): Boolean =
            Build.VERSION.SDK_INT < 31 || listOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_ADVERTISE,
            ).all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    }
}
