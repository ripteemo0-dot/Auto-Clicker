package com.example.imageclicker

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.WindowManager
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import java.io.File

class CaptureService : Service() {
    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private val thread = HandlerThread("scan").apply { start() }
    private lateinit var handler: Handler
    private var lastClick = 0L
    private var lastNote = 0L
    private var curW = 0
    private var curH = 0

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        OpenCVLoader.initLocal()
        handler = Handler(thread.looper)
    }

    private fun builder() = Notification.Builder(this, "scan")
        .setContentTitle("Image Clicker aktif")
        .setSmallIcon(android.R.drawable.ic_menu_search)

    // Skor kecocokan ditampilkan di notifikasi supaya mudah disetel
    private fun note(text: String) {
        getSystemService(NotificationManager::class.java)
            .notify(1, builder().setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).build())
    }

    @Suppress("DEPRECATION")
    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        if (i == null || i.action == "stop") { stopSelf(); return START_NOT_STICKY }
        if (projection != null) return START_NOT_STICKY

        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("scan", "Auto klik", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, builder().build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)

        val mp = getSystemService(MediaProjectionManager::class.java)
            .getMediaProjection(i.getIntExtra("code", 0), i.getParcelableExtra<Intent>("data")!!)
        // Android 14+: callback wajib didaftarkan sebelum createVirtualDisplay
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }, handler)

        val dm = realMetrics()
        curW = dm.widthPixels; curH = dm.heightPixels
        reader = ImageReader.newInstance(curW, curH, PixelFormat.RGBA_8888, 2)
        display = mp.createVirtualDisplay(
            "scan", curW, curH, dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader!!.surface, null, null
        )
        projection = mp
        handler.post(loop)
        return START_NOT_STICKY
    }

    // Ukuran asli layar saat ini (berubah saat layar diputar, mis. masuk ke game landscape)
    @Suppress("DEPRECATION")
    private fun realMetrics() = DisplayMetrics().also {
        getSystemService(WindowManager::class.java).defaultDisplay.getRealMetrics(it)
    }

    // Ukuran penangkap harus sama dengan layar, kalau tidak hasilnya diskalakan dan gambar tidak cocok
    private fun resize(dm: DisplayMetrics) {
        curW = dm.widthPixels; curH = dm.heightPixels
        val old = reader
        reader = ImageReader.newInstance(curW, curH, PixelFormat.RGBA_8888, 2)
        display?.resize(curW, curH, dm.densityDpi)
        display?.setSurface(reader!!.surface)
        old?.close()
    }

    private val loop = object : Runnable {
        override fun run() { scan(); handler.postDelayed(this, 500) }
    }

    private fun scan() {
        val dm = realMetrics()
        if (dm.widthPixels != curW || dm.heightPixels != curH) resize(dm)
        val img = reader?.acquireLatestImage() ?: return
        val w = img.width; val h = img.height
        val gray = Mat()
        var view: Mat? = null
        try {
            img.use {
                val p = it.planes[0]
                val bmp = Bitmap.createBitmap(p.rowStride / p.pixelStride, h, Bitmap.Config.ARGB_8888)
                bmp.copyPixelsFromBuffer(p.buffer)
                val rgba = Mat()
                Utils.bitmapToMat(bmp, rgba)
                Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
                rgba.release(); bmp.recycle()
            }
            view = gray.submat(0, h, 0, w) // buang padding baris
            if (System.currentTimeMillis() - lastClick < 2000) return // jeda agar tidak spam klik

            var best = -1.0; var skipped = 0
            // shortcut: template dibaca ulang tiap scan, ganti cache jika daftar gambar banyak
            for (f in File(filesDir, "templates").listFiles().orEmpty()) {
                val t = Imgcodecs.imread(f.path, Imgcodecs.IMREAD_GRAYSCALE)
                if (t.empty() || t.cols() > w || t.rows() > h) { t.release(); skipped++; continue }
                val r = Mat()
                Imgproc.matchTemplate(view, t, r, Imgproc.TM_CCOEFF_NORMED)
                val mm = Core.minMaxLoc(r)
                best = maxOf(best, mm.maxVal)
                val hit = mm.maxVal >= THRESHOLD
                if (hit) {
                    ClickService.instance?.tap((mm.maxLoc.x + t.cols() / 2).toFloat(), (mm.maxLoc.y + t.rows() / 2).toFloat())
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
        } catch (e: Exception) {
            note("Error: ${e.message}")
        } finally {
            view?.release(); gray.release()
        }
    }

    override fun onDestroy() {
        instance = null
        handler.removeCallbacksAndMessages(null)
        display?.release(); reader?.close(); projection?.stop()
        thread.quitSafely()
        super.onDestroy()
    }

    companion object {
        @Volatile var instance: CaptureService? = null
        const val THRESHOLD = 0.80
    }
}
