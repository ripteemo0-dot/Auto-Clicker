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

    fun delete(c: Context, name: String) { File(root(c), name).deleteRecursively() }
}
