package dev.carlink.launcher

import android.app.Activity
import android.app.NotificationManager
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import android.widget.*

internal object Widgets {
    const val HOST_ID = 10921
    const val MUSIC = "ru.yandex.music"
    const val MAPS = "ru.yandex.yandexmaps"

    val packages = listOf(MAPS, MUSIC)

    fun prefs(context: Context) = context.getSharedPreferences("widgets", Context.MODE_PRIVATE)

    fun id(context: Context, pkg: String): Int {
        val id = prefs(context).getInt(pkg, -1)
        if (id < 0) return -1
        val info = AppWidgetManager.getInstance(context).getAppWidgetInfo(id)
        return if (info?.provider?.packageName == pkg) id else -1
    }

    fun providers(context: Context, pkg: String): List<AppWidgetProviderInfo> = runCatching {
        AppWidgetManager.getInstance(context).getInstalledProvidersForPackage(pkg, Process.myUserHandle())
    }.getOrDefault(emptyList()).sortedByDescending { it.minWidth.toLong() * it.minHeight }

    fun mediaAccess(context: Context): Boolean =
        context.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(
            ComponentName(context, NowPlayingService::class.java))

    fun options(info: AppWidgetProviderInfo) = Bundle().apply {
        putInt(AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY, AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN)
        putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, info.minWidth.coerceAtLeast(1))
        putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, info.minHeight.coerceAtLeast(1))
        putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, info.minWidth.coerceAtLeast(320))
        putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, info.minHeight.coerceAtLeast(180))
    }
}

class WidgetSetupActivity : Activity() {
    private lateinit var host: AppWidgetHost
    private lateinit var content: LinearLayout
    private var pendingId = -1
    private var pendingPackage: String? = null
    private var feedback = ""
    private var directConfiguration = false
    private var retryProvider: ComponentName? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        host = AppWidgetHost(this, Widgets.HOST_ID)
        pendingId = state?.getInt("pendingId", -1) ?: -1
        pendingPackage = state?.getString("pendingPackage")
        directConfiguration = state?.getBoolean("directConfiguration") ?: false
        retryProvider = state?.getString("retryProvider")?.let(ComponentName::unflattenFromString)
        feedback = state?.getString("feedback").orEmpty()
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 24, 32, 24) }
        setContentView(ScrollView(this).apply { addView(content) })
        render()
        if (state == null) {
            val requested = intent.getStringExtra("widget")
            if (requested == Widgets.MAPS) {
                feedback = "Выбери виджет пробок Яндекс Карт и заверши его настройку на смартфоне."
                render()
            }
        }
    }

    override fun onResume() { super.onResume(); if (::content.isInitialized) render() }

    private fun render() {
        content.removeAllViews()
        if (feedback.isNotBlank()) content.addView(TextView(this).apply { text = feedback; textSize = 16f })
        for ((pkg, title) in listOf(Widgets.MAPS to "Яндекс Карты")) {
            val id = Widgets.id(this, pkg)
            val manager = AppWidgetManager.getInstance(this)
            val current = if (id >= 0) manager.getAppWidgetInfo(id) else null
            content.addView(TextView(this).apply { text = "$title · ${if (current != null) "добавлен" else "не добавлен"}"; textSize = 22f })
            val providers = Widgets.providers(this, pkg)
            if (providers.isEmpty()) content.addView(TextView(this).apply {
                text = "Установленная версия приложения не предоставляет виджеты Android."
            })
            providers.forEach { info ->
                content.addView(Button(this).apply {
                    val selected = current?.provider == info.provider
                    text = "${if (selected) "✓ " else "Добавить · "}${info.loadLabel(packageManager)} · ${info.minWidth}×${info.minHeight}"
                    if (info.previewImage != 0) runCatching {
                        val preview = info.loadPreviewImage(this@WidgetSetupActivity, resources.displayMetrics.densityDpi)
                        preview?.setBounds(0, 0, 96, 96)
                        if (preview != null) setCompoundDrawables(preview, null, null, null)
                    }
                    isEnabled = !selected && pendingId < 0
                    setOnClickListener { directConfiguration = false; retryProvider = null; bind(info) }
                })
            }
            if (current != null) content.addView(Button(this).apply {
                text = "Удалить виджет"
                isEnabled = pendingId < 0
                setOnClickListener {
                    host.deleteAppWidgetId(id)
                    Widgets.prefs(this@WidgetSetupActivity).edit().remove(pkg).apply()
                    render()
                }
            })
        }
        retryProvider?.let { provider ->
            Widgets.providers(this, Widgets.MAPS).firstOrNull { it.provider == provider }?.let { info ->
                content.addView(Button(this).apply {
                    text = "Повторить настройку напрямую"
                    isEnabled = pendingId < 0
                    setOnClickListener { directConfiguration = true; retryProvider = null; bind(info) }
                })
            }
        }
        content.addView(TextView(this).apply {
            text = "Музыка отображается встроенной карточкой CarLink через MediaSession."
            textSize = 16f
        })
        if (!Widgets.mediaAccess(this)) content.addView(Button(this).apply {
            text = "Разрешить данные музыки и навигации"
            setOnClickListener { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        })
        content.addView(Button(this).apply { text = "Готово"; isEnabled = pendingId < 0; setOnClickListener { finish() } })
    }

    private fun bind(info: AppWidgetProviderInfo) {
        if (pendingId >= 0) return
        pendingId = host.allocateAppWidgetId()
        pendingPackage = info.provider.packageName
        feedback = ""
        retryProvider = null
        val options = Widgets.options(info)
        android.util.Log.i("CarLinkWidget", "Bind id=$pendingId provider=${info.provider.flattenToShortString()} configure=${info.configure}")
        try {
            if (AppWidgetManager.getInstance(this).bindAppWidgetIdIfAllowed(pendingId, info.provider, options)) configure()
            else startActivityForResult(Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, pendingId)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, info.profile)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_OPTIONS, options), 50)
        } catch (e: Exception) { android.util.Log.w("CarLinkWidget", "Bind launch failed", e); cancel("Не удалось запросить разрешение на виджет") }
    }

    private fun configure() {
        val info = AppWidgetManager.getInstance(this).getAppWidgetInfo(pendingId)
        if (info == null) { cancel("Android не привязал виджет"); return }
        val optional = Build.VERSION.SDK_INT >= 31 &&
            info.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_CONFIGURATION_OPTIONAL != 0
        if (info.configure != null && !optional) {
            android.util.Log.i("CarLinkWidget", "Configure id=$pendingId direct=$directConfiguration")
            try {
                if (directConfiguration && info.profile == Process.myUserHandle()) {
                    startActivityForResult(Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE)
                        .setComponent(info.configure).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, pendingId), 51)
                } else host.startAppWidgetConfigureActivityForResult(this, pendingId, 0, 51, null)
            } catch (e: Exception) {
                android.util.Log.w("CarLinkWidget", "Configuration launch failed", e)
                cancel("Не удалось открыть настройки виджета Яндекс Карт")
            }
        } else save()
    }

    private fun save() {
        val pkg = pendingPackage ?: return
        val info = AppWidgetManager.getInstance(this).getAppWidgetInfo(pendingId)
        if (info?.provider?.packageName != pkg) { cancel("Виджет не привязан"); return }
        val old = Widgets.prefs(this).getInt(pkg, -1)
        if (old >= 0 && old != pendingId) host.deleteAppWidgetId(old)
        Widgets.prefs(this).edit().putInt(pkg, pendingId).apply()
        pendingId = -1; pendingPackage = null
        android.util.Log.i("CarLinkWidget", "Saved provider=$pkg")
        feedback = "Виджет добавлен на панель CarLink"
        render()
    }

    private fun cancel(message: String) {
        if (pendingId >= 0) host.deleteAppWidgetId(pendingId)
        pendingId = -1; pendingPackage = null
        feedback = message
        render()
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        if (request == 50 || request == 51) {
            val info = if (pendingId >= 0) AppWidgetManager.getInstance(this).getAppWidgetInfo(pendingId) else null
            android.util.Log.i("CarLinkWidget", "Result stage=$request code=$result id=$pendingId returnedId=${data?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1)} bound=${info != null}")
            if (result != RESULT_OK) {
                if (request == 50) cancel("Android не разрешил привязку виджета. Подтверди системный диалог.")
                else {
                    val retry = info?.configure != null && info.profile == Process.myUserHandle() && !directConfiguration
                    retryProvider = if (retry) info?.provider else null
                    cancel("Яндекс Карты завершили настройку без подтверждения. Виджет не добавлен.")
                }
            } else if (request == 50) configure() else save()
        }
    }

    override fun onSaveInstanceState(out: Bundle) {
        out.putInt("pendingId", pendingId); out.putString("pendingPackage", pendingPackage)
        out.putBoolean("directConfiguration", directConfiguration)
        out.putString("feedback", feedback)
        out.putString("retryProvider", retryProvider?.flattenToString())
        super.onSaveInstanceState(out)
    }

    companion object {
        @JvmStatic fun offerInitialSetup(activity: Activity) {
            val prefs = Widgets.prefs(activity)
            if (prefs.getBoolean("initial_widget_offer_v3", false)) return
            val needsWidget = (Widgets.id(activity, Widgets.MAPS) < 0 && Widgets.providers(activity, Widgets.MAPS).isNotEmpty()) || !Widgets.mediaAccess(activity)
            if (!needsWidget) return
            prefs.edit().putBoolean("initial_widget_offer_v3", true).apply()
            activity.startActivity(Intent(activity, WidgetSetupActivity::class.java))
        }
    }

}
