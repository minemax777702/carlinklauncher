package dev.carlink.launcher

import android.app.ActivityOptions
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.content.*
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.BatteryManager
import android.provider.Settings
import android.view.*
import android.widget.*

/** Native, scalable dashboard shared by the local screen, emulator, and CarbitLink display. */
class CockpitPanel(context: Context) : LinearLayout(context) {
    private val foreground = 0xfff0f3f8.toInt()
    private val muted = 0xffa4afbf.toInt()
    private val accent = 0xffa5ddff.toInt()
    private val host get() = WidgetRuntime.host(context)
    private val battery = BatteryIcon(context)
    private val clock = TextClock(context)
    private val linkState = label("", 13f, muted)
    private val musicTitle = label("Яндекс Музыка", 22f)
    private val artist = label("", 15f, muted)
    private val artwork = ImageView(context)
    private val play = control("▶") { mediaAction(1) }
    private val musicCard = vertical()
    private val mapCard = vertical()
    private var currentMusic = -2
    private var currentMaps = -2
    private var lastWidgetOwner = false
    private var controller: MediaController? = null
    private var musicNative = false
    private var shownArt: Bitmap? = null
    private val tick = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            refresh()
            postDelayed(this, 1000)
        }
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(0xff0a111b.toInt())
        setPadding(dp(18), dp(12), dp(18), dp(14))
        val top = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val brand = label("CarLink", 23f).apply { typeface = Typeface.DEFAULT_BOLD }
        top.addView(brand)
        top.addView(linkState, LayoutParams(0, -2, 1f).apply { marginStart = dp(18) })
        top.addView(battery, LayoutParams(dp(85), dp(34)))
        clock.format24Hour = "HH:mm"; clock.format12Hour = "HH:mm"
        clock.setTextColor(foreground); clock.textSize = 26f
        top.addView(clock, LayoutParams(-2, -2).apply { marginStart = dp(14) })
        addView(top, LayoutParams(-1, dp(46)))

        val cards = LinearLayout(context).apply { orientation = HORIZONTAL }
        cards.addView(mapCard, LayoutParams(0, -1, 1.15f).apply { marginEnd = dp(10) })
        cards.addView(musicCard, LayoutParams(0, -1, 1f))
        addView(cards, LayoutParams(-1, 0, 1f).apply { topMargin = dp(10); bottomMargin = dp(10) })

        val nav = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        listOf(
            "Главная" to { home() },
            "Карты" to { openApp(Widgets.MAPS) },
            "Музыка" to { openApp(Widgets.MUSIC) },
            "Wi-Fi" to { launch(Intent(context, WifiLinkActivity::class.java)) },
            "Виджеты" to { launch(Intent(context, WidgetSetupActivity::class.java)) }
        ).forEach { (name, action) ->
            nav.addView(control(name, action), LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(5) })
        }
        addView(nav, LayoutParams(-1, -2))
    }

    fun home() { updateWidgets(true); refresh() }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
    private fun label(value: String, size: Float, color: Int = foreground) = TextView(context).apply {
        text = value; textSize = size; setTextColor(color); maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.END
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
    }

    private fun vertical() = LinearLayout(context).apply {
        orientation = VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(14))
        background = rounded(0xff182330.toInt(), 18)
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun control(text: String, action: () -> Unit) = TextView(context).apply {
        this.text = text; textSize = 17f; gravity = Gravity.CENTER
        setTextColor(foreground); background = rounded(0xff2a3a4b.toInt(), 12)
        isClickable = true; isFocusable = true; setOnClickListener { action() }
    }

    private fun launch(intent: Intent) {
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val options = ActivityOptions.makeBasic().apply { launchDisplayId = Display.DEFAULT_DISPLAY }
            context.startActivity(intent, options.toBundle())
        } catch (_: Exception) { Toast.makeText(context, "Не удалось открыть приложение", Toast.LENGTH_SHORT).show() }
    }

    private fun openApp(pkg: String) {
        val intent = context.packageManager.getLaunchIntentForPackage(pkg)
        if (intent != null) launch(intent)
        else Toast.makeText(context, "Приложение не установлено", Toast.LENGTH_SHORT).show()
    }

    private fun nativeWidget(card: LinearLayout, pkg: String, id: Int): Boolean {
        val info = AppWidgetManager.getInstance(context).getAppWidgetInfo(id) ?: return false
        if (info.provider.packageName != pkg) return false
        return runCatching {
            val widget = host.createView(context, id, info)
            card.addView(widget, LayoutParams(-1, 0, 1f))
            widget.addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
                if (r > l && b > t) {
                    val density = resources.displayMetrics.density
                    val w = ((r - l) / density).toInt(); val h = ((b - t) / density).toInt()
                    widget.updateAppWidgetSize(null, w, h, w, h)
                }
            }
            true
        }.getOrDefault(false)
    }

    private fun appIcon(pkg: String): ImageView = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        runCatching { setImageDrawable(context.packageManager.getApplicationIcon(pkg)) }
    }

    private fun updateWidgets(force: Boolean = false) {
        val owner = WidgetRuntime.owner === this
        val changed = owner != lastWidgetOwner
        lastWidgetOwner = owner
        val map = if (owner) Widgets.id(context, Widgets.MAPS) else -1
        val music = if (owner) Widgets.id(context, Widgets.MUSIC) else -1
        if (force || changed || map != currentMaps) {
            currentMaps = map
            mapCard.removeAllViews()
            if (!nativeWidget(mapCard, Widgets.MAPS, map)) {
                mapCard.addView(appIcon(Widgets.MAPS), LayoutParams(dp(64), dp(64)).apply { gravity = Gravity.CENTER_HORIZONTAL })
                mapCard.addView(label("Яндекс Карты", 24f).apply { gravity = Gravity.CENTER }, LayoutParams(-1, -2).apply { topMargin = dp(12) })
                mapCard.addView(control("Открыть", { openApp(Widgets.MAPS) }), LayoutParams(-1, dp(48)).apply { topMargin = dp(16) })
            }
        }
        if (force || changed || music != currentMusic) {
            currentMusic = music
            musicCard.removeAllViews()
            musicNative = nativeWidget(musicCard, Widgets.MUSIC, music)
            if (!musicNative) {
                val mediaRow = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
                val icon = appIcon(Widgets.MUSIC)
                mediaRow.addView(icon, LayoutParams(dp(42), dp(42)))
                mediaRow.addView(label("Яндекс Музыка", 17f), LayoutParams(-2, -2).apply { marginStart = dp(10) })
                musicCard.addView(mediaRow)
                artwork.scaleType = ImageView.ScaleType.FIT_CENTER
                musicCard.addView(artwork, LayoutParams(-1, 0, 1f).apply { topMargin = dp(8) })
                musicCard.addView(musicTitle)
                musicCard.addView(artist)
                val controls = LinearLayout(context).apply { gravity = Gravity.CENTER }
                controls.addView(control("⏮") { mediaAction(0) }, LayoutParams(0, dp(48), 1f))
                controls.addView(play, LayoutParams(0, dp(48), 1f).apply { marginStart = dp(6); marginEnd = dp(6) })
                controls.addView(control("⏭") { mediaAction(2) }, LayoutParams(0, dp(48), 1f))
                musicCard.addView(controls, LayoutParams(-1, -2).apply { topMargin = dp(10) })
            }
        }
    }

    private fun refresh() {
        battery.invalidate()
        linkState.text = if (WifiLinkService.active) WifiLinkService.status else ""
        updateWidgets()
        if (musicNative) return
        val manager = context.getSystemService(MediaSessionManager::class.java)
        controller = runCatching {
            manager.getActiveSessions(ComponentName(context, NowPlayingService::class.java))
                .firstOrNull { it.packageName == Widgets.MUSIC }
        }.getOrNull()
        val media = controller?.metadata
        musicTitle.text = media?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "Открыть музыку"
        artist.text = media?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: ""
        val art = media?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: media?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        if (art !== shownArt) { shownArt = art; artwork.setImageBitmap(art) }
        if (art == null) artwork.visibility = View.GONE else artwork.visibility = View.VISIBLE
        musicTitle.setOnClickListener { openApp(Widgets.MUSIC) }
        play.text = if (controller?.playbackState?.state == PlaybackState.STATE_PLAYING) "Ⅱ" else "▶"
    }

    private fun mediaAction(action: Int) {
        val session = controller
        if (session == null) { openApp(Widgets.MUSIC); return }
        runCatching {
            when (action) {
                0 -> session.transportControls.skipToPrevious()
                1 -> if (session.playbackState?.state == PlaybackState.STATE_PLAYING) session.transportControls.pause() else session.transportControls.play()
                2 -> session.transportControls.skipToNext()
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        WidgetRuntime.attach(this)
        updateWidgets(true)
        post(tick)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        WidgetRuntime.detach(this)
        super.onDetachedFromWindow()
    }

    private class BatteryIcon(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            val battery = context.getSystemService(BatteryManager::class.java)
            val level = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            val percent = level.takeIf { it in 0..100 }
            canvas.save()
            canvas.scale(width / 85f, height / 34f)
            paint.color = 0xffa4afbf.toInt(); paint.style = Paint.Style.STROKE; paint.strokeWidth = 1.8f
            canvas.drawRoundRect(2f, 9f, 31f, 25f, 4f, 4f, paint)
            paint.style = Paint.Style.FILL
            canvas.drawRoundRect(32f, 14f, 35f, 20f, 1f, 1f, paint)
            paint.color = if ((percent ?: 100) <= 15) 0xffff776c.toInt() else 0xffa5ddff.toInt()
            percent?.let { canvas.drawRoundRect(5f, 12f, 5f + 23f * it / 100f, 22f, 2f, 2f, paint) }
            if (battery.isCharging) {
                paint.color = 0xfff0f3f8.toInt()
                val bolt = Path().apply { moveTo(18f, 9f); lineTo(12f, 18f); lineTo(17f, 18f); lineTo(15f, 26f); lineTo(23f, 15f); lineTo(18f, 15f); close() }
                canvas.drawPath(bolt, paint)
            }
            paint.color = 0xfff0f3f8.toInt(); paint.textSize = 15f
            canvas.drawText(percent?.let { "$it%" } ?: "—", 41f, 23f, paint)
            canvas.restore()
        }
    }
}

/** One listener per widget host ID. The car display has priority while attached. */
private object WidgetRuntime {
    private var appHost: AppWidgetHost? = null
    private val panels = linkedSetOf<CockpitPanel>()
    val owner: CockpitPanel?
        get() = panels.lastOrNull { it.display?.displayId != Display.DEFAULT_DISPLAY } ?: panels.lastOrNull()
    fun host(context: Context): AppWidgetHost = appHost ?: AppWidgetHost(context.applicationContext, Widgets.HOST_ID).also { appHost = it }
    fun attach(panel: CockpitPanel) {
        if (panels.isEmpty()) runCatching { host(panel.context).startListening() }
        panels.add(panel)
    }
    fun detach(panel: CockpitPanel) {
        panels.remove(panel)
        if (panels.isEmpty()) runCatching { appHost?.stopListening() }
    }
}
