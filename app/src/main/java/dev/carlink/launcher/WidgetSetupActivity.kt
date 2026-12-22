package dev.carlink.launcher

import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.*

internal object Widgets {
    const val HOST_ID = 10921
    const val MUSIC = "ru.yandex.music"
    const val MAPS = "ru.yandex.yandexmaps"

    fun prefs(context: Context) = context.getSharedPreferences("widgets", Context.MODE_PRIVATE)
    fun id(context: Context, pkg: String) = prefs(context).getInt(pkg, -1)
    fun providers(context: Context, pkg: String): List<AppWidgetProviderInfo> =
        AppWidgetManager.getInstance(context).installedProviders.filter { it.provider.packageName == pkg }
}

class WidgetSetupActivity : Activity() {
    private lateinit var host: AppWidgetHost
    private lateinit var content: LinearLayout
    private var pendingId = -1
    private var pendingPackage: String? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        host = AppWidgetHost(this, Widgets.HOST_ID)
        pendingId = state?.getInt("pendingId", -1) ?: -1
        pendingPackage = state?.getString("pendingPackage")
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 24, 32, 24) }
        setContentView(ScrollView(this).apply { addView(content) })
        render()
    }

    private fun render() {
        content.removeAllViews()
        for ((pkg, title) in listOf(Widgets.MUSIC to "Яндекс Музыка", Widgets.MAPS to "Яндекс Карты")) {
            content.addView(TextView(this).apply { text = title; textSize = 22f })
            val providers = Widgets.providers(this, pkg)
            if (providers.isEmpty()) content.addView(TextView(this).apply { text = "Приложение не предоставляет виджеты" })
            providers.forEach { info ->
                content.addView(Button(this).apply {
                    text = info.loadLabel(packageManager)
                    setOnClickListener { bind(info) }
                })
            }
            if (Widgets.id(this, pkg) >= 0) content.addView(Button(this).apply {
                text = "Удалить виджет"
                setOnClickListener {
                    host.deleteAppWidgetId(Widgets.id(this@WidgetSetupActivity, pkg))
                    Widgets.prefs(this@WidgetSetupActivity).edit().remove(pkg).apply()
                    render()
                }
            })
        }
        content.addView(Button(this).apply { text = "Доступ к музыке"; setOnClickListener {
            startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        } })
        content.addView(Button(this).apply { text = "Готово"; setOnClickListener { finish() } })
    }

    private fun bind(info: AppWidgetProviderInfo) {
        if (pendingId >= 0) return
        pendingId = host.allocateAppWidgetId()
        pendingPackage = info.provider.packageName
        if (AppWidgetManager.getInstance(this).bindAppWidgetIdIfAllowed(pendingId, info.provider)) configure()
        else startActivityForResult(Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, pendingId)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider), 50)
    }

    private fun configure() {
        val info = AppWidgetManager.getInstance(this).getAppWidgetInfo(pendingId)
        if (info == null) { cancel(); return }
        if (info.configure != null) {
            try {
                host.startAppWidgetConfigureActivityForResult(this, pendingId, 0, 51, null)
            } catch (_: Exception) { cancel() }
        } else save()
    }

    private fun save() {
        val pkg = pendingPackage ?: return
        val old = Widgets.id(this, pkg)
        if (old >= 0 && old != pendingId) host.deleteAppWidgetId(old)
        Widgets.prefs(this).edit().putInt(pkg, pendingId).apply()
        pendingId = -1; pendingPackage = null
        render()
    }

    private fun cancel() {
        if (pendingId >= 0) host.deleteAppWidgetId(pendingId)
        pendingId = -1; pendingPackage = null
        render()
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        if (request == 50 || request == 51) {
            if (result != RESULT_OK) cancel()
            else if (request == 50) configure() else save()
        }
    }

    override fun onSaveInstanceState(out: Bundle) {
        out.putInt("pendingId", pendingId); out.putString("pendingPackage", pendingPackage)
        super.onSaveInstanceState(out)
    }
}
