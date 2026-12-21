package com.example.imageclicker

import android.content.Context
import java.io.File

// Preset = folder berisi gambar tombol. Hanya preset aktif yang dipindai ClickService.
object Presets {
    private const val DEFAULT = "Default"

    private fun root(c: Context) = File(c.filesDir, "presets").apply { mkdirs() }
    private fun prefs(c: Context) = c.getSharedPreferences("imageclicker", Context.MODE_PRIVATE)

    // gambar dari versi lama (filesDir/templates) dipindah ke preset Default
    private fun migrate(c: Context) {
        val old = File(c.filesDir, "templates")
        val files = old.listFiles() ?: return
        val dst = File(root(c), DEFAULT).apply { mkdirs() }
        files.forEach { it.renameTo(File(dst, it.name)) }
        old.delete()
    }

    fun names(c: Context): List<String> {
        migrate(c)
        val list = root(c).listFiles { f -> f.isDirectory }?.map { it.name }?.sorted().orEmpty()
        if (list.isEmpty()) { File(root(c), DEFAULT).mkdirs(); return listOf(DEFAULT) }
        return list
    }

    fun active(c: Context): String {
        val all = names(c)
        val a = prefs(c).getString("preset", null)
        return if (a != null && a in all) a else all.first()
    }

    fun setActive(c: Context, name: String) = prefs(c).edit().putString("preset", name).apply()

    fun dir(c: Context): File = File(root(c), active(c)).apply { mkdirs() }

    // null = nama tidak valid
    fun create(c: Context, raw: String): String? {
        val n = raw.trim().replace(Regex("[/\\\\]"), "")
        if (n.isEmpty() || n.startsWith(".")) return null
        File(root(c), n).mkdirs()
        setActive(c, n)
        return n
    }

    // urutan tetap (lama -> baru), dipakai daftar di aplikasi dan skor di notifikasi: Gambar 1, 2, ...
    fun files(c: Context): List<File> =
        dir(c).listFiles()?.sortedWith(compareBy({ it.lastModified() }, { it.name })).orEmpty()

    // kecocokan minimal per gambar (0.70..0.95); gambar berupa tulisan biasanya perlu lebih longgar
    private fun thrKey(f: File) = "thr:${f.parentFile?.name}/${f.name}"
    fun threshold(c: Context, f: File): Double =
        maxOf(prefs(c).getFloat(thrKey(f), ClickService.THRESHOLD.toFloat()).toDouble(), ClickService.MIN_THRESHOLD)
    fun setThreshold(c: Context, f: File, v: Float) = prefs(c).edit().putFloat(thrKey(f), v).apply()

    // cek warna per gambar: membedakan tombol serupa yang warnanya beda (mis. Close biru vs merah)
    private fun colKey(f: File) = "col:${f.parentFile?.name}/${f.name}"
    fun colorMatch(c: Context, f: File): Boolean = prefs(c).getBoolean(colKey(f), false)
    fun setColorMatch(c: Context, f: File, v: Boolean) = prefs(c).edit().putBoolean(colKey(f), v).apply()

    fun delete(c: Context, name: String) { File(root(c), name).deleteRecursively() }
}
