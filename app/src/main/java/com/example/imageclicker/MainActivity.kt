package com.example.imageclicker

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.File
import kotlin.math.roundToInt

class MainActivity : Activity() {
    private val dir get() = Presets.dir(this) // folder gambar milik preset aktif
    private lateinit var info: TextView
    private lateinit var list: LinearLayout

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 96, 48, 48) }
        info = TextView(this).also { box.addView(it) }
        fun btn(t: String, a: () -> Unit) = box.addView(Button(this).apply { text = t; setOnClickListener { a(); refresh() } })

        btn("1. Aktifkan Accessibility") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        btn("2. Tambah gambar tombol (ke preset aktif)") { pick() }
        btn("Pilih preset") { choosePreset() }
        btn("Preset baru") { newPreset() }
        btn("Hapus preset ini") { removePreset() }
        btn("Hapus semua gambar di preset ini") { confirmClear() }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 32, 0, 0) }
        box.addView(list)
        setContentView(ScrollView(this).apply { addView(box) })

        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        handleExtras(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleExtras(intent)
    }

    // dipicu tombol mengambang
    private fun handleExtras(i: Intent) {
        if (i.getBooleanExtra("add", false)) pick()
    }

    private fun pick() = startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*"), 2)

    override fun onResume() { super.onResume(); ClickService.instance?.showOverlay(); refresh() }

    private fun refresh() {
        info.text = "Accessibility: ${if (ClickService.instance != null) "aktif" else "mati"}\n" +
            "Preset aktif: ${Presets.active(this)}\n" +
            "Gambar tombol: ${dir.listFiles()?.size ?: 0}"
        buildList()
    }

    // ---- Daftar gambar (hapus satu per satu) ----

    private fun buildList() {
        list.removeAllViews()
        val d = resources.displayMetrics.density
        val files = Presets.files(this)
        if (files.isEmpty()) {
            list.addView(TextView(this).apply { text = "Belum ada gambar di preset ini." })
            return
        }
        files.forEachIndexed { i, f ->
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, (8 * d).toInt(), 0, (8 * d).toInt())
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(ImageView(this).apply {
                setImageBitmap(thumb(f))
                scaleType = ImageView.ScaleType.FIT_CENTER
                setBackgroundColor(0x22000000)
            }, LinearLayout.LayoutParams((72 * d).toInt(), (72 * d).toInt()))
            row.addView(TextView(this).apply {
                text = "Gambar ${i + 1}"; textSize = 16f
                setPadding((16 * d).toInt(), 0, 0, 0)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(Button(this).apply { text = "Hapus"; setOnClickListener { confirmDelete(f, i + 1) } })
            item.addView(row)

            // kecocokan minimal per gambar: tulisan (mis. Skip) biasanya perlu lebih longgar
            val pct = (Presets.threshold(this, f) * 100).roundToInt().coerceIn(70, 95)
            val lbl = TextView(this).apply { textSize = 13f; text = thrText(pct) }
            val bar = SeekBar(this).apply {
                max = 25 // 70%..95%
                progress = pct - 70
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                        lbl.text = thrText(p + 70)
                        if (fromUser) Presets.setThreshold(this@MainActivity, f, (p + 70) / 100f)
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            }
            val cb = CheckBox(this).apply {
                text = "Cocokkan warna (bedakan tombol serupa beda warna)"; textSize = 13f
                isChecked = Presets.colorMatch(this@MainActivity, f)
                setOnCheckedChangeListener { _, on -> Presets.setColorMatch(this@MainActivity, f, on) }
            }
            item.addView(lbl); item.addView(bar); item.addView(cb)
            list.addView(item)
        }
    }

    private fun thrText(p: Int) = "Kecocokan minimal $p% (lebih rendah = lebih longgar)"

    // thumbnail kecil supaya hemat memori
    private fun thumb(f: File): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var s = 1
        while (o.outWidth / (s * 2) >= 160 && o.outHeight / (s * 2) >= 160) s *= 2
        return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
    }

    private fun confirmDelete(f: File, no: Int) {
        AlertDialog.Builder(this).setTitle("Hapus Gambar $no?")
            .setPositiveButton("Hapus") { _, _ -> f.delete(); refresh() }
            .setNegativeButton("Batal", null).show()
    }

    private fun confirmClear() {
        AlertDialog.Builder(this).setTitle("Hapus semua gambar di preset ini?")
            .setPositiveButton("Hapus") { _, _ -> dir.listFiles()?.forEach { it.delete() }; refresh() }
            .setNegativeButton("Batal", null).show()
    }

    // ---- Preset ----

    private fun choosePreset() {
        val names = Presets.names(this).toTypedArray()
        AlertDialog.Builder(this).setTitle("Pilih preset")
            .setSingleChoiceItems(names, names.indexOf(Presets.active(this))) { d, i ->
                Presets.setActive(this, names[i]); d.dismiss(); refresh()
            }.show()
    }

    private fun newPreset() {
        val et = EditText(this).apply { hint = "Nama preset"; inputType = InputType.TYPE_CLASS_TEXT; setSingleLine() }
        AlertDialog.Builder(this).setTitle("Preset baru").setView(et)
            .setPositiveButton("Buat") { _, _ ->
                if (Presets.create(this, et.text.toString()) == null) toast("Nama tidak valid")
                refresh()
            }
            .setNegativeButton("Batal", null).show()
    }

    private fun removePreset() {
        val a = Presets.active(this)
        AlertDialog.Builder(this).setTitle("Hapus preset \"$a\"?")
            .setMessage("Semua gambar di dalamnya ikut terhapus.")
            .setPositiveButton("Hapus") { _, _ -> Presets.delete(this, a); refresh() }
            .setNegativeButton("Batal", null).show()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    @Deprecated("pakai API lama agar tanpa dependensi AndroidX")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        if (res != RESULT_OK || data == null) return
        if (req == 2) contentResolver.openInputStream(data.data!!)!!.use { i ->
            File(dir, "${System.currentTimeMillis()}.png").outputStream().use { i.copyTo(it) }
        }
        refresh()
    }
}
