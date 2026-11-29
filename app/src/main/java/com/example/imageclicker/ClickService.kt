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
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

class ClickService : AccessibilityService() {
    private var root: View? = null

    override fun onServiceConnected() { instance = this; showOverlay() }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        root?.let { try { getSystemService(WindowManager::class.java).removeView(it) } catch (_: Exception) {} }
        root = null
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    fun tap(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 50)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    // Tombol mengambang: TYPE_ACCESSIBILITY_OVERLAY tidak butuh izin "tampil di atas aplikasi lain"
    private fun showOverlay() {
        if (root != null) return
        val ctx = ContextThemeWrapper(this, android.R.style.Theme_DeviceDefault)
        val wm = getSystemService(WindowManager::class.java)
        val size = (48 * resources.displayMetrics.density).toInt()

        val menu = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(Button(ctx).apply {
                text = "Mulai"
                setOnClickListener {
                    (parent as View).visibility = View.GONE
                    startActivity(
                        Intent(this@ClickService, MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            .putExtra("start", true)
                    )
                }
            })
            addView(Button(ctx).apply {
                text = "Berhenti"
                setOnClickListener {
                    (parent as View).visibility = View.GONE
                    startService(Intent(this@ClickService, CaptureService::class.java).setAction("stop"))
                }
            })
        }

        val bubble = TextView(ctx).apply {
            text = "⚡"; textSize = 22f; gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#CC3F51B5")) }
        }

        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(bubble, LinearLayout.LayoutParams(size, size))
            addView(menu)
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
                    menu.visibility = if (menu.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                }
            }
            true
        }

        wm.addView(box, lp)
        root = box
    }

    companion object { @Volatile var instance: ClickService? = null }
}
