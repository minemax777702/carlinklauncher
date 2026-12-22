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
    private fun button(icon:Int, title:String, action:()->Unit) = ImageButton(context).apply {
        setImageResource(icon); contentDescription=title; background=null
        setColorFilter(Color.WHITE); setOnClickListener { action() }
    }
    private val play = button(android.R.drawable.ic_media_play,"Играть") { mediaAction(1) }
    private val previous = button(android.R.drawable.ic_media_previous,"Назад") { mediaAction(0) }
    private val next = button(android.R.drawable.ic_media_next,"Далее") { mediaAction(2) }
    private val playbackControls = LinearLayout(context).apply {
        gravity=Gravity.CENTER
        addView(previous,LayoutParams(0,-1,1f))
        addView(play,LayoutParams(dp(58),dp(58)))
        addView(next,LayoutParams(0,-1,1f))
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
    private val tabs = mutableListOf<ImageButton>()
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

    private val settings = vertical()
    private val body = LinearLayout(context)
    private val details = vertical()
    private val cover = FrameLayout(context)
    
    init {
        orientation=HORIZONTAL
        setBackgroundColor(Color.BLACK)
        setPadding(0,dp(4),dp(4),dp(4))
        val dock=vertical().apply { gravity=Gravity.CENTER_HORIZONTAL }
        addView(dock,LayoutParams(dp(74),-1))
        clock.format24Hour="HH:mm"; clock.format12Hour="HH:mm"
        clock.setTextColor(ink); clock.setTextSize(0,19f*uiScale)
        dock.addView(clock)
        dock.addView(battery,LayoutParams(dp(62),dp(26)))
        fun item(icon:Int,name:String,pkg:String?=null,action:()->Unit) {
            val b=button(icon,name,action)
            if(pkg!=null) runCatching {
                b.setImageDrawable(context.packageManager.getApplicationIcon(pkg))
                b.clearColorFilter()
            }
            b.scaleType=ImageView.ScaleType.FIT_CENTER
            b.setPadding(dp(13),dp(13),dp(13),dp(13))
            tabs.add(b)
            dock.addView(FrameLayout(context).apply {
                addView(b,FrameLayout.LayoutParams(dp(62),dp(62),Gravity.CENTER))
            },LayoutParams(-1,0,1f))
        }
        item(android.R.drawable.ic_menu_view,"Главная"){home()}
        item(android.R.drawable.ic_menu_mapmode,"Карты",Widgets.MAPS){showPage(1)}
        item(android.R.drawable.ic_media_play,"Музыка",Widgets.MUSIC){showPage(2)}
        item(android.R.drawable.ic_menu_preferences,"Настройки"){showPage(3)}
        item(android.R.drawable.ic_menu_call,"Телефон"){launch(Intent(Intent.ACTION_DIAL))}
        addView(musicCard,LayoutParams(0,-1,32f))
        addView(mapCard,LayoutParams(0,-1,68f))
        addView(settings,LayoutParams(0,-1,1f))
        settings.addView(label("Настройки",26f))
        settings.addView(linkState)
        settings.addView(control("Wi-Fi Direct"){launch(Intent(context,WifiLinkActivity::class.java))},LayoutParams(-1,dp(60)).apply{topMargin=dp(16)})
        settings.addView(control("Виджеты и доступ к уведомлениям"){launch(Intent(context,WidgetSetupActivity::class.java))},LayoutParams(-1,dp(60)).apply{topMargin=dp(8)})
        for(card in listOf(mapCard,musicCard)){
            card.clipToOutline=true
            card.outlineProvider=object:ViewOutlineProvider(){
                override fun getOutline(v:View,o:Outline){o.setRoundRect(0,0,v.width,v.height,dp(17).toFloat())}
            }
        }
        musicCard.setPadding(dp(15),dp(12),dp(15),dp(12))
        body.gravity=Gravity.CENTER
        body.addView(cover)
        body.addView(details)
        cover.addView(artwork,FrameLayout.LayoutParams(1,1,Gravity.CENTER))
        cover.addOnLayoutChangeListener { v,_,_,_,_,_,_,_,_ ->
            val size=minOf(v.width,v.height)
            if(size>0 && artwork.layoutParams.width!=size) artwork.layoutParams=FrameLayout.LayoutParams(size,size,Gravity.CENTER)
        }
        details.addView(musicTitle); details.addView(artist)
        showPage(0)
    }
    fun home(){showPage(0);refresh()}
    private fun showPage(value:Int){
        
        val wide=value==2
        settings.visibility=if(value==3) VISIBLE else GONE
        musicCard.visibility=if(value==0 || wide) VISIBLE else GONE
        mapCard.visibility=if(value==3) GONE else VISIBLE
        musicCard.layoutParams=LayoutParams(0,-1,if(wide)68f else 32f).apply{marginEnd=dp(5)}
        mapCard.layoutParams=LayoutParams(0,-1,if(wide)32f else 68f)
        body.orientation=if(wide) HORIZONTAL else VERTICAL
        cover.layoutParams=if(wide) LayoutParams(0,-1,0.44f) else LayoutParams(-1,0,1f)
        details.layoutParams=if(wide) LayoutParams(0,-1,0.56f).apply{marginStart=dp(18)} else LayoutParams(-1,-2).apply{topMargin=dp(8)}
        for(t in listOf(musicTitle,artist)) t.gravity=if(wide) Gravity.START else Gravity.CENTER
        tabs.forEachIndexed{i,b->b.background=if(i==value) rounded(0xff273542.toInt(),31) else null}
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
            play.background = rounded(accent, 29)
            play.setColorFilter(0xff09121c.toInt())
            previous.background = null
            next.background = null
            progress.progressTintList = android.content.res.ColorStateList.valueOf(accent)
            val mediaRow = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            mediaRow.addView(appIcon(Widgets.MUSIC), LayoutParams(dp(32), dp(32)))
            mediaRow.addView(label("Яндекс Музыка", 15f, muted), LayoutParams(-2, -2).apply { marginStart = dp(8) })
            musicCard.addView(mediaRow)
            artwork.scaleType = ImageView.ScaleType.FIT_CENTER
            artwork.clipToOutline = true
            artwork.background = rounded(Color.TRANSPARENT,14)
            artwork.outlineProvider=object:ViewOutlineProvider(){
                override fun getOutline(v:View,o:Outline){o.setRoundRect(0,0,v.width,v.height,dp(14).toFloat())}
            }
            musicCard.addView(body,LayoutParams(-1,0,1f).apply{topMargin=dp(8)})
            musicCard.addView(progress, LayoutParams(-1, dp(6)).apply { topMargin = dp(10) })
            musicCard.addView(timing, LayoutParams(-1, -2))
            musicCard.addView(mediaPermission, LayoutParams(-1, dp(44)).apply { topMargin = dp(8) })
            musicCard.addView(playbackControls, LayoutParams(-1, dp(58)).apply { topMargin = dp(12) })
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
        if (art !== shownArt) {
            shownArt=art
            artwork.setImageBitmap(art)
            musicCard.background=art?.let {
                val small=Bitmap.createScaledBitmap(it,8,8,true)
                android.graphics.drawable.LayerDrawable(arrayOf<android.graphics.drawable.Drawable>(
                    android.graphics.drawable.BitmapDrawable(resources,small).apply{setFilterBitmap(true)},
                    GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(0x72070a12,0xda080a14.toInt()))
                ))
            }
        }
        if (art == null) {
            artwork.setImageDrawable(runCatching { context.packageManager.getApplicationIcon(Widgets.MUSIC) }.getOrNull())
            artwork.scaleType = ImageView.ScaleType.CENTER_INSIDE
        } else artwork.scaleType = ImageView.ScaleType.FIT_CENTER
        val state = controller?.playbackState
        val playing = state?.state == PlaybackState.STATE_PLAYING
        play.setImageResource(if(playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play)
        play.contentDescription=if(playing) "Пауза" else "Играть"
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
