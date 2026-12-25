package dev.carlink.launcher

import android.app.ActivityOptions
import androidx.car.app.*
import android.content.*
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadata
import android.media.Rating
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.view.*
import android.widget.*

/** Native, scalable dashboard shared by the local screen, emulator, and CarbitLink display. */
class CockpitPanel(context: Context) : LinearLayout(context) {
    private val ink = 0xfff0f3f8.toInt()
    private val muted = 0xffa4afbf.toInt()
    private val accent = 0xffa5ddff.toInt()
    private val uiScale = minOf(resources.displayMetrics.widthPixels / 960f, resources.displayMetrics.heightPixels / 540f).coerceIn(0.7f, 3f)
    private var closeShade:()->Unit={}
    private var toggleShade:()->Unit={}
    private val audioWarning by lazy {
        android.widget.TextView(context).apply {
            text = "Нет Bluetooth-аудио · Подключите телефон к автомобилю"
            textSize = 14f
            setTextColor(Color.WHITE)
            setPadding(dp(12), dp(5), dp(12), dp(5))
            setBackgroundColor(0xEE873900.toInt())
            visibility = View.GONE
        }
    }

    private fun refreshAudioWarning() {
        val car = display?.let { it.displayId != Display.DEFAULT_DISPLAY } == true
        val missing = car && context.getSystemService(android.media.AudioManager::class.java)
            ?.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
            ?.none { it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP } == true
        audioWarning.visibility = if (missing) View.VISIBLE else View.GONE
    }

    private val hud = PhoneHud(context,uiScale)
    private val pages = LinearLayout(context).apply { orientation=HORIZONTAL }
    private val linkState = label("", 13f, muted)
    private val musicTitle = label("Яндекс Музыка", 23f).apply {
        typeface=Typeface.DEFAULT_BOLD
        maxLines=1
    }
    private val artist = label("", 16f, muted).apply { maxLines=1 }
    private val elapsed = label("", 13f, muted)
    private val durationLabel = label("", 13f, muted)
    private val timing = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(elapsed, LayoutParams(0, -2, 1f))
        addView(durationLabel.apply { gravity = Gravity.END }, LayoutParams(-2, -2))
    }
    private val artwork = ImageView(context)
    private fun button(icon:String, title:String, action:()->Unit) = ImageButton(context).apply {
        setImageDrawable(Lucide(icon,dp(30))); contentDescription=title; background=null
        setColorFilter(Color.WHITE); setOnClickListener { action() }
    }
    private val play = button("play","Играть") { mediaAction(1) }
    private val previous = button("skip-back","Назад") { mediaAction(0) }
    private val next = button("skip-forward","Далее") { mediaAction(2) }
    private val favorite = button("heart","Нравится") { runFavorite() }.apply {
        visibility=GONE
        scaleType=ImageView.ScaleType.FIT_CENTER
        setPadding(dp(13),dp(13),dp(13),dp(13))
    }
    private val shuffleButton=button("shuffle","Перемешать"){runPlaybackMode("shuffle")}.apply{visibility=GONE}
    private val repeatButton=button("repeat","Повтор"){runPlaybackMode("repeat")}.apply{visibility=GONE}
    private val playbackControls = LinearLayout(context).apply {
        gravity=Gravity.CENTER
        for(control in listOf(previous,next)){
            control.scaleType=ImageView.ScaleType.FIT_CENTER
            control.setPadding(dp(13),dp(13),dp(13),dp(13))
        }
        play.scaleType=ImageView.ScaleType.FIT_CENTER
        play.setPadding(dp(15),dp(15),dp(15),dp(15))
        addView(shuffleButton,LayoutParams(dp(42),dp(42)))
        addView(previous,LayoutParams(dp(52),dp(52)))
        addView(play,LayoutParams(dp(66),dp(66)).apply{marginStart=dp(12);marginEnd=dp(12)})
        addView(next,LayoutParams(dp(52),dp(52)))
        addView(repeatButton,LayoutParams(dp(42),dp(42)))

        addOnLayoutChangeListener { _,left,_,right,_,oldLeft,_,oldRight,_ ->
            if(right-left!=oldRight-oldLeft) sizePlaybackButtons()
        }
    }
    private val additionalButtons = LinearLayout(context).apply {
        gravity=Gravity.CENTER
    }
    private val additionalControls = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled=false
        isFillViewport=true
        visibility=GONE
        addView(additionalButtons,FrameLayout.LayoutParams(-2,-1))
    }
    private val queueHeading=label("Очередь треков",20f).apply {
        typeface=Typeface.DEFAULT_BOLD
        maxLines=1
    }
    private var queueExpanded=true
    private val queueToggle=button("list","Свернуть очередь"){queueExpanded=!queueExpanded;updateQueueVisibility()}.apply{
        visibility=GONE
        background=rounded(0x24ffffff,10)
    }
    private val libraryButton=button("list-music","Плейлисты"){showMediaLibrary()}.apply{
        visibility=GONE
        scaleType=ImageView.ScaleType.CENTER_INSIDE
        background=rounded(0x24ffffff,10)
    }
    private val waveButton=control("Моя волна"){startWave()}.apply{visibility=GONE}
    private val queueCount=label("",13f,muted).apply { maxLines=1 }
    private val queueRows=vertical().apply { gravity=Gravity.TOP }
    private val queueScroll=ScrollView(context).apply {
        isFillViewport=false
        isVerticalScrollBarEnabled=false
        addView(queueRows,FrameLayout.LayoutParams(-1,-2))
    }
    private val queuePanel=vertical().apply {
        gravity=Gravity.TOP
        visibility=GONE
        setPadding(dp(14),dp(12),dp(14),dp(8))
        background=rounded(0x66070c14,18)
        addView(LinearLayout(context).apply {
            gravity=Gravity.CENTER_VERTICAL
            addView(ImageView(context).apply {
                setImageDrawable(Lucide("list",dp(22)))
                setColorFilter(accent)
            },LayoutParams(dp(24),dp(24)).apply{marginEnd=dp(8)})
            addView(queueHeading,LayoutParams(0,-2,1f))
            addView(queueCount,LayoutParams(-2,-2))

        },LayoutParams(-1,-2))

        addView(queueScroll,LayoutParams(-1,0,1f).apply{topMargin=dp(12)})
    }
    private fun sizePlaybackButtons(){
        val available=playbackControls.width
        if(available<=0)return
        val hasFavorite=shuffleButton.visibility==VISIBLE || repeatButton.visibility==VISIBLE
        val desired=dp(if(hasFavorite)292 else 196).coerceAtLeast(1)
        val factor=minOf(1f,available.toFloat()/desired)
        fun size(view:ImageButton,diameter:Int,padding:Int,margin:Int){
            val target=(dp(diameter)*factor).toInt().coerceAtLeast(1)
            val gap=(dp(margin)*factor).toInt()
            val params=view.layoutParams as LayoutParams
            if(params.width!=target || params.height!=target || params.marginStart!=gap || params.marginEnd!=gap){
                params.width=target
                params.height=target
                params.marginStart=gap
                params.marginEnd=gap
                view.layoutParams=params
            }
            val inset=(dp(padding)*factor).toInt()
            view.setPadding(inset,inset,inset,inset)
        }
        size(previous,52,13,4)
        size(play,60,15,4)
        size(next,52,13,4)

        size(shuffleButton,44,10,4)
        size(repeatButton,44,10,4)
    }
    private fun playerButtonBackground(primary:Boolean):android.graphics.drawable.Drawable {
        val surface=GradientDrawable(GradientDrawable.Orientation.TL_BR,
            if(primary)intArrayOf(0xffd5efff.toInt(),0xff8acdf5.toInt())
            else intArrayOf(0x32ffffff,0x12ffffff)).apply{
            cornerRadius=dp(if(primary)24 else 18).toFloat()
            setStroke(dp(1).coerceAtLeast(1),if(primary)0xffd7efff.toInt() else 0x24ffffff)
        }
        val mask=rounded(Color.WHITE,if(primary)24 else 18)
        return android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(if(primary)0x44091a26 else 0x44ffffff),
            surface,mask
        )
    }

    private fun configurePlayerProgress(){
        fun track(color:Int)=rounded(color,4).apply{setSize(dp(1),dp(6))}
        val layers=android.graphics.drawable.LayerDrawable(arrayOf(
            track(0x40ffffff),
            android.graphics.drawable.ClipDrawable(track(accent),Gravity.START,
                android.graphics.drawable.ClipDrawable.HORIZONTAL)
        )).apply {
            setId(0,android.R.id.background)
            setId(1,android.R.id.progress)
            for(index in 0..1){
                setLayerHeight(index,dp(6))
                setLayerGravity(index,Gravity.CENTER_VERTICAL or Gravity.FILL_HORIZONTAL)
            }
        }
        progress.progressDrawable=layers
        progress.thumb=GradientDrawable().apply {
            shape=GradientDrawable.OVAL
            setColor(accent)
            setSize(dp(15),dp(15))
        }
        progress.thumbOffset=dp(7)
        progress.splitTrack=false
    }

    private data class MediaTrack(
        val token:android.media.session.MediaSession.Token,
        val id:String,
        val title:String,
        val artist:String,
        val duration:Long
    )
    private data class PendingSeek(val track:MediaTrack,val position:Long,val sentAt:Long)
    private var currentTrack:MediaTrack?=null
    private var draggingTrack:MediaTrack?=null
    private var pendingSeek:PendingSeek?=null
    private val progress=SeekBar(context).apply{
        max=1000
        thumbTintList=android.content.res.ColorStateList.valueOf(accent)
        progressTintList=android.content.res.ColorStateList.valueOf(accent)
        progressBackgroundTintList=android.content.res.ColorStateList.valueOf(0x66ffffff)
        contentDescription="Перемотка трека"
        isEnabled=false
        setPadding(dp(7),0,dp(7),0)
        setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
            override fun onStartTrackingTouch(bar:SeekBar){
                draggingTrack=currentTrack
                pendingSeek=null
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            override fun onProgressChanged(bar:SeekBar,value:Int,fromUser:Boolean){
                if(fromUser)draggingTrack?.let{elapsed.text=formatTime(it.duration*value/1000L)}
            }
            override fun onStopTrackingTouch(bar:SeekBar){
                val track=draggingTrack
                draggingTrack=null
                parent?.requestDisallowInterceptTouchEvent(false)
                val session=controller
                if(track!=null && track==currentTrack && session!=null && session.sessionToken==track.token &&
                    ((session.playbackState?.actions ?: 0L) and PlaybackState.ACTION_SEEK_TO)!=0L){
                    val position=(track.duration*bar.progress/1000L).coerceIn(0,track.duration)
                    runCatching{
                        session.transportControls.seekTo(position)
                        pendingSeek=PendingSeek(track,position,android.os.SystemClock.elapsedRealtime())
                        elapsed.text=formatTime(position)
                    }.onFailure{
                        android.util.Log.w("CarLinkMedia","Перемотка не выполнена",it)
                    }
                }
                refresh()
            }
        })
    }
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
    private fun menuWallpaper(index: Int = context.getSharedPreferences("appearance",0).getInt("wallpaper",0)): GradientDrawable {
        val colors = when (index) {
            1 -> intArrayOf(0xff201333.toInt(),0xff78477e.toInt(),0xff19233f.toInt())
            2 -> intArrayOf(0xff082931.toInt(),0xff167968.toInt(),0xff101d31.toInt())
            3 -> intArrayOf(0xff12151b.toInt(),0xff454e5c.toInt(),0xff131820.toInt())
            else -> intArrayOf(0xff101b37.toInt(),0xff246390.toInt(),0xff102338.toInt())
        }
        return GradientDrawable(GradientDrawable.Orientation.TL_BR,colors)
    }

    private var updateBackgroundSelection: () -> Unit = {}
    private var weatherTile: View? = null
    private val appGrid by lazy {
        LinearLayout(context).apply {
            orientation=VERTICAL
            visibility=GONE
            isClickable=true
            background=menuWallpaper()
            gravity=Gravity.CENTER
            setPadding(dp(16),dp(32),dp(16),dp(12))
            fun row():LinearLayout = LinearLayout(context).also { it.gravity=Gravity.CENTER; addView(it,LayoutParams(-1,0,1f)) }
            fun tile(parent:LinearLayout,icon:String,label:String,action:()->Unit):View{
                val cell=LinearLayout(context).apply {
                    orientation=VERTICAL
                    gravity=Gravity.CENTER
                    val glass=GradientDrawable(GradientDrawable.Orientation.TL_BR,intArrayOf(0x77283d54,0xaa091421.toInt())).apply{
                        cornerRadius=dp(24).toFloat()
                        setStroke(1,0x40ffffff)
                    }
                    background=android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x44ffffff),glass,null)
                    setOnClickListener { action() }
                    addView(ImageView(context).apply {
                        background=rounded(when(icon){
                            "map" -> 0x5547ce99
                            "music" -> 0x55bf82fa
                            "phone" -> 0x5538c9de
                            else -> 0x55629cff
                        },22)
                        setPadding(dp(13),dp(13),dp(13),dp(13))
                        setImageDrawable(Lucide(icon,dp(34)))
                        setColorFilter(Color.WHITE)
                    },LayoutParams(dp(60),dp(60)))
                    addView(TextView(context).apply {
                        text=label
                        typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
                        textSize=17f
                        gravity=Gravity.CENTER
                        setTextColor(Color.WHITE)
                    },LayoutParams(-1,-2).apply{topMargin=dp(8)})
                }
                parent.addView(cell,LayoutParams(0,-1,1f).apply{setMargins(dp(5),dp(5),dp(5),dp(5))})
                return cell
            }
            val top=row()
            tile(top,"columns-2","Разделение"){home()}
            tile(top,"map","Навигация"){showPage(1)}
            tile(top,"music","Музыка"){showPage(2)}
            val bottom=row()
            tile(bottom,"phone","Телефон"){toggleApps();launch(Intent(Intent.ACTION_DIAL))}
            weatherTile = tile(bottom,"cloud","Погода"){showPage(4)}.apply {
                visibility = if (context.getSharedPreferences("weather", Context.MODE_PRIVATE).getBoolean("enabled", true)) VISIBLE else GONE
            }
            tile(bottom,"settings","Настройки"){showPage(3)}
        }
    }

    private val tabs = mutableListOf<ImageButton>()
    private val musicCard = vertical()
    private val mediaConnection = YandexMediaConnection(context.applicationContext)
    private val mapCard = vertical()
    private var lastMapOwner = false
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

    private val telemetry by lazy {
        TextView(context).apply {
            gravity=Gravity.CENTER
            textSize=13f
            setTextColor(0xffc4deef.toInt())
            background=rounded(0xf2141e27.toInt(),12)
            isClickable=true
        }
    }
    private var sampleTime=0L
    private var sampleFrames=0L

    private var nextRamSample = 0L
    private var cachedRam = 0L
    private var nextHudSample = 0L
    private var lastGpsFix: Boolean? = null
    private var nextSessionScan = 0L
    private var activeMusic: MediaController? = null
    private var cachedMedia: MediaMetadata? = null
    private var mediaDirty = true
    private var stateDirty = true
    private var cachedPlayback: PlaybackState? = null
    private var queueDeadline = 0L
    private var queueItem: Long? = null
    private var queueActions: Long? = null
    private var artJob: java.util.concurrent.Future<*>? = null
    private var artRevision = 0L

    private fun renderCover(source: Bitmap?) {
        val revision = ++artRevision
        artJob?.cancel(true)
        artwork.setImageDrawable(null)
        musicCard.background = null
        if (source == null) return
        val limit = maxOf(artwork.width, artwork.height, dp(320)).coerceAtMost(1280)
        artJob = LauncherWorkers.submit {
            val result = runCatching {
                val ratio = minOf(1.0, limit.toDouble() / maxOf(source.width, source.height))
                val cover = if (ratio == 1.0) source else Bitmap.createScaledBitmap(
                    source, (source.width * ratio).toInt().coerceAtLeast(1),
                    (source.height * ratio).toInt().coerceAtLeast(1), true
                )
                cover to Bitmap.createScaledBitmap(cover, 8, 8, true)
            }.getOrNull()
            if (!Thread.currentThread().isInterrupted) post {
                if (revision == artRevision && isAttachedToWindow) {
                    artwork.setImageBitmap(result?.first ?: source)
                    result?.second?.let { small ->
                        musicCard.background = android.graphics.drawable.LayerDrawable(arrayOf<android.graphics.drawable.Drawable>(
                            android.graphics.drawable.BitmapDrawable(resources, small).apply { setFilterBitmap(true) },
                            GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x72070a12, 0xda080a14.toInt()))
                        ))
                    }
                }
            }
        } ?: run { artwork.setImageBitmap(source); null }
    }
    private val mediaObserver = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            HuTrace.note("Media state=${state?.state}")
            stateDirty = true
        }
        override fun onQueueChanged(queue: MutableList<android.media.session.MediaSession.QueueItem>?) {
            queueDeadline = 0L
        }
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            HuTrace.note("Media metadata changed")
            mediaDirty = true
        }
        override fun onSessionDestroyed() {
            nextSessionScan = 0L
            mediaDirty = true
        }
    }

    private fun updateTelemetry(){
        if(!telemetry.isShown)return
        val now=android.os.SystemClock.elapsedRealtime()
        val frames=hostCheck.receivedFrames()
        val elapsed=now-sampleTime
        val fps=if(sampleTime>0 && elapsed>0) ((frames-sampleFrames)*1000+elapsed/2)/elapsed else null
        sampleTime=now
        sampleFrames=frames
        if(telemetry.y+((telemetry.parent as? View)?.translationY ?: 0f)+telemetry.height<=0f)return
        if(now >= nextRamSample){
            cachedRam=android.os.Debug.getPss()/1024
            nextRamSample=now+5000L
        }
        val ram=cachedRam
        telemetry.showChanged("Навигация: ${fps ?: "—"} FPS    •    Экран: ${width} × ${height}    •    ОЗУ процесса: $ram МиБ")
    }

    private val hostCheck = MapsCheck(context)
    private val weatherPreferences = context.getSharedPreferences("weather", Context.MODE_PRIVATE)
    private var weatherSwitch: Switch? = null
    private val dockWeatherIcon = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        setColorFilter(accent)
    }
    private val dockTemperature = label("—", 18f, accent).apply {
        gravity = Gravity.CENTER
        setSingleLine()
        includeFontPadding = false
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val dockWeather = LinearLayout(context).apply {
        gravity = Gravity.CENTER
        orientation = HORIZONTAL
        addView(dockWeatherIcon, LayoutParams(dp(17), dp(17)))
        addView(dockTemperature, LayoutParams(-2, -2).apply { marginStart = dp(4) })
        contentDescription = "Открыть погоду"
        visibility = if (weatherPreferences.getBoolean("enabled", true)) VISIBLE else GONE
        setOnClickListener { showPage(4) }
    }
    private val weather by lazy { WeatherPanel(context, uiScale, ::updateWeatherUi) }

    private fun updateWeatherUi(allowed: Boolean, temperature: String, icon: String) {
        dockWeather.visibility = if (allowed) VISIBLE else GONE
        dockTemperature.text = temperature
        dockWeatherIcon.setImageDrawable(Lucide(icon, dp(18)))
        weatherTile?.visibility = if (allowed) VISIBLE else GONE
        weatherSwitch?.let { if (it.isChecked != allowed) it.isChecked = allowed }
        if (!allowed && dockPage == 4) showPage(0)
    }
    private val bannerQueue = java.util.ArrayDeque<NowPlayingService.Banner>()
    private var notificationTestSwitch: Switch? = null
    private var activeBanner: NowPlayingService.Banner? = null
    private val bannerApp = label("",13f,accent).apply { setSingleLine() }
    private val bannerTitle = label("",19f,ink).apply {
        typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
        setSingleLine()
        ellipsize=android.text.TextUtils.TruncateAt.END
    }
    private val bannerDetail = label("",16f,muted).apply {
        maxLines=2
        ellipsize=android.text.TextUtils.TruncateAt.END
    }
    private val bannerIcon = ImageView(context).apply { scaleType=ImageView.ScaleType.FIT_CENTER }
    private val bannerTimeout = Runnable { dismissNotificationBanner() }
    private val bannerListener: (NowPlayingService.Banner?)->Unit = { banner ->
        if (banner==null) clearNotificationBanners()
        else if (DisplayPanels.owner === this && notificationBannersEnabled() && isAttachedToWindow) {
            enqueueNotificationBanner(banner)
        }
    }
    private val bannerReplyButtons = LinearLayout(context).apply {
        gravity=Gravity.CENTER_VERTICAL
        visibility=GONE
        listOf("Хорошо","Ок","Еду","Отвечу позже").forEachIndexed{ index,answer ->
            addView(control(answer){
                val banner=activeBanner
                if(banner!=null && NowPlayingService.sendReply(context,banner,answer)) dismissNotificationBanner()
                else Toast.makeText(context,"Ответ недоступен",Toast.LENGTH_SHORT).show()
            }.apply{setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,17f*uiScale)}, LayoutParams(0,dp(45),1f).apply{if(index>0)marginStart=dp(6)})
        }
    }
    private val notificationBanner = object:LinearLayout(context){
        private var downX=0f
        private var downY=0f
        private var swiping=false
        override fun onInterceptTouchEvent(event:MotionEvent):Boolean {
            when(event.actionMasked){
                MotionEvent.ACTION_DOWN->{downX=event.rawX;downY=event.rawY;swiping=false}
                MotionEvent.ACTION_MOVE->{
                    val dx=event.rawX-downX
                    if(kotlin.math.abs(dx)>ViewConfiguration.get(context).scaledTouchSlop && kotlin.math.abs(dx)>kotlin.math.abs(event.rawY-downY)){
                        swiping=true
                        parent.requestDisallowInterceptTouchEvent(true)
                        animate().cancel()
                        return true
                    }
                }
            }
            return super.onInterceptTouchEvent(event)
        }
        override fun onTouchEvent(event:MotionEvent):Boolean {
            when(event.actionMasked){
                MotionEvent.ACTION_DOWN->{downX=event.rawX;downY=event.rawY;swiping=false;return true}
                MotionEvent.ACTION_MOVE->{
                    val dx=event.rawX-downX
                    if(swiping || (kotlin.math.abs(dx)>ViewConfiguration.get(context).scaledTouchSlop && kotlin.math.abs(dx)>kotlin.math.abs(event.rawY-downY))){
                        swiping=true
                        parent.requestDisallowInterceptTouchEvent(true)
                        translationX=dx
                        alpha=(1f-kotlin.math.abs(dx)/width.coerceAtLeast(1)).coerceAtLeast(0.35f)
                    }
                    return true
                }
                MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL->{
                    parent.requestDisallowInterceptTouchEvent(false)
                    if(event.actionMasked==MotionEvent.ACTION_UP && swiping && kotlin.math.abs(event.rawX-downX)>minOf(dp(80).toFloat(),width*0.25f))dismissNotificationBanner()
                    else animate().translationX(0f).alpha(1f).setDuration(150L).start()
                    swiping=false
                    return true
                }
            }
            return true
        }
    }.apply {
        orientation=VERTICAL
        gravity=Gravity.CENTER_VERTICAL
        visibility=GONE
        elevation=dp(12).toFloat()
        background=GradientDrawable().apply {
            setColor(0xff182530.toInt())
            cornerRadius=dp(18).toFloat()
            setStroke(dp(1).coerceAtLeast(1),0xff385268.toInt())
        }
        setPadding(dp(14),dp(11),dp(8),dp(11))
        isClickable=true
        addView(LinearLayout(context).apply{
            orientation=HORIZONTAL
            gravity=Gravity.CENTER_VERTICAL
            addView(bannerIcon,LayoutParams(dp(44),dp(44)).apply { marginEnd=dp(12) })
            addView(vertical().apply {
                gravity=Gravity.CENTER_VERTICAL
                addView(bannerApp,LayoutParams(-1,-2))
                addView(bannerTitle,LayoutParams(-1,-2).apply { topMargin=dp(3) })
                addView(bannerDetail,LayoutParams(-1,-2).apply { topMargin=dp(3) })
            },LayoutParams(0,-2,1f))
        },LayoutParams(-1,-2))
        addView(bannerReplyButtons,LayoutParams(-1,-2).apply{topMargin=dp(10)})
    }

    private fun notificationBannersEnabled() =
        context.getSharedPreferences("appearance",Context.MODE_PRIVATE).getBoolean("notification_banners",true)

    private fun deviceLocked() =
        context.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true

    private fun clearTestNotifications() {
        bannerQueue.removeIf { it.automaticTest }
        if(activeBanner?.automaticTest==true) dismissNotificationBanner()
    }

    private fun setNotificationTest(value:Boolean) {
        val allowed=value && notificationBannersEnabled() && LauncherTestNotifications.canPost(context)
        if(value && !allowed && notificationBannersEnabled()) launch(Intent(context,NotificationTestPermissionActivity::class.java))
        if(DisplayPanels.notificationTestEnabled!=allowed){
            DisplayPanels.notificationTestEnabled=allowed
            DisplayPanels.nextNotificationTestAt=0L
            if(!allowed)LauncherTestNotifications.cancelAutomatic(context)
            else if(!NowPlayingService.connected)Toast.makeText(context,"Разрешите CarLink доступ к уведомлениям для проверки баннеров",Toast.LENGTH_LONG).show()
        }
        refreshNotificationTest()
    }

    private fun refreshNotificationTest() {
        val enabled=notificationBannersEnabled()
        if(!enabled) {
            if(DisplayPanels.notificationTestEnabled)LauncherTestNotifications.cancelAutomatic(context)
            DisplayPanels.notificationTestEnabled=false
            DisplayPanels.nextNotificationTestAt=0L
        }
        val testing=DisplayPanels.notificationTestEnabled && enabled
        notificationTestSwitch?.let{ control ->
            control.isEnabled=enabled
            control.alpha=if(enabled)1f else 0.45f
            if(control.isChecked!=testing) control.isChecked=testing
        }
        if(!testing){
            clearTestNotifications()
            return
        }
        if(!isAttachedToWindow || DisplayPanels.owner!==this) return
        val now=android.os.SystemClock.elapsedRealtime()
        if(now<DisplayPanels.nextNotificationTestAt) return
        if(!LauncherTestNotifications.canPost(context)){
            setNotificationTest(false)
            return
        }
        DisplayPanels.nextNotificationTestAt=now+7000L
        // Real notifications always take priority over generated test banners.
        if(activeBanner!=null || bannerQueue.isNotEmpty()) return
        val sequence=DisplayPanels.notificationTestSequence++
        val samples=listOf(
            "Проверка отображения на экране автомобиля.",
            "Проверка быстрых ответов: выберите любой из четырёх вариантов.",
            "Пример длинного текста для проверки переноса строки и размеров баннера уведомления."
        )
        LauncherTestNotifications.post(context,samples[sequence.mod(samples.size)],sequence.mod(2)==1,true)
    }

    private fun notificationDuration(banner:NowPlayingService.Banner):Long {
        val prefs=context.getSharedPreferences("appearance",Context.MODE_PRIVATE)
        val seconds=if(banner.canReply) prefs.getInt("notification_reply_seconds",10) else prefs.getInt("notification_seconds",5)
        return seconds.coerceIn(2,30)*1000L
    }

    private fun sendCustomNotification(value:String,withReply:Boolean) {
        if(value.isBlank()){
            Toast.makeText(context,"Введите текст уведомления",Toast.LENGTH_SHORT).show()
            return
        }
        if(!LauncherTestNotifications.canPost(context)){
            launch(Intent(context,NotificationTestPermissionActivity::class.java))
            return
        }
        if(LauncherTestNotifications.post(context,value.trim().take(400),withReply,false)){
            if(!NowPlayingService.connected)Toast.makeText(context,"Уведомление отправлено. Разрешите CarLink доступ к уведомлениям.",Toast.LENGTH_LONG).show()
        }else Toast.makeText(context,"Не удалось отправить уведомление",Toast.LENGTH_SHORT).show()
    }

    private fun enqueueNotificationBanner(banner: NowPlayingService.Banner) {
        if (banner.secret && deviceLocked()) return
        if(banner.automaticTest && !DisplayPanels.notificationTestEnabled)return
        if (activeBanner?.key == banner.key) {
            showNotificationBanner(banner)
            return
        }
        bannerQueue.removeIf { it.key == banner.key }
        while(bannerQueue.size>=16) bannerQueue.removeFirst()
        bannerQueue.addLast(banner)
        if(activeBanner==null) showNextNotificationBanner()
    }

    private fun showNextNotificationBanner() {
        if (!isAttachedToWindow || DisplayPanels.owner !== this || !notificationBannersEnabled()) {
            clearNotificationBanners()
            return
        }
        val now=android.os.SystemClock.elapsedRealtime()
        while(bannerQueue.isNotEmpty()){
            val next=bannerQueue.removeFirst()
            if(now-next.createdAt>60_000L || (next.secret && deviceLocked())) continue
            showNotificationBanner(next)
            return
        }
    }

    private fun showNotificationBanner(banner: NowPlayingService.Banner) {
        activeBanner=banner
        bannerApp.text=banner.app
        bannerIcon.setImageDrawable(runCatching{context.packageManager.getApplicationIcon(banner.packageName)}
            .getOrElse{Lucide("bell",dp(32))})
        updateNotificationContent()
        if(activeBanner !== banner) return
        notificationBanner.animate().cancel()
        notificationBanner.alpha=0f
        notificationBanner.translationX=0f
        notificationBanner.translationY=-dp(12).toFloat()
        notificationBanner.visibility=VISIBLE
        notificationBanner.animate().alpha(1f).translationY(0f).setDuration(160L).start()
        removeCallbacks(bannerTimeout)
        postDelayed(bannerTimeout,notificationDuration(banner))
    }

    private fun updateNotificationContent() {
        val banner=activeBanner ?: return
        val locked=deviceLocked()
        if(locked && banner.secret){
            dismissNotificationBanner()
            return
        }
        val redact=locked && banner.sensitive
        val title=if(redact)"Новое уведомление" else banner.title
        val detail=if(redact)"Содержимое скрыто" else banner.detail
        bannerTitle.text=title
        bannerDetail.text=detail
        bannerDetail.visibility=if(detail.isBlank())GONE else VISIBLE
        bannerReplyButtons.visibility=if(banner.canReply && NowPlayingService.canSendReply(context,banner))VISIBLE else GONE
    }

    private fun dismissNotificationBanner() {
        removeCallbacks(bannerTimeout)
        notificationBanner.animate().cancel()
        notificationBanner.visibility=GONE
        activeBanner=null
        bannerReplyButtons.visibility=GONE
        notificationBanner.translationX=0f
        bannerApp.text=""
        bannerTitle.text=""
        bannerDetail.text=""
        bannerIcon.setImageDrawable(null)
        showNextNotificationBanner()
    }

    private fun clearNotificationBanners() {
        bannerQueue.clear()
        removeCallbacks(bannerTimeout)
        notificationBanner.animate().cancel()
        notificationBanner.visibility=GONE
        activeBanner=null
        bannerReplyButtons.visibility=GONE
        notificationBanner.translationX=0f
        bannerApp.text=""
        bannerTitle.text=""
        bannerDetail.text=""
        bannerIcon.setImageDrawable(null)
    }

    private val settings = vertical()
    private val body = LinearLayout(context)
    private val playerColumn = vertical().apply { gravity=Gravity.TOP }
    private val details = vertical()
    private val cover = FrameLayout(context)
    
    init {
        orientation=HORIZONTAL
        setBackgroundColor(0xff080b0f.toInt())
        setPadding(0,0,dp(5),dp(5))
        val dock=vertical().apply { gravity=Gravity.CENTER_HORIZONTAL }
        addView(dock,LayoutParams(dp(74),-1))
        dock.setPadding(0,dp(4),0,0)
        fun dockClock(pattern:String,size:Float,color:Int)=TextClock(context).apply{
            format12Hour=pattern
            format24Hour=pattern
            gravity=Gravity.CENTER
            setTextColor(color)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,size*uiScale)
            typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
            includeFontPadding=false
            setSingleLine()
        }
        dock.addView(vertical().apply{
            gravity=Gravity.CENTER
            background=rounded(0xff141e27.toInt(),16)
            setPadding(dp(2),dp(12),dp(2),dp(7))
            addView(dockClock("HH:mm",24f,ink).apply {
                setAutoSizeTextTypeUniformWithConfiguration(dp(18),dp(24),1,android.util.TypedValue.COMPLEX_UNIT_PX)
                fontFeatureSettings="tnum"
                contentDescription="Время. Открыть шторку"
                setOnClickListener{toggleShade()}
            },LayoutParams(-1,dp(30)))
            addView(dockWeather,LayoutParams(-1,dp(27)).apply{topMargin=dp(4)})
        },LayoutParams(-1,-2).apply{setMargins(dp(4),dp(2),dp(4),dp(2))})
        fun item(icon:String,name:String,action:()->Unit) {
            val b=button(icon,name,action)

            b.scaleType=ImageView.ScaleType.FIT_CENTER
            b.setPadding(dp(13),dp(13),dp(13),dp(13))
            tabs.add(b)
            dock.addView(FrameLayout(context).apply {
                addView(b,FrameLayout.LayoutParams(dp(62),dp(62),Gravity.CENTER))
            },LayoutParams(-1,0,1f))
        }
        item("columns-2","Разделение"){home()}
        item("map","Карты"){showPage(1)}
        item("music","Музыка"){showPage(2)}
        item("layout-grid","Приложения"){toggleApps()}
        addView(createShade(),LayoutParams(0,-1,1f))
        pages.addView(musicCard,LayoutParams(0,-1,32f))
        pages.addView(mapCard,LayoutParams(0,-1,68f))
        pages.addView(settings,LayoutParams(0,-1,1f))
        hud.onGpsClick {
            closeShade()
            if(mapCard.visibility!=VISIBLE)showPage(1)
            hostCheck.toggleLocationDetails()
        }
        hud.onCellClick {
            if(context.checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
                launch(Intent(context,Dashboard.SignalPermission::class.java))
            }else hud.showNetworkDetails()
        }
        settings.gravity=Gravity.TOP
        settings.setPadding(dp(14),dp(16),dp(14),dp(12))
        settings.addView(label("Настройки",26f).apply{
            typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
        })
        val settingsTabs = LinearLayout(context).apply { gravity=Gravity.CENTER_VERTICAL }
        val sections = mutableListOf<LinearLayout>()
        val tabButtons = mutableListOf<TextView>()
        settings.addView(android.widget.HorizontalScrollView(context).apply{
            isHorizontalScrollBarEnabled=true
            isFillViewport=true
            addView(settingsTabs,FrameLayout.LayoutParams(-2,-1))
        },LayoutParams(-1,dp(56)).apply{topMargin=dp(12)})
        val groups=LinearLayout(context).apply{isBaselineAligned=false}
        settings.addView(ScrollView(context).apply {
            isFillViewport=true
            isVerticalScrollBarEnabled=false
            addView(groups,FrameLayout.LayoutParams(-1,-2))
        },LayoutParams(-1,0,1f).apply{topMargin=dp(8)})
        fun selectSettingsTab(selected:Int) {
            sections.forEachIndexed { index, section -> section.visibility=if(index==selected)VISIBLE else GONE }
            tabButtons.forEachIndexed { index, tab ->
                tab.background=rounded(if(index==selected)0xff2b455b.toInt() else 0xff171f26.toInt(),12)
                tab.setTextColor(if(index==selected)accent else muted)
                tab.isSelected=index==selected
            }
        }
        fun section(title:String):LinearLayout{
            val index=sections.size
            val column=vertical().apply{
                gravity=Gravity.TOP
                setPadding(dp(12),dp(8),dp(12),dp(8))
                background=rounded(0xff171f26.toInt(),18)
            }
            sections.add(column)
            groups.addView(column,LayoutParams(0,-2,1f))
            val tab=control(title){selectSettingsTab(index)}.apply {
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,19f*uiScale)
                typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
            }
            tabButtons.add(tab)
            tab.setSingleLine(true)
            tab.setPadding(dp(16),0,dp(16),0)
            tab.minimumWidth=dp(112)
            settingsTabs.addView(tab,LayoutParams(-2,-1).apply{if(index>0)marginStart=dp(6)})
            selectSettingsTab(0)
            return column
        }
        fun styleSettingRow(row:TextView,glyph:String) {
            row.gravity=Gravity.START or Gravity.CENTER_VERTICAL
            row.setPadding(dp(18),dp(10),dp(18),dp(10))
            row.minimumHeight=0
            row.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,20f*uiScale)
            row.typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
            row.setTextColor(ink)
            row.includeFontPadding=false
            row.maxLines=2
            row.ellipsize=android.text.TextUtils.TruncateAt.END
            val icon=Lucide(glyph,dp(27)).apply{
                colorFilter=PorterDuffColorFilter(accent,PorterDuff.Mode.SRC_IN)
            }
            row.setCompoundDrawablesWithIntrinsicBounds(icon,null,null,null)
            row.compoundDrawablePadding=dp(15)
            row.background=android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x33abe0ff),
                rounded(0xff26333e.toInt(),14),null
            )
        }
        fun option(column:LinearLayout,title:String,glyph:String,action:()->Unit):TextView{
            val row=control(title,action)
            styleSettingRow(row,glyph)
            column.addView(row,LayoutParams(-1,dp(64)).apply{topMargin=dp(7)})
            return row
        }
        fun settingSwitch(column:LinearLayout,title:String,glyph:String,checked:Boolean,onChange:(Boolean)->Unit):Switch{
            val row=Switch(context).apply {
                text=title
                isChecked=checked
                setOnCheckedChangeListener { _, value -> onChange(value) }
            }
            styleSettingRow(row,glyph)
            row.switchPadding=dp(12)
            column.addView(row,LayoutParams(-1,dp(64)).apply{topMargin=dp(7)})
            return row
        }
        val appearance=section("Оформление")
        val prefsUi=context.getSharedPreferences("appearance",0)
        weatherSwitch=settingSwitch(appearance,"Погода","cloud",weatherPreferences.getBoolean("enabled",true)){ checked ->
            if(weatherPreferences.getBoolean("enabled",true)!=checked)
                weatherPreferences.edit().putBoolean("enabled",checked).apply()
        }
        settingSwitch(appearance,"Производительность","gauge",prefsUi.getBoolean("metrics",true)){ enabled ->
            prefsUi.edit().putBoolean("metrics",enabled).apply()
            telemetry.visibility=if(enabled) VISIBLE else GONE
            sampleTime=0L
        }
        val backgroundNames=listOf("Синий","Фиолетовый","Бирюзовый","Графит")
        val backgroundOptions=vertical().apply{
            gravity=Gravity.TOP
            visibility=GONE
            setPadding(dp(10),dp(10),dp(10),dp(10))
            background=rounded(0xff101820.toInt(),14)
        }
        val backgroundOption=option(appearance,"Фон меню","palette"){
            backgroundOptions.visibility=if(backgroundOptions.visibility==VISIBLE)GONE else VISIBLE
            updateBackgroundSelection()
        }
        appearance.addView(backgroundOptions,LayoutParams(-1,-2).apply{topMargin=dp(7)})
        val swatches=LinearLayout(context).apply{gravity=Gravity.CENTER_VERTICAL}
        backgroundOptions.addView(swatches,LayoutParams(-1,dp(70)))
        val presets=backgroundNames.mapIndexed{ index,name ->
            val swatch=label(name,18f).apply {
                gravity=Gravity.CENTER
                typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
                isFocusable=true
                contentDescription="Фон меню: "+name
                setOnClickListener {
                    if(MenuBackgroundStore.selectPreset(context,index)){
                        refreshMenuBackground()
                        backgroundOptions.visibility=GONE
                        updateBackgroundSelection()
                    }else Toast.makeText(context,"Не удалось удалить прежний фон",Toast.LENGTH_SHORT).show()
                }
            }
            swatches.addView(swatch,LayoutParams(0,-1,1f).apply{if(index>0)marginStart=dp(7)})
            swatch
        }
        val photoOption=option(backgroundOptions,"Выбрать своё фото","image"){
            launch(Intent(context,MenuPhotoActivity::class.java))
        }
        updateBackgroundSelection={
            val photo=prefsUi.getString("photo","").orEmpty().isNotEmpty()
            val index=prefsUi.getInt("wallpaper",0).coerceIn(0,backgroundNames.lastIndex)
            backgroundOption.text="Фон меню · "+if(photo)"Своё фото" else backgroundNames[index]
            val arrow=Lucide(if(backgroundOptions.visibility==VISIBLE)"chevron-up" else "chevron-down",dp(25)).apply{
                colorFilter=PorterDuffColorFilter(accent,PorterDuff.Mode.SRC_IN)
            }
            backgroundOption.setCompoundDrawablesWithIntrinsicBounds(backgroundOption.compoundDrawables[0],null,arrow,null)
            presets.forEachIndexed{ position,swatch ->
                val selected=!photo && index==position
                swatch.background=menuWallpaper(position).apply{
                    cornerRadius=dp(12).toFloat()
                    setStroke(dp(if(selected)3 else 1),if(selected)accent else 0xff405365.toInt())
                }
                swatch.isSelected=selected
            }
            photoOption.isSelected=photo
            photoOption.text=if(photo)"Заменить своё фото" else "Выбрать своё фото"
        }
        updateBackgroundSelection()
        val connections=section("Подключение")
        option(connections,"В меню подключения","chevron-left"){
            closeShade()
            val preview=context as? CarPreviewActivity
            if(preview!=null)preview.finish()
            else launch(Intent(context,Dashboard::class.java).addFlags(
                Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        option(connections,"Wi-Fi Direct","wifi"){launch(Intent(context,WifiLinkActivity::class.java))}
        connections.addView(linkState,LayoutParams(-1,-2).apply{topMargin=dp(8)})
        val navigation=section("Навигация")
        val navigationPrefs=context.getSharedPreferences("navigation",0)
        val navigatorRows=vertical()
        navigation.addView(navigatorRows)
        fun refreshNavigators(){
            navigatorRows.removeAllViews()
            val intent=Intent("androidx.car.app.CarAppService").addCategory("androidx.car.app.category.NAVIGATION")
            val services=context.packageManager.queryIntentServices(intent,0).map{it.serviceInfo}
                .filter{it.exported && it.enabled}.distinctBy{it.packageName to it.name}
                .sortedBy{it.packageName}
            val selectedPackage=Dashboard.mapPackage(context)
            val selectedService=navigationPrefs.getString("service","ru.dublgis.car.CarService")
            if(services.isEmpty())navigatorRows.addView(label("Автомобильные навигаторы не найдены",20f))
            services.forEach{service->
                val name=context.packageManager.getApplicationLabel(service.applicationInfo).toString()
                val selected=service.packageName==selectedPackage && service.name==selectedService
                option(navigatorRows,(if(selected)"✓ " else "")+name,"map"){
                    navigationPrefs.edit().putString("package",service.packageName).putString("service",service.name).apply()
                    refreshNavigators()
                    closeShade()
                    if(hostCheck.panel.isAttachedToWindow)hostCheck.start()
                }
            }
        }
        option(navigation,"Обновить список","refresh-cw"){refreshNavigators()}
        refreshNavigators()
        navigation.addView(label("Совместимость проверяется при подключении к сервису",18f))
        val rendererPermission="android.car.permission.TEMPLATE_RENDERER"
        val rendererStatus=if(context.checkSelfPermission(rendererPermission)==android.content.pm.PackageManager.PERMISSION_GRANTED)
            "Разрешение TEMPLATE_RENDERER предоставлено"
        else if(runCatching{context.packageManager.getPermissionInfo(rendererPermission,0)}.isSuccess)
            "Разрешение TEMPLATE_RENDERER не предоставлено"
        else "Разрешение TEMPLATE_RENDERER отсутствует в системе"
        navigation.addView(label(rendererStatus,18f))
        val notifications=section("Уведомления")
        settingSwitch(notifications,"Уведомления","bell",notificationBannersEnabled()){ enabled ->
            prefsUi.edit().putBoolean("notification_banners",enabled).apply()
            if(!enabled){
                clearNotificationBanners()
                setNotificationTest(false)
            }else refreshNotificationTest()
        }
        val tests = section("Тесты")
        notificationTestSwitch=settingSwitch(tests,"Системный тест · 7 с","bell",DisplayPanels.notificationTestEnabled){ enabled ->
            setNotificationTest(enabled)
        }.apply {
            isEnabled=notificationBannersEnabled()
            alpha=if(isEnabled)1f else 0.45f
        }
        fun durationSetting(title:String,key:String,initial:Int) {
            val value=label(prefsUi.getInt(key,initial).coerceIn(2,30).toString()+" с",20f).apply{gravity=Gravity.CENTER}
            val line=LinearLayout(context).apply{
                gravity=Gravity.CENTER_VERTICAL
                setPadding(dp(16),dp(7),dp(7),dp(7))
                background=rounded(0xff26333e.toInt(),14)
                addView(label(title,20f),LayoutParams(0,-2,1f))
                fun adjust(delta:Int) {
                    val updated=(prefsUi.getInt(key,initial).coerceIn(2,30)+delta).coerceIn(2,30)
                    prefsUi.edit().putInt(key,updated).apply()
                    value.text=updated.toString()+" с"
                }
                addView(button("minus","Уменьшить "+title){adjust(-1)}.apply{
                    setPadding(dp(9),dp(9),dp(9),dp(9))
                    background=rounded(0xff344653.toInt(),12)
                },LayoutParams(dp(48),dp(48)))
                addView(value,LayoutParams(dp(66),-2))
                addView(button("plus","Увеличить "+title){adjust(1)}.apply{
                    setPadding(dp(9),dp(9),dp(9),dp(9))
                    background=rounded(0xff344653.toInt(),12)
                },LayoutParams(dp(48),dp(48)))
            }
            notifications.addView(line,LayoutParams(-1,dp(64)).apply{topMargin=dp(7)})
        }
        durationSetting("Все уведомления","notification_seconds",5)
        durationSetting("Уведомления с ответом","notification_reply_seconds",10)
        val custom=vertical().apply{
            gravity=Gravity.TOP
            visibility=GONE
            setPadding(dp(10),dp(10),dp(10),dp(10))
            background=rounded(0xff101820.toInt(),14)
        }
        option(notifications,"Кастомное уведомление","bell"){
            custom.visibility=if(custom.visibility==VISIBLE)GONE else VISIBLE
        }
        notifications.addView(custom,LayoutParams(-1,-2).apply{topMargin=dp(7)})
        val customText=EditText(context).apply{
            hint="Текст уведомления"
            setTextColor(ink)
            setHintTextColor(muted)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,20f*uiScale)
            setPadding(dp(12),dp(9),dp(12),dp(9))
            background=rounded(0xff26333e.toInt(),12)
            inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            maxLines=3
            filters=arrayOf(android.text.InputFilter.LengthFilter(400))
        }
        custom.addView(customText,LayoutParams(-1,dp(80)))
        val sendButtons=LinearLayout(context).apply{
            gravity=Gravity.CENTER_VERTICAL
            addView(control("Обычное"){sendCustomNotification(customText.text.toString(),false)}.apply{
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,19f*uiScale)
            },LayoutParams(0,dp(52),1f))
            addView(control("С ответом"){sendCustomNotification(customText.text.toString(),true)}.apply{
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,19f*uiScale)
            },LayoutParams(0,dp(52),1f).apply{marginStart=dp(8)})
        }
        custom.addView(sendButtons,LayoutParams(-1,-2).apply{topMargin=dp(8)})
        val sound = section("Звук")
        val audioPrefs = context.getSharedPreferences("wireless", 0)
        fun bindAudioSettings() {
            sound.removeAllViews()
            val experiments = vertical()
            tests.addView(experiments)
            fun huSwitch(key: String, title: String, initial: Boolean = false) {
                settingSwitch(experiments, title, "settings", audioPrefs.getBoolean(key, initial)) { enabled ->
                    audioPrefs.edit().putBoolean(key, enabled).apply()
                    HuTrace.note("CONFIG $key=$enabled")
                    if (key == "huDisplay" && enabled) LinkProbe.display()
                }
            }
            huSwitch("huDisplay", "Экран · отправлять размеры при подключении Wi-Fi")
            huSwitch("huMic", "Микрофон ГУ · показать поддержку")
            huSwitch("huCalls", "Звонки Bluetooth · показать поддержку")
            huSwitch("huReverse", "Задняя передача · показывать сигнал ГУ")
            huSwitch("huNight", "Ночной режим · затемнять интерфейс по сигналу ГУ")
            huSwitch("huWheel", "Кнопки мультимедиа через CarbitLink", true)
            val info = label("", 17f)
            experiments.addView(info)
            val poll = object : Runnable {
                override fun run() {
                    if (!info.isAttachedToWindow) return
                    if (info.isShown) {
                        fun value(v: Boolean?) = when(v) { true -> "да"; false -> "нет"; null -> "нет данных" }
                        val lines = mutableListOf<String>()
                        if (audioPrefs.getBoolean("huMic",false)) lines.add("Микрофон: " + value(LinkProbe.mic))
                        if (audioPrefs.getBoolean("huCalls",false)) lines.add("Звонки: " + value(LinkProbe.calls))
                        if (audioPrefs.getBoolean("huReverse",false)) lines.add("Задний ход: " + value(LinkProbe.reverse))
                        if (audioPrefs.getBoolean("huNight",false)) lines.add("Ночь: " + value(LinkProbe.night))
                        if (audioPrefs.getBoolean("huWheel",true)) lines.add("Код кнопки: " + (LinkProbe.wheelKey.takeIf { it != 0 } ?: "—"))
                        info.text = lines.joinToString("\n")
                    }
                    info.postDelayed(this, 1000)
                }
            }
            info.addOnAttachStateChangeListener(object : android.view.View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: android.view.View) { v.post(poll) }
                override fun onViewDetachedFromWindow(v: android.view.View) { v.removeCallbacks(poll) }
            })
            if (info.isAttachedToWindow) info.post(poll)
            val playerBox = vertical()
            settingSwitch(experiments, "Тестовый плеер", "settings", false) { enabled ->
                playerBox.removeAllViews()
                if (enabled) TestPlayer(playerBox)
            }
            experiments.addView(playerBox)
            option(experiments, "Диагностика ГУ · запись и экспорт", "settings") {
                launch(Intent(context, HuDiagnostics::class.java))
            }
            option(experiments, "CarbitLink · проверка звука и экрана", "settings") {
                launch(Intent(context, LinkLab::class.java))
            }
            val pxcRows = mutableMapOf<String, Switch>()
            fun refreshPxc() {
                val wifi = audioPrefs.getInt("audioRoute", 0) == 2
                val master = audioPrefs.getBoolean("pxcExperiment", false)
                pxcRows.forEach { (key, row) ->
                    val enabled = wifi && (key == "pxcExperiment" || master)
                    row.isEnabled = enabled
                    row.alpha = if (enabled) 1f else 0.45f
                    if (!enabled && row.isChecked) row.isChecked = false
                }
            }
            fun toggle(key: String, title: String, initial: Boolean) {
                val control = settingSwitch(if (key.startsWith("pxc")) experiments else sound, title, "settings", audioPrefs.getBoolean(key, initial)) {
                    audioPrefs.edit().putBoolean(key, it).apply()
                    HuTrace.note("CONFIG $key=$it")
                    if (key == "pxcExperiment") refreshPxc()
                }
                if (key.startsWith("pxc")) pxcRows[key] = control
            }
            fun choice(key: String, title: String, values: List<Int>, initial: Int, unit: String) {
                var index = values.indexOf(audioPrefs.getInt(key, initial))
                if (index < 0) index = values.indexOf(initial)
                fun caption() = "$title: ${values[index]} $unit"
                lateinit var row: TextView
                fun change(step: Int) {
                    index = (index + step + values.size) % values.size
                    audioPrefs.edit().putInt(key, values[index]).apply()
                    row.text = caption()
                }
                row = option(sound, caption(), "settings") { change(1) }
                row.setOnLongClickListener { change(-1); true }
            }
            val indicator = android.widget.TextView(context).apply {
                setTextColor(android.graphics.Color.WHITE)
                textSize = 15f
                setPadding(16, 12, 16, 12)
            }
            sound.addView(indicator)
            val manager = context.getSystemService(android.media.AudioManager::class.java)
            val refresh = object : Runnable {
                override fun run() {
                    if (!indicator.isAttachedToWindow) return
                    if (indicator.isShown) {
                        val source = LinkProbe.pcmSource
                        val sending = source != null && source === LinkProbe.channel &&
                            android.os.SystemClock.elapsedRealtime() - LinkProbe.lastPcm in 0L..1000L
                        val wifi = if (sending) "Wi-Fi: отправка PCM" else LinkProbe.pcmStatus
                        val bt = runCatching {
                            if (manager.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).any {
                                it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                            }) "A2DP доступен" else "A2DP недоступен"
                        }.getOrDefault("A2DP неизвестен")
                        val label = "$wifi  ·  $bt"
                        if (indicator.text.toString() != label) indicator.text = label
                    }
                    indicator.postDelayed(this, 1000L)
                }
            }
            indicator.addOnAttachStateChangeListener(object : android.view.View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: android.view.View) { v.post(refresh) }
                override fun onViewDetachedFromWindow(v: android.view.View) { v.removeCallbacks(refresh) }
            })
            if (indicator.isAttachedToWindow) indicator.post(refresh)
            val modes = listOf("Обычный", "Bluetooth · остановить Wi-Fi Audio", "Wi-Fi · запросить захват на телефоне")
            val rows = mutableListOf<TextView>()
            fun selectRoute(mode: Int) {
                audioPrefs.edit().putInt("audioRoute", mode).apply()
                refreshPxc()
                HuTrace.note("CONFIG audioRoute=$mode")
                rows.forEachIndexed { index, row ->
                    row.text = (if (mode == index) "✓ " else "") + modes[index]
                }
                val app = context.applicationContext
                if (mode == 1) app.stopService(android.content.Intent(app, WifiAudio::class.java))
                if (mode == 2) runCatching {
                    val request = android.content.Intent(app, LinkLab::class.java)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        .putExtra("requestWifiAudio", true)
                    app.startActivity(request, android.app.ActivityOptions.makeBasic()
                        .setLaunchDisplayId(android.view.Display.DEFAULT_DISPLAY).toBundle())
                }.onFailure { HuTrace.note("Откройте Wi-Fi Audio на телефоне") }
            }
            modes.forEachIndexed { index, title ->
                val selected = audioPrefs.getInt("audioRoute", 0) == index
                rows.add(option(sound, (if (selected) "✓ " else "") + title, "settings") {
                    selectRoute(index)
                })
            }
            toggle("pxcExperiment", "Эксперимент 0x10021 · только режим Wi-Fi, после переподключения", false)
            toggle("pxcMusic", "Запрашивать MUSIC по Wi-Fi", false)
            toggle("pxcNoBt", "Запрашивать отключение автоперехода на Bluetooth", false)
            refreshPxc()
            toggle("wifiAudioPriority", "Ускорять восстановление после изменения Bluetooth", false)
            toggle("pcmMute", "Обнулять системную громкость медиа при запуске Wi-Fi Audio", true)
            choice("pcmPrime", "Буфер со следующего запуска", listOf(40,60,80,100),60,"мс")
            choice("pcmCache", "Кэш ГУ при запуске · cacheTime", listOf(100,200,300,500,750,1000),500,"")
            choice("pcmRetries", "Попытки восстановления · 0 = выкл.", (0..5).toList(),3,"")
            choice("pcmDelay", "Начальная задержка между повторами", listOf(250,500,1000,1500,2000),1000,"мс")
            choice("pcmWindow", "Ускоренное восстановление после Bluetooth", listOf(2,5,10,15),5,"с")
            val keys = listOf("pxcExperiment","pxcMusic","pxcNoBt","audioRoute","wifiAudioPriority","pcmMute","pcmPrime","pcmCache","pcmRetries","pcmDelay","pcmWindow")
            option(sound, "Удерживайте для сброса настроек звука", "settings") {}.setOnLongClickListener {
                val editor = audioPrefs.edit()
                keys.forEach { editor.remove(it) }
                editor.apply()
                sound.post { tests.removeView(experiments); bindAudioSettings() }
                true
            }
        }
        bindAudioSettings()
        val permissions=section("Разрешения")
        fun appSettings(pkg:String){
            launch(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,android.net.Uri.parse("package:"+pkg)))
        }
        option(permissions,"Сотовая сеть","signal"){
            if(context.checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
                launch(Intent(context,Dashboard.SignalPermission::class.java))
            else hud.showNetworkDetails()
        }
        option(permissions,"CarLink","settings"){appSettings(context.packageName)}
        option(permissions,"Навигация","locate-fixed"){appSettings(Dashboard.mapPackage(context))}
        option(permissions,"Доступ к уведомлениям","list"){launch(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))}

        for(card in listOf(mapCard,musicCard)){
            card.clipToOutline=true
            card.outlineProvider=object:ViewOutlineProvider(){
                override fun getOutline(v:View,o:Outline){o.setRoundRect(0,0,v.width,v.height,dp(17).toFloat())}
            }
        }
        musicCard.setPadding(dp(15),dp(12),dp(15),dp(12))
        body.gravity=Gravity.CENTER
        body.addView(playerColumn)
        body.addView(queuePanel)
        playerColumn.addView(cover,LayoutParams(-1,0,1f))
        playerColumn.addView(details,LayoutParams(-1,-2).apply{topMargin=dp(6)})
        cover.addView(artwork,FrameLayout.LayoutParams(1,1,Gravity.CENTER))
        cover.addView(favorite,FrameLayout.LayoutParams(dp(42),dp(42),Gravity.TOP or Gravity.END))
        cover.addOnLayoutChangeListener { v,_,_,_,_,_,_,_,_ ->
            val size=minOf(v.width,v.height)
            if(size>0 && artwork.layoutParams.width!=size) artwork.layoutParams=FrameLayout.LayoutParams(size,size,Gravity.CENTER)
            if(size>0){
                val params=favorite.layoutParams as FrameLayout.LayoutParams
                val top=(v.height-size)/2+dp(8)
                val end=(v.width-size)/2+dp(8)
                if(params.topMargin!=top || params.marginEnd!=end){
                    params.topMargin=top;params.marginEnd=end;favorite.layoutParams=params
                }
            }
        }
        details.addView(musicTitle); details.addView(artist)
        showPage(0)
    }
    private fun createShade():FrameLayout{
        val travel=dp(98).toFloat()
        telemetry.visibility=if(context.getSharedPreferences("appearance",0).getBoolean("metrics",true)) VISIBLE else GONE
        val edgeHeight=dp(22)
        val shade=LinearLayout(context).apply{
            orientation=VERTICAL
            translationY=-travel
            elevation=0f
        }
        val bar=LinearLayout(context).apply{
            gravity=Gravity.CENTER_VERTICAL
            background=rounded(0xff141e27.toInt(),dp(16))
            setPadding(dp(6),0,dp(8),0)
            isClickable=true
        }
        hud.setBackgroundColor(Color.TRANSPARENT)
        bar.addView(hud,LayoutParams(0,-1,1f))
        shade.gravity=Gravity.BOTTOM
        shade.addView(bar,LayoutParams(-1,dp(64)))
        shade.addView(telemetry,LayoutParams(-1,dp(34)))
        var expanded=false
        fun settle(open:Boolean){
            expanded=open
            shade.animate().cancel()
            shade.animate().translationY(if(open)0f else -travel).setDuration(170).start()
        }
        closeShade={settle(false)}
        toggleShade={settle(!expanded)}
        val slop=ViewConfiguration.get(context).scaledTouchSlop
        return object:FrameLayout(context){
            private var down=0f
            private var origin=0f
            private var tracking=false
            private var dragging=false
            override fun onInterceptTouchEvent(event:MotionEvent):Boolean{
                when(event.actionMasked){
                    MotionEvent.ACTION_DOWN->{
                        down=event.y
                        origin=shade.translationY
                        dragging=false
                        tracking=down<=if(expanded)travel else edgeHeight.toFloat()
                        if(expanded && !tracking){
                            settle(false)
                            return true
                        }
                    }
                    MotionEvent.ACTION_MOVE->if(tracking && kotlin.math.abs(event.y-down)>slop){
                        shade.animate().cancel()
                        dragging=true
                        return true
                    }
                }
                return false
            }
            override fun dispatchTouchEvent(event:MotionEvent):Boolean{
                if(event.actionMasked==MotionEvent.ACTION_MOVE && tracking && !dragging &&
                    kotlin.math.abs(event.y-down)>slop)requestDisallowInterceptTouchEvent(false)
                return super.dispatchTouchEvent(event)
            }
            override fun onTouchEvent(event:MotionEvent):Boolean{
                if(dragging)when(event.actionMasked){
                    MotionEvent.ACTION_MOVE->shade.translationY=(origin+event.y-down).coerceIn(-travel,0f)
                    MotionEvent.ACTION_UP->settle(origin+event.y-down > -travel/2)
                    MotionEvent.ACTION_CANCEL->settle(expanded)
                }
                return true
            }
        }.apply{
            addView(pages,FrameLayout.LayoutParams(-1,-1))
            addView(appGrid,FrameLayout.LayoutParams(-1,-1))
            addView(audioWarning, FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin=dp(8) })
            addView(shade,FrameLayout.LayoutParams(-1,travel.toInt()))
            addView(notificationBanner,FrameLayout.LayoutParams(-1,-2,Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                setMargins(dp(10),dp(8),dp(10),0)
            })
        }
    }
    private var dockPage = 0

    private fun updateDock(){
        val selected = if (appGrid.visibility == VISIBLE) tabs.lastIndex else if (dockPage in 0..2) dockPage else -1
        tabs.forEachIndexed { index, button ->
            button.isSelected = index == selected
            button.background = if (button.isSelected) rounded(0xff273542.toInt(),31) else null
        }
    }

    private fun toggleApps(){
        closeShade()
        val open=appGrid.visibility!=VISIBLE
        appGrid.visibility=if(open) VISIBLE else GONE
        updateDock()
    }

    fun home(){showPage(0);refresh()}
    private fun showPage(value:Int){
        if(value==4 && !weatherPreferences.getBoolean("enabled",true)) return
        appGrid.visibility=GONE
        closeShade()
        
        val wide=value==2
        settings.visibility=if(value==3) VISIBLE else GONE
        musicCard.visibility=if(value==0 || wide) VISIBLE else GONE
        if(value==4 && weather.parent==null)pages.addView(weather,LayoutParams(0,-1,1f))
        if(pages.childCount>3)weather.visibility=if(value==4)VISIBLE else GONE
        if(value==4)weather.onShown()
        mapCard.visibility=if(value>=3 || wide) GONE else VISIBLE
        musicCard.layoutParams=LayoutParams(0,-1,if(wide)68f else 32f).apply{marginEnd=if(wide) 0 else dp(5)}
        mapCard.layoutParams=LayoutParams(0,-1,if(wide)32f else 68f)
        body.orientation=HORIZONTAL
        body.gravity=Gravity.TOP
        playerColumn.layoutParams=LayoutParams(0,-1,if(wide)0.51f else 1f)
        queuePanel.layoutParams=LayoutParams(0,-1,0.49f).apply{marginStart=dp(18)}
        updateQueueVisibility(value)
        for(t in listOf(musicTitle,artist)) t.gravity=Gravity.CENTER
        dockPage = value
        updateDock()
        refreshAdditionalMedia(controller,controller?.playbackState)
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

    private fun appIcon(pkg: String): ImageView = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        runCatching { setImageDrawable(context.packageManager.getApplicationIcon(pkg)) }
    }

    private fun updatePanels() {
        val owner = DisplayPanels.owner === this
        val changed = owner != lastMapOwner
        lastMapOwner = owner
        if (changed || mapCard.childCount==0) {
            mapCard.removeAllViews()
            if(owner) mapCard.addView(hostCheck.panel,LayoutParams(-1,-1))
            else mapCard.addView(label("Навигация · экран автомобиля",18f))
        }
        if (!playerBuilt) {
            playerBuilt = true
            play.background=playerButtonBackground(true)
            play.setColorFilter(0xff091822.toInt())
            previous.background=playerButtonBackground(false)
            next.background=playerButtonBackground(false)
            favorite.background=playerButtonBackground(false)
            configurePlayerProgress()
            val mediaRow = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            mediaRow.addView(appIcon(MusicAccess.MUSIC), LayoutParams(dp(32), dp(32)))
            mediaRow.addView(label("Яндекс Музыка", 15f, muted), LayoutParams(-2, -2).apply { marginStart = dp(8) })
            mediaRow.addView(View(context),LayoutParams(0,1,1f))
            mediaRow.addView(waveButton,LayoutParams(dp(110),dp(40)).apply{marginEnd=dp(8)})
            mediaRow.addView(libraryButton,LayoutParams(dp(56),dp(48)).apply{marginEnd=dp(8)})
            mediaRow.addView(queueToggle,LayoutParams(dp(42),dp(40)))
            musicCard.addView(mediaRow)
            artwork.scaleType = ImageView.ScaleType.FIT_CENTER
            artwork.clipToOutline = true
            artwork.background = rounded(Color.TRANSPARENT,14)
            artwork.outlineProvider=object:ViewOutlineProvider(){
                override fun getOutline(v:View,o:Outline){o.setRoundRect(0,0,v.width,v.height,dp(14).toFloat())}
            }
            musicCard.addView(body,LayoutParams(-1,0,1f).apply{topMargin=dp(8)})
            playerColumn.addView(progress, LayoutParams(-1, dp(30)).apply { topMargin = dp(4) })
            playerColumn.addView(timing, LayoutParams(-1, -2))
            playerColumn.addView(mediaPermission, LayoutParams(-1, dp(44)).apply { topMargin = dp(6) })
            playerColumn.addView(playbackControls, LayoutParams(-1, dp(68)).apply { topMargin = dp(6) })
            playerColumn.addView(additionalControls,LayoutParams(-1,dp(43)).apply{topMargin=dp(6)})
        }
    }

    private var photoJob: java.util.concurrent.Future<*>? = null
    private var loadedPhoto: String? = null
    private var loadedWallpaper = -1
    private fun decodeMenuPhoto(file: java.io.File, width: Int, height: Int): Bitmap? {
        val options = android.graphics.BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        android.graphics.BitmapFactory.decodeFile(file.path, options)
        val w = options.outWidth
        val h = options.outHeight
        if (w <= 0 || h <= 0) return null

        var sample = 1
        while (sample < (1 shl 30)) {
            val next = sample * 2
            val fits = w / next >= width && h / next >= height
            val pixels = ((w.toLong() + sample - 1) / sample) *
                ((h.toLong() + sample - 1) / sample)
            if (!fits && pixels <= 4_194_304L) break
            sample = next
        }
        options.inJustDecodeBounds = false
        options.inSampleSize = sample
        return android.graphics.BitmapFactory.decodeFile(file.path, options)
    }

    private fun refreshMenuBackground() {
        val preferences=context.getSharedPreferences("appearance",0)
        val photo=preferences.getString("photo","").orEmpty()
        val wallpaper=preferences.getInt("wallpaper",0)
        if(photo!=loadedPhoto || wallpaper!=loadedWallpaper){
            photoJob?.cancel(true)
            loadedPhoto=photo
            loadedWallpaper=wallpaper
            appGrid.background=menuWallpaper(wallpaper)
            updateBackgroundSelection()
            if (photo.isEmpty()) return
            val metrics = resources.displayMetrics
            val targetWidth = appGrid.width.takeIf { it > 0 } ?: metrics.widthPixels
            val targetHeight = appGrid.height.takeIf { it > 0 } ?: metrics.heightPixels
            photoJob = LauncherWorkers.submit {
                val bitmap = decodeMenuPhoto(java.io.File(context.filesDir, "menu.jpg"), targetWidth, targetHeight)
                if(bitmap!=null && !Thread.currentThread().isInterrupted) post {
                    if(isAttachedToWindow && loadedPhoto==photo && context.getSharedPreferences("appearance",0).getString("photo","").orEmpty()==photo) appGrid.background=object:android.graphics.drawable.BitmapDrawable(resources,bitmap){
                        override fun draw(canvas:android.graphics.Canvas){
                            val scale=maxOf(bounds.width().toFloat()/bitmap.width,bounds.height().toFloat()/bitmap.height)
                            val x=(bounds.width()-bitmap.width*scale)/2
                            val y=(bounds.height()-bitmap.height*scale)/2
                            canvas.drawBitmap(bitmap,null,android.graphics.RectF(x,y,bounds.width()-x,bounds.height()-y),paint)
                            canvas.drawColor(0x44000000)
                        }
                    }
                }
            } ?: run { loadedPhoto = null; null }
        }
    }

    private fun TextView.showChanged(value: CharSequence) {
        if (!android.text.TextUtils.equals(text, value)) text = value
    }

    private var fallbackShown = false

    private val huPrefs by lazy { context.getSharedPreferences("wireless", 0) }
    private var huDim = false
    private fun refresh() {
        val dim = LinkProbe.night == true && huPrefs.getBoolean("huNight", false)
        if (dim != huDim) {
            huDim = dim
            alpha = if (dim) 0.78f else 1f
        }
        refreshMenuBackground()
        if(!notificationBannersEnabled() || DisplayPanels.owner !== this){
            if(activeBanner!=null || bannerQueue.isNotEmpty()) clearNotificationBanners()
        }else updateNotificationContent()
        refreshNotificationTest()
        refreshAudioWarning()
        updateTelemetry()
        val nowMs = android.os.SystemClock.elapsedRealtime()
        if (hud.isShown) {
            val fix = hostCheck.hasFreshLocation()
            if (fix != lastGpsFix || nowMs >= nextHudSample) {
                hud.refresh(fix)
                lastGpsFix = fix
                nextHudSample = nowMs + 3000L
            }
        } else nextHudSample = 0L
        val metrics=resources.displayMetrics
        linkState.showChanged(listOfNotNull(
            "Экран CarLink · ${metrics.widthPixels} × ${metrics.heightPixels} пикс.",
            if(WifiLinkService.active) WifiLinkService.status else null
        ).joinToString("\n"))
        updatePanels()
        val hint = NowPlayingService.hint
        navigation.visibility = if (hint == null) View.GONE else View.VISIBLE
        navigationTitle.showChanged(hint?.title.orEmpty())
        navigationDetail.showChanged(hint?.detail.orEmpty())
        if (!musicCard.isShown) {
            nextSessionScan = 0L
            return
        }
        if (nowMs >= nextSessionScan) {
            val manager = context.getSystemService(MediaSessionManager::class.java)
            activeMusic = runCatching {
                manager.getActiveSessions(ComponentName(context, NowPlayingService::class.java))
                    .firstOrNull { it.packageName == MusicAccess.MUSIC }
            }.getOrNull()
            nextSessionScan = nowMs + 5000L
            stateDirty = true
        }
        val selected = activeMusic ?: mediaConnection.controller
        if (controller?.sessionToken != selected?.sessionToken) {
            controller?.unregisterCallback(mediaObserver)
            controller = selected
            selected?.registerCallback(mediaObserver, android.os.Handler(android.os.Looper.getMainLooper()))
            mediaDirty = true
        }
        if (mediaDirty) {
            queueDeadline = 0L
            stateDirty = true
            cachedMedia = controller?.metadata
            mediaDirty = false
        }
        val media = cachedMedia
        val allowed = MusicAccess.mediaAccess(context)
        mediaPermission.visibility = if (allowed || controller != null) View.GONE else View.VISIBLE
        musicTitle.showChanged(media?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: if (allowed || controller != null) "Нет активного воспроизведения" else "Доступ к музыке не разрешён")
        artist.showChanged(media?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: "")
        val art = media?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: media?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        if (art !== shownArt) {
            shownArt=art
            renderCover(art)
        }
        if (art == null && !fallbackShown) {
            artwork.setImageDrawable(runCatching { context.packageManager.getApplicationIcon(MusicAccess.MUSIC) }.getOrNull())
            artwork.scaleType = ImageView.ScaleType.CENTER_INSIDE
            fallbackShown = artwork.drawable != null
        } else if (art != null && (fallbackShown || artwork.scaleType != ImageView.ScaleType.FIT_CENTER)) {
            fallbackShown = false
            artwork.scaleType = ImageView.ScaleType.FIT_CENTER
        }
        if (stateDirty) {
            cachedPlayback = controller?.playbackState
            stateDirty = false
        }
        val state = cachedPlayback
        val playing = state?.state == PlaybackState.STATE_PLAYING
        val glyph=if(playing) "pause" else "play"
        if(play.tag!=glyph){play.tag=glyph;play.setImageDrawable(Lucide(glyph,dp(30)))} 
        play.contentDescription=if(playing) "Пауза" else "Играть"
        val actions = state?.actions ?: 0L
        refreshAdditionalMedia(controller,state)
        setControlEnabled(previous, actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS != 0L)
        setControlEnabled(next, actions and PlaybackState.ACTION_SKIP_TO_NEXT != 0L)
        setControlEnabled(play, controller != null && actions and (PlaybackState.ACTION_PLAY_PAUSE or
            if (playing) PlaybackState.ACTION_PAUSE else PlaybackState.ACTION_PLAY) != 0L)
        val duration = media?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        val track=controller?.takeIf{duration>0 && media!=null}?.let{
            MediaTrack(it.sessionToken,media?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID).orEmpty(),
                media?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty(),
                media?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty(),duration)
        }
        if(track!=currentTrack){
            currentTrack=track
            draggingTrack=null
            pendingSeek=null
        }
        val position = (state?.position ?: 0L) + if (playing && state != null && state.lastPositionUpdateTime>0)
            ((android.os.SystemClock.elapsedRealtime() - state.lastPositionUpdateTime).coerceAtLeast(0) * state.playbackSpeed).toLong() else 0L
        progress.visibility = if (duration > 0) View.VISIBLE else View.GONE
        timing.visibility = progress.visibility
        progress.isEnabled=track!=null && actions and PlaybackState.ACTION_SEEK_TO!=0L
        progress.alpha=if(progress.isEnabled)1f else 0.65f
        if(duration>0){
            val current=position.coerceIn(0,duration)
            val requested=pendingSeek
            if(requested!=null && (requested.track!=track ||
                    android.os.SystemClock.elapsedRealtime()-requested.sentAt>2000 ||
                    kotlin.math.abs(current-requested.position)<1500)){
                pendingSeek=null
            }
            if(draggingTrack==null){
                val shown=pendingSeek?.position ?: current
                progress.progress=(shown.toDouble()/duration*1000).toInt()
                elapsed.showChanged(formatTime(shown))
            }
            durationLabel.showChanged(formatTime(duration))
        }
    }

    private data class QueueTrack(val id:Long?,val mediaId:String,val title:String,val artist:String,
        val current:Boolean,val previous:Boolean,val browsed:Boolean=false)
    private var queueSnapshot:List<QueueTrack> = emptyList()
    private var queueArtSnapshot:Map<Int,Bitmap> = emptyMap()
    private var queueSession:android.media.session.MediaSession.Token?=null
    private var queueStatus=""
    private var queueCanSkip=false

    private fun actionWords(value:String):String =
        value.lowercase(java.util.Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+")," ").trim()

    private fun favoriteAction(state:PlaybackState?):PlaybackState.CustomAction? {
        return state?.customActions.orEmpty().firstOrNull { action ->
            val name=actionWords(action.name.toString())
            val id=actionWords(action.action)
            val words=id.split(' ')
            val negative=name.contains("не нравится") || name.contains("дизлайк") ||
                name.contains("dislike") || name.contains("thumb down") ||
                words.any{it in setOf("dislike","disliked","ban")} ||
                id.contains("thumb down") || id.contains("thumbs down") || id.contains("dislike")
            !negative && (name.startsWith("нравится ") || name.startsWith("лайк ") ||
                name.startsWith("like ") || name in setOf("лайк","нравится","мне нравится","убрать лайк",
                "в избранное","добавить в избранное","удалить из избранного","убрать из избранного",
                "like","liked","unlike","favorite","favourite","add to favorites","remove from favorites",
                "thumbs up","thumb up") ||
                words.any{it in setOf("like","liked","unlike","favorite","favourite","favorites","favourites")} ||
                id.contains("thumb up") || id.contains("thumbs up") || id.contains("togglelike") || id.contains("setlike"))
        }
    }

    private fun favoriteSelected(action:PlaybackState.CustomAction):Boolean {
        val name=actionWords(action.name.toString())
        val id=actionWords(action.action)
        if(name.contains("не выбрано") || name.contains("not selected") || name.contains("unselected"))return false
        return name.endsWith(" выбрано") || name.endsWith(" selected") ||
            name.startsWith("убрать") || name.startsWith("удалить") ||
            name.startsWith("remove") || name=="unlike" || name=="liked" ||
            id.split(' ').contains("unlike") || id.contains("remove favorite") ||
            id.contains("remove from favorites")
    }

    private fun supportsRating(session:MediaController?,state:PlaybackState?):Boolean =
        session!=null && state!=null && state.actions and PlaybackState.ACTION_SET_RATING!=0L

    private fun runFavorite(){
        val session=controller ?: return
        runCatching {
            val state=session.playbackState
            val custom=favoriteAction(state)
            if(custom!=null){
                session.transportControls.sendCustomAction(custom,null)
            }else if(supportsRating(session,state)){
                val rating=session.metadata?.getRating(MediaMetadata.METADATA_KEY_USER_RATING)
                when(session.ratingType){
                    Rating.RATING_HEART -> session.transportControls.setRating(
                        Rating.newHeartRating(rating?.hasHeart()!=true))
                    Rating.RATING_THUMB_UP_DOWN -> session.transportControls.setRating(
                        if(rating?.isThumbUp==true)Rating.newUnratedRating(Rating.RATING_THUMB_UP_DOWN)
                        else Rating.newThumbRating(true))
                    else -> Unit
                }
            }
            Unit
        }
        refreshAdditionalMedia(session,session.playbackState)
    }


    private fun updateQueueVisibility(page:Int=dockPage){
        val wide=page==2
        queuePanel.visibility=if(wide && queueExpanded)VISIBLE else GONE
        queueToggle.visibility=if(wide)VISIBLE else GONE
        queueToggle.contentDescription=if(queueExpanded)"Свернуть очередь" else "Развернуть очередь"
        queueToggle.setColorFilter(if(queueExpanded)accent else ink)
    }

    private fun refreshAdditionalMedia(session:MediaController?,state:PlaybackState?){
        val customFavorite=favoriteAction(state)
        val ratingType=if(supportsRating(session,state))session?.ratingType else null
        val nativeFavorite=ratingType==Rating.RATING_HEART || ratingType==Rating.RATING_THUMB_UP_DOWN
        val showFavorite=customFavorite!=null || nativeFavorite
        val selected=if(customFavorite!=null)favoriteSelected(customFavorite) else {
            val rating=session?.metadata?.getRating(MediaMetadata.METADATA_KEY_USER_RATING)
            rating?.hasHeart()==true || rating?.isThumbUp==true
        }
        val visibility=if(showFavorite)VISIBLE else GONE
        if(favorite.visibility!=visibility){
            favorite.visibility=visibility
            sizePlaybackButtons()
        }
        favorite.contentDescription=if(selected)"Убрать лайк" else "Нравится"
        favorite.setColorFilter(Color.WHITE)
        if(favorite.isSelected!=selected || favorite.tag!="favorite-styled"){
            favorite.isSelected=selected
            favorite.tag="favorite-styled"
            favorite.background=rounded(if(selected)0xffe32659.toInt() else 0xdd101820.toInt(),14)
            favorite.setImageDrawable(Lucide("heart",dp(26),selected))
        }
        val wide=dockPage==2
        refreshPlaybackMode(shuffleButton,"shuffle",state,wide)
        refreshPlaybackMode(repeatButton,"repeat",state,wide)
        sizePlaybackButtons()
        val canPlayLibrary=session!=null &&
            mediaConnection.controller?.sessionToken==session.sessionToken &&
            ((state?.actions ?: 0L) and PlaybackState.ACTION_PLAY_FROM_MEDIA_ID)!=0L
        val canStartWave=session!=null && (waveAction(state)!=null ||
            (canPlayLibrary && !mediaConnection.wave?.mediaId.isNullOrBlank()))
        val canOpenPlaylists=canPlayLibrary && mediaConnection.playlists.any {
            !it.mediaId.isNullOrBlank() && (it.isPlayable || it.isBrowsable)
        }
        waveButton.visibility=if(wide && canStartWave)VISIBLE else GONE
        libraryButton.visibility=if(wide && canOpenPlaylists)VISIBLE else GONE
        additionalControls.visibility=GONE
        updateQueueVisibility()
        if(wide && queueExpanded)refreshMediaQueue(session,state)
    }

    private fun playbackModeAction(state:PlaybackState?,mode:String):PlaybackState.CustomAction? =
        state?.customActions.orEmpty().firstOrNull {
            val words=actionWords(it.name.toString()+" "+it.action)
            if(mode=="shuffle")words.contains("shuffle") || words.contains("перемеш")
            else words.contains("repeat") || words.contains("повтор")
        }

    private fun refreshPlaybackMode(button:ImageButton,mode:String,state:PlaybackState?,wide:Boolean){
        val action=playbackModeAction(state,mode)
        button.visibility=if(wide)VISIBLE else GONE
        button.isEnabled=action!=null
        button.alpha=if(action!=null)1f else 0.35f
        val words=actionWords(action?.name?.toString().orEmpty())
        val active=(words.contains("выключить") || words.contains("отключить") ||
            words.contains("disable") || words.contains("turn off")) && !words.contains("не выбрано")
        button.setColorFilter(if(active)accent else ink)
        button.contentDescription=action?.name?.toString() ?: if(mode=="shuffle")"Перемешивание недоступно" else "Повтор недоступен"
    }

    private fun runPlaybackMode(mode:String){
        val session=controller ?: return
        val action=playbackModeAction(session.playbackState,mode) ?: return
        runCatching{session.transportControls.sendCustomAction(action,null)}
    }

    private fun waveAction(state:PlaybackState?):PlaybackState.CustomAction? =
        state?.customActions.orEmpty().firstOrNull {
            val name=actionWords(it.name.toString())
            val id=actionWords(it.action)
            name in setOf("моя волна","запустить мою волну","my wave","start my wave") ||
                id in setOf("my wave","mywave","start my wave","play my wave")
        }

    private fun startWave(){
        val session=controller ?: run{openMusicForSelection("Моя волна");return}
        val state=session.playbackState
        val action=waveAction(state)
        if(action!=null){
            runCatching{session.transportControls.sendCustomAction(action,null)}
            return
        }
        val id=mediaConnection.wave?.mediaId
        if(id!=null && mediaConnection.controller?.sessionToken==session.sessionToken &&
            (state?.actions ?: 0L) and PlaybackState.ACTION_PLAY_FROM_MEDIA_ID!=0L)playLibraryItem(session,id)
        else openMusicForSelection("Моя волна")
    }

    private fun playLibraryItem(session:MediaController,id:String){
        if(controller?.sessionToken!=session.sessionToken ||
            mediaConnection.controller?.sessionToken!=session.sessionToken ||
            (session.playbackState?.actions ?: 0L) and PlaybackState.ACTION_PLAY_FROM_MEDIA_ID==0L)return
        runCatching{session.transportControls.playFromMediaId(id,null)}
    }

    private fun openMusicForSelection(title:String){
        Toast.makeText(context,"Яндекс Музыка не предоставляет действие: "+title,Toast.LENGTH_SHORT).show()
    }

    private fun showMediaLibrary(){
        val session=controller ?: run{openMusicForSelection("Плейлисты");return}
        if(mediaConnection.controller?.sessionToken!=session.sessionToken ||
            (session.playbackState?.actions ?: 0L) and PlaybackState.ACTION_PLAY_FROM_MEDIA_ID==0L){
            openMusicForSelection("Плейлисты");return
        }
        val items=mediaConnection.playlists.toList()
        if(items.isEmpty()){openMusicForSelection("Плейлисты");return}
        val popup=PopupMenu(context,libraryButton)
        items.forEachIndexed{index,item->
            popup.menu.add(0,index,index,item.description.title?.toString() ?: "Плейлист")
        }
        popup.setOnMenuItemClickListener{ selected ->
            val item=items.getOrNull(selected.itemId)
            val id=item?.mediaId
            if(item!=null && id!=null){
                if(item.isPlayable)playLibraryItem(session,id)
                else mediaConnection.openPlaylist(id){tracks->
                    if(controller?.sessionToken==session.sessionToken && tracks.isNotEmpty()){
                        val trackMenu=PopupMenu(context,libraryButton)
                        tracks.forEachIndexed{index,track->
                            trackMenu.menu.add(0,index,index,track.description.title?.toString() ?: "Трек")
                        }
                        trackMenu.setOnMenuItemClickListener{choice->
                            tracks.getOrNull(choice.itemId)?.mediaId?.let{playLibraryItem(session,it)}
                            true
                        }
                        trackMenu.show()
                    }
                }
            }
            true
        }
        popup.show()
    }


    private fun refreshMediaQueue(session:MediaController?,state:PlaybackState?){
        val now = android.os.SystemClock.elapsedRealtime()
        if (now < queueDeadline && queueItem == state?.activeQueueItemId &&
            queueActions == state?.actions && queueSession == session?.sessionToken) return
        queueItem = state?.activeQueueItemId
        queueActions = state?.actions
        queueDeadline = now + 5000L
        val queue=runCatching{session?.queue.orEmpty()}.getOrDefault(emptyList())
        val metadata=cachedMedia
        val currentId=metadata?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID).orEmpty()
        val currentTitle=metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        val currentArtist=metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
        fun artistOf(description:android.media.MediaDescription)=
            description.subtitle?.toString()?.takeIf{it.isNotBlank()}
                ?: description.description?.toString().orEmpty()
        fun findCurrent(descriptions:List<android.media.MediaDescription>):Int{
            if(currentId.isNotBlank()){
                val matches=descriptions.indices.filter{descriptions[it].mediaId==currentId}
                if(matches.size==1)return matches.first()
            }
            if(currentTitle.isBlank())return -1
            val matches=descriptions.indices.filter{
                val description=descriptions[it]
                description.title?.toString()==currentTitle &&
                    (currentArtist.isBlank() || artistOf(description)==currentArtist)
            }
            return matches.singleOrNull() ?: -1
        }
        val nativeIndex=queue.indexOfFirst{state!=null && state.activeQueueItemId!=-1L && it.queueId==state.activeQueueItemId}
            .takeIf{it>=0} ?: findCurrent(queue.map{it.description})
        val token=session?.sessionToken
        val browserQueue=if(token!=null && mediaConnection.controller?.sessionToken==token)
            mediaConnection.queueItems else emptyList()
        val browserIndex=findCurrent(browserQueue.map{it.description})
        // Only use an explicitly exposed playback queue, never a library or unrelated playlist.
        val nativeUpcoming=if(nativeIndex>=0)queue.size-nativeIndex-1 else queue.size
        val useBrowser=browserQueue.isNotEmpty() &&
            (queue.isEmpty() || (nativeUpcoming==0 && browserIndex>=0 && browserIndex<browserQueue.lastIndex))
        val activeIndex=if(useBrowser)browserIndex else nativeIndex
        val descriptions=if(useBrowser)browserQueue.map{it.description} else queue.map{it.description}
        val trackArt=mutableMapOf<Int,Bitmap>()
        val firstIndex=activeIndex.coerceAtLeast(0)
        val tracks=descriptions.drop(firstIndex).mapIndexed { rowIndex,description ->
            val index=firstIndex+rowIndex
            val art=if(index==activeIndex)shownArt ?: description.iconBitmap else description.iconBitmap
            art?.let{trackArt[rowIndex]=it}
            QueueTrack(if(useBrowser)null else queue[index].queueId,description.mediaId.orEmpty(),
                description.title?.toString()?.takeIf{it.isNotBlank()} ?: if(index==activeIndex && currentTitle.isNotBlank())currentTitle else "Трек ${index+1}",
                artistOf(description),index==activeIndex,activeIndex>=0 && index<activeIndex,useBrowser)
        }.toMutableList()
        val sourceCount=tracks.size
        if(tracks.isEmpty() && currentTitle.isNotBlank()){
            tracks.add(QueueTrack(null,currentId,currentTitle,currentArtist,true,false))
            shownArt?.let{trackArt[0]=it}
        }
        val status=when{
            session==null -> "Нет активного плеера"
            sourceCount==0 -> "Яндекс Музыка не передаёт очередь"
            activeIndex<0 -> "Текущий трек в очереди не определён"
            else -> ""
        }
        val flags=state?.actions ?: 0L
        val canSkip=if(useBrowser)flags and PlaybackState.ACTION_PLAY_FROM_MEDIA_ID!=0L
            else flags and PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM!=0L
        updateQueueVisibility()
        queueCount.showChanged(if(sourceCount>0)sourceCount.toString() else "")
        if(tracks==queueSnapshot && trackArt==queueArtSnapshot && status==queueStatus && token==queueSession && canSkip==queueCanSkip)return
        val sameSession=queueSession==token
        val oldScroll=if(sameSession)queueScroll.scrollY else 0
        val activeChanged=queueSnapshot.firstOrNull{it.current}!=tracks.firstOrNull{it.current}
        queueSnapshot=tracks.toList()
        queueArtSnapshot=trackArt.toMap()
        queueSession=token
        queueStatus=status
        queueCanSkip=canSkip
        queueRows.removeAllViews()
        var activeRow:View?=null
        for((index,track) in tracks.withIndex()){
            val clickable=canSkip && !track.current &&
                (if(track.browsed)track.mediaId.isNotBlank() else track.id!=null && track.id!=-1L)
            val row=LinearLayout(context).apply{
                gravity=Gravity.CENTER_VERTICAL
                setPadding(dp(8),dp(5),dp(9),dp(5))
                background=rounded(if(track.current)0x32a5ddff else 0x13ffffff,12)
                if(trackArt[index]!=null || track.current)addView(ImageView(context).apply{
                    background=rounded(0x24ffffff,8)
                    clipToOutline=true
                    val art=trackArt[index]
                    if(art!=null){
                        scaleType=ImageView.ScaleType.CENTER_CROP
                        setImageBitmap(art)
                    }else{
                        scaleType=ImageView.ScaleType.CENTER_INSIDE
                        setImageDrawable(Lucide(if(track.current)"play" else "music",dp(21)))
                        setColorFilter(if(track.current)accent else muted)
                    }
                },LayoutParams(dp(42),dp(42)))
                addView(vertical().apply{
                    addView(label(track.title,16f,if(track.current)accent else ink).apply{
                        maxLines=1
                        if(track.current)typeface=Typeface.DEFAULT_BOLD
                    })
                    val subtitle=listOfNotNull(
                        if(track.current)"Сейчас играет" else null,
                        track.artist.takeIf{it.isNotBlank()}
                    ).joinToString(" · ")
                    if(subtitle.isNotBlank())addView(label(subtitle,13f,muted).apply{maxLines=1})
                },LayoutParams(0,-2,1f).apply{marginStart=dp(10)})
                if(track.current || clickable)addView(ImageView(context).apply{
                    setImageDrawable(Lucide(if(track.current)"audio-lines" else "play",dp(20)))
                    scaleType=ImageView.ScaleType.CENTER_INSIDE
                    setColorFilter(if(track.current)accent else muted)
                },LayoutParams(dp(30),dp(30)))
                if(clickable){
                    isFocusable=true
                    contentDescription="Воспроизвести ${track.title}"
                    setOnClickListener{
                        val current=controller ?: return@setOnClickListener
                        if(current.sessionToken!=token)return@setOnClickListener
                        val actions=current.playbackState?.actions ?: 0L
                        if(track.browsed){
                            if(actions and PlaybackState.ACTION_PLAY_FROM_MEDIA_ID!=0L &&
                                mediaConnection.controller?.sessionToken==token &&
                                mediaConnection.queueItems.any{it.mediaId==track.mediaId})
                                runCatching{current.transportControls.playFromMediaId(track.mediaId,null)}
                        }else if(track.id!=null && actions and PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM!=0L &&
                            current.queue.orEmpty().any{it.queueId==track.id})
                            runCatching{current.transportControls.skipToQueueItem(track.id)}
                    }
                }
            }
            queueRows.addView(row,LayoutParams(-1,dp(56)).apply{bottomMargin=dp(5)})
            if(track.current)activeRow=row
        }
        if(status.isNotEmpty()){
            queueRows.addView(label(status,14f,muted).apply{
                setPadding(dp(5),dp(8),dp(5),dp(8))
            },LayoutParams(-1,-2))
        }
        val target=activeRow
        queueScroll.post{
            if(queueSnapshot==tracks && queueSession==token){
                if((!sameSession || activeChanged) && target!=null)
                    queueScroll.scrollTo(0,target.top)
                else queueScroll.scrollTo(0,oldScroll)
            }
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
        val key = when (action) {
            0 -> 88
            1 -> 85
            2 -> 87
            else -> return
        }
        MusicKeys.send(context, key, controller ?: mediaConnection.controller)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        DisplayPanels.attach(this)
        mediaConnection.connect()
        updatePanels()
        weather.start()
        NowPlayingService.addBannerListener(bannerListener)
        removeCallbacks(tick)
        post(tick)
    }

    override fun onDetachedFromWindow() {
        NowPlayingService.removeBannerListener(bannerListener)
        clearNotificationBanners()
        photoJob?.cancel(true)
        photoJob = null
        loadedPhoto = null
        weather.stop()
        removeCallbacks(tick)
        DisplayPanels.detach(this)
        hostCheck.close()
        controller?.unregisterCallback(mediaObserver)
        artRevision++
        artJob?.cancel(true)
        artJob = null
        queueRows.removeAllViews()
        queueSnapshot = emptyList()
        queueArtSnapshot = emptyMap()
        queueSession = null
        queueItem = null
        queueActions = null
        queueStatus = ""
        queueCanSkip = false
        currentTrack = null
        draggingTrack = null
        pendingSeek = null
        cachedPlayback = null
        stateDirty = true
        queueDeadline = 0L
        cachedMedia = null
        activeMusic = null
        nextSessionScan = 0L
        mediaDirty = true
        shownArt = null
        artwork.setImageDrawable(null)
        musicCard.background = null
        fallbackShown = false
        mediaConnection.close()
        controller = null
        super.onDetachedFromWindow()
    }


}

/** The independent display takes priority over a phone preview. */

internal object MusicKeys {
    fun send(context: android.content.Context, key: Int, fallback: android.media.session.MediaController? = null) {
        val target = runCatching {
            context.getSystemService(android.media.session.MediaSessionManager::class.java)
                .getActiveSessions(android.content.ComponentName(context, NowPlayingService::class.java))
                .firstOrNull { it.packageName == MusicAccess.MUSIC && it.playbackState != null }
        }.getOrNull() ?: fallback?.takeIf { it.packageName == MusicAccess.MUSIC }
        if (target == null) {
            HuTrace.note("Нет сессии Яндекс Музыки: $key")
            return
        }
        runCatching {
            val controls = target.transportControls
            when (key) {
                87 -> controls.skipToNext()
                88 -> controls.skipToPrevious()
                126 -> controls.play()
                127 -> controls.pause()
                85 -> when (target.playbackState?.state) {
                    3, 6, 8 -> controls.pause()
                    else -> controls.play()
                }
                else -> return
            }
            HuTrace.note("Яндекс Музыка: команда $key")
        }.onFailure { HuTrace.note("Ошибка медиакоманды $key") }
    }
}
