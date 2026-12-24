package dev.carlink.launcher

import android.app.ActivityOptions
import androidx.car.app.*
import androidx.car.app.constraints.IConstraintHost
import androidx.car.app.serialization.Bundleable
import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.navigation.model.TravelEstimate
import androidx.car.app.navigation.model.Trip
import androidx.car.app.navigation.model.PanModeDelegate
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.TemplateWrapper
import android.os.IBinder
import android.os.Parcel
import android.content.*
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadata
import android.media.Rating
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
    private val playbackSpacer=View(context).apply{importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO}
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

    private fun updateTelemetry(){
        if(telemetry.visibility!=VISIBLE)return
        val now=android.os.SystemClock.elapsedRealtime()
        val frames=hostCheck.receivedFrames()
        val elapsed=now-sampleTime
        val fps=if(sampleTime>0 && elapsed>0) ((frames-sampleFrames)*1000+elapsed/2)/elapsed else null
        sampleTime=now
        sampleFrames=frames
        if(telemetry.y+((telemetry.parent as? View)?.translationY ?: 0f)+telemetry.height<=0f)return
        val ram=android.os.Debug.getPss()/1024
        telemetry.text="Навигация: ${fps ?: "—"} FPS    •    Экран: ${width} × ${height}    •    ОЗУ процесса: $ram МиБ"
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
        settings.addView(settingsTabs,LayoutParams(-1,dp(56)).apply{topMargin=dp(12)})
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
            settingsTabs.addView(tab,LayoutParams(0,-1,1f).apply{if(index>0)marginStart=dp(6)})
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
        val notifications=section("Уведомления")
        settingSwitch(notifications,"Уведомления","bell",notificationBannersEnabled()){ enabled ->
            prefsUi.edit().putBoolean("notification_banners",enabled).apply()
            if(!enabled){
                clearNotificationBanners()
                setNotificationTest(false)
            }else refreshNotificationTest()
        }
        notificationTestSwitch=settingSwitch(notifications,"Системный тест · 7 с","bell",DisplayPanels.notificationTestEnabled){ enabled ->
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
            photoJob = LauncherWorkers.pool.submit {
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
            }
        }
    }

    private fun refresh() {
        refreshMenuBackground()
        if(!notificationBannersEnabled() || DisplayPanels.owner !== this){
            if(activeBanner!=null || bannerQueue.isNotEmpty()) clearNotificationBanners()
        }else updateNotificationContent()
        refreshNotificationTest()
        refreshAudioWarning()
        updateTelemetry()
        hud.refresh(hostCheck.hasFreshLocation())
        val metrics=resources.displayMetrics
        linkState.text=listOfNotNull(
            "Экран CarLink · ${metrics.widthPixels} × ${metrics.heightPixels} пикс.",
            if(WifiLinkService.active) WifiLinkService.status else null
        ).joinToString("\n")
        updatePanels()
        val hint = NowPlayingService.hint
        navigation.visibility = if (hint == null) View.GONE else View.VISIBLE
        navigationTitle.text = hint?.title.orEmpty()
        navigationDetail.text = hint?.detail.orEmpty()
        val manager = context.getSystemService(MediaSessionManager::class.java)
        controller = runCatching {
            manager.getActiveSessions(ComponentName(context, NowPlayingService::class.java))
                .firstOrNull { it.packageName == MusicAccess.MUSIC }
        }.getOrNull() ?: mediaConnection.controller
        val media = controller?.metadata
        val allowed = MusicAccess.mediaAccess(context)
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
            artwork.setImageDrawable(runCatching { context.packageManager.getApplicationIcon(MusicAccess.MUSIC) }.getOrNull())
            artwork.scaleType = ImageView.ScaleType.CENTER_INSIDE
        } else artwork.scaleType = ImageView.ScaleType.FIT_CENTER
        val state = controller?.playbackState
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
                elapsed.text=formatTime(shown)
            }
            durationLabel.text=formatTime(duration)
        }
    }

    private data class ExtraMediaCommand(val id:String,val title:String,val icon:String)
    private data class QueueTrack(val id:Long?,val mediaId:String,val title:String,val artist:String,
        val current:Boolean,val previous:Boolean,val browsed:Boolean=false)
    private var extraCommandSnapshot:List<ExtraMediaCommand> = emptyList()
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

    private fun customIcon(action:PlaybackState.CustomAction):String {
        val words=actionWords(action.name.toString()+" "+action.action)
        return when {
            words.contains("dislike") || words.contains("дизлайк") || words.contains("не нравится") ||
                words.contains("thumb down") || words.contains("thumbs down") -> "heart-off"
            words.contains("repeat") || words.contains("повтор") -> "repeat"
            words.contains("shuffle") || words.contains("перемеш") -> "shuffle"
            words.contains("download") || words.contains("скач") -> "download"
            words.contains("timer") || words.contains("таймер") -> "timer"
            words.contains("lyrics") || words.contains("текст") -> "list"
            words.contains("share") || words.contains("поделиться") -> "share"
            words.contains("radio") || words.contains("волна") -> "music"
            else -> "list"
        }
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

    private fun executeExtraMedia(id:String,anchor:View){
        val session=controller ?: return
        val state=session.playbackState ?: return
        val flags=state.actions
        val transport=session.transportControls
        runCatching {
            when {
                id.startsWith("custom:") -> state.customActions.orEmpty()
                    .firstOrNull{it.action==id.removePrefix("custom:")}
                    ?.let{transport.sendCustomAction(it,null)}
                id=="rewind" && flags and PlaybackState.ACTION_REWIND!=0L -> transport.rewind()
                id=="forward" && flags and PlaybackState.ACTION_FAST_FORWARD!=0L -> transport.fastForward()
                id=="stop" && flags and PlaybackState.ACTION_STOP!=0L -> transport.stop()
                id=="dislike" && supportsRating(session,state) && session.ratingType==Rating.RATING_THUMB_UP_DOWN ->
                    transport.setRating(Rating.newThumbRating(false))
                id=="speed" && android.os.Build.VERSION.SDK_INT>=29 && flags and PlaybackState.ACTION_SET_PLAYBACK_SPEED!=0L -> {
                    val popup=PopupMenu(context,anchor)
                    val speeds=listOf(0.5f,0.75f,1f,1.25f,1.5f,2f)
                    speeds.forEachIndexed{index,speed->popup.menu.add(0,index,index,"${speed}×")}
                    popup.setOnMenuItemClickListener { item ->
                        val active=controller
                        if(active?.sessionToken==session.sessionToken && (active?.playbackState?.actions ?: 0L) and PlaybackState.ACTION_SET_PLAYBACK_SPEED!=0L)
                            runCatching{active?.transportControls?.setPlaybackSpeed(speeds[item.itemId])}
                        true
                    }
                    popup.show()
                }
                id=="rating" && supportsRating(session,state) -> {
                    val style=session.ratingType
                    val values=when(style){
                        Rating.RATING_3_STARS -> (1..3).map{it.toFloat()}
                        Rating.RATING_4_STARS -> (1..4).map{it.toFloat()}
                        Rating.RATING_5_STARS -> (1..5).map{it.toFloat()}
                        Rating.RATING_PERCENTAGE -> (0..100 step 20).map{it.toFloat()}
                        else -> emptyList()
                    }
                    if(values.isNotEmpty()){
                        val popup=PopupMenu(context,anchor)
                        values.forEachIndexed{index,value->popup.menu.add(0,index,index,
                            if(style==Rating.RATING_PERCENTAGE)"${value.toInt()}%" else "${value.toInt()} ★")}
                        popup.setOnMenuItemClickListener { item ->
                            val active=controller
                            if(active?.sessionToken==session.sessionToken && active?.ratingType==style &&
                                supportsRating(active,active?.playbackState)){
                                val value=values[item.itemId]
                                val rating=if(style==Rating.RATING_PERCENTAGE)Rating.newPercentageRating(value)
                                    else Rating.newStarRating(style,value)
                                runCatching{active?.transportControls?.setRating(rating)}
                            }
                            true
                        }
                        popup.show()
                    }
                }
                else -> Unit
            }
            Unit
        }
    }

    private fun refreshMediaQueue(session:MediaController?,state:PlaybackState?){
        val queue=runCatching{session?.queue.orEmpty()}.getOrDefault(emptyList())
        val metadata=session?.metadata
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
            activeIndex==descriptions.lastIndex -> "Следующие треки пока не переданы"
            activeIndex<0 -> "Текущий трек в очереди не определён"
            else -> ""
        }
        val flags=state?.actions ?: 0L
        val canSkip=if(useBrowser)flags and PlaybackState.ACTION_PLAY_FROM_MEDIA_ID!=0L
            else flags and PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM!=0L
        updateQueueVisibility()
        queueCount.text=if(sourceCount>0)sourceCount.toString() else ""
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
        DisplayPanels.attach(this)
        mediaConnection.connect()
        updatePanels()
        weather.start()
        NowPlayingService.addBannerListener(bannerListener)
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
        mediaConnection.close()
        controller = null
        super.onDetachedFromWindow()
    }


}

/** The independent display takes priority over a phone preview. */
private object DisplayPanels {
    private val panels = linkedSetOf<CockpitPanel>()
    var notificationTestEnabled=false
    var nextNotificationTestAt=0L
    var notificationTestSequence=0
    val owner: CockpitPanel?
        get() = panels.lastOrNull { it.display?.displayId != Display.DEFAULT_DISPLAY } ?: panels.lastOrNull()
    fun attach(panel: CockpitPanel) { panels.add(panel) }
    fun detach(panel: CockpitPanel) {
        panels.remove(panel)
        if(panels.isEmpty()){
            if(notificationTestEnabled)LauncherTestNotifications.cancelAutomatic(panel.context)
            notificationTestEnabled=false
            nextNotificationTestAt=0L
            notificationTestSequence=0
        }
    }
}

/* Lucide 0.468.0
ISC License

Copyright (c) for portions of Lucide are held by Cole Bemis 2013-2022 as part of Feather (MIT). All other copyright (c) for Lucide are held by Lucide Contributors 2022.

Permission to use, copy, modify, and/or distribute this software for any
purpose with or without fee is hereby granted, provided that the above
copyright notice and this permission notice appear in all copies.

THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL WARRANTIES
WITH REGARD TO THIS SOFTWARE INCLUDING ALL IMPLIED WARRANTIES OF
MERCHANTABILITY AND FITNESS. IN NO EVENT SHALL THE AUTHOR BE LIABLE FOR
ANY SPECIAL, DIRECT, INDIRECT, OR CONSEQUENTIAL DAMAGES OR ANY DAMAGES
WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR PROFITS, WHETHER IN AN
ACTION OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS ACTION, ARISING OUT OF
OR IN CONNECTION WITH THE USE OR PERFORMANCE OF THIS SOFTWARE.
*/
internal class Lucide(name:String,private val size:Int,filled:Boolean=false):android.graphics.drawable.Drawable(){
    private val path=androidx.core.graphics.PathParser.createPathFromPathData(paths.getValue(name))!!
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply{
        color=Color.WHITE; style=if(filled)Paint.Style.FILL_AND_STROKE else Paint.Style.STROKE; strokeWidth=2f
        strokeCap=Paint.Cap.ROUND; strokeJoin=Paint.Join.ROUND
    }
    override fun draw(canvas:Canvas){
        canvas.save()
        canvas.translate(bounds.left.toFloat(),bounds.top.toFloat())
        canvas.scale(bounds.width()/24f,bounds.height()/24f)
        canvas.drawPath(path,paint)
        canvas.restore()
    }
    override fun getIntrinsicWidth()=size
    override fun getIntrinsicHeight()=size
    override fun setAlpha(alpha:Int){paint.alpha=alpha;invalidateSelf()}
    override fun setColorFilter(filter:ColorFilter?){paint.colorFilter=filter;invalidateSelf()}
    override fun getOpacity()=PixelFormat.TRANSLUCENT
    companion object{
        private val paths=mapOf(
            "house" to "M15 21v-8a1 1 0 0 0-1-1h-4a1 1 0 0 0-1 1v8 M3 10a2 2 0 0 1 .709-1.528l7-5.999a2 2 0 0 1 2.582 0l7 5.999A2 2 0 0 1 21 10v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z",
            "map" to "M14.106 5.553a2 2 0 0 0 1.788 0l3.659-1.83A1 1 0 0 1 21 4.619v12.764a1 1 0 0 1-.553.894l-4.553 2.277a2 2 0 0 1-1.788 0l-4.212-2.106a2 2 0 0 0-1.788 0l-3.659 1.83A1 1 0 0 1 3 19.381V6.618a1 1 0 0 1 .553-.894l4.553-2.277a2 2 0 0 1 1.788 0z M15 5.764v15 M9 3.236v15",
            "music" to "M9 18V5l12-2v13 M3 18a3 3 0 1 0 6 0a3 3 0 1 0 -6 0 M15 16a3 3 0 1 0 6 0a3 3 0 1 0 -6 0",
            "settings" to "M12.22 2h-.44a2 2 0 0 0-2 2v.18a2 2 0 0 1-1 1.73l-.43.25a2 2 0 0 1-2 0l-.15-.08a2 2 0 0 0-2.73.73l-.22.38a2 2 0 0 0 .73 2.73l.15.1a2 2 0 0 1 1 1.72v.51a2 2 0 0 1-1 1.74l-.15.09a2 2 0 0 0-.73 2.73l.22.38a2 2 0 0 0 2.73.73l.15-.08a2 2 0 0 1 2 0l.43.25a2 2 0 0 1 1 1.73V20a2 2 0 0 0 2 2h.44a2 2 0 0 0 2-2v-.18a2 2 0 0 1 1-1.73l.43-.25a2 2 0 0 1 2 0l.15.08a2 2 0 0 0 2.73-.73l.22-.39a2 2 0 0 0-.73-2.73l-.15-.08a2 2 0 0 1-1-1.74v-.5a2 2 0 0 1 1-1.74l.15-.09a2 2 0 0 0 .73-2.73l-.22-.38a2 2 0 0 0-2.73-.73l-.15.08a2 2 0 0 1-2 0l-.43-.25a2 2 0 0 1-1-1.73V4a2 2 0 0 0-2-2z M9 12a3 3 0 1 0 6 0a3 3 0 1 0 -6 0",
            "phone" to "M22 16.92v3a2 2 0 0 1-2.18 2 19.79 19.79 0 0 1-8.63-3.07 19.5 19.5 0 0 1-6-6 19.79 19.79 0 0 1-3.07-8.67A2 2 0 0 1 4.11 2h3a2 2 0 0 1 2 1.72 12.84 12.84 0 0 0 .7 2.81 2 2 0 0 1-.45 2.11L8.09 9.91a16 16 0 0 0 6 6l1.27-1.27a2 2 0 0 1 2.11-.45 12.84 12.84 0 0 0 2.81.7A2 2 0 0 1 22 16.92z",
            "locate-fixed" to "M2 12h3 M19 12h3 M12 2v3 M12 19v3 M5 12a7 7 0 1 0 14 0a7 7 0 1 0 -14 0 M10 12a2 2 0 1 0 4 0a2 2 0 1 0 -4 0",
            "search" to "M11 3a8 8 0 1 0 0 16a8 8 0 1 0 0-16 M21 21l-4.35-4.35",
            "delete" to "M10 5a2 2 0 0 0-1.6.8L3 12l5.4 6.2A2 2 0 0 0 10 19h10a2 2 0 0 0 2-2V7a2 2 0 0 0-2-2ZM12 9l6 6M18 9l-6 6",
            "space" to "M22 12v2a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V12",
            "arrow-up" to "M5 12l7-7 7 7M12 19V5",
            "sun" to "M12 2v2 M12 20v2 m4.93 4.93 1.41 1.41 m17.66 17.66 1.41 1.41 M2 12h2 M20 12h2 m6.34 17.66-1.41 1.41 m19.07 4.93-1.41 1.41 M8 12 a4 4 0 1 0 8 0 a4 4 0 1 0 -8 0",
            "moon" to "M12 3a6 6 0 0 0 9 9 9 9 0 1 1-9-9Z",
            "cloud-sun" to "M12 2v2 m4.93 4.93 1.41 1.41 M20 12h2 m19.07 4.93-1.41 1.41 M15.947 12.65a4 4 0 0 0-5.925-4.128 M13 22H7a5 5 0 1 1 4.9-6H13a3 3 0 0 1 0 6Z",
            "cloud-moon" to "M10.188 8.5A6 6 0 0 1 16 4a1 1 0 0 0 6 6 6 6 0 0 1-3 5.197 M13 16a3 3 0 1 1 0 6H7a5 5 0 1 1 4.9-6Z",
            "cloud" to "M17.5 19H9a7 7 0 1 1 6.71-9h1.79a4.5 4.5 0 1 1 0 9Z",
            "cloud-fog" to "M4 14.899A7 7 0 1 1 15.71 8h1.79a4.5 4.5 0 0 1 2.5 8.242 M16 17H7 M17 21H9",
            "cloud-drizzle" to "M4 14.899A7 7 0 1 1 15.71 8h1.79a4.5 4.5 0 0 1 2.5 8.242 M8 19v1 M8 14v1 M16 19v1 M16 14v1 M12 21v1 M12 16v1",
            "cloud-rain" to "M4 14.899A7 7 0 1 1 15.71 8h1.79a4.5 4.5 0 0 1 2.5 8.242 M16 14v6 M8 14v6 M12 16v6",
            "cloud-snow" to "M4 14.899A7 7 0 1 1 15.71 8h1.79a4.5 4.5 0 0 1 2.5 8.242 M8 15h.01 M8 19h.01 M12 17h.01 M12 21h.01 M16 15h.01 M16 19h.01",
            "cloud-lightning" to "M6 16.326A7 7 0 1 1 15.71 8h1.79a4.5 4.5 0 0 1 .5 8.973 m13 12-3 5h4l-3 5",
            "wind" to "M12.8 19.6A2 2 0 1 0 14 16H2 M17.5 8a2.5 2.5 0 1 1 2 4H2 M9.8 4.4A2 2 0 1 1 11 8H2",
            "droplet" to "M12 22a7 7 0 0 0 7-7c0-2-1-3.9-3-5.5s-3.5-4-4-6.5c-.5 2.5-2 4.9-4 6.5C6 11.1 5 13 5 15a7 7 0 0 0 7 7z",
            "gauge" to "m12 14 4-4 M3.34 19a10 10 0 1 1 17.32 0",
            "umbrella" to "M22 12a10.06 10.06 1 0 0-20 0Z M12 12v8a2 2 0 0 0 4 0 M12 2v1",
            "refresh-cw" to "M3 12a9 9 0 0 1 9-9 9.75 9.75 0 0 1 6.74 2.74L21 8 M21 3v5h-5 M21 12a9 9 0 0 1-9 9 9.75 9.75 0 0 1-6.74-2.74L3 16 M8 16H3v5",
            "power" to "M12 2v10 M18.4 6.6a9 9 0 1 1-12.77.04",
            "image" to "M5 3h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2Z M7 9a2 2 0 1 0 4 0a2 2 0 1 0-4 0 M21 15l-3.086-3.086a2 2 0 0 0-2.828 0L6 21",
            "palette" to "M12 2C6.5 2 2 6.5 2 12s4.5 10 10 10c.926 0 1.648-.746 1.648-1.688 0-.437-.18-.835-.437-1.125-.29-.289-.438-.652-.438-1.125a1.64 1.64 0 0 1 1.668-1.668h1.996c3.051 0 5.555-2.503 5.555-5.554C21.965 6.012 17.461 2 12 2z M13.5 6.5h.01 M17.5 10.5h.01 M8.5 7.5h.01 M6.5 12.5h.01",
            "thermometer" to "M14 4v10.54a4 4 0 1 1-4 0V4a2 2 0 0 1 4 0Z",
            "bell" to "M10.268 21a2 2 0 0 0 3.464 0 M3.262 15.326A1 1 0 0 0 4 17h16a1 1 0 0 0 .74-1.673C19.41 13.956 18 12.499 18 8A6 6 0 0 0 6 8c0 4.499-1.411 5.956-2.738 7.326",
            "cloud-off" to "m2 2 20 20 M5.782 5.782A7 7 0 0 0 9 19h8.5a4.5 4.5 0 0 0 1.307-.193 M21.532 16.5A4.5 4.5 0 0 0 17.5 10h-1.79A7.008 7.008 0 0 0 10 5.07",
            "chevron-down" to "M6 9l6 6 6-6",
            "chevron-up" to "M18 15l-6-6-6 6",
            "columns-2" to "M5 3h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2z M12 3v18",
            "layout-grid" to "M3 3h7v7H3z M14 3h7v7h-7z M3 14h7v7H3z M14 14h7v7h-7z",
            "chevron-left" to "M15 18l-6-6 6-6",
            "plus" to "M12 5v14 M5 12h14",
            "minus" to "M5 12h14",
            "bookmark" to "M6 4a1 1 0 0 1 1-1h10a1 1 0 0 1 1 1v17l-6-4-6 4z",
            "history" to "M3 12a9 9 0 1 0 9-9 9.75 9.75 0 0 0-6.74 2.74L3 8 M3 3v5h5 M12 7v5l4 2",
            "circle-x" to "M12 2a10 10 0 1 0 0 20a10 10 0 1 0 0-20 M15 9l-6 6 M9 9l6 6",
            "route" to "M6 16a2 2 0 1 0 0 4a2 2 0 1 0 0-4 M18 4a2 2 0 1 0 0 4a2 2 0 1 0 0-4 M8 18h8.5a3 3 0 0 0 0-6h-9a3 3 0 0 1 0-6H16",
            "list" to "M8 6h13 M8 12h13 M8 18h13 M3 6h.01 M3 12h.01 M3 18h.01",
            "traffic-cone" to "M9.3 7l-4.3 13 M14.7 7l4.3 13 M9.3 7l1.5-4.3a1.3 1.3 0 0 1 2.4 0L14.7 7 M8 11h8 M6.5 15h11 M3 20h18v2H3z",
            "bluetooth" to "M6.5 6.5l11 11L12 23V1l5.5 5.5-11 11",
            "usb" to "M12 17v-14 M9 6l3-3 3 3 M12 14l-6-4V8 M12 16l6-4V9 M5 7a1 1 0 1 0 2 0a1 1 0 1 0 -2 0 M17 7h2v2h-2z M10 19a2 2 0 1 0 4 0a2 2 0 1 0 -4 0",
            "wifi" to "M2 8.82a15 15 0 0 1 20 0 M5 12.86a10 10 0 0 1 14 0 M8.5 16.5a5 5 0 0 1 7 0 M12 20h.01",
            "signal-zero" to "M2 20h.01",
            "signal-low" to "M2 20h.01 M7 20v-4",
            "signal-medium" to "M2 20h.01 M7 20v-4 M12 20v-8",
            "signal-high" to "M2 20h.01 M7 20v-4 M12 20v-8 M17 20V8",
            "signal" to "M2 20h.01 M7 20v-4 M12 20v-8 M17 20V8 M22 20V4",
            "move" to "M12 3v18 M3 12h18 M9 6l3-3 3 3 M9 18l3 3 3-3 M6 9l-3 3 3 3 M18 9l3 3-3 3",
            "skip-back" to "M19 20 9 12 19 4v16Z M5 19V5",
            "skip-forward" to "M5 4l10 8-10 8V4Z M19 5v14",
            "heart" to "M20.84 4.61a5.5 5.5 0 0 0-7.78 0L12 5.67l-1.06-1.06a5.5 5.5 0 0 0-7.78 7.78l1.06 1.06L12 21.23l7.78-7.78 1.06-1.06a5.5 5.5 0 0 0 0-7.78Z",
            "heart-off" to "M3 3l18 18 M10 5a5.5 5.5 0 0 1 2 1.7L13 5.6a5.5 5.5 0 0 1 7.8 7.8L18 16 M4 8a5.5 5.5 0 0 0 .2 5.4L12 21l3-3",
            "repeat" to "M17 2l4 4-4 4 M3 11V9a3 3 0 0 1 3-3h15 M7 22l-4-4 4-4 M21 13v2a3 3 0 0 1-3 3H3",
            "shuffle" to "M2 5h2.5a5 5 0 0 1 4.2 2.3l6.6 9.4a5 5 0 0 0 4.2 2.3H22 M18 15l4 4-4 4 M2 19h2.5a5 5 0 0 0 4.2-2.3l1-1.4 M14.3 8.7l1-1.4A5 5 0 0 1 19.5 5H22 M18 1l4 4-4 4",
            "download" to "M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4 M7 10l5 5 5-5 M12 15V3",
            "timer" to "M10 2h4 M12 14l3-3 M12 14m-8 0a8 8 0 1 0 16 0a8 8 0 1 0-16 0",
            "share" to "M12 16V3 M7 8l5-5 5 5 M4 13v6a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-6",
            "rewind" to "M11 19 2 12l9-7v14Z M22 19l-9-7 9-7v14Z",
            "fast-forward" to "M2 5l9 7-9 7V5Z M13 5l9 7-9 7V5Z",
            "square" to "M5 3h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2Z",
            "star" to "M12 3l2.8 5.7 6.2.9-4.5 4.4 1.1 6.2L12 17.3l-5.6 2.9 1.1-6.2L3 9.6l6.2-.9L12 3Z",
            "list-music" to "M3 6h12 M3 10h12 M3 14h8 M17 18V8l5-2v10 M13 18a2 2 0 1 0 4 0a2 2 0 1 0 -4 0 M18 16a2 2 0 1 0 4 0a2 2 0 1 0 -4 0",
            "audio-lines" to "M2 10v4 M6 6v12 M10 3v18 M14 8v8 M18 5v14 M22 10v4",
            "play" to "M6 3 20 12 6 21 6 3Z",
            "pause" to "M7 4h2q1 0 1 1v14q0 1 -1 1h-2q-1 0 -1 -1V5q0 -1 1 -1Z M15 4h2q1 0 1 1v14q0 1 -1 1h-2q-1 0 -1 -1V5q0 -1 1 -1Z"
        )
    }
}

private class MapsCheck(private val ctx:Context){
    private val mapScale=minOf(ctx.resources.displayMetrics.widthPixels/960f,ctx.resources.displayMetrics.heightPixels/540f).coerceIn(0.75f,2f)
    private fun mp(value:Int)=(value*mapScale+0.5f).toInt().coerceAtLeast(1)
    val status=TextView(ctx).apply { setTextColor(Color.WHITE); maxLines=3 }
    private val handler=android.os.Handler(android.os.Looper.getMainLooper())
    private var connection:ServiceConnection?=null
    private var mapTimeout: Runnable? = null

    private fun cancelMapTimeout() {
        mapTimeout?.let { handler.removeCallbacks(it) }
        mapTimeout = null
    }

    private fun armMapTimeout(owner: ServiceConnection, delay: Long, message: String) {
        cancelMapTimeout()
        val task = object : Runnable {
            override fun run() {
                if (mapTimeout !== this || connection !== owner) return
                mapTimeout = null
                if (waitingForFirstFrame) finish(message)
            }
        }
        mapTimeout = task
        handler.postDelayed(task, delay)
    }
    private var reader:android.media.ImageReader?=null
    private var surfaceCallback:ISurfaceCallback?=null
    private var manager:IAppManager?=null
    private var refresh:()->Unit={}
    private val picture=ImageView(ctx).apply { scaleType=ImageView.ScaleType.MATRIX }
    private var resizeMap:()->Unit={}
    private var recoverSurface:(Boolean)->Unit={}
    fun receivedFrames():Long = frameSerial
    private var frameSerial=0L
    private var frameFingerprint=0L
    @Volatile private var lastGpsAt=0L
    private var currentLocation:android.location.Location?=null
    private var providerLocation:android.location.Location?=null
    private val locationDetails=TextView(ctx).apply{
        visibility=View.GONE
        setTextColor(Color.WHITE)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,mp(16).toFloat())
        background=tile()
        setPadding(mp(16),mp(12),mp(16),mp(12))
        setOnClickListener{toggleLocationDetails()}
    }
    private val updateDetails=object:Runnable{
        override fun run(){
            if(locationDetails.visibility!=View.VISIBLE)return
            fun permission(pkg:String):String{
                fun has(name:String)=ctx.packageManager.checkPermission(name,pkg)==android.content.pm.PackageManager.PERMISSION_GRANTED
                return when{
                    has(android.Manifest.permission.ACCESS_FINE_LOCATION)->"точная"
                    has(android.Manifest.permission.ACCESS_COARSE_LOCATION)->"приблизительная"
                    else->"нет доступа"
                }
            }
            fun describe(fix:android.location.Location?):String{
                if(fix==null)return "нет данных"
                val age=((android.os.SystemClock.elapsedRealtimeNanos()-fix.elapsedRealtimeNanos)/1000000000L).coerceAtLeast(0)
                val accuracy=if(fix.hasAccuracy())"±${fix.accuracy.toInt()} м · " else ""
                return "$accuracy$age с назад"
            }
            val pkg="ru.dublgis.dgismobile"
            val background=ctx.packageManager.checkPermission(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION,pkg)==android.content.pm.PackageManager.PERMISSION_GRANTED
            val details=listOf(
                "Геолокация CarLink · ${permission(ctx.packageName)}",
                "Геолокация Навигатор · ${permission(pkg)}",
                "Фоновый доступ Навигатор · "+if(background)"есть" else "нет",
                "Последняя позиция · ${describe(currentLocation)}",
                "От Навигатор · ${describe(providerLocation)}"
            ).joinToString("\n")
            if (locationDetails.text.toString() != details) locationDetails.text = details
            handler.postDelayed(this, 5_000L)
        }
    }
    fun toggleLocationDetails(){
        handler.removeCallbacks(updateDetails)
        if(locationDetails.visibility==View.VISIBLE){
            locationDetails.visibility=View.GONE
            return
        }
        locationDetails.visibility=View.VISIBLE
        locationDetails.bringToFront()
        updateDetails.run()
    }
    fun hasFreshLocation():Boolean {
        val location=currentLocation ?: return false
        val age=android.os.SystemClock.elapsedRealtimeNanos()-location.elapsedRealtimeNanos
        return age in 0L..30_000_000_000L
    }
    private var localLocationListener:android.location.LocationListener?=null
    private fun useLocation(location:android.location.Location,fromProvider:Boolean){
        if(fromProvider){
            providerLocation=android.location.Location(location)
            lastGpsAt=android.os.SystemClock.elapsedRealtime()
        }
        val present=currentLocation
        if(present==null || location.elapsedRealtimeNanos>=present.elapsedRealtimeNanos){
            currentLocation=android.location.Location(location)
        }
    }
    private fun startPhoneLocation(){
        val manager=ctx.getSystemService(android.location.LocationManager::class.java)
        val fine=ctx.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)==android.content.pm.PackageManager.PERMISSION_GRANTED
        val coarse=ctx.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION)==android.content.pm.PackageManager.PERMISSION_GRANTED
        if(!fine && !coarse)return
        val listener=object:android.location.LocationListener{
            override fun onLocationChanged(location:android.location.Location){useLocation(location,false)}
            override fun onProviderEnabled(provider:String){}
            override fun onProviderDisabled(provider:String){}
            override fun onStatusChanged(provider:String?,status:Int,extras:android.os.Bundle?){}
        }
        localLocationListener=listener
        val providers=if(fine)listOf(android.location.LocationManager.GPS_PROVIDER,android.location.LocationManager.NETWORK_PROVIDER)
            else listOf(android.location.LocationManager.NETWORK_PROVIDER)
        for(provider in providers)runCatching{
            if(manager.isProviderEnabled(provider)){
                manager.getLastKnownLocation(provider)?.let{useLocation(it,false)}
                manager.requestLocationUpdates(provider,1000L,0f,listener,handler.looper)
            }
        }.onFailure{android.util.Log.w("CarLinkMaps","GPS смартфона: $provider",it)}
    }
    private fun stopPhoneLocation(){
        localLocationListener?.let{listener->
            runCatching{ctx.getSystemService(android.location.LocationManager::class.java).removeUpdates(listener)}
        }
        localLocationListener=null
    }
    private var visibleMapArea:Rect?=null
    private val resultRefresh=Runnable{if(connection!=null)refresh()}
    private val resultRefreshLate=Runnable{if(connection!=null)refresh()}
    private fun refreshResults(){
        handler.removeCallbacks(resultRefresh)
        handler.removeCallbacks(resultRefreshLate)
        handler.postDelayed(resultRefresh,700)
        handler.postDelayed(resultRefreshLate,2400)
    }
    private fun isLocationAction(title:String,resourceName:String,screen:String,ordinal:Int,iconId:String):Boolean{
        return MapHostConstraints.isLocationAction(title,resourceName,screen,ordinal,iconId=="растровая")
    }
    private var publishMapAreas:()->Unit={}
    private val mapAreaUpdate=Runnable{publishMapAreas()}
    private fun requestMapAreas(){
        handler.removeCallbacks(mapAreaUpdate)
        handler.postDelayed(mapAreaUpdate,100)
    }
    private fun mapContentFingerprint(bitmap:Bitmap):Long{
        var hash=1125899906842597L
        for(x in 0..8)for(y in 0..8){
            hash=hash*31+(bitmap.getPixel(x*(bitmap.width-1)/8,y*(bitmap.height-1)/8) and 0xffffff)
        }
        return hash
    }
    private fun mapActionCallback(name:String,locate:Boolean=false):OnDoneCallback{
        val owner=connection
        val before=frameSerial
        val fingerprint=frameFingerprint
        val scope=lastScreenType
        return actionDone(name,onAccepted={
            if(locate){updateMapMatrix();publishMapAreas()}
            requestMapAreas()
            handler.postDelayed({
                if(connection===owner && lastScreenType==scope){
                    val gpsAge=if(lastGpsAt>0)android.os.SystemClock.elapsedRealtime()-lastGpsAt else -1
                    android.util.Log.i("CarLinkMaps","Кнопка $name: новых кадров=${frameSerial-before}, изменение карты=${frameFingerprint!=fingerprint}, возраст GPS мс=$gpsAge")
                    if(frameSerial==before)expectRouteFrame(name)
                }
            },900)
        })
    }
    private val recoveryToken = Any()

    private fun cancelSurfaceRecovery() {
        handler.removeCallbacksAndMessages(recoveryToken)
    }

    private fun scheduleSurfaceRecovery(action: Runnable, delay: Long) {
        cancelSurfaceRecovery()
        handler.postAtTime(action, recoveryToken, android.os.SystemClock.uptimeMillis() + delay)
    }

    private var frameCheckSerial=0L
    private var awaitingRouteFrame=false
    private var panMode=false
    private var activeNavigation=false
    private var routeTrip:Trip?=null
    private var routeTemplate:NavigationTemplate?=null
    private var lastScreenType:Class<*>?=null
    private var surfaceAnnouncement=0L
    private fun expectRouteFrame(reason:String){
        val owner=connection ?: return
        val check=++frameCheckSerial
        val before=frameSerial
        awaitingRouteFrame=true
        scheduleSurfaceRecovery(first@{
            if(connection!==owner || check!=frameCheckSerial || frameSerial!=before)return@first
            android.util.Log.w("CarLinkMaps","Нет нового кадра после: $reason; повторная передача поверхности")
            picture.alpha=0.25f
            loader.visibility=View.VISIBLE
            recoverSurface(false)
            scheduleSurfaceRecovery(second@{
                if(connection!==owner || check!=frameCheckSerial || frameSerial!=before)return@second
                android.util.Log.w("CarLinkMaps","Карта не обновилась; замена поверхности без разрыва сеанса")
                recoverSurface(true)
            },1700)
        },1300)
    }
    private fun hasMapContent(bitmap:Bitmap):Boolean{
        val first=bitmap.getPixel(0,0) and 0xffffff
        for(x in 0..8)for(y in 0..8){
            if((bitmap.getPixel(x*(bitmap.width-1)/8,y*(bitmap.height-1)/8) and 0xffffff) != first)return true
        }
        return false
    }
    private val resize=Runnable { resizeMap() }
    private val inverse=Matrix()
    private fun updateMapMatrix(){
        val drawable=picture.drawable ?: return
        val w=picture.width.toFloat()
        val h=picture.height.toFloat()
        val sw=drawable.intrinsicWidth.toFloat()
        val sh=drawable.intrinsicHeight.toFloat()
        if(minOf(w,h,sw,sh)<=0f)return
        val scale=minOf(w/sw,h/sh)
        val matrix=Matrix().apply{
            setTranslate(-sw/2f,-sh/2f)
            postScale(scale,scale)
            postTranslate(w/2f,h/2f)
        }
        picture.imageMatrix=matrix
        matrix.invert(inverse)
    }
    private fun mapPoint(x:Float,y:Float):FloatArray{
        return floatArrayOf(x,y).also{inverse.mapPoints(it)}
    }
    private fun mapDelta(x:Float,y:Float):FloatArray{
        return floatArrayOf(x,y).also{inverse.mapVectors(it)}
    }
    private fun releaseSurface(afterRelease:()->Unit={}){
        val old=reader
        reader=null
        surfaceAnnouncement++
        if(old==null){afterRelease();return}
        val callback=surfaceCallback
        var released=false
        val release=Runnable{
            if(!released){
                released=true
                runCatching{old.close()}
                afterRelease()
            }
        }
        if(callback==null){release.run();return}
        handler.postDelayed(release,1500)
        fun finishRelease(){
            handler.post{handler.removeCallbacks(release);release.run()}
        }
        runCatching{
            callback.onSurfaceDestroyed(
                Bundleable.create(SurfaceContainer(old.surface,old.width,old.height,160)),
                object:IOnDoneCallback.Stub(){
                    override fun onSuccess(response:Bundleable?){finishRelease()}
                    override fun onFailure(error:Bundleable){finishRelease()}
                }
            )
        }.onFailure{handler.removeCallbacks(release);release.run()}
    }
    private fun gesture(name:String,send:(ISurfaceCallback)->Unit){
        val cb=surfaceCallback
        if(cb==null){android.util.Log.w("CarLinkMaps","$name: нет SurfaceCallback");return}
        runCatching{send(cb)}.onFailure{android.util.Log.e("CarLinkMaps",name,it)}
    }
    private fun scaleBy(factor:Float){
        android.util.Log.i("CarLinkMaps","Zoom $factor")
        val area=visibleMapArea
        val x=area?.exactCenterX() ?: (reader?.width?:picture.width)/2f
        val y=area?.exactCenterY() ?: (reader?.height?:picture.height)/2f
        gesture("Zoom"){it.onScale(x,y,factor)}
    }
    private val mapBadges=mutableListOf<Pair<Row,View>>()
    private val tapSlop=ViewConfiguration.get(ctx).scaledTouchSlop.coerceAtLeast(mp(6))
    private fun openTappedPlace(point:FloatArray):Boolean{
        if(mapBadges.isEmpty() || awaitingRouteFrame || pending!=null)return false
        val frame=(picture.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap ?: return false
        val x=point[0].toInt()
        val y=point[1].toInt()
        if(x !in 0 until frame.width || y !in 0 until frame.height)return false
        val radius=mp(72).coerceIn(80,144)
        val left=maxOf(0,x-radius)
        val top=maxOf(0,y-radius)
        val w=minOf(frame.width,x+radius)-left
        val h=minOf(frame.height,y+radius)-top
        val pixels=IntArray(w*h)
        frame.getPixels(pixels,0,w,left,top,w,h)
        val pin=MapPin.at(pixels,w,h,x-left,y-top) ?: return false
        val bitmap=Bitmap.createBitmap(48,48,Bitmap.Config.ARGB_8888)
        val canvas=Canvas(bitmap)
        val sample=IntArray(48*48)
        var best=0.0
        var second=0.0
        var target:View?=null
        for((row,view) in mapBadges){
            val badge=icon(row.image) ?: continue
            bitmap.eraseColor(Color.TRANSPARENT)
            badge.setBounds(0,0,48,48)
            badge.draw(canvas)
            bitmap.getPixels(sample,0,48,0,0,48,48)
            val score=MapPin.score(pin,MapPin.badge(sample,48))
            if(score>best){
                second=best
                best=score
                target=view
            }else second=maxOf(second,score)
        }
        val selected=target ?: return false
        if(best<0.69 || best-second<0.09 || !selected.isEnabled || !selected.isAttachedToWindow)return false
        return selected.performClick()
    }
    private var lastX=0f
    private var lastY=0f
    private var drag=false
    private var multi=false
    private val zoom=ScaleGestureDetector(ctx,object:ScaleGestureDetector.SimpleOnScaleGestureListener(){
        override fun onScale(d:ScaleGestureDetector):Boolean{
            val point=mapPoint(d.focusX,d.focusY)
            gesture("Pinch"){it.onScale(point[0],point[1],d.scaleFactor)}
            return true
        }
    })
    private var touching=false
    private var pending:TemplateWrapper?=null
    private var renderedTemplate:TemplateWrapper?=null
    private val providerChoices=ProviderChoices()
    private fun redrawChoices(){
        if(connection==null)return
        if(pending==null)pending=renderedTemplate
        if(!touching && !handler.hasCallbacks(flush))handler.post(flush)
    }
    private val flush=Runnable{
        if(!touching){
            val next=pending
            pending=null
            if(next!=null && connection!=null)runCatching{render(next)}.onFailure{android.util.Log.e("CarLinkMaps","UI",it)}
        }
    }
    val panel:FrameLayout=object:FrameLayout(ctx){
        override fun dispatchTouchEvent(ev:MotionEvent):Boolean{
            if(ev.actionMasked==MotionEvent.ACTION_DOWN){
                touching=true
                handler.removeCallbacks(flush)
                android.util.Log.d("CarLinkMaps","Касание карты")
            }
            val handled=super.dispatchTouchEvent(ev)
            if(ev.actionMasked==MotionEvent.ACTION_UP || ev.actionMasked==MotionEvent.ACTION_CANCEL){
                touching=false
                handler.postDelayed(flush,100)
            }
            return handled
        }
    }.apply{
        addView(picture,FrameLayout.LayoutParams(-1,-1))
        addView(status,FrameLayout.LayoutParams(-1,-2,Gravity.CENTER))
        status.gravity=Gravity.CENTER
        status.setOnClickListener{start()}
        picture.setOnTouchListener{v,event->
            v.parent.requestDisallowInterceptTouchEvent(true)
            when(event.actionMasked){
                MotionEvent.ACTION_DOWN->{lastX=event.x;lastY=event.y;drag=false;multi=false}
                MotionEvent.ACTION_POINTER_DOWN->multi=true
                MotionEvent.ACTION_MOVE->if(!multi && event.pointerCount==1){
                    val dx=lastX-event.x
                    val dy=lastY-event.y
                    if(drag || dx*dx+dy*dy>=tapSlop*tapSlop){
                        if(!drag)android.util.Log.i("CarLinkMaps","Pan")
                        drag=true
                        val delta=mapDelta(dx,dy)
                        gesture("Pan"){it.onScroll(delta[0],delta[1])}
                        lastX=event.x;lastY=event.y
                    }
                }
                MotionEvent.ACTION_UP->if(!drag && !multi){
                    val point=mapPoint(event.x,event.y)
                    val opened=runCatching{openTappedPlace(point)}.onFailure{
                        android.util.Log.w("CarLinkMaps","Выбор метки",it)
                    }.getOrDefault(false)
                    if(!opened)gesture("Tap"){it.onClick(point[0],point[1])}
                }
            }
            zoom.onTouchEvent(event)
            true
        }
        addOnLayoutChangeListener{_,l,t,r,b,ol,ot,oright,ob->
            if(r>l && b>t && (r-l!=oright-ol || b-t!=ob-ot)){
                if(connection==null)schedule()
                else {
                    handler.removeCallbacks(resize)
                    handler.postDelayed(resize,180)
                }
                updateMapMatrix()
                layoutOverlays()
            }
        }
        picture.addOnLayoutChangeListener{_,_,_,_,_,_,_,_,_->updateMapMatrix()}
        addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener{
            override fun onViewAttachedToWindow(v:View){schedule()}
            override fun onViewDetachedFromWindow(v:View){close()}
        })
    }
    private val routeCard=LinearLayout(ctx).apply{
        orientation=LinearLayout.VERTICAL
        visibility=View.GONE
        setPadding(16,12,16,12)
        background=tile()
    }
    private val routeManeuver=TextView(ctx).apply{
        setTextColor(Color.WHITE)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,26f)
        maxLines=3
        gravity=Gravity.CENTER_VERTICAL
    }
    private val routeLanes=ImageView(ctx).apply{
        scaleType=ImageView.ScaleType.FIT_CENTER
        visibility=View.GONE
    }
    private val routeEstimate=TextView(ctx).apply{
        setTextColor(0xffabe0ff.toInt())
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,24f)
        maxLines=3
    }
    private fun localizeArrival(text: String): String =
        text.replace(Regex("""(?i)\barrival\s+(?:in|at)\s+(?=\d{1,2}:\d{2}\b)"""), "прибытие в ")

    private fun rowText(value: androidx.car.app.model.CarText?): String {
        val raw = value?.toCharSequence() ?: return ""
        if (raw !is android.text.Spanned) return localizeArrival(raw.toString().trim())
        val result = StringBuilder(raw.toString())
        var boundary = raw.length
        val spans = raw.getSpans(0, raw.length, Any::class.java)
        for (span in spans.sortedByDescending { raw.getSpanStart(it) }) {
            val start = raw.getSpanStart(span)
            val end = raw.getSpanEnd(span)
            if (start < 0 || end < start || end > boundary) continue
            val label = when (span) {
                is androidx.car.app.model.DistanceSpan -> formatDistance(span.distance) ?: continue
                is androidx.car.app.model.DurationSpan -> {
                    val minutes = (span.durationSeconds + 59L) / 60L
                    when {
                        minutes < 60 -> "$minutes мин"
                        minutes % 60L == 0L -> "${minutes / 60} ч"
                        else -> "${minutes / 60} ч ${minutes % 60} мин"
                    }
                }
                else -> continue
            }
            result.replace(start, end, " $label ")
            boundary = start
        }
        return localizeArrival(result.toString().replace(Regex(" +"), " ").trim())
    }
    private fun formatDistance(distance:Distance?):String?{
        if(distance==null)return null
        val number=java.text.NumberFormat.getNumberInstance(java.util.Locale.forLanguageTag("ru-RU")).apply{
            maximumFractionDigits=1
            minimumFractionDigits=if(distance.displayUnit==Distance.UNIT_KILOMETERS_P1 || distance.displayUnit==Distance.UNIT_MILES_P1)1 else 0
        }.format(distance.displayDistance)
        val unit=when(distance.displayUnit){
            Distance.UNIT_METERS->"м"
            Distance.UNIT_KILOMETERS,Distance.UNIT_KILOMETERS_P1->"км"
            Distance.UNIT_MILES,Distance.UNIT_MILES_P1->"ми"
            Distance.UNIT_FEET->"фут"
            Distance.UNIT_YARDS->"ярд"
            else->return null
        }
        return "$number $unit"
    }
    private fun formatEstimate(estimate:TravelEstimate?):String{
        if(estimate==null)return ""
        val remaining=listOfNotNull(
            formatDistance(estimate.remainingDistance),
            RoutePresentation.remainingTime(estimate.remainingTimeSeconds)
        ).joinToString(" · ")
        val arrival=estimate.arrivalTimeAtDestination?.let{
            val time=java.time.Instant.ofEpochMilli(it.timeSinceEpochMillis)
                .atOffset(java.time.ZoneOffset.ofTotalSeconds(it.zoneOffsetSeconds))
                .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
            "Прибытие в $time"
        }
        return listOfNotNull(remaining.takeIf{it.isNotBlank()},arrival).joinToString("\n")
    }
    private fun updateRouteCard(){
        val nav=routeTemplate
        if(nav==null || keyboardOpen){routeCard.visibility=View.GONE;return}
        val info=nav.navigationInfo as? RoutingInfo
        val step=info?.currentStep ?: routeTrip?.steps?.firstOrNull()
        val distance=routeTrip?.stepTravelEstimates?.firstOrNull()?.remainingDistance ?: info?.currentDistance
        val cue=step?.cue?.toString()?.takeIf{it.isNotBlank()} ?: step?.road?.toString()
        val maneuver=listOfNotNull(formatDistance(distance),cue?.let(RoutePresentation::localize)).joinToString("\n")
        routeManeuver.text=maneuver
        val glyph=icon(step?.maneuver?.icon)
        routeManeuver.setCompoundDrawables(glyph,null,null,null)
        routeManeuver.compoundDrawablePadding=12
        routeManeuver.visibility=if(maneuver.isNotBlank() || glyph!=null)View.VISIBLE else View.GONE
        val lanes=icon(step?.lanesImage)
        routeLanes.setImageDrawable(lanes)
        routeLanes.visibility=if(lanes!=null)View.VISIBLE else View.GONE
        val estimate=routeTrip?.destinationTravelEstimates?.lastOrNull() ?: nav.destinationTravelEstimate
        routeEstimate.text=formatEstimate(estimate)
        routeEstimate.visibility=if(routeEstimate.text.isNotBlank())View.VISIBLE else View.GONE
        routeCard.visibility=if(routeManeuver.visibility==View.VISIBLE || routeLanes.visibility==View.VISIBLE || routeEstimate.visibility==View.VISIBLE)View.VISIBLE else View.GONE
    }
    private val controls=LinearLayout(ctx).apply{orientation=LinearLayout.VERTICAL}
    private val menu=LinearLayout(ctx).apply{orientation=LinearLayout.VERTICAL}
    private val scroll=android.widget.ScrollView(ctx).apply{addView(menu);visibility=View.GONE}
    private val visibleLists=mutableListOf<()->Unit>()
    private val reportedRanges=mutableMapOf<Int,Triple<Int,Int,Int>>()
    private fun reportVisibleItems(){
        if(connection==null || scroll.visibility!=View.VISIBLE)return
        visibleLists.forEach{it()}
    }
    private val loader=android.widget.ProgressBar(ctx).apply{indeterminateTintList=android.content.res.ColorStateList.valueOf(0xffabe0ff.toInt())}
    private data class Destination(val label:String,val lat:Double,val lon:Double)
    private var navigateTo:((Destination)->Unit)?=null
    private var destination:Destination?=null
    private var addresses=listOf<Destination>()
    private var searchingAddresses=false
    private var addressError=false
    private var addressSerial=0L
    private val worker=java.util.concurrent.ThreadPoolExecutor(0,1,15L,java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.ArrayBlockingQueue<Runnable>(1),java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy())
    private fun cancelAddressSearch(){
        addressSerial++
        addresses=emptyList()
        searchingAddresses=false
        addressError=false
        destination=null
        worker.queue.clear()
    }
    @Suppress("DEPRECATION")
    private fun scheduleAddresses(){
        val text=query.trim()
        if(text.length<3)return
        val serial=addressSerial
        searchingAddresses=true
        handler.postDelayed({
            if(serial==addressSerial && searchingAddresses){
                searchingAddresses=false
                addressError=true
                redrawChoices()
            }
        },8000L)
        handler.postDelayed({
            if(serial!=addressSerial)return@postDelayed
            val fix=currentLocation?.takeIf{hasFreshLocation()}
            worker.execute{
                val result=runCatching{
                    check(android.location.Geocoder.isPresent())
                    val service=android.location.Geocoder(ctx.applicationContext,java.util.Locale.forLanguageTag("ru-RU"))
                    val nearby=fix?.let{
                        service.getFromLocationName(text,6,(it.latitude-.45).coerceAtLeast(-90.0),
                            (it.longitude-.8).coerceAtLeast(-180.0),(it.latitude+.45).coerceAtMost(90.0),
                            (it.longitude+.8).coerceAtMost(180.0))
                    }
                    val hits=if(nearby.isNullOrEmpty())service.getFromLocationName(text,6) else nearby
                    hits.orEmpty().filter{it.hasLatitude() && it.hasLongitude()}.mapNotNull{hit->
                        hit.getAddressLine(0)?.takeIf{it.isNotBlank()}?.let{Destination(it,hit.latitude,hit.longitude)}
                    }.distinctBy{it.label}
                }
                handler.post{
                    if(serial==addressSerial){
                        addresses=result.getOrNull().orEmpty()
                        addressError=result.isFailure
                        searchingAddresses=false
                        redrawChoices()
                    }
                }
            }
        },650L)
    }
    private fun showDestination(point:Destination){
        destination=point
        redrawChoices()
    }
    private var addressOnly=false
    private var findButton:View?=null
    private var query=""
    private var activeSearch:androidx.car.app.model.SearchTemplate?=null
    private val searchDispatch=SearchDispatch()
    private var searchField:EditText?=null
    private var searchSubmitAfter=0L
    private var waitingForSearchResult=false
    private val clearSearchWaiting=Runnable{
        if(waitingForSearchResult){
            waitingForSearchResult=false
            redrawChoices()
        }
    }
    private fun awaitSearchResult(){
        waitingForSearchResult=true
        handler.removeCallbacks(clearSearchWaiting)
        handler.postDelayed(clearSearchWaiting,3500L)
    }
    private var keyboardOpen=false
    private var keyboardSymbols=false
    private var keyboardLatin=false
    private var gridMode=false
    private val keyboard=LinearLayout(ctx).apply{
        orientation=LinearLayout.VERTICAL
        setPadding(8,8,8,8)
        setBackgroundColor(0xff14191e.toInt())
        visibility=View.GONE
    }
    private val sendSearchChange=Runnable{dispatchSearch()}
    private fun dispatchSearch(){
        val search=activeSearch ?: return
        val delay=searchSubmitAfter-android.os.SystemClock.elapsedRealtime()
        val command=searchDispatch.next(allowSubmit=delay<=0L)
        if(command==null){
            if(delay>0L && searchDispatch.hasPendingSubmit()){
                handler.removeCallbacks(sendSearchChange)
                handler.postDelayed(sendSearchChange,delay)
            }
            return
        }
        val stage=if(command.kind==SearchDispatch.Kind.CHANGE)"Текст поиска" else "Отправка поиска"
        android.util.Log.i("CarLinkMaps","$stage: ${command.text.length} символов")
        val done=actionDone(stage,onAccepted={
            if(searchDispatch.complete(command,true)){
                redrawChoices()
                if(command.kind==SearchDispatch.Kind.CHANGE){
                    searchSubmitAfter=android.os.SystemClock.elapsedRealtime()+650L
                }
                refreshResults()
                handler.removeCallbacks(sendSearchChange)
                handler.post(sendSearchChange)
            }
        },onRejected={
            if(searchDispatch.complete(command,false)){
                waitingForSearchResult=false
                handler.post(sendSearchChange)
            }
        })
        runCatching{
            when(command.kind){
                SearchDispatch.Kind.CHANGE->search.searchCallbackDelegate.sendSearchTextChanged(command.text,done)
                SearchDispatch.Kind.SUBMIT->search.searchCallbackDelegate.sendSearchSubmitted(command.text,done)
            }
        }.onFailure{
            searchDispatch.complete(command,false)
            waitingForSearchResult=false
            showActionError("Поиск",it)
        }
    }
    private fun layoutOverlays(){
        if(panel.width<=0 || panel.height<=0)return
        val keyboardHeight=if(keyboardOpen)(panel.height*0.56f).toInt() else 0
        if(keyboard.layoutParams.height!=keyboardHeight)keyboard.layoutParams=FrameLayout.LayoutParams(-1,keyboardHeight,Gravity.BOTTOM)
        findButton?.visibility=if(keyboardOpen)View.GONE else View.VISIBLE
        keyboard.visibility=if(keyboardOpen)View.VISIBLE else View.GONE
        val cardWidth=minOf((panel.width*0.52f).toInt(),520).coerceAtLeast(1)
        if(routeCard.layoutParams.width!=cardWidth)routeCard.layoutParams=FrameLayout.LayoutParams(cardWidth,-2,Gravity.BOTTOM or Gravity.START).apply{setMargins(14,0,0,14)}
        updateRouteCard()
        fitMapControls()
        requestMapAreas()
        val width=(if(gridMode)panel.width-mp(75) else minOf(mp(400),(panel.width*(if(activeSearch!=null || addressOnly)0.73f else 0.52f)).toInt())).coerceAtLeast(1)
        val current=scroll.layoutParams as FrameLayout.LayoutParams
        if(current.width!=width || current.bottomMargin!=keyboardHeight+mp(10)){
            scroll.layoutParams=FrameLayout.LayoutParams(width,-2,Gravity.TOP or Gravity.START).apply{
                setMargins(mp(10),mp(10),0,keyboardHeight+mp(10))
            }
        }
    }
    private fun showKeyboard(show:Boolean){
        keyboardOpen=show
        layoutOverlays()
        if(show)keyboard.bringToFront()
    }
    private fun submitSearch(){
        if(addressOnly){
            showKeyboard(false)
            if(!searchingAddresses && addresses.isEmpty()){
                cancelAddressSearch()
                scheduleAddresses()
            }
            redrawChoices()
            return
        }
        if(activeSearch==null)return
        handler.removeCallbacks(sendSearchChange)
        showKeyboard(false)
        searchField?.clearFocus()
        if(query.isNotBlank())awaitSearchResult()
        searchDispatch.submit(query.trim())
        dispatchSearch()
    }
    private var keyboardUpper=false
    private fun buildKeyboard(){
        keyboard.removeAllViews()
        val letters=mutableListOf<Pair<android.widget.TextView,String>>()
        fun toggleCase(button:View){
            keyboardUpper=!keyboardUpper
            button.isSelected=keyboardUpper
            button.alpha=if(keyboardUpper)1f else 0.72f
            letters.forEach{(label,letter)->label.text=if(keyboardUpper)letter.uppercase() else letter}
        }
        fun row(values:List<String>,action:(String)->Unit){
            val line=LinearLayout(ctx)
            keyboard.addView(line,LinearLayout.LayoutParams(-1,0,1f))
            for(value in values){
                val icon=when(value){
                    "Shift"->"arrow-up"
                    "⌄"->"chevron-down"
                    "⌫"->"delete"
                    "Пробел"->"space"
                    "Найти"->"search"
                    else->null
                }
                val key:View=if(icon!=null) android.widget.ImageButton(ctx).apply{
                    setImageDrawable(Lucide(icon,mp(30)))
                    scaleType=android.widget.ImageView.ScaleType.CENTER_INSIDE
                } else android.widget.TextView(ctx).apply{
                    if(value.length==1 && value[0].isLetter())letters.add(this to value)
                    text=if(keyboardUpper)value.uppercase() else value
                    gravity=Gravity.CENTER
                    includeFontPadding=false
                    setTextColor(Color.WHITE)
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,mp(if(value.length>1)18 else 24).toFloat())
                }
                key.contentDescription=when(value){
                    "⌄"->"Свернуть клавиатуру"
                    "⌫"->"Удалить символ"
                    else->value
                }
                key.setPadding(0,0,0,0)
                key.isFocusable=false
                val fill=GradientDrawable().apply{
                    cornerRadius=mp(12).toFloat()
                    setColor(when{
                        value=="Найти"->0xff176bd5.toInt()
                        icon=="space"->0xff354357.toInt()
                        icon!=null || value.length>1->0xff202d40.toInt()
                        else->0xff303e51.toInt()
                    })
                }
                key.background=android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x55ffffff),fill,null)
                if(value=="Shift"){
                    key.contentDescription="Верхний регистр"
                    key.isSelected=keyboardUpper
                    key.alpha=if(keyboardUpper)1f else 0.72f
                    key.setOnClickListener{toggleCase(it)}
                }else key.setOnClickListener{action(value)}
                if(value=="⌫")key.setOnLongClickListener{searchField?.text?.clear();true}
                val weight=when(value){"Пробел"->3.6f;"Найти"->1.65f;else->1.2f}
                line.addView(key,LinearLayout.LayoutParams(0,-1,weight).apply{val gap=mp(3);setMargins(gap,gap,gap,gap)})
            }
        }
        fun insert(value:String){
            val field=searchField ?: return
            val start=field.selectionStart.coerceIn(0,field.length())
            val end=field.selectionEnd.coerceIn(start,field.length())
            if(value=="⌫"){
                if(start!=end)field.text.delete(start,end)
                else if(start>0)field.text.delete(start-1,start)
            }else field.text.replace(start,end,if(value=="Пробел")" " else if(keyboardUpper)value.uppercase() else value)
        }
        val rows=if(keyboardSymbols)listOf("12345","67890","-/.,№") else if(keyboardLatin)listOf("qwertyuiop","asdfghjkl","zxcvbnm")else listOf("йцукенгшщзх","фывапролджэ","ячсмитьбюёъ")
        rows.forEach{row(it.map{letter->letter.toString()},::insert)}
        row((if(keyboardSymbols)emptyList<String>() else listOf("Shift"))+listOf(if(keyboardSymbols) (if(keyboardLatin)"ABC" else "АБВ") else "123",if(keyboardLatin)"РУС" else "ENG","Пробел","⌫","Найти","⌄")){value->
            when(value){
                "123","АБВ","ABC"->{keyboardSymbols=!keyboardSymbols;buildKeyboard()}
                "РУС","ENG"->{keyboardSymbols=false;keyboardLatin=!keyboardLatin;buildKeyboard()}
                "Найти"->submitSearch()
                "⌄"->showKeyboard(false)
                else->insert(value)
            }
        }
    }
    private fun showActionError(name:String,error:Throwable){
        android.util.Log.e("CarLinkMaps",name,error)
        Toast.makeText(ctx,"Навигатор: действие не выполнено",Toast.LENGTH_SHORT).show()
    }
    private fun actionDone(name:String,onAccepted:()->Unit={},onRejected:()->Unit={}):OnDoneCallback{
        val owner=connection
        val requested=requestSerial
        interactionSerial++
        pending=null
        return object:OnDoneCallback{
            override fun onSuccess(response:Bundleable?){
                handler.post{
                    if(connection===owner && owner!=null){
                        android.util.Log.i("CarLinkMaps","Действие принято: $name")
                        onAccepted()
                        handler.postDelayed({if(connection===owner && requestSerial==requested)refresh()},150)
                    }
                }
            }
            override fun onFailure(response:Bundleable){
                handler.post{
                    if(connection===owner && owner!=null){
                        android.util.Log.e("CarLinkMaps","Действие $name: "+runCatching{(response.get() as? FailureResponse)?.stackTrace}.getOrNull())
                        onRejected()
                        Toast.makeText(ctx,"Навигатор: действие отклонено",Toast.LENGTH_SHORT).show()
                        if(requestSerial==requested)refresh()
                    }
                }
            }
        }
    }
    private fun tile(color:Int=0xf019222b.toInt(),radius:Int=16)=GradientDrawable().apply{
        cornerRadius=mp(radius).toFloat()
        setColor(color)
        setStroke(1,0x337d93a3)
    }
    private fun actionBackground(side:Boolean,primary:Boolean=false,danger:Boolean=false):android.graphics.drawable.Drawable{
        val radius=if(side)18 else 14
        val normal=when{
            primary->0xffa5ddff.toInt()
            danger->0xf04b2930.toInt()
            else->0xf019222b.toInt()
        }
        val states=android.graphics.drawable.StateListDrawable().apply{
            addState(intArrayOf(-android.R.attr.state_enabled),tile(0xe01a2128.toInt(),radius))
            addState(intArrayOf(android.R.attr.state_activated),tile(0xf03b5669.toInt(),radius))
            addState(intArrayOf(),tile(normal,radius))
        }
        return android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(if(primary)0x28000000 else 0x44a5ddff),states,null
        )
    }
    init{
        panel.setBackgroundColor(0xff14191e.toInt())
        panel.addView(loader,FrameLayout.LayoutParams(54,54,Gravity.CENTER))
        panel.addView(scroll,FrameLayout.LayoutParams(300,-2).apply{setMargins(mp(10),mp(10),0,mp(10))})
        scroll.setOnScrollChangeListener{_,_,_,_,_->reportVisibleItems()}
        scroll.addOnLayoutChangeListener{_,_,_,_,_,_,_,_,_->reportVisibleItems();requestMapAreas()}
        panel.addView(android.widget.ScrollView(ctx).apply{
            isVerticalScrollBarEnabled=false
            overScrollMode=View.OVER_SCROLL_NEVER
            addView(controls)
        },FrameLayout.LayoutParams(mp(55),-2,Gravity.END or Gravity.CENTER_VERTICAL).apply{setMargins(0,mp(9),mp(10),mp(9))})
        routeCard.addView(routeManeuver,LinearLayout.LayoutParams(-1,-2))
        routeCard.addView(routeLanes,LinearLayout.LayoutParams(-1,64))
        routeCard.addView(routeEstimate,LinearLayout.LayoutParams(-1,-2))
        panel.addView(routeCard,FrameLayout.LayoutParams(300,-2,Gravity.BOTTOM or Gravity.START).apply{setMargins(14,0,0,14)})
        routeCard.addOnLayoutChangeListener{_,_,_,_,_,_,_,_,_->requestMapAreas()}
        panel.addView(locationDetails,FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        panel.addView(keyboard,FrameLayout.LayoutParams(-1,0,Gravity.BOTTOM))
        buildKeyboard()
    }
    private fun icon(value:Any?):android.graphics.drawable.Drawable?{
        val carIcon=value as? androidx.car.app.model.CarIcon ?: return null
        val compat=carIcon.icon ?: return null
        val drawable=runCatching{compat.loadDrawable(ctx)}.getOrNull()
            ?: runCatching{
                if(compat.type==androidx.core.graphics.drawable.IconCompat.TYPE_RESOURCE){
                    compat.loadDrawable(ctx.createPackageContext(compat.resPackage,0))
                }else null
            }.getOrNull()
        return drawable?.mutate()?.apply{setBounds(0,0,42,42)}
    }
    private fun key(parent:LinearLayout,title:String,image:Any?=null,semanticIcon:String?=null,action:()->Unit):View{
        val side=parent===controls
        val displayTitle=RoutePresentation.localize(title)
        val mapped=semanticIcon ?: MapActionGlyph.resolve(displayTitle)
        val primary=!side && displayTitle in setOf("Найти","Начать маршрут")
        val danger=displayTitle=="Завершить"
        val ink=when{
            primary->0xff102432.toInt()
            danger->0xffffc5cc.toInt()
            else->0xffeaf0f4.toInt()
        }
        val glyph=mapped?.let{Lucide(it,mp(if(side)31 else 25)).apply{
            setBounds(0,0,mp(if(side)31 else 25),mp(if(side)31 else 25))
            colorFilter=PorterDuffColorFilter(ink,PorterDuff.Mode.SRC_IN)
        }} ?: icon(image)?.apply {
            setBounds(0,0,mp(if(side)26 else 24),mp(if(side)26 else 24))
        }
        val view:View=if(side && glyph!=null){
            ImageButton(ctx).apply{
                setImageDrawable(glyph)
                scaleType=ImageView.ScaleType.FIT_CENTER
                setPadding(mp(13),mp(13),mp(13),mp(13))
                contentDescription=displayTitle
                stateListAnimator=null
            }
        }else Button(ctx).apply{
            minimumHeight=0;minimumWidth=0;includeFontPadding=false;backgroundTintList=null
            isAllCaps=false;minWidth=0;stateListAnimator=null
            contentDescription=displayTitle
            text=displayTitle
            typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
            gravity=if(side || primary)Gravity.CENTER else Gravity.CENTER_VERTICAL
            setTextColor(ink)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,mp(if(side)24 else 19).toFloat())
            if(glyph!=null){
                setCompoundDrawables(glyph,null,null,null)
                compoundDrawablePadding=mp(10)
            }
            if(side)setPadding(0,0,0,0)else setPadding(mp(14),mp(10),mp(12),mp(10))
            minHeight=if(side)0 else mp(58)
            maxLines=if(side)2 else 4
        }
        view.background=actionBackground(side,primary,danger)
        view.setOnClickListener{
            android.util.Log.i("CarLinkMaps","Нажатие: "+title.takeIf{side}.orEmpty())
            runCatching{action()}.onFailure{showActionError(title,it)}
        }
        parent.addView(view,LinearLayout.LayoutParams(-1,if(side)mp(62) else -2).apply{bottomMargin=mp(6)})
        return view
    }
    private fun fitMapControls(){
        val count=controls.childCount
        if(count==0 || panel.height<=0)return
        val gap=mp(6)
        val height=((panel.height-mp(18)-gap*count)/count).coerceIn(mp(48),mp(55))
        for(i in 0 until count){
            val child=controls.getChildAt(i)
            val layout=child.layoutParams as LinearLayout.LayoutParams
            if(layout.height!=height || layout.bottomMargin!=gap){
                layout.height=height
                layout.bottomMargin=gap
                child.layoutParams=layout
            }
            child.alpha=if(child.isEnabled)1f else 0.48f
            if(child is ImageButton){
                val padding=(height*0.22f).toInt()
                child.setPadding(padding,padding,padding,padding)
            }
        }
    }
    private fun checkableRow(title:String,checked:Boolean,enabled:Boolean,radio:Boolean,action:()->Unit){
        val line=LinearLayout(ctx).apply{
            gravity=Gravity.CENTER_VERTICAL
            setPadding(mp(14),mp(10),mp(14),mp(10))
            minimumHeight=mp(64)
            background=actionBackground(false)
            isEnabled=enabled
        }
        val mark=object:View(ctx){
            private val ink=Paint(Paint.ANTI_ALIAS_FLAG).apply{
                strokeWidth=mp(2).toFloat()
                strokeCap=Paint.Cap.ROUND
                strokeJoin=Paint.Join.ROUND
            }
            override fun onDraw(canvas:Canvas){
                val size=width.toFloat()
                val r=if(radio)size/2 else size*.22f
                ink.color=if(checked)0xffabe0ff.toInt() else 0xffa4afbf.toInt()
                ink.style=Paint.Style.STROKE
                val inset=ink.strokeWidth/2
                canvas.drawRoundRect(inset,inset,size-inset,size-inset,r,r,ink)
                if(!checked)return
                if(radio){
                    ink.style=Paint.Style.FILL
                    canvas.drawCircle(size/2,size/2,size*.24f,ink)
                }else{
                    canvas.drawLine(size*.23f,size*.5f,size*.43f,size*.7f,ink)
                    canvas.drawLine(size*.43f,size*.7f,size*.78f,size*.31f,ink)
                }
            }
        }
        line.addView(TextView(ctx).apply{
            text=RoutePresentation.localize(title)
            setTextColor(Color.WHITE)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,mp(18).toFloat())
            includeFontPadding=false
        },LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=mp(14)})
        line.addView(mark,LinearLayout.LayoutParams(mp(24),mp(24)))
        line.alpha=if(enabled)1f else .55f
        line.contentDescription=title
        line.accessibilityDelegate=object:View.AccessibilityDelegate(){
            override fun onInitializeAccessibilityNodeInfo(host:View,info:android.view.accessibility.AccessibilityNodeInfo){
                super.onInitializeAccessibilityNodeInfo(host,info)
                info.className=if(radio)RadioButton::class.java.name else CheckBox::class.java.name
                info.isCheckable=true
                info.isChecked=checked
            }
        }
        if(enabled && !(radio && checked))line.setOnClickListener{
            line.isEnabled=false
            runCatching{action()}.onFailure{line.isEnabled=true;showActionError("Настройка",it)}
        }
        menu.addView(line,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=mp(6)})
    }
    private fun collapsePlacesMenu() {
        val button = key(menu, if (historyExpanded) "Свернуть список" else "Избранное и места", semanticIcon = if (historyExpanded) "chevron-up" else "chevron-down") {
            toggleHistory()
        }
        menu.removeView(button)
        menu.addView(button, 0)
        if (!historyExpanded) {
            for (index in 1 until menu.childCount) menu.getChildAt(index).visibility = View.GONE
            visibleLists.clear()
            mapBadges.clear()
        }
    }

    private var historyExpanded = false

    private fun toggleHistory() {
        historyExpanded = !historyExpanded
        scroll.scrollTo(0, 0)
        redrawChoices()
    }

    private fun render(wrapper:TemplateWrapper){
        val t=wrapper.template
        renderedTemplate=wrapper
        android.util.Log.i("CarLinkMaps","Экран: "+t.javaClass.name)
        val previousType=lastScreenType
        lastScreenType=t.javaClass
        routeTemplate=t as? NavigationTemplate
        val mapScreen=t.javaClass.simpleName in setOf("NavigationTemplate","MapTemplate","MapWithContentTemplate","PlaceListNavigationTemplate","RoutePreviewNavigationTemplate")
        if(mapScreen && previousType!=null && previousType!=lastScreenType &&
            (activeNavigation || routeTemplate!=null || previousType==NavigationTemplate::class.java)){
            expectRouteFrame("смена шаблона навигации")
        }else if(!mapScreen && awaitingRouteFrame){
            awaitingRouteFrame=false
            frameCheckSerial++
            picture.alpha=1f
            loader.visibility=View.GONE
        }
        if(previousType!=lastScreenType)reportedRanges.clear()
        mapBadges.clear()
        visibleLists.clear()
        controls.removeAllViews()
        menu.removeAllViews()
        findButton=null

        val previousScroll=if(previousType==lastScreenType)scroll.scrollY else 0
        fun read(obj:Any?,method:String):Any?=runCatching{obj?.javaClass?.getMethod(method)?.invoke(obj)}.getOrNull()
        val seen=providerIdentitySet<Action>()
        val sourceSeen=providerIdentitySet<Any>()
        val content=read(t,"getContentTemplate")?:t
        val mapController=read(t,"getMapController")
        val panDelegate=(read(mapController,"getPanModeDelegate") ?: read(t,"getPanModeDelegate")) as? PanModeDelegate
        if(panDelegate==null || previousType!=lastScreenType)panMode=false
        var hasBack=false
        var hasPan=false
        val navigate=read(content,"getNavigateAction") as? Action
        var nativeMapButtons=0
        fun action(a:Action,target:LinearLayout?=null){
            if(!seen.add(a))return
            val click=a.onClickDelegate
            val title=if(a===navigate)"Начать маршрут" else a.title?.toString().orEmpty()
            val isBack=a.type==Action.TYPE_BACK
            val isPan=a.type==Action.TYPE_PAN
            if(isBack && hasBack || isPan && hasPan)return
            if(click==null && !isBack && !(isPan && panDelegate!=null))return
            if(isBack)hasBack=true
            if(isPan)hasPan=true
            val parent=target ?: if(title.isBlank())controls else menu
            val name=title.ifBlank{when{
                isBack->"‹"
                isPan->"Перемещение карты"
                else->"⋯"
            }}
            val mapButton=parent===controls && !isBack && !isPan
            val iconId=runCatching{
                val compat=a.icon?.icon
                if(compat?.type==androidx.core.graphics.drawable.IconCompat.TYPE_RESOURCE)
                    compat.resPackage+":"+compat.resId else "растровая"
            }.getOrDefault("неизвестная")
            val resourceName=runCatching{
                val compat=a.icon?.icon
                if(compat?.type==androidx.core.graphics.drawable.IconCompat.TYPE_RESOURCE)
                    ctx.packageManager.getResourcesForApplication(compat.resPackage).getResourceEntryName(compat.resId)
                else ""
            }.getOrDefault("")
            val mapButtonName=if(title.isNotBlank())title else "№${controls.childCount+1} [$iconId]"
            val locate=mapButton && isLocationAction(title,resourceName,t.javaClass.simpleName,controls.childCount+1,iconId)
            val glyph=when{
                locate->"locate-fixed"
                isPan->"move"
                isBack->"chevron-left"
                else->MapActionGlyph.resolve(title,resourceName)
            }
            if(mapButton || glyph=="plus" || glyph=="minus")nativeMapButtons++
            val view=key(parent,if(locate)"Моё местоположение" else name,a.icon,glyph){
                when{
                    isBack->goBack()
                    isPan && panDelegate!=null->{
                        val entering=!panMode
                        val owner=connection
                        val callback=actionDone("Перемещение карты")
                        panDelegate.sendPanModeChanged(entering,object:OnDoneCallback{
                            override fun onSuccess(response:Bundleable?){
                                handler.post{if(connection===owner)panMode=entering}
                                callback.onSuccess(response)
                            }
                            override fun onFailure(response:Bundleable){callback.onFailure(response)}
                        })
                    }
                    else->click?.sendClick(if(mapButton)mapActionCallback(mapButtonName,locate) else actionDone(title.ifBlank{"Кнопка карты"}))
                }
            }
            view.isEnabled=a.isEnabled
            view.alpha=if(a.isEnabled)1f else 0.48f
            view.isActivated=isPan && panMode
        }
        fun actions(obj:Any?,target:LinearLayout?=null){
            (obj as? List<*>)?.filterIsInstance<Action>()?.forEach{action(it,target)}
        }
        if(navigate!=null)action(navigate,menu)
        for(item in listOf(t,content,mapController).filterNotNull()){
            if(!sourceSeen.add(item))continue
            actions(read(read(item,"getActionStrip"),"getActions"))
            actions(read(read(item,"getMapActionStrip"),"getActions"),controls)
            actions(read(item,"getActions"))
            val header=read(item,"getHeader")
            actions(read(header,"getEndHeaderActions"))
            (read(header,"getStartHeaderAction") as? Action)?.let{action(it,controls)}
            (read(item,"getHeaderAction") as? Action)?.let{action(it,controls)}
        }
        android.util.Log.i("CarLinkMaps","Действия шаблона: ${seen.size}; кнопок карты: ${controls.childCount}")
        if(mapScreen && content !is androidx.car.app.model.SearchTemplate && content !is androidx.car.app.model.GridTemplate){
            // 2GIS also sends unlabelled bitmap buttons. Keep its original zoom callbacks.
            if(nativeMapButtons==0){
                key(controls,"+"){scaleBy(1.5f)}
                key(controls,"−"){scaleBy(1f/1.5f)}
            }
        }
        val grid=content is androidx.car.app.model.GridTemplate
        gridMode=grid
        val pane=read(content,"getPane")
        val scopeParts=mutableListOf(t.javaClass.name,content.javaClass.name)
        scopeParts.addAll(wrapper.templateInfosForScreenStack.drop(1).map{it.templateId})
        read(content,"getTitle")?.let{scopeParts.add(it.toString())}
        read(read(content,"getHeader"),"getTitle")?.let{scopeParts.add(it.toString())}
        fun scopeRows(rows:List<*>?){
            rows?.forEach{row->if(row is Row)scopeParts.add(row.title.toString())}
        }
        scopeRows(read(pane,"getRows") as? List<*>)
        for(method in listOf("getSingleList","getItemList","getRouteList","getPlaceList")){
            scopeRows((read(content,method) as? ItemList)?.items)
        }
        (read(content,"getSectionedLists") as? List<*>)?.forEach{section->
            scopeRows((read(section,"getItemList") as? ItemList)?.items)
        }
        providerChoices.enter(scopeParts.joinToString("\u001f"))
        actions(read(pane,"getActions"))
        fun note(value:Any?){
            if(value==null)return
            menu.addView(TextView(ctx).apply{
                text=RoutePresentation.localize(value.toString());setTextColor(0xffc7d1dc.toInt());background=tile()
                setPadding(mp(14),mp(11),mp(14),mp(11));setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,mp(17).toFloat())
            })
        }
        val providerMessage=read(content,"getMessage")
        if(providerMessage!=null)android.util.Log.i("CarLinkMaps","Сообщение от Навигатор: ${content.javaClass.simpleName}; длина=${providerMessage.toString().length}")
        val emptyMessage=providerMessage?.toString()?.contains("ничего не найдено",true)==true
        val routePreview=content.javaClass.simpleName=="RoutePreviewNavigationTemplate"
        val emptyRoute=routePreview && navigate==null && read(content,"isLoading")!=true
        val emptyPlaces=mapScreen && (read(content,"getItemList") as? ItemList)?.let{it.items.isEmpty() && it.noItemsMessage!=null}==true
        if(!emptyMessage && !emptyRoute && !emptyPlaces)addressOnly=false
        if(emptyMessage && activeSearch!=null && query.isNotBlank())addressOnly=true
        if(content !is androidx.car.app.model.SearchTemplate && !addressOnly)note(providerMessage)
        if((emptyMessage || emptyRoute) && !addressOnly && content !is androidx.car.app.model.SearchTemplate){
            key(menu,"Указать адрес"){addressOnly=true;showKeyboard(true);redrawChoices()}
        }
        if(navigate!=null && read(content,"isLoading")==true)note("Построение маршрута…")
        if(content is androidx.car.app.model.MessageTemplate || grid){
            cancelMapTimeout();loader.visibility=View.GONE
        }
        fun choose(key:String,value:Int,action:(OnDoneCallback)->Unit){
            val change=providerChoices.begin(key,value)
            val callback=actionDone("Настройка",onAccepted={
                if(providerChoices.complete(key,change.token,true)){
                    redrawChoices()
                    if(key.contains("мини",true) && key.contains("карт",true)){
                        recoverSurface(false)
                        publishMapAreas()
                        expectRouteFrame("Мини-карта")
                    }
                }
                refreshResults()
            },onRejected={
                if(providerChoices.complete(key,change.token,false))redrawChoices()
            })
            try{action(callback)}catch(error:Exception){
                providerChoices.complete(key,change.token,false)
                redrawChoices()
                throw error
            }
            redrawChoices()
        }
        fun renderRow(row:Row,list:ItemList?=null,index:Int=-1,group:String="pane"){
            val title = (listOf(row.title) + row.texts)
                .map { rowText(it) }
                .filter { it.isNotBlank() }
                .joinToString("\n")
                .ifBlank { if (routePreview) "Маршрут ${index + 1}" else "Вариант ${index + 1}" }
            val toggle=row.toggle
            val selection=list?.onSelectedDelegate
            val click=row.onClickDelegate
            when{
                toggle!=null->{
                    val key="$group:$index:${row.title}"
                    val actual=if(toggle.isChecked)1 else 0
                    val choice=providerChoices.get(key,actual)
                    val value=choice?.value ?: actual
                    checkableRow(title,value==1,row.isEnabled && toggle.isEnabled && (choice?.acknowledged!=false),false){
                        val target=1-value
                        android.util.Log.i("CarLinkMaps","Переключатель: $title → $target")
                        choose(key,target){toggle.onCheckedChangeDelegate.sendCheckedChange(target==1,it)}
                    }
                }
                list!=null && selection!=null->{
                    val key="$group:selected"
                    val choice=providerChoices.get(key,list.selectedIndex)
                    val selected=choice?.value ?: list.selectedIndex
                    checkableRow(title,selected==index,row.isEnabled && choice?.acknowledged!=false,true){
                        android.util.Log.i("CarLinkMaps","Выбран пункт $index: $title")
                        choose(key,index){selection.sendSelected(index,it)}
                    }
                }
                click!=null->key(menu,title,row.image){
                    showKeyboard(false)
                    click.sendClick(actionDone("Строка",onAccepted={refreshResults()}))
                }.isEnabled=row.isEnabled
                else->note(title)
            }
        }
        (read(pane,"getRows") as? List<*>)?.forEachIndexed{index,row->
            if(row is Row)renderRow(row,index=index)else note(read(row,"getTitle"))
        }
        val search=content as? androidx.car.app.model.SearchTemplate
        if(search!=null || addressOnly){
            val entering=activeSearch==null && !addressOnly
            activeSearch=search
            if(entering && search!=null){
                query=search.initialSearchText.orEmpty()
                keyboardOpen=search.isShowKeyboardByDefault
                searchSubmitAfter=0L
                val requestInitial=query.isNotBlank() && search.itemList?.items.isNullOrEmpty()
                searchDispatch.start(query,requestInitial)
                if(requestInitial){
                    scheduleAddresses()
                    handler.removeCallbacks(sendSearchChange)
                    handler.postDelayed(sendSearchChange,200)
                }
            }
            val cursor=searchField?.selectionStart?.coerceIn(0,query.length) ?: query.length
            val field=EditText(ctx).apply{
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,mp(20).toFloat())
                hint=search?.searchHint ?: "Куда?"
                setSingleLine()
                showSoftInputOnFocus=false
                imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
                background=tile()
                setPadding(mp(14),mp(10),mp(14),mp(10))
                setCompoundDrawables(Lucide("search",mp(22)).apply{
                    setBounds(0,0,mp(22),mp(22))
                    colorFilter=PorterDuffColorFilter(0xffa4afbf.toInt(),PorterDuff.Mode.SRC_IN)
                },null,null,null)
                compoundDrawablePadding=mp(10)
                setTextColor(0xffeaf0f4.toInt());setHintTextColor(0xffa4afbf.toInt())
                setText(query);setSelection(cursor)
                setOnClickListener{showKeyboard(true)}
                setOnEditorActionListener{_,_,_->submitSearch();true}
            }
            searchField=field
            field.addTextChangedListener(object:android.text.TextWatcher{
                override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
                override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){
                    query=s.toString()
                    cancelAddressSearch()
                    scroll.scrollTo(0,0)
                    if(addressOnly){
                        scheduleAddresses()
                        redrawChoices()
                        return
                    }
                    awaitSearchResult()
                    searchDispatch.edit(query)
                    handler.removeCallbacks(sendSearchChange)
                    handler.postDelayed(sendSearchChange,180)
                    scheduleAddresses()
                }
                override fun afterTextChanged(s:android.text.Editable?){}
            })
            val point=destination
            if(point!=null){
                menu.removeAllViews()
                note("Из текущего местоположения")
                note(point.label)
                key(menu,"Начать маршрут"){
                    destination=null
                    navigateTo?.invoke(point)
                    redrawChoices()
                }
                key(menu,"Изменить адрес"){destination=null;showKeyboard(true);redrawChoices()}
                scroll.visibility=View.VISIBLE
                scroll.scrollTo(0,0)
                layoutOverlays()
                return
            }
            menu.addView(field,0,LinearLayout.LayoutParams(-1,mp(54)).apply{bottomMargin=mp(6)})
            findButton=key(menu,"Найти"){submitSearch()}
            android.util.Log.i("CarLinkMaps","Результаты поиска: ${search?.itemList?.items?.size ?: 0}; загрузка: ${search?.isLoading==true}")
            if(search?.isLoading==false && !search?.itemList?.items.isNullOrEmpty() &&
                !searchDispatch.hasPendingChange()){
                waitingForSearchResult=false
                handler.removeCallbacks(clearSearchWaiting)
            }
            if(search?.itemList?.items.isNullOrEmpty() || searchDispatch.hasPendingChange()){
                if(query.isBlank())note("Введите улицу и номер дома")
                else if(addresses.isNotEmpty()){
                    note("Адреса · Android")
                    for(address in addresses)key(menu,address.label){
                        if(address !in addresses)return@key
                        showKeyboard(false)
                        showDestination(address)
                    }
                }else if(waitingForSearchResult || searchingAddresses || search?.isLoading==true)note("Поиск…")
                else if(query.trim().length<3)note("Введите минимум три символа")
                else note(if(addressError)"Сервис адресов недоступен" else "Уточните город, улицу и номер дома")
            }
        }else{
            handler.removeCallbacks(sendSearchChange)
            cancelAddressSearch()
            activeSearch=null;searchField=null;keyboardOpen=false;query=""
            searchDispatch.clear()
            searchSubmitAfter=0L
            waitingForSearchResult=false
            handler.removeCallbacks(clearSearchWaiting)
        }
        val listsSeen=providerIdentitySet<ItemList>()
        var historyShown = false
        var hasPlaces = false
        fun renderList(list:ItemList, sectionTitle:Any?=null){
            if (list.items.any { it is Row && it.texts.isNotEmpty() }) hasPlaces = true
            val heading = listOfNotNull(sectionTitle,read(content,"getTitle"),read(read(content,"getHeader"),"getTitle")).joinToString(" ")
            val history = !routePreview && search==null && !addressOnly && navigate==null &&
                list.onSelectedDelegate==null && list.items.isNotEmpty() &&
                list.items.all { it is Row && it.toggle==null } &&
                (Regex("последн|недавн|история поездок|recent",RegexOption.IGNORE_CASE).containsMatchIn(heading) ||
                    (mapScreen && !hasBack && !activeNavigation && heading.isBlank() && sectionTitle==null))
            if(history) historyShown=true
            if(sectionTitle!=null) note(sectionTitle)
            if(search!=null && searchDispatch.hasPendingChange())return
            if(!listsSeen.add(list))return
            val ordinal=listsSeen.size
            android.util.Log.i("CarLinkMaps","Список ${content.javaClass.simpleName}: ${list.items.size}, выбор: ${list.onSelectedDelegate!=null}")
            val rowViews=mutableListOf<Pair<Int,View>>()
            var line=LinearLayout(ctx)
            list.items.forEachIndexed{i,row->
                if(row is androidx.car.app.model.GridItem){
                    if(i%2==0){line=LinearLayout(ctx);menu.addView(line)}
                    val cell=LinearLayout(ctx).apply{orientation=LinearLayout.VERTICAL}
                    line.addView(cell,LinearLayout.LayoutParams(0,-2,1f).apply{rightMargin=6})
                    val title=listOfNotNull(row.title?.toString(),row.text?.toString()).joinToString("\n").ifBlank{"⋯"}
                    val click=row.onClickDelegate
                    key(cell,title,row.image){click?.sendClick(actionDone("Пункт меню"))}.isEnabled=click!=null
                    rowViews.add(i to line)
                }
                if(row is Row){
                    val before=menu.childCount
                    renderRow(row,list,i,"list:$ordinal")
                    if(menu.childCount>before){
                        val itemView=menu.getChildAt(before)
                        rowViews.add(i to itemView)
                        if(mapScreen && row.image!=null && row.onClickDelegate!=null && row.toggle==null &&
                            list.onSelectedDelegate==null && itemView.isClickable){
                            mapBadges.add(row to itemView)
                        }
                    }
                }
            }
            if(list.items.isEmpty()){
                android.util.Log.i("CarLinkMaps","Пустой список: ${content.javaClass.simpleName}; показано сообщение: ${list.noItemsMessage!=null}")
                if(search==null && navigate==null && !addressOnly){
                    note(list.noItemsMessage)
                    if(!emptyMessage && !emptyRoute && mapScreen && list.noItemsMessage!=null){
                        key(menu,"Указать адрес"){addressOnly=true;showKeyboard(true);redrawChoices()}
                    }
                }
            }
            val delegate=list.onItemVisibilityChangedDelegate
            if(delegate!=null && rowViews.isNotEmpty()){
                val signature=list.items.hashCode()
                visibleLists.add{
                    if(scroll.height>0){
                        val top=scroll.scrollY
                        val bottom=top+scroll.height
                        val visible=rowViews.filter{(_,view)->view.height>0 && view.bottom>top && view.top<bottom}
                        if(visible.isNotEmpty()){
                            val first=visible.first().first
                            val end=visible.last().first+1
                            val range=Triple(signature,first,end)
                            if(reportedRanges[ordinal]!=range){
                                reportedRanges[ordinal]=range
                                runCatching{
                                    delegate.sendItemVisibilityChanged(first,end,object:OnDoneCallback{
                                        override fun onSuccess(response:Bundleable?){}
                                        override fun onFailure(response:Bundleable){
                                            android.util.Log.w("CarLinkMaps","Список: "+runCatching{(response.get() as? FailureResponse)?.stackTrace}.getOrNull())
                                        }
                                    })
                                }.onFailure{android.util.Log.w("CarLinkMaps","Видимые элементы",it)}
                            }
                        }
                    }
                }
            }
        }
        for(name in listOf("getSingleList","getItemList","getRouteList","getPlaceList")){
            (read(content,name) as? ItemList)?.let { renderList(it) }
        }
        (read(content,"getSectionedLists") as? List<*>)?.forEach{section->
            val items=read(section,"getItemList") as? ItemList
            if(items!=null && !listsSeen.contains(items)){
                renderList(items,read(section,"getHeader"))
            }
        }
        val favorites = (0 until menu.childCount).any { index ->
            val child = menu.getChildAt(index)
            child.contentDescription?.toString()?.contains("Избранное", true)==true ||
                (child as? TextView)?.text?.contains("Избранное", true)==true
        }
        if (!routePreview && navigate==null && search==null && !addressOnly &&
            (historyShown || favorites || (hasPlaces && mapScreen && !activeNavigation &&
                listsSeen.none { it.onSelectedDelegate!=null }))) collapsePlacesMenu()
        else historyExpanded=false
        scroll.visibility=if(menu.childCount>0)View.VISIBLE else View.GONE
        if(!hasBack)key(controls,"‹"){goBack()}
        layoutOverlays()
        if(keyboardOpen)keyboard.bringToFront()
        scroll.post{scroll.scrollTo(0,previousScroll);reportVisibleItems()}
    }
    private fun goBack(){
        showKeyboard(false)
        val done=actionDone("Назад")
        manager?.onBackPressed(object:IOnDoneCallback.Stub(){
            override fun onSuccess(response:Bundleable?){done.onSuccess(response)}
            override fun onFailure(error:Bundleable){done.onFailure(error)}
        })
    }
    private fun silentDone()=object:IOnDoneCallback.Stub(){
        override fun onSuccess(response:Bundleable?){}
        override fun onFailure(error:Bundleable){android.util.Log.w("CarLinkMaps","Ответ сервиса: "+runCatching{(error.get() as? FailureResponse)?.stackTrace}.getOrNull())}
    }
    @Volatile private var receivedLocation=false
    private var requestSerial=0L
    private var interactionSerial=0L
    private var busy=false
    private var again=false
    private var retriesLeft = 0
    private var waitingForFirstFrame = false
    private val retryStartup = Runnable {
        if (panel.isAttachedToWindow && panel.width > 0) connectMap()
    }
    private val bindAfterLaunch=Runnable{if(panel.isAttachedToWindow)connectMap()}
    private val restart=Runnable{if(panel.isAttachedToWindow && panel.width>0)start()}
    private fun schedule(){handler.removeCallbacks(restart);handler.postDelayed(restart,250)}
    fun close(){
        handler.removeCallbacks(bindAfterLaunch)
        waitingForFirstFrame = false
        cancelSurfaceRecovery()
        handler.removeCallbacks(retryStartup)
        handler.removeCallbacks(restart)
        handler.removeCallbacks(resize);resizeMap={};recoverSurface={}
        handler.removeCallbacks(mapAreaUpdate);publishMapAreas={};lastGpsAt=0L
        handler.removeCallbacks(resultRefresh);handler.removeCallbacks(resultRefreshLate)
        handler.removeCallbacks(clearSearchWaiting)
        stopPhoneLocation()
        handler.removeCallbacks(updateDetails)
        locationDetails.visibility=View.GONE
        providerLocation=null
        currentLocation=null;visibleMapArea=null;cancelAddressSearch();addressOnly=false;navigateTo=null;searchSubmitAfter=0L;waitingForSearchResult=false
        frameCheckSerial++;awaitingRouteFrame=false;picture.alpha=1f;panMode=false;activeNavigation=false;routeTrip=null;routeTemplate=null;lastScreenType=null
        routeCard.visibility=View.GONE
        mapBadges.clear()
        visibleLists.clear();reportedRanges.clear()
        handler.removeCallbacks(sendSearchChange)
        activeSearch=null;searchField=null;query="";keyboardOpen=false;searchDispatch.clear();providerChoices.clear();renderedTemplate=null
        keyboard.visibility=View.GONE
        handler.removeCallbacks(flush);pending=null;touching=false
        refresh={};busy=false;again=false
        manager?.let { active -> runCatching { active.stopLocationUpdates(silentDone()) } }
        manager=null
        receivedLocation=false
        releaseSurface()
        surfaceCallback=null
        picture.setImageDrawable(null)
        cancelMapTimeout()
        connection?.let { runCatching { ctx.unbindService(it) } }
        connection=null
    }
    private fun finish(message:String){
        android.util.Log.i("CarLinkMaps",message)
        loader.visibility=View.GONE;status.visibility=View.VISIBLE;status.text=message
        val retry = waitingForFirstFrame && retriesLeft > 0 && panel.isAttachedToWindow
        close()
        if (retry) {
            retriesLeft--
            handler.postDelayed(retryStartup, 1800L)
        }
    }
    fun start(){
        close()
        retriesLeft = 2
        Dashboard.requestNavigator(panel.rootView)
        handler.postDelayed(bindAfterLaunch,1200L)
    }
    private fun connectMap(){
        close()
        waitingForFirstFrame = true
        startPhoneLocation()
        val provider="2ГИС"
        android.util.Log.i("CarLinkMaps","Проверка: $provider")
        status.visibility=View.GONE;loader.visibility=View.VISIBLE;controls.removeAllViews();menu.removeAllViews()
        val intent=Intent("androidx.car.app.CarAppService")
            .setClassName("ru.dublgis.dgismobile","ru.dublgis.car.CarService")
        val client=object:ServiceConnection{
            override fun onServiceDisconnected(name:ComponentName){if(connection===this) finish("Сервис отключился")}
            override fun onNullBinding(name:ComponentName){if(connection===this) finish("Сервис не предоставил Binder")}
            override fun onServiceConnected(name:ComponentName,binder:android.os.IBinder){
                val owner=this
                if(connection!==owner)return
                armMapTimeout(owner, 20_000L, "2ГИС не передал шаблон или кадр за 20 секунд")
                val app=androidx.car.app.ICarApp.Stub.asInterface(binder)
                fun step(block:()->Unit){
                    handler.post {
                        if(connection===owner)try{block()}catch(e:Exception){finish("Ошибка: "+e.message)}
                    }
                }
                fun callback(stage:String,success:(androidx.car.app.serialization.Bundleable?)->Unit)=
                    object:androidx.car.app.IOnDoneCallback.Stub(){
                        override fun onSuccess(response:androidx.car.app.serialization.Bundleable?){step{success(response)}}
                        override fun onFailure(error:androidx.car.app.serialization.Bundleable){
                            step {
                                val failure = error.get() as? androidx.car.app.FailureResponse
                                if (failure == null) {
                                    finish("$stage: неизвестный формат отказа")
                                } else {
                                    val code = failure.errorType
                                    val trace = failure.stackTrace
                                    android.util.Log.e("CarLinkMaps", "$stage [$code]\n$trace")
                                    val reason = trace.lineSequence().firstOrNull { it.isNotBlank() }
                                        ?: "Нет описания ошибки"
                                    finish("$provider: $stage [$code]: $reason")
                                }
                            }
                        }
                    }
                navigateTo={point->
                    val intent=Intent("androidx.car.app.action.NAVIGATE",android.net.Uri.parse("geo:${point.lat},${point.lon}"))
                    app.onNewIntent(intent,object:IOnDoneCallback.Stub(){
                        override fun onSuccess(response:Bundleable?){step{refresh();refreshResults()}}
                        override fun onFailure(error:Bundleable){step{
                            Toast.makeText(ctx,"Навигатор отклонил маршрут",Toast.LENGTH_LONG).show()
                            showDestination(point)
                        }}
                    })
                }
                step{
                    app.getAppInfo(callback("Сведения о сервисе"){ result ->
                        val info=result?.get() as androidx.car.app.AppInfo
                        val level=minOf(info.latestCarAppApiLevel,androidx.car.app.versioning.CarAppApiLevels.getLatest())
                        require(level>=info.minCarAppApiLevel){"Несовместимые версии API"}
                        val data=androidx.car.app.HandshakeInfo(ctx.packageName,level)
                        app.onHandshakeCompleted(androidx.car.app.serialization.Bundleable.create(data),
                            callback("Рукопожатие"){
                                val dpi=160
                                fun configuration(w:Int,h:Int)=android.content.res.Configuration(ctx.resources.configuration).apply{
                                    setLocales(android.os.LocaleList(java.util.Locale.forLanguageTag("ru-RU")))
                                    densityDpi=dpi;screenWidthDp=w;screenHeightDp=h
                                    smallestScreenWidthDp=minOf(w,h)
                                    orientation=android.content.res.Configuration.ORIENTATION_LANDSCAPE
                                }
                                var waitingForRelease=false
                                var readySurface:android.media.ImageReader?=null
                                var lastArea:Rect?=null
                                fun updateAreas(force:Boolean=false){
                                    val source=reader ?: return
                                    val cb=surfaceCallback ?: return
                                    if(source!==readySurface || panel.width<=0 || panel.height<=0)return
                                    val pw=panel.width
                                    val ph=panel.height
                                    val controlsView=controls.parent as? View
                                    var left=0
                                    if(scroll.visibility==View.VISIBLE && menu.childCount>0)left=maxOf(left,scroll.right)
                                    if(routeCard.visibility==View.VISIBLE)left=maxOf(left,routeCard.right)
                                    val right=if(controls.childCount>0 && controlsView!=null && controlsView.left>0)controlsView.left else pw
                                    val bottom=if(keyboardOpen && keyboard.top>0)keyboard.top else ph
                                    if(right<=left)left=0
                                    val bounds=RectF(left.toFloat(),0f,right.toFloat(),bottom.toFloat())
                                    inverse.mapRect(bounds)
                                    val area=Rect()
                                    bounds.roundOut(area)
                                    if(!area.intersect(0,0,source.width,source.height))area.setEmpty()
                                    if(area.isEmpty)area.set(0,0,source.width,source.height)
                                    if(force || lastArea!=area){
                                        lastArea=Rect(area)
                                        visibleMapArea=Rect(area)
                                        runCatching{
                                            cb.onVisibleAreaChanged(area,silentDone())
                                            cb.onStableAreaChanged(area,silentDone())
                                        }.onFailure{android.util.Log.w("CarLinkMaps","Видимая область карты",it)}
                                    }
                                }
                                publishMapAreas={updateAreas()}
                                fun announce(cb:ISurfaceCallback,source:android.media.ImageReader){
                                    val w=source.width
                                    val h=source.height
                                    val serial=++surfaceAnnouncement
                                    readySurface=null;lastArea=null
                                    val box=Bundleable.create(SurfaceContainer(source.surface,w,h,dpi))
                                    android.util.Log.i("CarLinkMaps","Передача поверхности Навигатор: ${w}x${h}")
                                    cb.onSurfaceAvailable(box,object:IOnDoneCallback.Stub(){
                                        override fun onSuccess(response:Bundleable?){
                                            step{
                                                if(reader===source && surfaceCallback===cb && serial==surfaceAnnouncement){
                                                    readySurface=source
                                                    updateAreas(true)
                                                    android.util.Log.i("CarLinkMaps","Поверхность принята Навигатор")
                                                }
                                            }
                                        }
                                        override fun onFailure(error:Bundleable){
                                            step{
                                                if(reader===source && serial==surfaceAnnouncement){
                                                    android.util.Log.e("CarLinkMaps","Поверхность: "+runCatching{(error.get() as? FailureResponse)?.stackTrace}.getOrNull())
                                                }
                                            }
                                        }
                                    })
                                }
                                fun offer(cb:ISurfaceCallback,force:Boolean=false,repeat:Boolean=false){
                                    val w=panel.width
                                    val h=panel.height
                                    if(w<=0 || h<=0 || waitingForRelease)return
                                    val existing=reader
                                    if(existing!=null){
                                        if(!force && existing.width==w && existing.height==h){
                                            if(repeat)announce(cb,existing)
                                            return
                                        }
                                        waitingForRelease=true
                                        releaseSurface{
                                            waitingForRelease=false
                                            if(connection===owner)surfaceCallback?.let{offer(it)}
                                        }
                                        return
                                    }
                                    android.util.Log.i("CarLinkMaps","Поверхность Навигатор: ${w}x${h}")
                                    val source=android.media.ImageReader.newInstance(w,h,PixelFormat.RGBX_8888,3)
                                    reader=source
                                    var bitmap:Bitmap?=null
                                    var firstFrame=true
                                    var scratch:java.nio.ByteBuffer?=null
                                    source.setOnImageAvailableListener({src->
                                        try { src.acquireLatestImage()?.use{frame->
                                            if(reader!==src)return@use
                                            val plane=frame.planes[0]
                                            require(plane.pixelStride==4 && plane.rowStride>=w*4)
                                            val target=bitmap?:Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888).also{
                                                it.setHasAlpha(false)
                                                bitmap=it
                                            }
                                            val buffer=plane.buffer
                                            if(plane.rowStride==w*4) target.copyPixelsFromBuffer(buffer)
                                            else {
                                                val packed=scratch?.takeIf{it.capacity()==target.byteCount}
                                                    ?:java.nio.ByteBuffer.allocateDirect(target.byteCount).also{scratch=it}
                                                packed.clear()
                                                val start=buffer.position()
                                                for(y in 0 until h){
                                                    val offset=start+y*plane.rowStride
                                                    buffer.limit(offset+w*4)
                                                    buffer.position(offset)
                                                    packed.put(buffer)
                                                }
                                                packed.flip()
                                                target.copyPixelsFromBuffer(packed)
                                            }
                                            if(awaitingRouteFrame && !hasMapContent(target)){
                                                picture.alpha=0.25f
                                                loader.visibility=View.VISIBLE
                                                return@use
                                            }
                                            if (waitingForFirstFrame || awaitingRouteFrame) cancelSurfaceRecovery()
                                            waitingForFirstFrame = false
                                            frameSerial++
                                            frameFingerprint=mapContentFingerprint(target)
                                            if(awaitingRouteFrame){
                                                awaitingRouteFrame=false
                                                picture.alpha=1f
                                                android.util.Log.i("CarLinkMaps","Кадр карты после смены режима получен")
                                            }
                                            if(firstFrame){
                                                firstFrame=false
                                                picture.setImageDrawable(android.graphics.drawable.BitmapDrawable(ctx.resources,target).apply{
                                                    gravity=Gravity.LEFT or Gravity.TOP
                                                    setTargetDensity(target.density)
                                                })
                                                updateMapMatrix()
                                                status.visibility=View.GONE;loader.visibility=View.GONE
                                                cancelMapTimeout()
                                                android.util.Log.i("CarLinkMaps","Первый кадр Навигатор")
                                            }
                                            if(loader.visibility==View.VISIBLE)loader.visibility=View.GONE
                                            picture.invalidate()
                                        } } catch(e:RuntimeException){
                                            android.util.Log.e("CarLinkMaps","Ошибка кадра Навигатор",e)
                                            if(reader===src)finish("Навигатор: "+e.message)
                                        }
                                    },handler)
                                    announce(cb,source)
                                    if (waitingForFirstFrame && !awaitingRouteFrame && !force) {
                                        scheduleSurfaceRecovery({
                                            if (connection === owner && reader === source && waitingForFirstFrame) {
                                                recoverSurface(true)
                                            }
                                        }, 6000L)
                                    }
                                }
                                recoverSurface={force->
                                    surfaceCallback?.let{offer(it,force=force,repeat=true)}
                                }
                                resizeMap={
                                    val cb=surfaceCallback
                                    val w=panel.width
                                    val h=panel.height
                                    if(cb!=null && w>0 && h>0 && (reader?.width!=w || reader?.height!=h)){
                                        app.onConfigurationChanged(configuration(w,h),silentDone())
                                        offer(cb)
                                    }
                                }
                                val appHost=object:android.os.Binder(){
                                    override fun onTransact(code:Int,p:Parcel,out:Parcel?,flags:Int):Boolean{
                                        if(code !in 2..7)return super.onTransact(code,p,out,flags)
                                        p.enforceInterface("androidx.car.app.IAppHost")
                                        when(code){
                                            2->step{refresh()}
                                            3->{
                                                val message=if(p.readInt()!=0)android.text.TextUtils.CHAR_SEQUENCE_CREATOR.createFromParcel(p) else null
                                                val duration=p.readInt()
                                                step{if(message!=null)Toast.makeText(ctx,message,if(duration==Toast.LENGTH_LONG)Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()}
                                            }
                                            4->{
                                                val cb=ISurfaceCallback.Stub.asInterface(p.readStrongBinder())
                                                step{
                                                    val changed=surfaceCallback?.asBinder()!=cb?.asBinder()
                                                    surfaceCallback=cb
                                                    if(changed){
                                                        surfaceAnnouncement++
                                                        android.util.Log.i("CarLinkMaps","SurfaceCallback: "+if(cb==null)"отключён" else "назначен")
                                                    }
                                                    if(cb!=null){
                                                        // The physical surface belongs to this host, not to an individual callback.
                                                        offer(cb,repeat=changed)
                                                        if(changed && activeNavigation)expectRouteFrame("новый SurfaceCallback")
                                                    }
                                                }
                                            }
                                            5->{
                                                val location=if(p.readInt()!=0)android.location.Location.CREATOR.createFromParcel(p) else null
                                                if(location!=null){
                                                    step{
                                                        useLocation(location,true)
                                                        if(!receivedLocation){
                                                            receivedLocation=true
                                                            android.util.Log.i("CarLinkMaps","Получено местоположение от Навигатор, точность: ${location.accuracy} м; курс: ${location.hasBearing()}")
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        out?.writeNoException()
                                        return true
                                    }
                                }
                                val nav=object:android.os.Binder(){
                                    override fun onTransact(code:Int,p:Parcel,out:Parcel?,flags:Int):Boolean{
                                        if(code !in 2..4)return super.onTransact(code,p,out,flags)
                                        p.enforceInterface("androidx.car.app.navigation.INavigationHost")
                                        when(code){
                                            2->step{
                                                if(!activeNavigation){
                                                    activeNavigation=true
                                                    routeTrip=null
                                                    updateMapMatrix()
                                                    android.util.Log.i("CarLinkMaps","Навигация начата")
                                                    expectRouteFrame("начало навигации")
                                                    refresh()
                                                }
                                            }
                                            3->step{
                                                activeNavigation=false
                                                routeTrip=null
                                                routeTemplate=null
                                                updateRouteCard()
                                                android.util.Log.i("CarLinkMaps","Навигация завершена")
                                                expectRouteFrame("завершение навигации")
                                                refresh()
                                            }
                                            4->{
                                                val data=if(p.readInt()!=0)Bundleable.CREATOR.createFromParcel(p) else null
                                                val trip=runCatching{data?.get() as? Trip}.onFailure{
                                                    android.util.Log.w("CarLinkMaps","Данные маршрута",it)
                                                }.getOrNull()
                                                if(trip!=null)step{
                                                    if(activeNavigation){
                                                        val first=routeTrip==null
                                                        routeTrip=trip
                                                        if(first)android.util.Log.i("CarLinkMaps","Данные маршрута получены")
                                                        updateRouteCard()
                                                    }
                                                }
                                            }
                                        }
                                        out?.writeNoException();return true
                                    }
                                }
                                val constraints=object:IConstraintHost.Stub(){
                                    override fun getContentLimit(contentType:Int):Int{
                                        val limit=MapHostConstraints.limit(contentType)
                                        android.util.Log.i("CarLinkMaps","Ограничение списка Навигатор: тип=$contentType, лимит=$limit")
                                        return limit
                                    }
                                    override fun isAppDrivenRefreshEnabled()=true
                                }
                                val car=object:ICarHost.Stub(){
                                    override fun getHost(type:String):IBinder?=when(type){
                                        "app"->appHost
                                        "navigation"->nav
                                        "constraints"->constraints
                                        else->{android.util.Log.d("CarLinkMaps","Запрошен host: $type");null}
                                    }
                                    override fun startCarApp(request:Intent){step{if(request.action=="androidx.car.app.action.NAVIGATE" || request.action==Intent.ACTION_VIEW)app.onNewIntent(request,callback("Маршрут"){})}}
                                    override fun finish(){step{this@MapsCheck.finish("Навигатор завершил сеанс")}}
                                }
                                app.onAppCreate(car,Intent(Intent.ACTION_MAIN),configuration(panel.width.coerceAtLeast(1),panel.height.coerceAtLeast(1)),callback("Создание"){
                                    app.onAppStart(callback("Запуск"){
                                        app.onAppResume(callback("Активация"){
                                            app.getManager("app",callback("Менеджер"){value->
                                                manager=value?.get() as IAppManager
                                                val locationManager=ctx.getSystemService(android.location.LocationManager::class.java)
                                                val packageName="ru.dublgis.dgismobile"
                                                val fine=ctx.packageManager.checkPermission(android.Manifest.permission.ACCESS_FINE_LOCATION,packageName)==android.content.pm.PackageManager.PERMISSION_GRANTED
                                                val background=ctx.packageManager.checkPermission(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION,packageName)==android.content.pm.PackageManager.PERMISSION_GRANTED
                                                android.util.Log.i("CarLinkMaps","Геолокация телефона: ${locationManager.isLocationEnabled}, точная: $fine, фоновая: $background")
                                                handler.postDelayed({
                                                    if(connection===owner && !receivedLocation)android.util.Log.w("CarLinkMaps","Навигатор не передал данные геолокации за 15 секунд")
                                                },15000)
                                                runCatching { manager?.startLocationUpdates(object:IOnDoneCallback.Stub(){
                                                    override fun onSuccess(response:Bundleable?){android.util.Log.i("CarLinkMaps","Запрос геолокации принят")}
                                                    override fun onFailure(error:Bundleable){android.util.Log.w("CarLinkMaps","GPS: "+(error.get() as? FailureResponse)?.stackTrace)}
                                                }) }.onFailure{android.util.Log.w("CarLinkMaps","GPS",it)}
                                                refresh={
                                                    if(busy)again=true else {
                                                    busy=true
                                                    requestSerial++
                                                    val interaction=interactionSerial
                                                    manager?.getTemplate(callback("Шаблон"){data->
                                                        busy=false
                                                        val wrapper=data?.get() as androidx.car.app.model.TemplateWrapper
                                                        if(interaction==interactionSerial){
                                                            pending=wrapper
                                                            if(!touching && !handler.hasCallbacks(flush))handler.post(flush)
                                                        }else again=true
                                                        if(again){again=false;refresh()}
                                                    })
                                                    }
                                                }
                                                refresh()
                                            })
                                        })
                                    })
                                })
                            })
                    })
                }
            }
        }
        try{
            if(ctx.bindService(intent,client,Context.BIND_AUTO_CREATE)){
                connection=client
                armMapTimeout(client, 15_000L, "Не удалось подключиться к сервису 2ГИС за 15 секунд")
            }else finish("Android не подключил сервис: $provider")
        }catch(e:Exception){finish("Подключение: "+e.message)}
    }
}

private object MenuBackgroundStore {
    @Synchronized
    fun selectPreset(context: Context, index: Int): Boolean {
        require(index in 0..3)
        val previous=java.io.File(context.filesDir,"menu.jpg")
        if(previous.exists() && !previous.delete()) return false
        context.getSharedPreferences("appearance",Context.MODE_PRIVATE).edit()
            .remove("photo").putInt("wallpaper",index).apply()
        return true
    }

    @Synchronized
    fun savePhoto(context: Context, temporary: java.io.File) {
        val destination=java.io.File(context.filesDir,"menu.jpg")
        check(temporary.renameTo(destination))
        context.getSharedPreferences("appearance",Context.MODE_PRIVATE).edit()
            .remove("wallpaper").putString("photo",java.util.UUID.randomUUID().toString()).apply()
    }
}

class MenuPhotoActivity: android.app.Activity(){
    override fun onCreate(state:android.os.Bundle?){
        super.onCreate(state)
        if(state==null) startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply{
            type="image/*"
            addCategory(Intent.CATEGORY_OPENABLE)
        },71)
    }
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode!=71) return
        val uri=data?.data
        if(resultCode!=RESULT_OK || uri==null){ finish(); return }
        LauncherWorkers.pool.execute {
            val ok=runCatching {
                val options=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true}
                contentResolver.openInputStream(uri)?.use{android.graphics.BitmapFactory.decodeStream(it,null,options)}
                require(options.outWidth>0 && options.outHeight>0)
                while(maxOf(options.outWidth,options.outHeight)/options.inSampleSize.coerceAtLeast(1)>2048)
                    options.inSampleSize=options.inSampleSize.coerceAtLeast(1)*2
                options.inJustDecodeBounds=false
                val image=requireNotNull(contentResolver.openInputStream(uri)?.use{android.graphics.BitmapFactory.decodeStream(it,null,options)})
                val temporary=java.io.File.createTempFile("menu-",".tmp",filesDir)
                try {
                    temporary.outputStream().use{check(image.compress(android.graphics.Bitmap.CompressFormat.JPEG,92,it))}
                    MenuBackgroundStore.savePhoto(this,temporary)
                } finally {
                    temporary.delete()
                    image.recycle()
                }
            }.isSuccess
            runOnUiThread{
                Toast.makeText(this,if(ok)"Фон меню сохранён" else "Не удалось открыть фото",Toast.LENGTH_SHORT).show()
                finish()
            }
        }
    }
}


private class WeatherPanel(
    ctx: Context,
    private val scale: Float,
    private val onWeatherChanged: (Boolean, String, String) -> Unit
) : LinearLayout(ctx) {
    private val preferences = context.getSharedPreferences("weather", Context.MODE_PRIVATE)
    private val white = 0xfff1f7ff.toInt()
    private val muted = 0xffa3bbd8.toInt()
    private val blue = 0xff73baff.toInt()
    private val content = LinearLayout(context).apply { orientation = VERTICAL }
    @Volatile private var forecastAllowed = preferences.getBoolean("enabled", true)
    private var loading = false
    @Volatile private var requestId = 0
    private var lastLoadedAt = 0L
    private var data: org.json.JSONObject? = null
    private var place = "По местоположению"
    private var status = ""
    private var expanded = false
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var running = false
    private var lastAttemptAt = -60_000L
    private var locationListener: android.location.LocationListener? = null
    private var locationTimeout: Runnable? = null
    private val requestLock = Any()
    private var activeConnection: java.net.HttpURLConnection? = null
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "enabled") applyPreference()
    }
    private val autoUpdate = object : Runnable {
        override fun run() {
            if (!running) return
            maybeRefresh()
            main.postDelayed(this, 30_000L)
        }
    }

    init {
        orientation = VERTICAL
        addView(ScrollView(context).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            addView(content, FrameLayout.LayoutParams(-1, -2))
        }, LayoutParams(-1, -1))
        render()
    }

    fun start() {
        if (running) return
        running = true
        preferences.registerOnSharedPreferenceChangeListener(preferenceListener)
        applyPreference()
        autoUpdate.run()
    }

    fun stop() {
        if (!running) return
        running = false
        preferences.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        main.removeCallbacks(autoUpdate)
        cancelWork()
    }

    fun onShown() = maybeRefresh()

    private fun maybeRefresh() {
        if (!running || !forecastAllowed || loading) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastAttemptAt < 60_000L) return
        if (data == null || status.isNotEmpty() || now - lastLoadedAt >= 900_000L) loadForecast()
    }

    private fun cancelWork() {
        synchronized(requestLock) {
            requestId++
            activeConnection?.disconnect()
            activeConnection = null
        }
        stopLocationRequest()
        loading = false
    }

    private fun applyPreference() {
        val allowed = preferences.getBoolean("enabled", true)
        if (forecastAllowed != allowed) {
            forecastAllowed = allowed
            if (!allowed) {
                cancelWork()
                data = null
                place = "По местоположению"
                status = ""
                expanded = false
                lastLoadedAt = 0L
            } else {
                lastAttemptAt = -60_000L
            }
        }
        render()
        maybeRefresh()
    }

    private fun px(value: Int) = (value * scale + 0.5f).toInt().coerceAtLeast(if (value == 0) 0 else 1)

    private fun text(value: String, size: Int, color: Int = white, bold: Boolean = false) = TextView(context).apply {
        text = value
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, size * scale)
        setTextColor(color)
        includeFontPadding = false
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun row() = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun column() = LinearLayout(context).apply { orientation = VERTICAL }

    private fun shape(top: Int, bottom: Int, stroke: Int, radius: Int) =
        GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(top, bottom)).apply {
            cornerRadius = px(radius).toFloat()
            setStroke(px(1), stroke)
        }

    private fun card() = column().apply {
        background = shape(0xff1a3457.toInt(), 0xff0a192e.toInt(), 0xff385477.toInt(), 14)
        setPadding(px(8), px(8), px(8), px(8))
    }

    private fun action(icon: String, title: String, callback: () -> Unit) =
        ImageButton(context).apply {
            contentDescription = title
            setImageDrawable(Lucide(icon, px(30)))
            setColorFilter(white)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(px(12), px(12), px(12), px(12))
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x33ffffff),
                GradientDrawable().apply {
                    setColor(0xff273542.toInt())
                    cornerRadius = px(15).toFloat()
                }, null
            )
            isFocusable = true
            setOnClickListener { callback() }
        }

    private fun render() {
        content.removeAllViews()
        content.setPadding(0, 0, 0, 0)
        val root = column().apply {
            background = shape(0xff183c68.toInt(), 0xff09182c.toInt(), 0xff548bca.toInt(), 20)
            setPadding(px(12), px(12), px(12), px(10))
        }
        content.addView(root, LayoutParams(-1, -2, 1f))
        val heading = row()
        root.addView(heading, LayoutParams(-1, -2))
        val titles = column()
        titles.addView(text(if (forecastAllowed && data != null) place else "Погода", 24, white, true))
        val json = data
        val current = json?.optJSONObject("current")
        onWeatherChanged(forecastAllowed, degrees(current?.optDouble("temperature_2m") ?: Double.NaN), weatherIcon(current?.optInt("weather_code", -1) ?: -1, current?.optInt("is_day", 1) != 0))
        val subtitle = when {
            loading -> "Обновление…"
            status.isNotEmpty() -> status
            current != null -> "Данные на " + current.optString("time").takeLast(5)
            forecastAllowed -> "Нет данных"
            else -> "Прогноз отключён"
        }
        titles.addView(text(subtitle, 13, muted).apply { setPadding(0, px(4), 0, 0) })
        heading.addView(titles, LayoutParams(0, -2, 1f))
        if (forecastAllowed) {
            heading.addView(action("refresh-cw", "Обновить погоду") { loadForecast() }.apply {
                isEnabled = !loading
                alpha = if (loading) 0.55f else 1f
            }, LayoutParams(px(56), px(56)))
        }
        if (!forecastAllowed || current == null) {
            val empty = column().apply {
                gravity = Gravity.CENTER
                setPadding(px(14), px(35), px(14), px(35))
                addView(WeatherSymbol(context, 2, true), LayoutParams(px(112), px(82)))
                addView(text(if (!forecastAllowed) "Погода по местоположению" else if (loading) "Получаем прогноз" else "Прогноз недоступен", 22, white, true).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, px(12), 0, px(8))
                })
                if (!forecastAllowed) {
                    addView(text("Погода отключена в настройках", 15, muted).apply { gravity = Gravity.CENTER })
                } else if (loading) {
                    addView(ProgressBar(context), LayoutParams(px(28), px(28)).apply { topMargin = px(8) })
                }
            }
            root.addView(empty, LayoutParams(-1, -2, 1f))
            return
        }

        val forecastData = requireNotNull(json)
        val hourly = forecastData.optJSONObject("hourly") ?: org.json.JSONObject()
        val daily = forecastData.optJSONObject("daily") ?: org.json.JSONObject()
        val times = hourly.optJSONArray("time")
        val hour = current.optString("time").take(13)
        val index = (0 until (times?.length() ?: 0)).firstOrNull { times?.optString(it)?.take(13) == hour } ?: 0

        fun hourlyValue(key: String) = valueAt(hourly, key, index)
        val hero = row()
        root.addView(hero, LayoutParams(-1, -2, 1f).apply { topMargin = px(8); bottomMargin = px(12) })
        hero.addView(WeatherSymbol(context, current.optInt("weather_code", -1), current.optInt("is_day", 1) == 1), LayoutParams(0, px(148), 1.05f))
        val temperatures = column().apply { gravity = Gravity.CENTER_VERTICAL }
        temperatures.addView(text(degrees(current.optDouble("temperature_2m")), 74, white, true))
        temperatures.addView(text(description(current.optInt("weather_code", -1)), 20, white, true))
        temperatures.addView(text("Ощущается как " + degrees(current.optDouble("apparent_temperature")), 16, muted).apply { setPadding(0, px(5), 0, 0) })
        val low = valueAt(daily, "temperature_2m_min", 0)
        val high = valueAt(daily, "temperature_2m_max", 0)
        temperatures.addView(text("Макс. " + degrees(high) + "   Мин. " + degrees(low), 13, muted).apply { setPadding(0, px(6), 0, 0) })
        hero.addView(temperatures, LayoutParams(0, -2, 1.4f))
        hero.addView(View(context).apply { setBackgroundColor(0xff436182.toInt()) }, LayoutParams(px(1), px(126)).apply { marginStart = px(8); marginEnd = px(12) })
        val metrics = column()
        metric(metrics, "Ветер", speed(current.optDouble("wind_speed_10m")) + " " + direction(current.optDouble("wind_direction_10m")))
        metric(metrics, "Влажность", number(current.optDouble("relative_humidity_2m"), " %"))
        metric(metrics, "Давление", number(current.optDouble("pressure_msl") * 0.750061683, " мм рт. ст."))
        metric(metrics, "Осадки", number(hourlyValue("precipitation_probability"), " %"))
        hero.addView(metrics, LayoutParams(0, -2, 1.6f))

        val forecast = row().apply { gravity = Gravity.TOP }
        root.addView(forecast, LayoutParams(-1, -2))
        val hoursCard = card()
        hoursCard.addView(text("По часам", 13, muted, true).apply { setPadding(px(4), 0, 0, px(6)) })
        val hours = row()
        hours.addView(forecastCell("Сейчас", current.optInt("weather_code", -1), current.optInt("is_day", 1) == 1, degrees(current.optDouble("temperature_2m")), true), LayoutParams(px(64), -2))
        for (i in index + 1 until minOf((times?.length() ?: 0), index + 24)) {
            hours.addView(forecastCell(times?.optString(i)?.takeLast(5).orEmpty(), valueAt(hourly, "weather_code", i).takeIf { it.isFinite() }?.toInt() ?: -1, valueAt(hourly, "is_day", i) != 0.0, degrees(valueAt(hourly, "temperature_2m", i))), LayoutParams(px(64), -2))
        }
        hoursCard.addView(horizontalScroll(hours), LayoutParams(-1, -2))
        forecast.addView(hoursCard, LayoutParams(0, -2, 1.42f).apply { marginEnd = px(8) })
        val daysCard = card()
        daysCard.addView(text("На неделю", 13, muted, true).apply { setPadding(px(4), 0, 0, px(6)) })
        val days = row()
        val dates = daily.optJSONArray("time")
        for (i in 0 until (dates?.length() ?: 0)) {
            val date = dates?.optString(i).orEmpty()
            val title = if (i == 0) "Сегодня" else runCatching {
                java.time.LocalDate.parse(date).format(java.time.format.DateTimeFormatter.ofPattern("EEE, d MMM", java.util.Locale("ru")))
            }.getOrDefault(date)
            days.addView(forecastCell(title, valueAt(daily, "weather_code", i).takeIf { it.isFinite() }?.toInt() ?: -1, true,
                degrees(valueAt(daily, "temperature_2m_max", i)) + " / " + degrees(valueAt(daily, "temperature_2m_min", i))), LayoutParams(px(103), -2))
        }
        daysCard.addView(horizontalScroll(days), LayoutParams(-1, -2))
        forecast.addView(daysCard, LayoutParams(0, -2, 1f))
        val bottom = row()
        bottom.addView(text("Open-Meteo", 12, muted), LayoutParams(0, -2, 1f))
        bottom.addView(text(if (expanded) "Свернуть" else "Подробнее", 15, muted).apply { setOnClickListener { expanded = !expanded; render() } }, LayoutParams(-2, -2))
        bottom.addView(action(if (expanded) "chevron-up" else "chevron-down", if (expanded) "Свернуть подробности" else "Подробнее") { expanded = !expanded; render() }, LayoutParams(px(56), px(56)).apply { marginStart = px(8) })
        root.addView(bottom, LayoutParams(-1, -2).apply { topMargin = px(8) })

        if (expanded) {
            val detail = card()
            detail.addView(text("Условия и дополнительные показатели", 19, white, true).apply { setPadding(px(8), px(6), px(8), px(8)) })
            val metricsList = listOf(
                "Порывы ветра" to speed(current.optDouble("wind_gusts_10m")),
                "Видимость" to number(hourlyValue("visibility") / 1000, " км", 1),
                "Облачность" to number(current.optDouble("cloud_cover"), " %"),
                "Низкие / средние / высокие облака" to listOf("cloud_cover_low", "cloud_cover_mid", "cloud_cover_high").joinToString(" / ") { number(hourlyValue(it), "%") },
                "Точка росы" to degrees(hourlyValue("dew_point_2m")),
                "Температура влажного термометра" to degrees(hourlyValue("wet_bulb_temperature_2m")),
                "Давление на поверхности" to number(current.optDouble("surface_pressure") * 0.750061683, " мм рт. ст."),
                "Глубина снега" to number(hourlyValue("snow_depth") * 100, " см", 1),
                "Дождь за текущий интервал" to number(current.optDouble("rain"), " мм", 1),
                "Ливни за текущий интервал" to number(current.optDouble("showers"), " мм", 1),
                "Снег за текущий интервал" to number(current.optDouble("snowfall"), " см", 1),
                "Все осадки за текущий интервал" to number(current.optDouble("precipitation"), " мм", 1),
                "Ультрафиолетовый индекс" to number(hourlyValue("uv_index"), "", 1),
                "Ультрафиолет при ясном небе" to number(hourlyValue("uv_index_clear_sky"), "", 1),
                "Высота нулевой изотермы" to number(hourlyValue("freezing_level_height"), " м"),
                "Температура поверхности земли" to degrees(hourlyValue("soil_temperature_0cm")),
                "Восход" to timeAt(daily, "sunrise", 0),
                "Закат" to timeAt(daily, "sunset", 0),
                "Световой день" to duration(valueAt(daily, "daylight_duration", 0)),
                "Солнечные часы сегодня" to duration(valueAt(daily, "sunshine_duration", 0)),
                "Осадки сегодня" to number(valueAt(daily, "precipitation_sum", 0), " мм", 1),
                "Снег сегодня" to number(valueAt(daily, "snowfall_sum", 0), " см", 1),
                "Дождь сегодня" to number(valueAt(daily, "rain_sum", 0), " мм", 1),
                "Ливни сегодня" to number(valueAt(daily, "showers_sum", 0), " мм", 1),
                "Продолжительность осадков сегодня" to number(valueAt(daily, "precipitation_hours", 0), " ч", 1),
                "Вероятность осадков сегодня" to number(valueAt(daily, "precipitation_probability_max", 0), " %"),
                "Максимальный ветер сегодня" to speed(valueAt(daily, "wind_speed_10m_max", 0)),
                "Максимальные порывы сегодня" to speed(valueAt(daily, "wind_gusts_10m_max", 0)),
                "Преобладающий ветер сегодня" to direction(valueAt(daily, "wind_direction_10m_dominant", 0)),
                "Максимальный ультрафиолет сегодня" to number(valueAt(daily, "uv_index_max", 0), "", 1),
                "Ультрафиолет при ясном небе сегодня" to number(valueAt(daily, "uv_index_clear_sky_max", 0), "", 1),
                "Макс. ощущаемая температура" to degrees(valueAt(daily, "apparent_temperature_max", 0)),
                "Мин. ощущаемая температура" to degrees(valueAt(daily, "apparent_temperature_min", 0)),
                "Солнечное излучение" to number(valueAt(daily, "shortwave_radiation_sum", 0), " МДж/м²", 1),
                "Высота местности" to number(forecastData.optDouble("elevation"), " м")
            )
            metricsList.chunked(2).forEach { pair ->
                val line = row()
                pair.forEach { (name, value) ->
                    val tile = column().apply {
                        setPadding(px(9), px(9), px(9), px(9))
                        addView(text(name, 13, muted))
                        addView(text(value, 20, white, true).apply { setPadding(0, px(3), 0, 0) })
                    }
                    line.addView(tile, LayoutParams(0, -2, 1f))
                }
                if (pair.size == 1) line.addView(View(context), LayoutParams(0, 1, 1f))
                detail.addView(line, LayoutParams(-1, -2))
            }
            root.addView(detail, LayoutParams(-1, -2).apply { topMargin = px(10) })
        }
    }

    private fun metric(parent: LinearLayout, title: String, value: String) {
        val line = row().apply { setPadding(0, px(7), 0, px(7)) }
        line.addView(ImageView(context).apply {
            setImageDrawable(Lucide(when(title) {
                "Ветер" -> "wind"
                "Влажность" -> "droplet"
                "Давление" -> "gauge"
                else -> "umbrella"
            }, px(24)))
            setColorFilter(white)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, LayoutParams(px(24), px(24)).apply { marginEnd = px(8) })
        line.addView(text(title, 15, muted), LayoutParams(0, -2, 1f))
        line.addView(text(value.trim(), 17, white, true).apply { gravity = Gravity.END }, LayoutParams(-2, -2))
        parent.addView(line, LayoutParams(-1, -2))
    }

    private fun horizontalScroll(child: View) = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(child, FrameLayout.LayoutParams(-2, -2))
    }

    private fun forecastCell(title: String, code: Int, day: Boolean, temperature: String, active: Boolean = false) =
        column().apply {
            gravity = Gravity.CENTER
            setPadding(px(3), px(8), px(3), px(8))
            if (active) background = shape(0xff1c64d6.toInt(), 0xff103d79.toInt(), 0xff559bff.toInt(), 10)
            addView(text(title, 13, white).apply { gravity = Gravity.CENTER; maxLines = 1 }, LayoutParams(-1, -2))
            addView(WeatherSymbol(context, code, day), LayoutParams(px(49), px(43)).apply { topMargin = px(4) })
            addView(text(temperature, 19, white, true).apply { gravity = Gravity.CENTER; maxLines = 1 }, LayoutParams(-1, -2))
            contentDescription = title + ", " + description(code) + ", " + temperature
        }

    private fun valueAt(json: org.json.JSONObject, key: String, index: Int): Double =
        json.optJSONArray(key)?.optDouble(index, Double.NaN) ?: Double.NaN

    private fun timeAt(json: org.json.JSONObject, key: String, index: Int): String =
        json.optJSONArray(key)?.optString(index)?.takeIf { it.contains('T') }?.takeLast(5) ?: "—"

    private fun number(value: Double, unit: String, precision: Int = 0): String =
        if (value.isFinite()) String.format(java.util.Locale("ru"), "%." + precision + "f", value) + unit else "—"

    private fun degrees(value: Double) = number(value, "°").replace('-', '−')
    private fun speed(value: Double) = number(value, " м/с", 1)

    private fun duration(seconds: Double): String {
        if (!seconds.isFinite() || seconds < 0) return "—"
        val minutes = (seconds / 60).toInt()
        return (minutes / 60).toString() + " ч " + (minutes % 60) + " мин"
    }

    private fun direction(value: Double): String {
        if (!value.isFinite()) return ""
        val directions = listOf("С", "СВ", "В", "ЮВ", "Ю", "ЮЗ", "З", "СЗ")
        return directions[((value + 22.5) / 45).toInt().mod(8)]
    }

    private fun stopLocationRequest() {
        locationTimeout?.let(main::removeCallbacks)
        locationTimeout = null
        locationListener?.let { listener ->
            runCatching { context.getSystemService(android.location.LocationManager::class.java).removeUpdates(listener) }
        }
        locationListener = null
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun requestLocation(manager: android.location.LocationManager) {
        val fine = context.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val coarse = context.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) {
            status = "Нет доступа к геолокации"
            render()
            return
        }
        val providers = if (fine) listOf(android.location.LocationManager.NETWORK_PROVIDER, android.location.LocationManager.GPS_PROVIDER)
            else listOf(android.location.LocationManager.NETWORK_PROVIDER)
        val listener = object : android.location.LocationListener {
            override fun onLocationChanged(location: android.location.Location) {
                if (locationListener !== this || !running || !forecastAllowed) return
                stopLocationRequest()
                loading = false
                loadForecast(location)
            }
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
            override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
        }
        locationListener = listener
        loading = true
        status = ""
        var registered = false
        for (provider in providers) runCatching {
            if (manager.isProviderEnabled(provider)) {
                manager.requestLocationUpdates(provider, 1000L, 0f, listener, main.looper)
                registered = true
            }
        }
        if (!registered) {
            stopLocationRequest()
            loading = false
            status = "Включите геолокацию"
        } else {
            val timeout = Runnable {
                if (locationListener !== listener) return@Runnable
                stopLocationRequest()
                loading = false
                status = "Ожидаем местоположение"
                render()
            }
            locationTimeout = timeout
            main.postDelayed(timeout, 20_000L)
        }
        render()
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun loadForecast(freshPoint: android.location.Location? = null) {
        if (!running || !forecastAllowed || loading) return
        lastAttemptAt = android.os.SystemClock.elapsedRealtime()
        val manager = context.getSystemService(android.location.LocationManager::class.java)
        val point = freshPoint ?: runCatching {
            manager.getProviders(true).mapNotNull { provider ->
                runCatching { manager.getLastKnownLocation(provider) }.getOrNull()
            }.maxByOrNull { it.elapsedRealtimeNanos }
        }.getOrNull()
        if (point == null || android.os.SystemClock.elapsedRealtimeNanos() - point.elapsedRealtimeNanos > 900_000_000_000L) {
            requestLocation(manager)
            return
        }
        val latitude = String.format(java.util.Locale.US, "%.2f", point.latitude)
        val longitude = String.format(java.util.Locale.US, "%.2f", point.longitude)
        val serial = ++requestId
        loading = true
        status = ""
        render()
        LauncherWorkers.pool.execute {
            val result = runCatching {
                val current = "temperature_2m,relative_humidity_2m,apparent_temperature,is_day,precipitation,rain,showers,snowfall,weather_code,cloud_cover,pressure_msl,surface_pressure,wind_speed_10m,wind_direction_10m,wind_gusts_10m"
                val hourly = "temperature_2m,dew_point_2m,precipitation_probability,snow_depth,weather_code,cloud_cover_low,cloud_cover_mid,cloud_cover_high,visibility,uv_index,uv_index_clear_sky,is_day,wet_bulb_temperature_2m,freezing_level_height,soil_temperature_0cm"
                val daily = "weather_code,temperature_2m_max,temperature_2m_min,apparent_temperature_max,apparent_temperature_min,sunrise,sunset,daylight_duration,sunshine_duration,uv_index_max,uv_index_clear_sky_max,precipitation_sum,rain_sum,showers_sum,snowfall_sum,precipitation_hours,precipitation_probability_max,wind_speed_10m_max,wind_gusts_10m_max,wind_direction_10m_dominant,shortwave_radiation_sum"
                val url = java.net.URL("https://api.open-meteo.com/v1/forecast?latitude=" + latitude + "&longitude=" + longitude + "&current=" + current + "&hourly=" + hourly + "&daily=" + daily + "&wind_speed_unit=ms&forecast_days=7&timezone=auto")
                val connection = url.openConnection() as java.net.HttpURLConnection
                try {
                    synchronized(requestLock) {
                        check(serial == requestId && forecastAllowed)
                        activeConnection = connection
                    }
                    connection.connectTimeout = 6000
                    connection.readTimeout = 8000
                    check(serial == requestId && forecastAllowed)
                    check(connection.responseCode == 200)
                    org.json.JSONObject(connection.inputStream.bufferedReader().use { it.readText() }).apply {
                        check(optJSONObject("current") != null)
                    }
                } finally {
                    connection.disconnect()
                    synchronized(requestLock) {
                        if (activeConnection === connection) activeConnection = null
                    }
                }
            }
            main.post {
                if (serial != requestId || !forecastAllowed || !running) return@post
                loading = false
                result.onSuccess {
                    data = it
                    lastLoadedAt = android.os.SystemClock.elapsedRealtime()
                    status = ""
                    place = "По местоположению"
                }.onFailure {
                    status = if (data == null) "Не удалось получить прогноз. Проверьте интернет." else "Нет связи · показаны предыдущие данные"
                }
                render()
            }
            if (result.isSuccess && serial == requestId && android.location.Geocoder.isPresent()) {
                @Suppress("DEPRECATION")
                val city = runCatching {
                    android.location.Geocoder(context, java.util.Locale("ru"))
                        .getFromLocation(latitude.toDouble(), longitude.toDouble(), 1)
                        ?.firstOrNull()?.let { it.locality ?: it.subAdminArea ?: it.adminArea }
                }.getOrNull()
                if (!city.isNullOrBlank()) main.post {
                    if (serial == requestId && forecastAllowed && running) { place = city; render() }
                }
            }
        }
    }

    private fun description(code: Int): String = when (code) {
        0 -> "Ясно"
        1 -> "Преимущественно ясно"
        2 -> "Облачно с прояснениями"
        3 -> "Пасмурно"
        45, 48 -> "Туман"
        51, 53, 55 -> "Морось"
        56, 57 -> "Ледяная морось"
        61, 63, 65 -> "Дождь"
        66, 67 -> "Ледяной дождь"
        71, 73, 75, 77 -> "Снег"
        80, 81, 82 -> "Ливни"
        85, 86 -> "Снегопад"
        95 -> "Гроза"
        96, 99 -> "Гроза с градом"
        else -> "Нет данных"
    }
}

private fun weatherIcon(code: Int, day: Boolean): String = when(code) {
    0 -> if(day) "sun" else "moon"
    1, 2 -> if(day) "cloud-sun" else "cloud-moon"
    3 -> "cloud"
    45, 48 -> "cloud-fog"
    51, 53, 55, 56, 57 -> "cloud-drizzle"
    61, 63, 65, 66, 67, 80, 81, 82 -> "cloud-rain"
    71, 73, 75, 77, 85, 86 -> "cloud-snow"
    95, 96, 99 -> "cloud-lightning"
    else -> "cloud-off"
}

private class WeatherSymbol(context: Context, code: Int, day: Boolean) : ImageView(context) {
    init {
        scaleType = ScaleType.FIT_CENTER
        setImageDrawable(Lucide(weatherIcon(code, day), 24))
        setColorFilter(0xffd5ecff.toInt())
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
}

internal object LauncherWorkers {
    val pool = java.util.concurrent.ThreadPoolExecutor(
        2, 2, 30L, java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.LinkedBlockingQueue<Runnable>(),
        java.util.concurrent.ThreadFactory { task ->
            Thread({
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                task.run()
            }, "CarLink-worker")
        }
    ).apply { allowCoreThreadTimeOut(true) }
}
