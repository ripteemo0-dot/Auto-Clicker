package com.example.imageclicker

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

class ClickService : AccessibilityService() {
    private var root: View? = null

    override fun onServiceConnected() { instance = this; showOverlay() }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        hideOverlay()
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    fun tap(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 50)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    fun hideOverlay() {
        root?.let { try { getSystemService(WindowManager::class.java).removeView(it) } catch (_: Exception) {} }
        root = null
    }

    // TYPE_ACCESSIBILITY_OVERLAY tidak butuh izin "tampil di atas aplikasi lain"
    fun showOverlay() {
        if (root != null) return
        val ctx = ContextThemeWrapper(this, android.R.style.Theme_DeviceDefault)
        val wm = getSystemService(WindowManager::class.java)
        val d = resources.displayMetrics.density
        val size = (44 * d).toInt()

        fun open(extra: String? = null) = startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .apply { extra?.let { putExtra(it, true) } }
        )

        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = GradientDrawable().apply { setColor(Color.parseColor("#CC333333")); cornerRadius = 12 * d }
        }
        fun item(symbol: String, color: String, action: () -> Unit) {
            panel.addView(TextView(ctx).apply {
                text = symbol; textSize = 22f; gravity = Gravity.CENTER
                setTextColor(Color.parseColor(color))
                setOnClickListener { panel.visibility = View.GONE; action() }
            }, LinearLayout.LayoutParams(size, size))
        }
        item("▶", "#2196F3") { open("start") }                                  // mulai
        item("■", "#F44336") { CaptureService.instance?.stopSelf() }           // berhenti
        item("＋", "#4CAF50") { open("add") }                                   // tambah gambar tombol
        item("⚙", "#FFC107") { open() }                                        // buka aplikasi
        item("✕", "#BDBDBD") { CaptureService.instance?.stopSelf(); hideOverlay() } // tutup tombol

        val bubble = TextView(ctx).apply {
            text = "⚡"; textSize = 22f; gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#CC3F51B5")) }
        }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(bubble, LinearLayout.LayoutParams(size, size))
            addView(panel, LinearLayout.LayoutParams(size, LinearLayout.LayoutParams.WRAP_CONTENT))
        }

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 0; y = 300 }

        var sx = 0; var sy = 0; var tx = 0f; var ty = 0f; var moved = false
        bubble.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = lp.x; sy = lp.y; tx = e.rawX; ty = e.rawY; moved = false }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - tx).toInt(); val dy = (e.rawY - ty).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) moved = true
                    if (moved) { lp.x = sx + dx; lp.y = sy + dy; wm.updateViewLayout(box, lp) }
                }
                MotionEvent.ACTION_UP -> if (!moved) {
                    panel.visibility = if (panel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                }
            }
            true
        }

        wm.addView(box, lp)
        root = box
    }

    companion object { @Volatile var instance: ClickService? = null }
}
