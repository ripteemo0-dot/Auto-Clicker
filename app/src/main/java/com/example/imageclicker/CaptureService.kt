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

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        OpenCVLoader.initLocal()
        handler = Handler(thread.looper)
    }

    @Suppress("DEPRECATION")
    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        if (i == null || i.action == "stop") { stopSelf(); return START_NOT_STICKY }
        if (projection != null) return START_NOT_STICKY

        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("scan", "Auto klik", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "scan")
            .setContentTitle("Image Clicker aktif")
            .setSmallIcon(android.R.drawable.ic_menu_search).build()
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)

        val mp = getSystemService(MediaProjectionManager::class.java)
            .getMediaProjection(i.getIntExtra("code", 0), i.getParcelableExtra<Intent>("data")!!)
        // Android 14+: callback wajib didaftarkan sebelum createVirtualDisplay
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }, handler)

        val m = resources.displayMetrics
        reader = ImageReader.newInstance(m.widthPixels, m.heightPixels, PixelFormat.RGBA_8888, 2)
        display = mp.createVirtualDisplay(
            "scan", m.widthPixels, m.heightPixels, m.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader!!.surface, null, null
        )
        projection = mp
        handler.post(loop)
        return START_NOT_STICKY
    }

    private val loop = object : Runnable {
        override fun run() { scan(); handler.postDelayed(this, 500) }
    }

    private fun scan() {
        val img = reader?.acquireLatestImage() ?: return
        val w = img.width; val h = img.height
        val gray = Mat()
        img.use {
            val p = it.planes[0]
            val bmp = Bitmap.createBitmap(p.rowStride / p.pixelStride, h, Bitmap.Config.ARGB_8888)
            bmp.copyPixelsFromBuffer(p.buffer)
            val rgba = Mat()
            Utils.bitmapToMat(bmp, rgba)
            Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
            rgba.release(); bmp.recycle()
        }
        val view = gray.submat(0, h, 0, w) // buang padding baris
        try {
            if (System.currentTimeMillis() - lastClick < 2000) return // jeda agar tidak spam klik
            // shortcut: template dibaca ulang tiap scan, ganti cache jika daftar gambar banyak
            for (f in File(filesDir, "templates").listFiles().orEmpty()) {
                val t = Imgcodecs.imread(f.path, Imgcodecs.IMREAD_GRAYSCALE)
                if (t.empty() || t.cols() > w || t.rows() > h) { t.release(); continue }
                val r = Mat()
                Imgproc.matchTemplate(view, t, r, Imgproc.TM_CCOEFF_NORMED)
                val mm = Core.minMaxLoc(r)
                val hit = mm.maxVal >= 0.85
                if (hit) {
                    ClickService.instance?.tap((mm.maxLoc.x + t.cols() / 2).toFloat(), (mm.maxLoc.y + t.rows() / 2).toFloat())
                    lastClick = System.currentTimeMillis()
                }
                r.release(); t.release()
                if (hit) break
            }
        } finally {
            view.release(); gray.release()
        }
    }

    override fun onDestroy() {
        instance = null
        handler.removeCallbacksAndMessages(null)
        display?.release(); reader?.close(); projection?.stop()
        thread.quitSafely()
        super.onDestroy()
    }

    companion object { @Volatile var instance: CaptureService? = null }
}
