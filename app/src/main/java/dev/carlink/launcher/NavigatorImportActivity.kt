package dev.carlink.launcher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import java.io.File
import java.util.UUID
import java.util.zip.ZipInputStream

internal object NavigatorPackages {
    fun active(context: Context): File? {
        val name = context.getSharedPreferences("navigation", 0).getString("offline_package", null) ?: return null
        if (!name.matches(Regex("[a-f0-9-]{36}"))) return null
        return File(context.filesDir, "navigator/" + name).takeIf { it.isDirectory }
    }

    fun install(context: Context, input: java.io.InputStream) {
        val directory = File(context.filesDir, "navigator")
        val target = File(directory, UUID.randomUUID().toString())
        check(target.mkdirs())
        val limits = mapOf("graph.bin" to 120L * 1024 * 1024, "map.geojson" to 16L * 1024 * 1024,
            "addresses.sqlite" to 64L * 1024 * 1024)
        val seen = mutableSetOf<String>()
        val old = active(context)
        try {
            ZipInputStream(input).use { zip ->
                val buffer = ByteArray(65536)
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val limit = limits[entry.name] ?: error("Неизвестный файл карты")
                    check(!entry.isDirectory && seen.add(entry.name))
                    var total = 0L
                    File(target, entry.name).outputStream().use { out ->
                        while (true) {
                            val count = zip.read(buffer)
                            if (count < 0) break
                            total += count
                            check(total <= limit) { "Регион слишком большой" }
                            out.write(buffer, 0, count)
                        }
                    }
                    zip.closeEntry()
                }
            }
            check(seen == limits.keys)
            File(target,"graph.bin").inputStream().use { stream ->
                val header = ByteArray(8)
                check(stream.read(header) == 8 && String(header, Charsets.US_ASCII) == "CLNAV001")
            }
            android.database.sqlite.SQLiteDatabase.openDatabase(File(target,"addresses.sqlite").path,null,
                android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT label, normalized, lat, lon FROM addresses LIMIT 1",null).use { it.moveToFirst() }
            }
            check(context.getSharedPreferences("navigation", 0).edit().putString("offline_package",target.name).commit())
            // The currently displayed map may still have the previous files open.
            directory.listFiles()?.filter { it != old && it != target }?.forEach { it.deleteRecursively() }
        } catch (error: Exception) {
            target.deleteRecursively()
            throw error
        }
    }
}

class NavigatorImportActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (state == null) startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }, 42)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        val uri = data?.data
        if (requestCode != 42 || resultCode != RESULT_OK || uri == null) { finish(); return }
        val text = android.widget.TextView(this).apply { text = "Импорт офлайн-карты…"; gravity = android.view.Gravity.CENTER }
        setContentView(text)
        Thread {
            val result = runCatching { contentResolver.openInputStream(uri)!!.use { NavigatorPackages.install(applicationContext,it) } }
            runOnUiThread {
                Toast.makeText(this, if(result.isSuccess) "Карта установлена" else "Ошибка импорта: " + result.exceptionOrNull()?.message, Toast.LENGTH_LONG).show()
                finish()
            }
        }.start()
    }
}
