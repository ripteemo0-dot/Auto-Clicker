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
import android.view.animation.OvershootInterpolator
import android.text.TextUtils
import android.widget.Toast
import android.widget.LinearLayout
import android.widget.TextView
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import kotlin.math.roundToInt
import kotlin.math.sqrt
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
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
    private var toggleBtn: TextView? = null
    private var toggleRunning: Boolean? = null
    private val exec = Executors.newSingleThreadScheduledExecutor()
    private var job: ScheduledFuture<*>? = null
    @Volatile private var busy = false
    @Volatile private var lastClick = 0L
    @Volatile private var shotAt = 0L
    private var overlayLp: WindowManager.LayoutParams? = null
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
        busy = false // jangan mewarisi status macet dari sesi sebelumnya
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("scan", "Auto klik", NotificationManager.IMPORTANCE_LOW))
        job = exec.scheduleWithFixedDelay({ shot() }, 0, 100, TimeUnit.MILLISECONDS)
        keepScreenOn(true)
        paintBubble()
    }

    fun stopScan() {
        job?.cancel(false); job = null
        keepScreenOn(false)
        getSystemService(NotificationManager::class.java).cancel(1)
        paintBubble()
    }

    private fun shot() {
        try {
            val now = System.currentTimeMillis()
            // callback screenshot kadang tidak pernah datang (layar mati/terkunci); jangan macet selamanya
            if (busy && now - shotAt > 5000) busy = false
            // 350 ms: Android membatasi 3 screenshot per detik; 500 ms jeda umum setelah klik (gambar yang sama: 2 detik)
            if (busy || now - lastClick < 500 || now - shotAt < 350) return
            busy = true; shotAt = now
            takeScreenshot(Display.DEFAULT_DISPLAY, exec, object : TakeScreenshotCallback {
                override fun onSuccess(r: ScreenshotResult) {
                    val hb = r.hardwareBuffer
                    try {
                        val hw = Bitmap.wrapHardwareBuffer(hb, r.colorSpace) ?: return
                        val bmp = hw.copy(Bitmap.Config.ARGB_8888, false)
                        hw.recycle()
                        try { match(bmp) } finally { bmp.recycle() }
                    } catch (e: Throwable) {
                        noteEvery("Error: ${e.message}")
                    } finally {
                        hb.close(); busy = false
                    }
                }
                override fun onFailure(code: Int) {
                    busy = false
                    noteEvery("Screenshot gagal, kode $code (${errName(code)})")
                }
            })
        } catch (e: Throwable) {
            busy = false // jangan sampai jadwal berhenti karena satu error
            noteEvery("Error: ${e.message}")
        }
    }

    private fun errName(c: Int) = when (c) {
        1 -> "kesalahan internal"; 2 -> "tanpa akses accessibility"; 3 -> "terlalu cepat"
        4 -> "display salah"; 5 -> "window salah"; 6 -> "layar diproteksi"; else -> "tidak dikenal"
    }

    // notifikasi dibatasi 1 per detik
    private fun noteEvery(text: String) {
        val now = System.currentTimeMillis()
        if (now - lastNote > 1000) { lastNote = now; note(text) }
    }

    // layar tidak mati sendiri selama memindai (screenshot tidak bisa jalan saat layar mati)
    private fun keepScreenOn(on: Boolean) {
        val r = root ?: return
        val p = overlayLp ?: return
        val f = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        p.flags = if (on) p.flags or f else p.flags and f.inv()
        try { getSystemService(WindowManager::class.java).updateViewLayout(r, p) } catch (_: Exception) {}
    }

    // Template dicocokkan di beberapa skala: gambar yang diambil dari HP lain (resolusi berbeda)
    // tetap cocok. Skala yang pernah berhasil dicoba lebih dulu supaya cepat.
    private val scales = doubleArrayOf(1.0, 0.9, 0.8, 0.7, 0.6, 0.5, 0.4, 1.1, 1.25, 1.5, 1.75, 2.0)
    private val goodScale = HashMap<String, Double>()
    private var globalScale: Double? = null      // skala dari klik terakhir; dipakai gambar yang belum punya skala sendiri
    @Volatile private var lastClickPath: String? = null
    private var scanNo = 0
    @Volatile private var lastClickInfo = ""
    private class Pend(val x: Float, val y: Float, val at: Long)
    private val pend = HashMap<String, Pend>() // satu slot per gambar, supaya gambar lain tidak saling menimpa

    // Kecocokan yang belum sangat kuat harus terlihat dua pemindaian berturut-turut di tempat yang sama
    // sebelum diklik: membuang kecocokan sesaat (animasi/transisi) dan elemen yang sedang bergerak.
    private fun confirmed(path: String, x: Float, y: Float): Boolean {
        val now = System.currentTimeMillis()
        val p = pend[path]
        if (p != null && now - p.at < 1200 && abs(p.x - x) <= 12f && abs(p.y - y) <= 12f) {
            pend.remove(path); return true
        }
        pend[path] = Pend(x, y, now)
        return false
    }

    // Bandingkan warna piksel berwarna milik template dengan piksel di lokasi yang sama pada layar.
    // Tulisan putih dan latar abu-abu tidak ikut dihitung, jadi hanya warna tombolnya yang menentukan.
    private fun colorOk(screen: Mat, tplBgr: Mat, x: Int, y: Int, tw: Int, th: Int): Boolean {
        val tc = Mat()
        Imgproc.resize(tplBgr, tc, Size(tw.toDouble(), th.toDouble()), 0.0, 0.0,
            if (tw < tplBgr.cols()) Imgproc.INTER_AREA else Imgproc.INTER_LINEAR)
        val hsv = Mat(); val mask = Mat()
        val patch = screen.submat(Rect(x, y, tw, th))
        try {
            Imgproc.cvtColor(tc, hsv, Imgproc.COLOR_BGR2HSV)
            Core.inRange(hsv, Scalar(0.0, 70.0, 50.0), Scalar(179.0, 255.0, 255.0), mask)
            if (Core.countNonZero(mask) < 20) return true // template nyaris tanpa warna: tidak ada yang dibandingkan
            val a = Core.mean(patch, mask).`val`; val b = Core.mean(tc, mask).`val`
            var sum = 0.0
            for (i in 0..2) { val d = a[i] - b[i]; sum += d * d }
            return sqrt(sum) <= COLOR_TOL
        } finally {
            patch.release(); mask.release(); hsv.release(); tc.release()
        }
    }

    private fun match(bmp: Bitmap) {
        val rgba = Mat()
        Utils.bitmapToMat(bmp, rgba)
        val full = Mat()
        Imgproc.cvtColor(rgba, full, Imgproc.COLOR_RGBA2GRAY)
        // layar besar dikecilkan setengah agar pemindaian cepat; koordinat klik dikalikan balik
        val ds = if (full.cols() > 800) 0.5 else 1.0
        val gray = if (ds < 1.0) Mat().also { Imgproc.resize(full, it, Size(), ds, ds, Imgproc.INTER_AREA); full.release() } else full
        // salinan warna (BGR) seukuran gray, baru dibuat kalau ada gambar yang memakai cek warna
        var colorMat: Mat? = null
        fun color(): Mat = colorMat ?: run {
            val bgr = Mat(); Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR)
            val out = if (ds < 1.0) Mat().also { Imgproc.resize(bgr, it, Size(), ds, ds, Imgproc.INTER_AREA); bgr.release() } else bgr
            colorMat = out; out
        }
        try {
            val w = gray.cols(); val h = gray.rows()
            val scores = ArrayList<String>(); var skipped = 0
            scanNo++
            for ((i, f) in Presets.files(this).withIndex()) {
                // gambar yang baru diklik diberi jeda agar tidak terklik dua kali; gambar lain boleh langsung
                if (f.path == lastClickPath && System.currentTimeMillis() - lastClick < 2000) { scores.add("G${i + 1} jeda"); continue }
                val t0 = Imgcodecs.imread(f.path, Imgcodecs.IMREAD_GRAYSCALE)
                if (t0.empty()) { t0.release(); skipped++; continue }
                val thr = Presets.threshold(this, f) // kecocokan minimal gambar ini
                val t0c = if (Presets.colorMatch(this, f)) Imgcodecs.imread(f.path, Imgcodecs.IMREAD_COLOR) else null
                var tBest = -1.0; var tScale = 0.0; var tried = false; var tRej = false
                var clicked = false; var waiting = false
                val cached = goodScale[f.path]
                val ref = cached ?: globalScale // skala acuan

                // true = kandidat sudah ditangani pada skala ini (diklik, atau menunggu konfirmasi)
                fun probe(sc: Double): Boolean {
                    val k = sc * ds
                    val tw = (t0.cols() * k).roundToInt(); val th = (t0.rows() * k).roundToInt()
                    if (tw < 12 || th < 12 || tw > w || th > h) return false
                    tried = true
                    val t = Mat()
                    Imgproc.resize(t0, t, Size(tw.toDouble(), th.toDouble()), 0.0, 0.0,
                        if (k < 1.0) Imgproc.INTER_AREA else Imgproc.INTER_LINEAR)
                    val r = Mat()
                    Imgproc.matchTemplate(gray, t, r, Imgproc.TM_CCOEFF_NORMED)
                    var mm = Core.minMaxLoc(r)
                    if (mm.maxVal > tBest) { tBest = mm.maxVal; tScale = sc }
                    // skala yang jauh dari skala acuan mencurigakan: butuh skor lebih tinggi
                    val need = if (ref != null && abs(sc / ref - 1.0) > 0.12) maxOf(thr, 0.88) else thr
                    // periksa beberapa puncak: kalau warnanya salah, buang lalu cari puncak berikutnya
                    var ok = false; var cx = 0; var cy = 0; var cs = 0.0; var tries = 0
                    while (!ok && mm.maxVal >= need && tries < 4) {
                        val x = mm.maxLoc.x.toInt(); val y = mm.maxLoc.y.toInt()
                        if (t0c == null || t0c.empty() || colorOk(color(), t0c, x, y, tw, th)) {
                            ok = true; cx = x; cy = y; cs = mm.maxVal
                        } else {
                            tRej = true
                            Imgproc.rectangle(r, Point((x - tw / 2).toDouble(), (y - th / 2).toDouble()),
                                Point((x + tw / 2).toDouble(), (y + th / 2).toDouble()), Scalar(-1.0), -1)
                            mm = Core.minMaxLoc(r); tries++
                        }
                    }
                    r.release(); t.release()
                    if (!ok) return false
                    val gx = ((cx + tw / 2.0) / ds).toFloat(); val gy = ((cy + th / 2.0) / ds).toFloat()
                    // kecocokan yang belum sangat kuat (< 0.90) harus terlihat dua kali berturut-turut
                    if (cs < maxOf(0.90, thr) && !confirmed(f.path, gx, gy)) { waiting = true; return true }
                    goodScale[f.path] = sc; globalScale = sc; lastClickPath = f.path
                    tap(gx, gy)
                    lastClick = System.currentTimeMillis()
                    lastClickInfo = "G${i + 1} skor ${"%.2f".format(cs)} skala ${"%.2f".format(sc)}"
                    clicked = true
                    return true
                }

                // Pemindaian cepat: hanya skala yang sudah diketahui (milik gambar ini, atau dari klik terakhir).
                // Skala lain digeledah bergiliran supaya ringan; sebelum ada skala yang diketahui, semua dicoba.
                val known = ref
                val sweep = known == null || (scanNo + i) % (if (cached == null) 4 else 16) == 0
                val order = if (known == null) scales.toList()
                    else if (!sweep) listOf(known)
                    else listOf(known) + scales.filter { it != known }
                var hit = order.any { probe(it) }
                // hampir cocok: perhalus skala di sekitar skala terbaik (tulisan tipis sangat peka terhadap skala)
                if (!hit && tBest >= thr - 0.15) {
                    val c = tScale
                    hit = doubleArrayOf(0.94, 0.96, 0.98, 1.02, 1.04, 1.06).any { probe(c * it) }
                }
                t0.release(); t0c?.release()
                if (!tried) { skipped++; scores.add("G${i + 1} –") }
                else scores.add("G${i + 1} ${"%.2f".format(tBest)}/${"%.2f".format(thr)}" +
                    (if (tRej) " (warna beda)" else "") + (if (waiting) " (konfirmasi)" else ""))
                if (clicked) break
            }
            val now = System.currentTimeMillis()
            if (now - lastNote > 1000) {
                lastNote = now
                note("[${Presets.active(this)}] Layar ${(w / ds).roundToInt()}x${(h / ds).roundToInt()}\n" +
                    "Skor/minimal: ${scores.joinToString(" | ")}" +
                    (if (lastClickInfo.isNotEmpty()) "\nKlik terakhir: $lastClickInfo" else "") +
                    if (skipped > 0) "\n$skipped gambar tidak bisa dipakai" else "")
            }
        } finally {
            gray.release(); rgba.release(); colorMat?.release()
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
        paintToggle()
    }

    // Tombol tunggal: ▶ biru (Mulai) <-> ■ merah (Berhenti), berganti dengan animasi putar + skala
    private fun paintToggle() {
        val t = toggleBtn ?: return
        val running = job != null
        if (toggleRunning == running) return
        val first = toggleRunning == null
        toggleRunning = running
        fun apply() {
            val r = job != null
            t.text = if (r) "■" else "▶"
            t.setTextColor(Color.parseColor(if (r) "#F44336" else "#2196F3"))
        }
        if (first) { apply(); return }
        t.animate().scaleX(0f).scaleY(0f).rotation(90f).alpha(0f).setDuration(120).withEndAction {
            apply()
            t.rotation = -90f
            t.animate().scaleX(1f).scaleY(1f).rotation(0f).alpha(1f)
                .setDuration(180).setInterpolator(OvershootInterpolator()).start()
        }.start()
    }

    fun hideOverlay() {
        root?.let { try { getSystemService(WindowManager::class.java).removeView(it) } catch (_: Exception) {} }
        root = null
        toggleBtn = null
        overlayLp = null
    }

    // TYPE_ACCESSIBILITY_OVERLAY tidak butuh izin "tampil di atas aplikasi lain"
    fun showOverlay() {
        if (root != null) return
        val ctx = ContextThemeWrapper(this, android.R.style.Theme_DeviceDefault)
        val wm = getSystemService(WindowManager::class.java)
        val d = resources.displayMetrics.density
        val size = (44 * d).toInt()
        toggleRunning = null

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
        // daftar preset, tampil di samping toolbar saat ☰ diketuk
        val presetPanel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = GradientDrawable().apply { setColor(Color.parseColor("#CC333333")); cornerRadius = 12 * d }
        }
        fun fillPresets() {
            presetPanel.removeAllViews()
            val active = Presets.active(this)
            for (n in Presets.names(this)) {
                presetPanel.addView(TextView(ctx).apply {
                    val on = n == active
                    text = if (on) "✓ $n" else n
                    textSize = 14f; setSingleLine(); ellipsize = TextUtils.TruncateAt.END
                    maxWidth = (160 * d).toInt()
                    setPadding((12 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (10 * d).toInt())
                    setTextColor(Color.parseColor(if (on) "#FFC107" else "#FFFFFF"))
                    setOnClickListener {
                        Presets.setActive(this@ClickService, n)
                        presetPanel.visibility = View.GONE; panel.visibility = View.GONE
                        Toast.makeText(this@ClickService, "Preset: $n", Toast.LENGTH_SHORT).show()
                    }
                })
            }
        }
        fun item(symbol: String, color: String, action: () -> Unit) {
            panel.addView(TextView(ctx).apply {
                text = symbol; textSize = 22f; gravity = Gravity.CENTER
                setTextColor(Color.parseColor(color))
                setOnClickListener { panel.visibility = View.GONE; presetPanel.visibility = View.GONE; action() }
            }, LinearLayout.LayoutParams(size, size))
        }
        // satu tombol Mulai/Berhenti; panel tetap terbuka supaya animasinya terlihat
        val tg = TextView(ctx).apply {
            textSize = 22f; gravity = Gravity.CENTER
            setOnClickListener { if (job != null) stopScan() else startScan() }
        }
        panel.addView(tg, LinearLayout.LayoutParams(size, size))
        toggleBtn = tg
        paintToggle()
        item("＋", "#4CAF50") { open("add") }                       // tambah gambar tombol
        panel.addView(TextView(ctx).apply {                        // pilih preset
            text = "☰"; textSize = 22f; gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#FFC107"))
            setOnClickListener {
                if (presetPanel.visibility == View.VISIBLE) presetPanel.visibility = View.GONE
                else { fillPresets(); presetPanel.visibility = View.VISIBLE }
            }
        }, LinearLayout.LayoutParams(size, size))
        item("✕", "#BDBDBD") { stopScan(); hideOverlay() }         // tutup tombol

        val b = TextView(ctx).apply { text = "⚡"; textSize = 22f; gravity = Gravity.CENTER }
        bubble = b
        paintBubble()
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(panel, LinearLayout.LayoutParams(size, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(presetPanel, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = (6 * d).toInt() })
        }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(b, LinearLayout.LayoutParams(size, size))
            addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 0; y = 300 }
        if (job != null) lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        overlayLp = lp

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
                    if (panel.visibility == View.GONE) presetPanel.visibility = View.GONE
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
        const val MIN_THRESHOLD = 0.70 // di bawah ini skor 'kebetulan' pada layar game (0.5-0.65) ikut lolos
        const val COLOR_TOL = 100.0 // jarak warna maksimum (skala 0..441); biru vs merah ~250
    }
}
