package dev.carlink.launcher

import android.app.ActivityOptions
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.content.*
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.BatteryManager
import android.view.*
import android.widget.*

/** Native, scalable dashboard shared by the local screen, emulator, and CarbitLink display. */
class CockpitPanel(context: Context) : LinearLayout(context) {
    private val ink = 0xfff0f3f8.toInt()
    private val muted = 0xffa4afbf.toInt()
    private val accent = 0xffa5ddff.toInt()
    private val uiScale = minOf(resources.displayMetrics.widthPixels / 960f, resources.displayMetrics.heightPixels / 540f).coerceIn(0.7f, 3f)
    private val host get() = WidgetRuntime.host(context)
    private val battery = BatteryIcon(context)
    private val clock = TextClock(context)
    private val linkState = label("", 13f, muted)
    private val musicTitle = label("Яндекс Музыка", 22f)
    private val artist = label("", 16f, muted)
    private val elapsed = label("", 13f, muted)
    private val durationLabel = label("", 13f, muted)
    private val timing = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(elapsed, LayoutParams(0, -2, 1f))
        addView(durationLabel.apply { gravity = Gravity.END }, LayoutParams(-2, -2))
    }
    private val artwork = ImageView(context)
    private val play = control("▶") { mediaAction(1) }
    private val previous = control("⏮") { mediaAction(0) }
    private val next = control("⏭") { mediaAction(2) }
    private val playbackControls = LinearLayout(context).apply {
        gravity = Gravity.CENTER
        addView(previous, LayoutParams(0, dp(48), 1f))
        addView(play, LayoutParams(0, dp(48), 1f).apply { marginStart = dp(6); marginEnd = dp(6) })
        addView(next, LayoutParams(0, dp(48), 1f))
    }
    private val progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
    private val navigationTitle = label("", 20f)
    private val navigationDetail = label("", 16f, muted)
    private val navigation = LinearLayout(context).apply {
        orientation = VERTICAL
        background = rounded(0xff243444.toInt(), 12)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        addView(navigationTitle); addView(navigationDetail)
        visibility = View.GONE
    }
    private val mediaPermission = control("Разрешить доступ к музыке и навигации") {
        launch(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }
    private val tabs = mutableListOf<TextView>()
    private val musicCard = vertical()
    private val mediaConnection = YandexMediaConnection(context.applicationContext)
    private val mapCard = vertical()
    private var currentMaps = -2
    private var lastWidgetOwner = false
    private var controller: MediaController? = null
    private var playerBuilt = false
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
        setBackgroundColor(0xff090d12.toInt())
        setPadding(dp(6), 0, dp(6), 0)
        val top = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val brand = label("CarLink", 23f).apply { typeface = Typeface.DEFAULT_BOLD }
        top.addView(brand)
        top.addView(linkState, LayoutParams(0, -2, 1f).apply { marginStart = dp(18) })
        top.addView(battery, LayoutParams(dp(85), dp(34)))
        clock.format24Hour = "HH:mm"; clock.format12Hour = "HH:mm"
        clock.setTextColor(ink); clock.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 26f * uiScale)
        top.addView(clock, LayoutParams(-2, -2).apply { marginStart = dp(14) })
        addView(top, LayoutParams(-1, dp(38)))

        val cards = LinearLayout(context).apply { orientation = HORIZONTAL }
        cards.addView(mapCard, LayoutParams(0, -1, 1.6f).apply { marginEnd = dp(10) })
        cards.addView(musicCard, LayoutParams(0, -1, 1f))
        addView(cards, LayoutParams(-1, 0, 1f).apply { topMargin = dp(2); bottomMargin = dp(2) })

        val nav = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        listOf(
            "Главная" to { home() },
            "Карты" to { showPage(1) },
            "Музыка" to { showPage(2) },
            "Wi-Fi" to { launch(Intent(context, WifiLinkActivity::class.java)) },
            "Виджеты" to { launch(Intent(context, WidgetSetupActivity::class.java)) }
        ).forEach { (name, action) ->
            val tab = control(name, action)
            tabs.add(tab)
            nav.addView(tab, LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(5) })
        }
        addView(nav, LayoutParams(-1, -2))
        showPage(0)
    }

    fun home() { showPage(0); refresh() }

    private fun showPage(page: Int) {
        (mapCard.layoutParams as LayoutParams).marginEnd = if (page == 0) dp(10) else 0
        mapCard.visibility = if (page == 2) View.GONE else View.VISIBLE
        musicCard.visibility = if (page == 1) View.GONE else View.VISIBLE
        tabs.forEachIndexed { index, tab ->
            tab.background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x334baeff), null, rounded(Color.WHITE, 20))
            tab.typeface = if (index == page) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            tab.setTextColor(if (index == page) accent else muted)
        }
    }

    private fun dp(value: Int) = (value * uiScale + 0.5f).toInt()
    private fun label(value: String, size: Float, color: Int = ink) = TextView(context).apply {
        text = value; setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, size * uiScale); setTextColor(color); maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.END
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
    }

    private fun vertical() = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun control(text: String, action: () -> Unit) = TextView(context).apply {
        this.text = text; setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 17f * uiScale); gravity = Gravity.CENTER
        setTextColor(ink); background = rounded(0xff2a3a4b.toInt(), 12)
        isClickable = true; isFocusable = true; setOnClickListener { action() }
    }

    private fun launch(intent: Intent) {
        try {
            if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val options = ActivityOptions.makeBasic().apply { launchDisplayId = Display.DEFAULT_DISPLAY }
            context.startActivity(intent, options.toBundle())
        } catch (_: Exception) { Toast.makeText(context, "Не удалось открыть приложение", Toast.LENGTH_SHORT).show() }
    }

    private fun setupWidget(pkg: String) {
        launch(Intent(context, WidgetSetupActivity::class.java).putExtra("widget", pkg))
    }

    private fun nativeWidget(card: LinearLayout, pkg: String, id: Int): Boolean {
        if (id < 0) return false
        val info = AppWidgetManager.getInstance(context).getAppWidgetInfo(id) ?: return false
        if (info.provider.packageName != pkg) return false
        return runCatching {
            val widget = host.createView(context, id, info).apply { setPadding(0, 0, 0, 0) }
            card.addView(widget, LayoutParams(-1, 0, 1f))
            widget.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
                if (r > l && b > t && (r-l != oldR-oldL || b-t != oldB-oldT)) {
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
        if (force || changed || map != currentMaps) {
            currentMaps = map
            mapCard.removeAllViews()
            if (!nativeWidget(mapCard, Widgets.MAPS, map)) {
                mapCard.addView(appIcon(Widgets.MAPS), LayoutParams(dp(64), dp(64)).apply { gravity = Gravity.CENTER_HORIZONTAL })
                mapCard.addView(label("Яндекс Карты", 24f).apply { gravity = Gravity.CENTER }, LayoutParams(-1, -2).apply { topMargin = dp(12) })
                val available = Widgets.providers(context, Widgets.MAPS).isNotEmpty()
                val message = if (!owner) "Виджет отображается на ГУ" else if (available) "Виджет ещё не добавлен" else "В этой версии приложения виджет недоступен"
                mapCard.addView(label(message, 15f, muted).apply { gravity = Gravity.CENTER })
                if (owner && available) mapCard.addView(control("Добавить виджет") { setupWidget(Widgets.MAPS) }, LayoutParams(-1, dp(48)).apply { topMargin = dp(12) })
            }
            mapCard.addView(navigation, LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        if (!playerBuilt) {
            playerBuilt = true
            play.background = rounded(accent, 24)
            play.setTextColor(0xff09121c.toInt())
            previous.background = null
            next.background = null
            progress.progressTintList = android.content.res.ColorStateList.valueOf(accent)
            val mediaRow = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            mediaRow.addView(appIcon(Widgets.MUSIC), LayoutParams(dp(32), dp(32)))
            mediaRow.addView(label("Яндекс Музыка", 15f, muted), LayoutParams(-2, -2).apply { marginStart = dp(8) })
            musicCard.addView(mediaRow)
            artwork.scaleType = ImageView.ScaleType.FIT_CENTER
            artwork.clipToOutline = true
            artwork.background = null
            musicCard.addView(artwork, LayoutParams(-1, 0, 1f).apply { topMargin = dp(10); bottomMargin = dp(10) })
            musicCard.addView(musicTitle)
            musicCard.addView(artist)
            musicCard.addView(progress, LayoutParams(-1, dp(6)).apply { topMargin = dp(10) })
            musicCard.addView(timing, LayoutParams(-1, -2))
            musicCard.addView(mediaPermission, LayoutParams(-1, dp(44)).apply { topMargin = dp(8) })
            musicCard.addView(playbackControls, LayoutParams(-1, -2).apply { topMargin = dp(12) })
        }
    }

    private fun refresh() {
        battery.invalidate()
        linkState.text = if (WifiLinkService.active) WifiLinkService.status else ""
        updateWidgets()
        val hint = NowPlayingService.hint
        navigation.visibility = if (hint == null) View.GONE else View.VISIBLE
        navigationTitle.text = hint?.title.orEmpty()
        navigationDetail.text = hint?.detail.orEmpty()
        val manager = context.getSystemService(MediaSessionManager::class.java)
        controller = runCatching {
            manager.getActiveSessions(ComponentName(context, NowPlayingService::class.java))
                .firstOrNull { it.packageName == Widgets.MUSIC }
        }.getOrNull() ?: mediaConnection.controller
        val media = controller?.metadata
        val allowed = Widgets.mediaAccess(context)
        mediaPermission.visibility = if (allowed || controller != null) View.GONE else View.VISIBLE
        musicTitle.text = media?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: if (allowed || controller != null) "Нет активного воспроизведения" else "Доступ к музыке не разрешён"
        artist.text = media?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: ""
        val art = media?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: media?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        if (art !== shownArt) { shownArt = art; artwork.setImageBitmap(art) }
        if (art == null) {
            artwork.setImageDrawable(runCatching { context.packageManager.getApplicationIcon(Widgets.MUSIC) }.getOrNull())
            artwork.scaleType = ImageView.ScaleType.CENTER_INSIDE
        } else artwork.scaleType = ImageView.ScaleType.FIT_CENTER
        val state = controller?.playbackState
        val playing = state?.state == PlaybackState.STATE_PLAYING
        play.text = if (playing) "Ⅱ" else "▶"
        val actions = state?.actions ?: 0L
        setControlEnabled(previous, actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS != 0L)
        setControlEnabled(next, actions and PlaybackState.ACTION_SKIP_TO_NEXT != 0L)
        setControlEnabled(play, controller != null && actions and (PlaybackState.ACTION_PLAY_PAUSE or
            if (playing) PlaybackState.ACTION_PAUSE else PlaybackState.ACTION_PLAY) != 0L)
        val duration = media?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        val position = (state?.position ?: 0L) + if (playing && state != null)
            ((android.os.SystemClock.elapsedRealtime() - state.lastPositionUpdateTime).coerceAtLeast(0) * state.playbackSpeed).toLong() else 0L
        progress.visibility = if (duration > 0) View.VISIBLE else View.GONE
        timing.visibility = progress.visibility
        if (duration > 0) {
            val current = position.coerceIn(0, duration)
            progress.progress = (current.toDouble() / duration * 1000).toInt()
            elapsed.text = formatTime(current)
            durationLabel.text = formatTime(duration)
        }
    }

    private fun formatTime(millis: Long): String {
        val seconds = millis / 1000
        return "%d:%02d".format(seconds / 60, seconds % 60)
    }

    private fun setControlEnabled(view: View, enabled: Boolean) {
        view.isEnabled = enabled
        view.alpha = if (enabled) 1f else 0.38f
    }

    private fun mediaAction(action: Int) {
        val session = controller ?: return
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
        mediaConnection.connect()
        updateWidgets(true)
        post(tick)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        WidgetRuntime.detach(this)
        mediaConnection.close()
        controller = null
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
