package com.example.imageclicker

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.File

class MainActivity : Activity() {
    private val dir get() = File(filesDir, "templates").apply { mkdirs() }
    private lateinit var info: TextView

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 96, 48, 48) }
        info = TextView(this).also { box.addView(it) }
        fun btn(t: String, a: () -> Unit) = box.addView(Button(this).apply { text = t; setOnClickListener { a(); refresh() } })

        btn("1. Aktifkan Accessibility") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        btn("2. Tambah gambar tombol") { pick() }
        btn("3. Mulai") { start() }
        btn("Berhenti") { startService(Intent(this, CaptureService::class.java).setAction("stop")) }
        btn("Hapus semua gambar") { dir.listFiles()?.forEach { it.delete() } }
        setContentView(box)

        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        handleExtras(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleExtras(intent)
    }

    // dipicu tombol mengambang
    private fun handleExtras(i: Intent) {
        if (i.getBooleanExtra("start", false)) start()
        if (i.getBooleanExtra("add", false)) pick()
    }

    private fun pick() = startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*"), 2)

    override fun onResume() { super.onResume(); ClickService.instance?.showOverlay(); refresh() }

    private fun refresh() {
        info.text = "Accessibility: ${if (ClickService.instance != null) "aktif" else "mati"}\n" +
            "Gambar tombol: ${dir.listFiles()?.size ?: 0}"
    }

    private fun start() {
        if (ClickService.instance == null) return toast("Aktifkan Accessibility dulu")
        if (dir.listFiles().isNullOrEmpty()) return toast("Tambah gambar tombol dulu")
        startActivityForResult(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), 1)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    @Deprecated("pakai API lama agar tanpa dependensi AndroidX")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        if (res != RESULT_OK || data == null) return
        if (req == 1) {
            startForegroundService(
                Intent(this, CaptureService::class.java).putExtra("code", res).putExtra("data", data)
            )
            moveTaskToBack(true) // kembali ke aplikasi sebelumnya
        }
        if (req == 2) contentResolver.openInputStream(data.data!!)!!.use { i ->
            File(dir, "${System.currentTimeMillis()}.png").outputStream().use { i.copyTo(it) }
        }
        refresh()
    }
}
