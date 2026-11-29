package com.example.imageclicker

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.ScreenshotResult
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback
import android.accessibilityservice.GestureDescription
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.ContextThemeWrapper
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.LinearLayout
import android.widget.TextView
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class ClickService : AccessibilityService() {
    private var root: View? = null
    private var bubble: TextView? = null
    private val exec = Executors.newSingleThreadScheduledExecutor()
    private var job: ScheduledFuture<*>? = null
    @Volatile private var busy = false
    @Volatile private var lastClick = 0L
    private var lastNote = 0L

    override fun onServiceConnected() { instance = this; OpenCVLoader.initLocal(); showOverlay() }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        stopScan()
        hideOverlay()
        return super.onUnbind(intent)
    }

    override fun onDestroy() { exec.shutdownNow(); super.onDestroy() }
    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    // ---- Pemindaian: tangkap layar lewat Accessibility, tanpa dialog "mulai merekam" ----

    fun startScan() {
        if (job != null) return
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("scan", "Auto klik", NotificationManager.IMPORTANCE_LOW))
        job = exec.scheduleWithFixedDelay({ shot() }, 0, 500, TimeUnit.MILLISECONDS)
        paintBubble()
    }

    fun stopScan() {
        job?.cancel(false); job = null
        getSystemService(NotificationManager::class.java).cancel(1)
        paintBubble()
    }

    private fun shot() {
        try {
            if (busy || System.currentTimeMillis() - lastClick < 2000) return // jeda agar tidak spam klik
            busy = true
            takeScreenshot(Display.DEFAULT_DISPLAY, exec, object : TakeScreenshotCallback {
                override fun onSuccess(r: ScreenshotResult) {
                    val hb = r.hardwareBuffer
                    try {
                        val hw = Bitmap.wrapHardwareBuffer(hb, r.colorSpace) ?: return
                        val bmp = hw.copy(Bitmap.Config.ARGB_8888, false)
                        hw.recycle()
                        try { match(bmp) } finally { bmp.recycle() }
                    } catch (e: Exception) {
                        note("Error: ${e.message}")
                    } finally {
                        hb.close(); busy = false
                    }
                }
                override fun onFailure(code: Int) { busy = false }
            })
        } catch (e: Exception) {
            busy = false // jangan sampai jadwal berhenti karena satu error
        }
    }

    private fun match(bmp: Bitmap) {
        val rgba = Mat()
        Utils.bitmapToMat(bmp, rgba)
        val gray = Mat()
        Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
        rgba.release()
        try {
            val w = gray.cols(); val h = gray.rows()
            var best = -1.0; var skipped = 0
            // shortcut: template dibaca ulang tiap scan, ganti cache jika daftar gambar banyak
            for (f in File(filesDir, "templates").listFiles().orEmpty()) {
                val t = Imgcodecs.imread(f.path, Imgcodecs.IMREAD_GRAYSCALE)
                if (t.empty() || t.cols() > w || t.rows() > h) { t.release(); skipped++; continue }
                val r = Mat()
                Imgproc.matchTemplate(gray, t, r, Imgproc.TM_CCOEFF_NORMED)
                val mm = Core.minMaxLoc(r)
                best = maxOf(best, mm.maxVal)
                val hit = mm.maxVal >= THRESHOLD
                if (hit) {
                    tap((mm.maxLoc.x + t.cols() / 2).toFloat(), (mm.maxLoc.y + t.rows() / 2).toFloat())
                    lastClick = System.currentTimeMillis()
                }
                r.release(); t.release()
                if (hit) break
            }
            val now = System.currentTimeMillis()
            if (now - lastNote > 1000) {
                lastNote = now
                note("Layar ${w}x$h | skor terbaik ${"%.2f".format(best)} (butuh ≥ $THRESHOLD)" +
                    if (skipped > 0) " | $skipped gambar dilewati (lebih besar dari layar)" else "")
            }
        } finally {
            gray.release()
        }
    }

    // Skor kecocokan ditampilkan di notifikasi supaya mudah disetel
    private fun note(text: String) {
        if (job == null) return
        val n = Notification.Builder(this, "scan")
            .setContentTitle("Image Clicker aktif").setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setSmallIcon(android.R.drawable.ic_menu_search).setOngoing(true).build()
        getSystemService(NotificationManager::class.java).notify(1, n)
    }

    fun tap(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 50)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    // ---- Tombol mengambang ----

    // Bulatan hijau = sedang memindai, biru = berhenti
    private fun paintBubble() {
        bubble?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor(if (job != null) "#CC2E7D32" else "#CC3F51B5"))
        }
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
        item("▶", "#2196F3") { startScan() }                       // mulai
        item("■", "#F44336") { stopScan() }                        // berhenti
        item("＋", "#4CAF50") { open("add") }                       // tambah gambar tombol
        item("⚙", "#FFC107") { open() }                            // buka aplikasi
        item("✕", "#BDBDBD") { stopScan(); hideOverlay() }         // tutup tombol

        val b = TextView(ctx).apply { text = "⚡"; textSize = 22f; gravity = Gravity.CENTER }
        bubble = b
        paintBubble()
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(b, LinearLayout.LayoutParams(size, size))
            addView(panel, LinearLayout.LayoutParams(size, LinearLayout.LayoutParams.WRAP_CONTENT))
        }

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 0; y = 300 }

        var sx = 0; var sy = 0; var tx = 0f; var ty = 0f; var moved = false
        b.setOnTouchListener { _, e ->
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

    companion object {
        @Volatile var instance: ClickService? = null
        const val THRESHOLD = 0.80
    }
}
