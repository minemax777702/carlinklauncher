package dev.carlink.launcher

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

object Updates {
    private const val base = "https://github.com/minemax777702/carlinklauncher/releases/download/preview/"
    private val busy = AtomicBoolean()

    private fun stream(name: String, onLength: (Long) -> Unit = {}): java.io.InputStream {
        for (attempt in 0..2) {
            val connection = URL(base + name + "?t=" + System.currentTimeMillis())
                .openConnection() as javax.net.ssl.HttpsURLConnection
            try {
                connection.connectTimeout = 15000
                connection.readTimeout = 30000
                connection.useCaches = false
                connection.instanceFollowRedirects = true
                connection.setRequestProperty("User-Agent", "CarLink-Android")
                connection.setRequestProperty("Cache-Control", "no-cache")
                val status = connection.responseCode
                if (status != 200) throw java.io.IOException("HTTP $status")
                onLength(connection.contentLengthLong)
                return connection.inputStream
            } catch (error: java.io.IOException) {
                connection.disconnect()
                val reason = when (error) {
                    is java.net.UnknownHostException -> "сервер недоступен (DNS)"
                    is java.net.SocketTimeoutException -> "истекло время ожидания"
                    is javax.net.ssl.SSLException -> "ошибка TLS"
                    else -> error.message?.takeIf { it.startsWith("HTTP ") } ?: error.javaClass.simpleName
                }
                android.util.Log.w("CarLinkUpdates", "$name: $reason")
                if (attempt == 2) throw java.io.IOException("$name: $reason", error)
                Thread.sleep(1000L * (attempt + 1))
            }
        }
        error("Нет соединения")
    }

    private fun task(a: Activity, silent: Boolean, work: () -> Unit) {
        if (!busy.compareAndSet(false,true)) return
        Thread {
            try { work() } catch (e: Exception) {
                if (!silent) a.runOnUiThread {
                    Toast.makeText(a, "Ошибка обновления: " + e.message, Toast.LENGTH_LONG).show()
                }
            } finally { busy.set(false) }
        }.start()
    }

    fun check(a: Activity, manual: Boolean) {
        val prefs = a.getSharedPreferences("updates",0)
        if (!manual && System.currentTimeMillis() - prefs.getLong("last",0) in 0L until 43200000L) return
        if (manual) Toast.makeText(a,"Проверка обновлений…",Toast.LENGTH_SHORT).show()
        task(a,!manual) {
            val info = JSONObject(stream("update.json").bufferedReader().use { it.readText() })
            val code = info.getLong("code")
            val digest = info.getString("sha256")
            val current = a.packageManager.getPackageInfo(a.packageName,0)
            a.runOnUiThread {
                if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                prefs.edit().putLong("last",System.currentTimeMillis()).apply()
                if (code <= current.longVersionCode) {
                    if (manual) Toast.makeText(a,"Установлена актуальная версия " + current.versionName,Toast.LENGTH_LONG).show()
                } else AlertDialog.Builder(a).setTitle("Обновление CarLink")
                    .setMessage("Версия " + current.versionName + " → 0.1." + code + "\n" + info.optString("notes"))
                    .setNegativeButton("Позже",null)
                    .setPositiveButton("Скачать") { _,_ -> download(a,code,digest) }.show()
            }
        }
    }

    private fun download(a: Activity, code: Long, digest: String) {
        if (!a.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(a,"Разрешите установку и повторите проверку",Toast.LENGTH_LONG).show()
            a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:" + a.packageName)))
            return
        }
        if (busy.get()) return
        val progress = android.app.ProgressDialog(a).apply {
            setTitle("Обновление CarLink")
            setMessage("Подключение к серверу…")
            setProgressStyle(android.app.ProgressDialog.STYLE_HORIZONTAL)
            isIndeterminate = true
            setCancelable(false)
            max = 100
            show()
        }
        task(a,false) {
            val dir = File(a.cacheDir,"updates").apply { mkdirs() }
            val file = File(dir,"CarLink.apk")
            val hash = MessageDigest.getInstance("SHA-256")
            try {
                var total = -1L
                var received = 0L
                var lastUpdate = 0L
                stream("CarLink.apk") { total = it }.use { input ->
                    file.outputStream().use { out ->
                        val buffer = ByteArray(65536)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            hash.update(buffer,0,count)
                            out.write(buffer,0,count)
                            received += count
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (now - lastUpdate >= 200) {
                                lastUpdate = now
                                val bytes = received
                                val size = total
                                a.runOnUiThread {
                                    if (!a.isDestroyed && !a.isFinishing) {
                                        progress.isIndeterminate = size <= 0
                                        if (size > 0) progress.progress = (bytes * 100 / size).coerceIn(0,100).toInt()
                                        progress.setMessage(String.format(java.util.Locale.getDefault(), "Загружено %.1f МБ", bytes / 1048576.0))
                                    }
                                }
                            }
                        }
                    }
                }
                a.runOnUiThread {
                    if (!a.isDestroyed && !a.isFinishing) {
                        progress.isIndeterminate = true
                        progress.setMessage("Проверка обновления…")
                    }
                }
                check(hash.digest().joinToString("") { "%02x".format(it) } == digest) { "Не совпадает SHA-256" }
                val flags = PackageManager.GET_SIGNING_CERTIFICATES
                val installed = a.packageManager.getPackageInfo(a.packageName,flags)
                val apk = requireNotNull(a.packageManager.getPackageArchiveInfo(file.absolutePath,flags))
                check(apk.packageName == a.packageName && apk.longVersionCode == code && code > installed.longVersionCode)
                val signers = requireNotNull(installed.signingInfo).apkContentsSigners.toSet()
                check(signers.isNotEmpty() && signers == requireNotNull(apk.signingInfo).apkContentsSigners.toSet())
                val uri = FileProvider.getUriForFile(a,a.packageName + ".updates",file)
                a.runOnUiThread {
                    if (!a.isDestroyed && !a.isFinishing) runCatching {
                        a.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    }.onFailure { Toast.makeText(a,"Установщик недоступен",Toast.LENGTH_LONG).show() }
                }
            } catch (e: Exception) { file.delete(); throw e }
            finally { a.runOnUiThread { if (progress.isShowing) progress.dismiss() } }
        }
    }
}
