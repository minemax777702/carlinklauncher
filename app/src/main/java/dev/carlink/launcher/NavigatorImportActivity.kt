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

    fun saved(context: Context): List<File> = File(context.filesDir, "navigator").listFiles()?.filter { directory ->
        directory.isDirectory && directory.name.matches(Regex("[a-f0-9-]{36}")) && listOf("graph.bin", "map.geojson", "addresses.sqlite").all { File(directory, it).isFile }
    }?.sortedBy { it.name }.orEmpty()

    private data class Bounds(val south: Double, val west: Double, val north: Double, val east: Double) {
        fun contains(latitude: Double, longitude: Double) = latitude in south..north && longitude in west..east
        val area get() = (north - south) * (east - west)
    }

    private fun bounds(directory: File): Bounds {
        val cache = File(directory, "bounds.txt")
        if (cache.isFile) {
            val values = cache.readText().split(',').map { it.toDouble() }
            if (values.size == 4 && values.all { it.isFinite() }) return Bounds(values[0], values[1], values[2], values[3])
        }
        val result = java.io.DataInputStream(File(directory, "graph.bin").inputStream().buffered()).use { input ->
            val header = ByteArray(8)
            input.readFully(header)
            require(String(header, Charsets.US_ASCII) == "CLNAV001")
            val count = Integer.reverseBytes(input.readInt())
            require(count in 1..1000000)
            input.readInt()
            input.readInt()
            var south = 90.0
            var north = -90.0
            var west = 180.0
            var east = -180.0
            repeat(count) {
                val latitude = Integer.reverseBytes(input.readInt()) / 1e7
                val longitude = Integer.reverseBytes(input.readInt()) / 1e7
                require(latitude in -90.0..90.0 && longitude in -180.0..180.0)
                south = minOf(south, latitude)
                north = maxOf(north, latitude)
                west = minOf(west, longitude)
                east = maxOf(east, longitude)
            }
            Bounds(south, west, north, east)
        }
        cache.writeText(listOf(result.south, result.west, result.north, result.east).joinToString(","))
        return result
    }

    fun forLocation(context: Context, latitude: Double, longitude: Double, current: File?): File? {
        val candidates = saved(context).mapNotNull { directory ->
            runCatching { directory to bounds(directory) }.getOrNull()
        }.filter { (_, bounds) -> bounds.contains(latitude, longitude) }
        return candidates.firstOrNull { it.first == current }?.first ?: candidates.minByOrNull { it.second.area }?.first
    }

    fun select(context: Context, directory: File) {
        require(directory in saved(context))
        check(context.getSharedPreferences("navigation", 0).edit().putString("offline_package", directory.name).commit())
    }

    fun install(context: Context, input: java.io.InputStream, label: String = "Импортированная карта") {
        val directory = File(context.filesDir, "navigator")
        val target = File(directory, UUID.randomUUID().toString())
        check(target.mkdirs())
        val limits = mapOf("graph.bin" to 120L * 1024 * 1024, "map.geojson" to 16L * 1024 * 1024,
            "addresses.sqlite" to 64L * 1024 * 1024)
        val seen = mutableSetOf<String>()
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
            bounds(target)
            File(target, "label.txt").writeText(label.take(200))
            check(context.getSharedPreferences("navigation", 0).edit().putString("offline_package",target.name).commit())
        } catch (error: Exception) {
            target.deleteRecursively()
            throw error
        }
    }
}

class NavigatorImportActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (state == null) showRegions()
    }

    private fun showRegions() {
        val regions = NavigatorPackages.saved(this)
        val labels = regions.map { runCatching { File(it, "label.txt").readText() }.getOrDefault(it.name) }
        android.app.AlertDialog.Builder(this).setTitle("Офлайн-регионы")
            .setItems((labels + listOf("Каталог регионов", "Скачать пакет по ссылке", "Импортировать файл")).toTypedArray()) { _, index ->
                when {
                    index < regions.size -> { NavigatorPackages.select(this, regions[index]); finish() }
                    index == regions.size -> showCatalog()
                    index == regions.size + 1 -> downloadDialog()
                    else -> importFile()
                }
            }.setNegativeButton("Закрыть") { _, _ -> finish() }.setOnCancelListener { finish() }.show()
    }

    private fun showCatalog() {
        val progress = android.app.ProgressDialog.show(this, "Офлайн-регионы", "Загрузка каталога…", true, false)
        Thread {
            val result = runCatching {
                val connection = java.net.URL("https://api.github.com/repos/minemax777702/carlinklauncher/releases/tags/navigator-regions").openConnection() as javax.net.ssl.HttpsURLConnection
                try {
                    connection.connectTimeout = 10000
                    connection.readTimeout = 15000
                    connection.setRequestProperty("Accept", "application/vnd.github+json")
                    connection.setRequestProperty("User-Agent", "CarLinkNavigator")
                    val assets = connection.inputStream.bufferedReader().use { org.json.JSONObject(it.readText()).getJSONArray("assets") }
                    buildList {
                        for (index in 0 until assets.length()) {
                            val asset = assets.getJSONObject(index)
                            val name = asset.getString("name")
                            val url = asset.getString("browser_download_url")
                            if (name.endsWith(".carlink.zip") && url.startsWith("https://github.com/minemax777702/carlinklauncher/releases/download/")) {
                                add(Triple(name.removeSuffix(".carlink.zip"), url, asset.getLong("size")))
                            }
                        }
                    }
                } finally { connection.disconnect() }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                progress.dismiss()
                val entries = result.getOrDefault(emptyList())
                if (entries.isEmpty()) {
                    Toast.makeText(this, "Нет доступных регионов или каталог недоступен", Toast.LENGTH_LONG).show()
                    showRegions()
                } else {
                    android.app.AlertDialog.Builder(this).setTitle("Скачать регион")
                        .setItems(entries.map { (name, _, size) -> name + " · " + (size / 1048576.0).let { String.format(java.util.Locale.ROOT, "%.1f МБ", it) } }.toTypedArray()) { _, index ->
                            download(entries[index].second)
                        }.setNegativeButton("Назад") { _, _ -> showRegions() }.show()
                }
            }
        }.start()
    }

    private fun downloadDialog() {
        val field = android.widget.EditText(this).apply { hint = "https://…/region.carlink.zip"; inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI }
        android.app.AlertDialog.Builder(this).setTitle("Скачать офлайн-регион").setView(field)
            .setNegativeButton("Назад") { _, _ -> showRegions() }
            .setPositiveButton("Скачать") { _, _ ->
                val url = field.text.toString().trim()
                if (!url.startsWith("https://")) { Toast.makeText(this, "Требуется HTTPS-ссылка", Toast.LENGTH_LONG).show(); showRegions() }
                else download(url)
            }.show()
    }

    private fun download(url: String) {
        setContentView(android.widget.TextView(this).apply { text = "Загрузка офлайн-региона…"; gravity = android.view.Gravity.CENTER })
        Thread {
            val result = runCatching {
                val connection = java.net.URL(url).openConnection() as javax.net.ssl.HttpsURLConnection
                try {
                    connection.connectTimeout = 15000
                    connection.readTimeout = 30000
                    connection.inputStream.use { NavigatorPackages.install(applicationContext, it, java.net.URI(url).path.substringAfterLast('/')) }
                } finally { connection.disconnect() }
            }
            runOnUiThread {
                Toast.makeText(this, if (result.isSuccess) "Регион скачан" else "Ошибка загрузки: " + result.exceptionOrNull()?.message, Toast.LENGTH_LONG).show()
                finish()
            }
        }.start()
    }

    private fun importFile() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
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
