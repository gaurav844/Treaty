package app.tether.wear.ui

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import app.tether.ancs.Ancs
import app.tether.wear.R
import app.tether.wear.notify.IncomingCalls
import app.tether.wear.service.TetherService

/**
 * Full-screen incoming-call screen for a call ringing on the iPhone (launched by the call notification's full-screen
 * intent). Decline / Answer are ANCS actions: answering answers on the iPhone, the audio stays there.
 * Closes itself when the call stops ringing.
 */
class IncomingCallActivity : Activity() {

    private val onCallChanged: () -> Unit = { runOnUiThread { if (IncomingCalls.current == null) finish() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val call = IncomingCalls.current ?: run { finish(); return }
        val pad = (resources.displayMetrics.widthPixels * 0.12).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(getColor(R.color.tether_bg))
        }
        root.addView(label(call.appName, 13f, getColor(R.color.tether_watch)))
        root.addView(label(call.caller, 20f, getColor(R.color.tether_line), bold = true))
        root.addView(label("Incoming call", 13f, getColor(R.color.tether_line)))

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, 0)
        }
        if (call.canDecline) buttons.addView(roundButton("✕", Color.parseColor("#FFE5484D")) { act(call.uid, Ancs.ACTION_NEGATIVE) })
        if (call.canAnswer) buttons.addView(roundButton("✓", Color.parseColor("#FF30A46C")) { act(call.uid, Ancs.ACTION_POSITIVE) })
        root.addView(buttons)
        setContentView(root)
    }

    override fun onStart() {
        super.onStart()
        IncomingCalls.addListener(onCallChanged)
        if (IncomingCalls.current == null) finish()
    }

    override fun onStop() {
        IncomingCalls.removeListener(onCallChanged)
        super.onStop()
    }

    private fun act(uid: Long, actionId: Int) {
        startService(TetherService.ancsActionIntent(this, uid, actionId))
        finish()
    }

    private fun label(text: String, sp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
        gravity = Gravity.CENTER
        maxLines = 2
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun roundButton(glyph: String, color: Int, onClick: () -> Unit) = TextView(this).apply {
        text = glyph
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
        contentDescription = if (glyph == "✕") "Decline" else "Answer"
        layoutParams = LinearLayout.LayoutParams(dp(52), dp(52)).apply { setMargins(dp(10), 0, dp(10), 0) }
        setOnClickListener { onClick() }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
