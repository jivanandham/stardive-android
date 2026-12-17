package dev.stardive.phone

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import dev.stardive.protocol.AgentPhase
import dev.stardive.protocol.AgentStatus

/**
 * The Android stand-in for the Dynamic Island: a dark pill at the top of the screen showing
 * what was heard, what is happening, a Stop button and, during a countdown, Cancel. It is an
 * accessibility overlay, so it needs no "draw over other apps" permission and is drawn above
 * every app. It is not focusable, so it never takes the keyboard from the app being driven.
 * Call everything on the main thread.
 */
class StatusOverlay(private val service: AccessibilityService) {
    var onStop: () -> Unit = {}
    var onCancel: () -> Unit = {}

    private val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var root: LinearLayout? = null
    private lateinit var label: TextView
    private lateinit var detail: TextView
    private lateinit var cancel: Button

    fun show(status: AgentStatus) {
        if (root == null) attach()
        label.text = if (status.countdown != null) "${status.label} ${status.countdown}" else status.label
        detail.text = status.detail
        detail.visibility = if (status.detail.isEmpty()) View.GONE else View.VISIBLE
        cancel.visibility = if (status.phase == AgentPhase.CONFIRMING) View.VISIBLE else View.GONE
        label.setTextColor(
            when (status.phase) {
                AgentPhase.CONFIRMING -> Color.rgb(255, 196, 0)
                AgentPhase.ERROR -> Color.rgb(255, 99, 88)
                AgentPhase.DONE -> Color.rgb(80, 220, 120)
                else -> Color.WHITE
            },
        )
    }

    fun hide() {
        root?.let { runCatching { wm.removeView(it) } }
        root = null
    }

    private fun attach() {
        val density = service.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        label = TextView(service).apply { setTextColor(Color.WHITE); textSize = 14f; setTypeface(typeface, android.graphics.Typeface.BOLD) }
        detail = TextView(service).apply { setTextColor(Color.LTGRAY); textSize = 12f; maxLines = 2 }
        val texts = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            addView(label); addView(detail)
        }
        fun pillButton(text: String, action: () -> Unit) = Button(service).apply {
            this.text = text
            textSize = 12f
            isAllCaps = false
            minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(Color.argb(70, 255, 255, 255)) }
            setOnClickListener { action() }
        }
        cancel = pillButton("Cancel") { onCancel() }.apply { visibility = View.GONE }
        val stop = pillButton("Stop") { onStop() }
        val pill = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(8), dp(8))
            background = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(Color.argb(235, 18, 18, 20)) }
            addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(cancel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(6) })
            addView(stop, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(6) })
        }
        val params = WindowManager.LayoutParams(
            (service.resources.displayMetrics.widthPixels * 0.9).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(36)
        }
        val container = LinearLayout(service).apply { addView(pill, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)) }
        wm.addView(container, params)
        root = container
    }
}
