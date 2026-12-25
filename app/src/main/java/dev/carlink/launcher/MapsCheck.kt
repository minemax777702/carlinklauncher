package dev.carlink.launcher

import androidx.car.app.*
import androidx.car.app.constraints.IConstraintHost
import androidx.car.app.serialization.Bundleable
import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.navigation.model.TravelEstimate
import androidx.car.app.navigation.model.LaneDirection
import androidx.car.app.navigation.model.Maneuver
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
import android.view.*
import android.widget.*

internal class MapsCheck(private val ctx:Context){
    private val screenColor=0xff232428.toInt()
    private val overlayColor=0xff303337.toInt()
    private val textColor=0xffe6e7ea.toInt()
    private val secondaryColor=0xffb9bcc4.toInt()
    private val accentColor=0xffb3d5ff.toInt()
    private var fullPage=false
    private var compactMap=false
    private var collapsedMenu=false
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
            val pkg=Dashboard.mapPackage(ctx)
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
        }
        val present=currentLocation
        if(present==null || location.elapsedRealtimeNanos>=present.elapsedRealtimeNanos){
            currentLocation=android.location.Location(location)
            acceptSpeed(location)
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
    private fun mapActionCallback(name:String,locate:Boolean=false):OnDoneCallback{
        val owner=connection
        val before=frameSerial
        val scope=lastScreenType
        return actionDone(name,onAccepted={
            if(locate){updateMapMatrix();publishMapAreas()}
            requestMapAreas()
            handler.postDelayed({
                if(connection===owner && lastScreenType==scope){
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
        runCatching { old.setOnImageAvailableListener(null, null) }
        var pending: (() -> Unit)? = {
            runCatching { old.close() }
            afterRelease()
        }
        val release = Runnable {
            val action = pending
            pending = null
            action?.invoke()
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
    private var moving=false
    private var hiddenForMotion=false
    private fun displayControls(){
        val state=if(hiddenForMotion && !keyboardOpen && !fullPage)View.INVISIBLE else View.VISIBLE
        if(!fullPage){
            for(view in listOf(controls,topControls)){
                view.animate().cancel()
                if(state==View.VISIBLE && view.alpha<1f){
                    view.visibility=View.VISIBLE
                    view.animate().alpha(1f).setDuration(180L).start()
                }else{
                    view.alpha=if(state==View.VISIBLE)1f else 0f
                    view.visibility=state
                }
            }
            placeSpeed()
        }
        requestMapAreas()
    }
    private val hideControls=Runnable{
        if(moving && !touching){
            hiddenForMotion=true
            displayControls()
        }
    }
    private fun revealControls(){
        handler.removeCallbacks(hideControls)
        hiddenForMotion=false
        displayControls()
        if(moving && !touching)handler.postDelayed(hideControls,5000L)
    }
    private val speedBadge by lazy {
        TextView(ctx).apply{
            gravity=Gravity.CENTER
            setTextColor(Color.BLACK)
            typeface=Typeface.DEFAULT_BOLD
            background=tile(Color.WHITE,100)
            elevation=mp(2).toFloat()
            visibility=View.GONE
        }
    }
    private fun placeSpeed(){
        val badge=speedBadge
        badge.visibility=View.GONE
        if(yandexUi() || fullPage || keyboardOpen || badge.text.isBlank() || panel.height<=0)return
        val d=minOf(mp(60),panel.height/6)
        val gap=mp(10)
        val x=panel.width-gap-d
        val y=if(topControls.visibility==View.VISIBLE && topControls.childCount>0)
            maxOf(topControls.bottom,mp(66))+gap else gap
        if(d<32 || x<0 || y+d>panel.height-gap)return
        for(v in listOf<View>(routeCard,routeFooter,scroll,controls,topControls)){
            if(v.visibility==View.VISIBLE && v.width>0 && v.height>0 &&
                v.left<x+d && v.right>x && v.top<y+d && v.bottom>y)return
        }
        val lp=badge.layoutParams as? FrameLayout.LayoutParams ?: return
        if(lp.width!=d || lp.topMargin!=y || lp.leftMargin!=x){
            badge.layoutParams=FrameLayout.LayoutParams(d,d,Gravity.LEFT or Gravity.TOP).apply{leftMargin=x;topMargin=y}
        }
        badge.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,d*.43f)
        badge.visibility=View.VISIBLE
    }
    private val staleSpeed=Runnable{
        speedBadge.text=""
        moving=false
        revealControls()
    }
    private fun acceptSpeed(fix:android.location.Location){
        if(!fix.hasSpeed() || !fix.speed.isFinite())return
        val age=(android.os.SystemClock.elapsedRealtimeNanos()-fix.elapsedRealtimeNanos)/1000000L
        if(age !in 0L..9999L)return
        handler.removeCallbacks(staleSpeed)
        handler.postDelayed(staleSpeed,10000L-age)
        speedBadge.text=(fix.speed*3.6f+.5f).toInt().coerceAtLeast(0).toString()
        placeSpeed()
        val next=fix.speed*3.6f >= (if(moving)2f else 5f)
        if(next!=moving){
            moving=next
            revealControls()
        }
    }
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
                revealControls()
                handler.removeCallbacks(flush)
            }
            val handled=super.dispatchTouchEvent(ev)
            if(ev.actionMasked==MotionEvent.ACTION_UP || ev.actionMasked==MotionEvent.ACTION_CANCEL){
                touching=false
                revealControls()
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
    }
    private val routeManeuver=TextView(ctx).apply{
        setTextColor(Color.WHITE)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,mp(28).toFloat())
        maxLines=2
        ellipsize=android.text.TextUtils.TruncateAt.END
        gravity=Gravity.CENTER_VERTICAL
        includeFontPadding=false
        setPadding(mp(16),mp(12),mp(16),mp(12))
        background=tile(0xff103f9e.toInt(),20)
        minimumHeight=mp(68)
    }
    private val nextTurn=TextView(ctx).apply{
        visibility=View.GONE
        gravity=Gravity.CENTER_VERTICAL
        setTextColor(Color.WHITE)
        background=tile(0xff183568.toInt(),14)
        maxLines=1
        ellipsize=android.text.TextUtils.TruncateAt.END
    }
    private val laneStrip=LinearLayout(ctx).apply{
        visibility=View.GONE
        background=tile(0xff162945.toInt(),14)
    }
    private var laneKey=""
    private fun laneSymbol(shape:Int)=when(shape){
        LaneDirection.SHAPE_STRAIGHT->"↑"
        LaneDirection.SHAPE_SLIGHT_LEFT->"↖"
        LaneDirection.SHAPE_SLIGHT_RIGHT->"↗"
        LaneDirection.SHAPE_NORMAL_LEFT->"←"
        LaneDirection.SHAPE_NORMAL_RIGHT->"→"
        LaneDirection.SHAPE_SHARP_LEFT->"↙"
        LaneDirection.SHAPE_SHARP_RIGHT->"↘"
        LaneDirection.SHAPE_U_TURN_LEFT->"↶"
        LaneDirection.SHAPE_U_TURN_RIGHT->"↷"
        else->"?"
    }
    private fun showLaneStrip(lanes:List<androidx.car.app.navigation.model.Lane>){
        laneStrip.visibility=if(lanes.isEmpty())View.GONE else View.VISIBLE
        if(lanes.isEmpty())return
        val width=routeCard.layoutParams.width.coerceAtLeast(1)
        val key=width.toString()+":"+widgetUnit(22)+":"+lanes.joinToString("|"){lane->
            lane.directions.joinToString(","){it.shape.toString()+":"+it.isRecommended}
        }
        if(key==laneKey)return
        laneKey=key
        laneStrip.removeAllViews()
        val widest=lanes.maxOf{it.directions.size}.coerceAtLeast(1)
        val size=minOf(widgetUnit(25),width*9/(10*lanes.size*widest)).coerceAtLeast(1)
        for(lane in lanes){
            val arrows=android.text.SpannableStringBuilder()
            for(direction in lane.directions){
                val start=arrows.length
                arrows.append(laneSymbol(direction.shape))
                val color=if(direction.isRecommended)0xff67f5bd.toInt() else 0xffb1bdd0.toInt()
                arrows.setSpan(android.text.style.ForegroundColorSpan(color),start,arrows.length,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            val cell=TextView(ctx).apply{
                gravity=Gravity.CENTER
                setSingleLine()
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,size.toFloat())
                text=arrows
                if(lane.directions.any{it.isRecommended})background=tile(0xff194b51.toInt(),10)
            }
            laneStrip.addView(cell,LinearLayout.LayoutParams(0,widgetUnit(40),1f))
        }
    }
    private val routeLanes=ImageView(ctx).apply{
        scaleType=ImageView.ScaleType.FIT_CENTER
        visibility=View.GONE
    }
    private val routeFooter=LinearLayout(ctx).apply{
        orientation=LinearLayout.HORIZONTAL
        gravity=Gravity.CENTER_VERTICAL
        background=tile(screenColor,20)
        setPadding(mp(16),mp(10),mp(16),mp(10))
        visibility=View.GONE
    }
    private val routeEstimate=TextView(ctx).apply{
        setTextColor(textColor)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,mp(22).toFloat())
        maxLines=2
        includeFontPadding=false
        gravity=Gravity.CENTER_VERTICAL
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
        val duration=RoutePresentation.remainingTime(estimate.remainingTimeSeconds)
        val distance=formatDistance(estimate.remainingDistance)
        val arrival=estimate.arrivalTimeAtDestination?.let{
            java.time.Instant.ofEpochMilli(it.timeSinceEpochMillis)
                .atOffset(java.time.ZoneOffset.ofTotalSeconds(it.zoneOffsetSeconds))
                .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
        }
        return if(compactMap)listOfNotNull(duration,arrival,distance).joinToString(" · ")
        else listOfNotNull(duration,listOfNotNull(arrival,distance).joinToString(" · ").takeIf{it.isNotBlank()}).joinToString("\n")
    }
    private fun updateRouteCard(){
        val nav=routeTemplate
        if(nav==null || keyboardOpen || fullPage){
            routeCard.visibility=View.GONE
            routeFooter.visibility=View.GONE
            requestMapAreas()
            return
        }
        val info=nav.navigationInfo as? RoutingInfo
        val step=info?.currentStep ?: routeTrip?.steps?.firstOrNull()
        val tripStep=routeTrip?.steps?.firstOrNull()
        val original=yandexUi()
        val fallback=tripStep?.takeIf{original && (step===it || (step?.maneuver?.type!=null && step?.maneuver?.type==it.maneuver?.type && !step?.road?.toString().isNullOrBlank() && step?.road?.toString()==it.road?.toString()))}
        val tripDistance=routeTrip?.stepTravelEstimates?.firstOrNull()?.remainingDistance
        val distance=if(original)info?.currentDistance ?: tripDistance else tripDistance ?: info?.currentDistance
        val label=formatDistance(distance).orEmpty()
        val cue=step?.cue?.toString()?.trim().orEmpty().ifBlank{fallback?.cue?.toString()?.trim().orEmpty()}
        val road=step?.road?.toString()?.trim().orEmpty().ifBlank{fallback?.road?.toString()?.trim().orEmpty()}
        val lines=listOf(cue,road).filter{it.isNotBlank() && it!=label}.distinctBy{it.lowercase()}
        val maneuver=if(original)label else listOf(label,mapLabel(cue.ifBlank{road})).filter{it.isNotBlank()}.joinToString(" · ")
        routeManeuver.text=maneuver
        val iconSize=if(original)widgetUnit(36) else mp(34)
        val glyph=icon(step?.maneuver?.icon ?: fallback?.maneuver?.icon)?.apply{setBounds(0,0,iconSize,iconSize)}
        if(glyph==null){
            val arrow=when(step?.maneuver?.type){
                androidx.car.app.navigation.model.Maneuver.TYPE_TURN_NORMAL_LEFT->"←"
                androidx.car.app.navigation.model.Maneuver.TYPE_TURN_NORMAL_RIGHT->"→"
                androidx.car.app.navigation.model.Maneuver.TYPE_U_TURN_LEFT->"↶"
                androidx.car.app.navigation.model.Maneuver.TYPE_U_TURN_RIGHT->"↷"
                androidx.car.app.navigation.model.Maneuver.TYPE_STRAIGHT->"↑"
                else->""
            }
            if(arrow.isNotEmpty())routeManeuver.text=arrow+"  "+maneuver
        }
        routeManeuver.setCompoundDrawables(glyph,null,null,null)
        routeManeuver.compoundDrawablePadding=mp(12)
        routeManeuver.visibility=if(routeManeuver.text.isNotBlank() || glyph!=null)View.VISIBLE else View.GONE
        if(original && lines.isNotEmpty()){
            val styled=android.text.SpannableStringBuilder(routeManeuver.text)
            for(line in lines){
                if(styled.isNotEmpty())styled.append("\n")
                val start=styled.length
                styled.append(line)
                styled.setSpan(android.text.style.AbsoluteSizeSpan(widgetUnit(if(compactMap)16 else 18)),start,styled.length,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            routeManeuver.text=styled
            routeManeuver.visibility=View.VISIBLE
        }
        routeManeuver.maxLines=if(original)3 else 2
        val inset=if(original)widgetUnit(12) else mp(16)
        val vertical=if(original)widgetUnit(9) else mp(12)
        routeManeuver.setPadding(inset,vertical,inset,vertical)
        routeManeuver.minimumHeight=if(original)widgetUnit(56) else mp(68)
        val lanes=icon(step?.lanesImage ?: fallback?.lanesImage)
        routeLanes.setImageDrawable(lanes)
        routeLanes.visibility=if(lanes!=null)View.VISIBLE else View.GONE
        val directions=step?.lanes.orEmpty().ifEmpty{fallback?.lanes.orEmpty()}
        showLaneStrip(if(original && lanes==null)directions else emptyList())
        val next=if(original && step!=null && info?.isLoading!=true)
            info?.nextStep ?: routeTrip?.steps?.getOrNull(1)?.takeIf{step==tripStep}
            else null
        val nextIcon=icon(next?.maneuver?.icon)
        val symbol=if(nextIcon!=null)"" else when(next?.maneuver?.type){
            Maneuver.TYPE_TURN_NORMAL_LEFT->"←"
            Maneuver.TYPE_TURN_NORMAL_RIGHT->"→"
            Maneuver.TYPE_TURN_SLIGHT_LEFT->"↖"
            Maneuver.TYPE_TURN_SLIGHT_RIGHT->"↗"
            Maneuver.TYPE_TURN_SHARP_LEFT->"↙"
            Maneuver.TYPE_TURN_SHARP_RIGHT->"↘"
            Maneuver.TYPE_U_TURN_LEFT->"↶"
            Maneuver.TYPE_U_TURN_RIGHT->"↷"
            Maneuver.TYPE_STRAIGHT->"↑"
            else->""
        }
        val instruction=next?.cue?.toString()?.trim().orEmpty().ifBlank{next?.road?.toString()?.trim().orEmpty()}
        val showNext=next!=null && (nextIcon!=null || symbol.isNotEmpty() || instruction.isNotEmpty()) &&
            routeManeuver.visibility==View.VISIBLE && panel.height>=widgetUnit(320)
        nextTurn.visibility=if(showNext)View.VISIBLE else View.GONE
        if(showNext){
            val side=widgetUnit(24)
            nextIcon?.setBounds(0,0,side,side)
            nextTurn.setCompoundDrawables(nextIcon,null,null,null)
            nextTurn.compoundDrawablePadding=widgetUnit(8)
            nextTurn.setPadding(widgetUnit(10),widgetUnit(5),widgetUnit(10),widgetUnit(5))
            nextTurn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,widgetUnit(17).toFloat())
            nextTurn.text=listOf("Затем",symbol,instruction).filter{it.isNotBlank()}.joinToString(" ")
        }
        val estimate=routeTrip?.destinationTravelEstimates?.lastOrNull() ?: nav.destinationTravelEstimate
        routeEstimate.text=formatEstimate(estimate)
        routeFooter.visibility=if(routeEstimate.text.isNotBlank())View.VISIBLE else View.GONE
        routeCard.visibility=if(routeManeuver.visibility==View.VISIBLE || routeLanes.visibility==View.VISIBLE || laneStrip.visibility==View.VISIBLE)View.VISIBLE else View.GONE
        requestMapAreas()
    }
    private val controls=LinearLayout(ctx).apply{orientation=LinearLayout.VERTICAL}
    private val topControls=LinearLayout(ctx).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.END}
    private val menu=LinearLayout(ctx).apply{orientation=LinearLayout.VERTICAL}
    private val scroll=android.widget.ScrollView(ctx).apply{
        addView(menu);visibility=View.GONE
        isVerticalScrollBarEnabled=false
        overScrollMode=View.OVER_SCROLL_NEVER
    }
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
    private val searchBar=LinearLayout(ctx).apply{gravity=Gravity.CENTER_VERTICAL;visibility=View.GONE;setBackgroundColor(0xff232428.toInt())}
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
    private fun widgetUnit(value:Int):Int{
        val scale=minOf(panel.height/500f,panel.width/560f).coerceIn(.68f,2f)
        return (value*scale+.5f).toInt().coerceAtLeast(1)
    }
    private fun layoutOverlays(){
        if(panel.width<=0 || panel.height<=0)return
        compactMap=panel.width.toFloat()/panel.height<1.6f
        val original=yandexUi()
        val gap=if(original)widgetUnit(10) else mp(10)
        val safeWidth=(panel.width-gap*3-widgetUnit(56)).coerceAtLeast(1)
        val pinned=searchBar.visibility==View.VISIBLE && fullPage
        val barHeight=if(pinned)widgetUnit(72) else 0
        if(pinned){
            val inset=widgetUnit(16)
            searchBar.setPadding(inset,0,inset,0)
            if(searchBar.layoutParams.height!=barHeight)searchBar.layoutParams=FrameLayout.LayoutParams(-1,barHeight,Gravity.TOP)
        }
        val keyboardHeight=if(keyboardOpen)minOf((panel.height*.52f).toInt(),(panel.height-barHeight-widgetUnit(76)).coerceAtLeast(0)) else 0
        if(keyboard.layoutParams.height!=keyboardHeight)keyboard.layoutParams=FrameLayout.LayoutParams(-1,keyboardHeight,Gravity.BOTTOM)
        findButton?.visibility=if(keyboardOpen)View.GONE else View.VISIBLE
        keyboard.visibility=if(keyboardOpen)View.VISIBLE else View.GONE
        val cardWidth=(if(original)minOf(safeWidth,(panel.width*(if(compactMap) .68f else .43f)).toInt(),widgetUnit(440)) else if(compactMap)panel.width-gap*2 else (panel.width*.40f).toInt()).coerceAtLeast(1)
        val cardLayout=routeCard.layoutParams as FrameLayout.LayoutParams
        if(cardLayout.width!=cardWidth || cardLayout.topMargin!=gap){
            routeCard.layoutParams=FrameLayout.LayoutParams(cardWidth,-2,Gravity.TOP or Gravity.START).apply{setMargins(gap,gap,0,0)}
        }
        val footerWidth=if(compactMap && yandexUi())cardWidth else if(compactMap)(panel.width*.84f).toInt() else cardWidth
        val footerGravity=Gravity.BOTTOM or (if(compactMap && !yandexUi())Gravity.CENTER_HORIZONTAL else Gravity.START)
        val footerLayout=routeFooter.layoutParams as FrameLayout.LayoutParams
        if(footerLayout.width!=footerWidth || footerLayout.gravity!=footerGravity || footerLayout.bottomMargin!=gap){
            routeFooter.layoutParams=FrameLayout.LayoutParams(footerWidth.coerceAtLeast(1),-2,footerGravity).apply{
                setMargins(if(compactMap && !yandexUi())0 else gap,0,0,gap)
            }
        }
        routeManeuver.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,(if(original)widgetUnit(if(compactMap)21 else 24) else mp(if(compactMap)22 else 28)).toFloat())
        routeEstimate.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,(if(original)widgetUnit(if(compactMap)18 else 20) else mp(if(compactMap)20 else 22)).toFloat())
        updateRouteCard()
        val topLayout=topControls.layoutParams as FrameLayout.LayoutParams
        val topMargin=if(compactMap && routeCard.visibility==View.VISIBLE)maxOf(routeCard.height,mp(72))+gap*2 else gap
        if(topLayout.topMargin!=topMargin){
            topLayout.topMargin=topMargin
            topControls.layoutParams=topLayout
        }
        fitMapControls()
        placeSpeed()
        val width=when{
            fullPage->panel.width
            collapsedMenu->mp(64)
            original->minOf(safeWidth,(panel.width*(if(compactMap) .73f else .49f)).toInt(),widgetUnit(490))
            else->(panel.width*(if(compactMap)0.72f else 0.48f)).toInt()
        }.coerceAtLeast(1)
        val current=scroll.layoutParams as FrameLayout.LayoutParams
        val margin=if(fullPage)0 else gap
        val bottom=keyboardHeight+margin
        val height=if(fullPage)(panel.height-keyboardHeight-barHeight).coerceAtLeast(1) else -2
        if(current.width!=width || current.height!=height || current.bottomMargin!=bottom || current.topMargin!=margin+barHeight || current.leftMargin!=margin){
            scroll.layoutParams=FrameLayout.LayoutParams(width,height,Gravity.TOP or Gravity.START).apply{
                setMargins(margin,margin+barHeight,0,bottom)
            }
        }
        val horizontal=if(pinned)widgetUnit(16) else if(fullPage && original)minOf(widgetUnit(64),(panel.width*.075f).toInt()) else if(fullPage)minOf(mp(72),(panel.width*.10f).toInt()) else 0
        val vertical=if(fullPage && original)widgetUnit(8) else if(fullPage)mp(10) else 0
        if(menu.paddingLeft!=horizontal || menu.paddingTop!=vertical)menu.setPadding(horizontal,vertical,horizontal,vertical)
        requestMapAreas()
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
    private fun tile(color:Int=screenColor,radius:Int=16)=GradientDrawable().apply{
        cornerRadius=mp(radius).toFloat()
        setColor(color)
    }
    private fun rowBackground():android.graphics.drawable.Drawable{
        val line=GradientDrawable().apply{setColor(0xff3a3b40.toInt())}
        val layers=android.graphics.drawable.LayerDrawable(arrayOf(line))
        layers.setLayerHeight(0,mp(1))
        layers.setLayerGravity(0,Gravity.BOTTOM)
        return android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x24ffffff),layers,tile(Color.WHITE,0))
    }
    private fun actionBackground(side:Boolean,primary:Boolean=false,danger:Boolean=false):android.graphics.drawable.Drawable{
        val radius=if(side || primary)100 else 18
        val normal=if(primary)accentColor else screenColor
        val states=android.graphics.drawable.StateListDrawable().apply{
            addState(intArrayOf(-android.R.attr.state_enabled),tile(0xff36383c.toInt(),radius))
            addState(intArrayOf(android.R.attr.state_activated),tile(0xff46556b.toInt(),radius))
            addState(intArrayOf(),tile(normal,radius))
        }
        return android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(if(primary)0x28000000 else 0x33ffffff),states,null
        )
    }
    init{
        panel.background=tile(screenColor,24)
        panel.clipToOutline=true
        panel.addView(loader,FrameLayout.LayoutParams(54,54,Gravity.CENTER))
        panel.addView(searchBar,FrameLayout.LayoutParams(-1,-2,Gravity.TOP))
        panel.addView(scroll,FrameLayout.LayoutParams(300,-2).apply{setMargins(mp(10),mp(10),0,mp(10))})
        scroll.setOnScrollChangeListener{_,_,_,_,_->reportVisibleItems()}
        scroll.addOnLayoutChangeListener{_,_,_,_,_,_,_,_,_->reportVisibleItems();requestMapAreas()}
        panel.addView(android.widget.ScrollView(ctx).apply{
            isVerticalScrollBarEnabled=false
            overScrollMode=View.OVER_SCROLL_NEVER
            addView(controls)
        },FrameLayout.LayoutParams(mp(58),-2,Gravity.END or Gravity.BOTTOM).apply{setMargins(0,mp(9),mp(10),mp(10))})
        panel.addView(topControls,FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.END).apply{setMargins(0,mp(10),mp(10),0)})
        routeCard.addView(routeManeuver,LinearLayout.LayoutParams(-1,-2))
        routeCard.addView(routeLanes,LinearLayout.LayoutParams(-1,mp(48)).apply{topMargin=mp(4)})
        routeCard.addView(laneStrip,LinearLayout.LayoutParams(-1,-2).apply{topMargin=mp(4)})
        routeCard.addView(nextTurn,LinearLayout.LayoutParams(-1,-2).apply{topMargin=mp(4)})
        panel.addView(routeCard,FrameLayout.LayoutParams(300,-2,Gravity.TOP or Gravity.START).apply{setMargins(mp(10),mp(10),0,0)})
        routeFooter.addView(routeEstimate,LinearLayout.LayoutParams(0,-2,1f))
        panel.addView(routeFooter,FrameLayout.LayoutParams(300,-2,Gravity.BOTTOM or Gravity.START).apply{setMargins(mp(10),0,0,mp(10))})
        routeCard.addOnLayoutChangeListener{_,_,_,_,_,_,_,_,_->requestMapAreas();if(compactMap)panel.post{layoutOverlays()}}
        routeFooter.addOnLayoutChangeListener{_,_,_,_,_,_,_,_,_->requestMapAreas()}
        panel.addView(speedBadge,FrameLayout.LayoutParams(1,1))
        for(v in listOf<View>(routeCard,routeFooter,scroll,controls,topControls,panel)){
            v.addOnLayoutChangeListener{_,_,_,_,_,_,_,_,_->placeSpeed()}
        }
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
    private fun yandexUi()=Dashboard.mapPackage(ctx)=="ru.yandex.yandexmaps"
    private fun mapLabel(value:String)=if(yandexUi())value else RoutePresentation.localize(value)
    private fun key(parent:LinearLayout,title:String,image:Any?=null,semanticIcon:String?=null,action:()->Unit):View{
        val side=parent===controls
        val displayTitle=mapLabel(title)
        val mapped=semanticIcon ?: MapActionGlyph.resolve(displayTitle)
        val primary=!side && displayTitle in setOf("Найти","Начать маршрут")
        val danger=displayTitle=="Завершить"
        val ink=when{
            primary->0xff12324b.toInt()
            else->textColor
        }
        val glyph=(if(yandexUi())icon(image)?.apply{val size=mp(if(side)31 else 25);setBounds(0,0,size,size)} else null) ?: mapped?.let{Lucide(it,mp(if(side)31 else 25)).apply{
            setBounds(0,0,mp(if(side)31 else 25),mp(if(side)31 else 25))
            colorFilter=PorterDuffColorFilter(ink,PorterDuff.Mode.SRC_IN)
        }} ?: icon(image)?.apply {
            setBounds(0,0,mp(if(side)26 else 24),mp(if(side)26 else 24))
        }
        val view:View=if(side && glyph!=null){
            ImageButton(ctx).apply{
                setImageDrawable(glyph)
                if(yandexUi())setColorFilter(Color.WHITE,PorterDuff.Mode.SRC_IN)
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
            typeface=Typeface.create("sans-serif",Typeface.NORMAL)
            gravity=if(side || primary)Gravity.CENTER else Gravity.CENTER_VERTICAL
            setTextColor(ink)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,mp(if(side)24 else 23).toFloat())
            if(glyph!=null){
                setCompoundDrawables(glyph,null,null,null)
                compoundDrawablePadding=mp(10)
            }
            if(side)setPadding(0,0,0,0)else setPadding(mp(16),mp(10),mp(16),mp(10))
            minHeight=if(side)0 else mp(64)
            maxLines=if(side)2 else 4
        }
        view.tag=mapped
        view.background=if(!side && !primary && parent===menu)rowBackground() else actionBackground(side,primary,danger)
        view.setOnClickListener{
            runCatching{action()}.onFailure{showActionError(title,it)}
        }
        parent.addView(view,LinearLayout.LayoutParams(-1,if(side)mp(56) else -2).apply{bottomMargin=if(side)mp(8) else 0})
        return view
    }
    private fun fitMapControls(){
        val count=controls.childCount
        if(panel.height<=0 || count==0)return
        if(yandexUi()){
            val edge=widgetUnit(10)
            val spacing=widgetUnit(7)
            val rail=controls.parent as? android.widget.ScrollView ?: return
            val frame=rail.layoutParams as FrameLayout.LayoutParams
            val reserve=if(topControls.childCount>0)mp(66) else 0
            val usable=(panel.height-edge*2-reserve).coerceAtLeast(1)
            val size=minOf(widgetUnit(56),(usable-spacing*(count-1))/count).coerceAtLeast(widgetUnit(48))
            rail.isVerticalScrollBarEnabled=size*count+spacing*(count-1)>usable
            if(frame.width!=size || frame.topMargin!=edge+reserve || frame.rightMargin!=edge || frame.bottomMargin!=edge){
                frame.width=size
                frame.setMargins(0,edge+reserve,edge,edge)
                rail.layoutParams=frame
            }
            for(i in 0 until count){
                val button=controls.getChildAt(i)
                val lp=button.layoutParams as LinearLayout.LayoutParams
                val after=if(i==count-1)0 else spacing
                if(lp.width!=size || lp.height!=size || lp.bottomMargin!=after || lp.topMargin!=0){
                    lp.width=size
                    lp.height=size
                    lp.setMargins(0,0,0,after)
                    button.layoutParams=lp
                }
                button.alpha=if(button.isEnabled)1f else .48f
                if(button is ImageButton){
                    val inset=(size*.24f).toInt()
                    button.setPadding(inset,inset,inset,inset)
                }
            }
            return
        }
        val gap=mp(8)
        val available=(panel.height-(if(topControls.childCount>0)mp(76) else mp(16))-
            (if(compactMap && routeFooter.visibility==View.VISIBLE)mp(64) else 0)).coerceAtLeast(mp(44))
        val height=((available-gap*count)/count).coerceIn(mp(40),mp(56))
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
                val padding=(height*0.23f).toInt()
                child.setPadding(padding,padding,padding,padding)
            }
        }
    }
    private fun arrangeMapActions(){
        if(yandexUi() && !fullPage){
            val actions=(0 until controls.childCount).map{controls.getChildAt(it)}
            val order=listOf("chevron-left","route","list","traffic-cone","search","settings","circle-x")
            val sorted=actions.sortedBy{button->order.indexOf(button.tag as? String ?: "").let{if(it<0)order.size else it}}
            if(sorted!=actions){
                controls.removeAllViews()
                sorted.forEach{controls.addView(it)}
            }
            return
        }
        val buttons=(0 until controls.childCount).map{controls.getChildAt(it)}
        for(button in buttons){
            if(button.tag !in setOf("search","settings","route","circle-x","list","traffic-cone","chevron-left"))continue
            if(fullPage || topControls.childCount>=3)continue
            controls.removeView(button)
            topControls.addView(button,LinearLayout.LayoutParams(mp(56),mp(56)).apply{marginStart=mp(8)})
        }
    }
    private fun addPageHeader(title:String,field:View?=null){
        val existing=listOf(controls,topControls).flatMap{group->(0 until group.childCount).map{group.getChildAt(it)}}.firstOrNull{it.tag=="chevron-left"}
        val back=existing ?: ImageButton(ctx).apply{
            setImageDrawable(Lucide("chevron-left",mp(28)))
            contentDescription="Назад"
            background=actionBackground(true)
            setOnClickListener{goBack()}
        }
        (back.parent as? android.view.ViewGroup)?.removeView(back)
        val header=LinearLayout(ctx).apply{
            orientation=LinearLayout.HORIZONTAL
            gravity=Gravity.CENTER_VERTICAL
            minimumHeight=mp(64)
            setPadding(if(fullPage && yandexUi())mp(14) else mp(10),mp(4),mp(12),mp(4))
        }
        header.addView(back,LinearLayout.LayoutParams(mp(48),mp(48)).apply{marginEnd=mp(12)})
        if(field!=null){
            (field.parent as? android.view.ViewGroup)?.removeView(field)
            header.addView(field,LinearLayout.LayoutParams(0,mp(52),1f))
        }else header.addView(TextView(ctx).apply{
            text=title
            setTextColor(textColor)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,mp(26).toFloat())
            includeFontPadding=false
            maxLines=2
            ellipsize=android.text.TextUtils.TruncateAt.END
        },LinearLayout.LayoutParams(0,-2,1f))
        if(field is EditText && fullPage){
            header.setPadding(0,0,0,0)
            header.minimumHeight=0
            back.layoutParams=LinearLayout.LayoutParams(widgetUnit(48),widgetUnit(48)).apply{marginEnd=widgetUnit(10)}
            field.layoutParams=LinearLayout.LayoutParams(0,widgetUnit(52),1f)
            field.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,widgetUnit(20).toFloat())
            field.setPadding(widgetUnit(14),0,widgetUnit(12),0)
            val submit=ImageButton(ctx).apply{
                contentDescription="Найти"
                setImageDrawable(Lucide("search",widgetUnit(24)))
                setColorFilter(Color.WHITE)
                background=tile(0xff2166db.toInt(),100)
                setOnClickListener{submitSearch()}
            }
            header.addView(submit,LinearLayout.LayoutParams(widgetUnit(48),widgetUnit(48)).apply{marginStart=widgetUnit(10)})
            searchBar.addView(header,LinearLayout.LayoutParams(-1,-1))
            searchBar.visibility=View.VISIBLE
        }else menu.addView(header,0,LinearLayout.LayoutParams(-1,-2))
    }
    private fun checkableRow(title:String,checked:Boolean,enabled:Boolean,radio:Boolean,action:()->Unit){
        val line=LinearLayout(ctx).apply{
            gravity=Gravity.CENTER_VERTICAL
            setPadding(mp(14),mp(10),mp(14),mp(10))
            minimumHeight=mp(64)
            background=rowBackground()
            isEnabled=enabled
        }
        val mark=object:View(ctx){
            private val ink=Paint(Paint.ANTI_ALIAS_FLAG).apply{
                strokeWidth=mp(2).toFloat()
                strokeCap=Paint.Cap.ROUND
                strokeJoin=Paint.Join.ROUND
            }
            override fun onDraw(canvas:Canvas){
                val w=width.toFloat()
                val h=height.toFloat()
                val inset=ink.strokeWidth/2
                ink.color=if(checked)accentColor else secondaryColor
                if(radio){
                    val radius=minOf(w,h)/2-inset
                    ink.style=Paint.Style.STROKE
                    canvas.drawCircle(w/2,h/2,radius,ink)
                    if(checked){
                        ink.style=Paint.Style.FILL
                        canvas.drawCircle(w/2,h/2,radius*.53f,ink)
                    }
                }else{
                    val radius=h/2
                    ink.style=if(checked)Paint.Style.FILL else Paint.Style.STROKE
                    canvas.drawRoundRect(inset,inset,w-inset,h-inset,radius,radius,ink)
                    ink.style=Paint.Style.FILL
                    ink.color=if(checked)0xff073c61.toInt() else secondaryColor
                    val thumb=h*.36f
                    canvas.drawCircle(if(checked)w-radius else radius,h/2,thumb,ink)
                }
            }
        }
        line.addView(TextView(ctx).apply{
            text=mapLabel(title)
            setTextColor(Color.WHITE)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,mp(23).toFloat())
            includeFontPadding=false
        },LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=mp(14)})
        line.addView(mark,LinearLayout.LayoutParams(mp(if(radio)26 else 46),mp(26)))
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
        menu.addView(line,LinearLayout.LayoutParams(-1,-2))
    }
    private fun collapsePlacesMenu() {
        collapsedMenu=!historyExpanded
        val button = key(menu, if (historyExpanded) "Свернуть список" else "Избранное и места", semanticIcon = if (historyExpanded) "chevron-up" else "list") {
            toggleHistory()
        }
        menu.removeView(button)
        menu.addView(button, 0)
        if (!historyExpanded) {
            button.background=actionBackground(true)
            if(button is Button){
                button.text=""
                button.setPadding(0,0,0,0)
                button.gravity=Gravity.CENTER
                val image=Lucide("list",mp(28)).apply{setBounds(0,0,mp(28),mp(28))}
                button.setCompoundDrawables(null,null,null,null)
                button.foreground=android.graphics.drawable.InsetDrawable(image,mp(17))
            }
            button.layoutParams=LinearLayout.LayoutParams(mp(64),mp(64))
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
        val mapScreen=t.javaClass.simpleName in setOf("NavigationTemplate","MapTemplate","MapWithContentTemplate","PlaceListNavigationTemplate","RoutePreviewNavigationTemplate","PlaceListMapTemplate")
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
        topControls.removeAllViews()
        menu.removeAllViews();searchBar.removeAllViews();searchBar.visibility=View.GONE
        collapsedMenu=false
        findButton=null

        val previousScroll=if(previousType==lastScreenType)scroll.scrollY else 0
        fun read(obj:Any?,method:String):Any?=runCatching{obj?.javaClass?.getMethod(method)?.invoke(obj)}.getOrNull()
        val seen=providerIdentitySet<Action>()
        val sourceSeen=providerIdentitySet<Any>()
        val tabContents=read(t,"getTabContents")
        val content=read(tabContents,"getTemplate") ?: read(t,"getContentTemplate") ?: t
        fullPage=!mapScreen || content is androidx.car.app.model.SearchTemplate || content is androidx.car.app.model.GridTemplate
        picture.visibility=if(fullPage)View.INVISIBLE else View.VISIBLE
        val screenTitle=mapLabel((read(read(content,"getHeader"),"getTitle") ?: read(content,"getTitle") ?: "").toString())
        scroll.background=tile(if(fullPage)screenColor else overlayColor,24)
        scroll.clipToOutline=true
        scroll.isFillViewport=fullPage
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
            val title=a.title?.toString().orEmpty().ifBlank{
                if(a===navigate)"Начать маршрут" else ""
            }
            val isBack=a.type==Action.TYPE_BACK
            val isPan=a.type==Action.TYPE_PAN
            if(isBack && hasBack || isPan && hasPan)return
            if(click==null && !isBack && !(isPan && panDelegate!=null))return
            if(isBack)hasBack=true
            if(isPan)hasPan=true
            val semantic=MapActionGlyph.resolve(title)
            val parent=target ?: if(title.isBlank() || (mapScreen && !fullPage &&
                semantic in setOf("search","settings","route","circle-x","list","traffic-cone")))controls else menu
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
        if(t is androidx.car.app.model.TabTemplate){
            val activeTab=t.activeTabContentId
            val tabs=LinearLayout(ctx).apply{orientation=LinearLayout.HORIZONTAL}
            menu.addView(tabs)
            t.tabs.forEach{tab->
                val selected=tab.contentId==activeTab
                key(tabs,tab.title.toString(),tab.icon){
                    t.tabCallbackDelegate.sendTabSelected(tab.contentId,actionDone("Вкладка",onAccepted={refreshResults()}))
                }.apply{
                    layoutParams=LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=mp(6)}
                    isActivated=selected
                    isEnabled=!selected
                    alpha=if(selected)1f else 0.75f
                }
            }
        }
        if(navigate!=null)action(navigate,menu)
        for(item in listOf(t,content,mapController).filterNotNull()){
            if(!sourceSeen.add(item))continue
            actions(read(read(item,"getActionStrip"),"getActions"))
            actions(read(read(item,"getMapActionStrip"),"getActions"),controls)
            actions(read(item,"getActions"))
            (read(item,"getAction") as? Action)?.let{action(it,menu)}
            (read(item,"getFloatingActionButton") as? Action)?.let{action(it,controls)}
            actions(read(item,"getFloatingActions"),controls)
            val header=read(item,"getHeader")
            actions(read(header,"getEndHeaderActions"))
            (read(header,"getStartHeaderAction") as? Action)?.let{action(it,controls)}
            (read(item,"getHeaderAction") as? Action)?.let{action(it,controls)}
        }
        android.util.Log.i("CarLinkMaps","Действия шаблона: ${seen.size}; кнопок карты: ${controls.childCount}")
        if(mapScreen && content !is androidx.car.app.model.SearchTemplate && content !is androidx.car.app.model.GridTemplate){
            // 2GIS also sends unlabelled bitmap buttons. Keep its original zoom callbacks.
            if(!yandexUi() && nativeMapButtons==0){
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
                text=mapLabel(value.toString());setTextColor(secondaryColor)
                setPadding(mp(16),mp(12),mp(16),mp(12));setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,mp(20).toFloat())
                if(content is androidx.car.app.model.MessageTemplate || content.javaClass.simpleName=="LongMessageTemplate")gravity=Gravity.CENTER
            })
        }
        if(content.javaClass.simpleName=="LongMessageTemplate"){
            note(read(read(content,"getHeader"),"getTitle") ?: read(content,"getTitle"))
        }
        val providerMessage=read(content,"getMessage")
        if(providerMessage!=null)android.util.Log.i("CarLinkMaps","Сообщение от Навигатор: ${content.javaClass.simpleName}; длина=${providerMessage.toString().length}")
        val emptyMessage=providerMessage?.toString()?.contains("ничего не найдено",true)==true
        val routePreview=content.javaClass.simpleName=="RoutePreviewNavigationTemplate"
        val emptyRoute=routePreview && navigate==null && read(content,"isLoading")!=true
        val emptyPlaces=mapScreen && (read(content,"getItemList") as? ItemList)?.let{it.items.isEmpty() && it.noItemsMessage!=null}==true
        if(!emptyMessage && !emptyRoute && !emptyPlaces)addressOnly=false
        if(!yandexUi() && emptyMessage && activeSearch!=null && query.isNotBlank())addressOnly=true
        if(content !is androidx.car.app.model.SearchTemplate && !addressOnly)note(providerMessage)
        if(!yandexUi() && (emptyMessage || emptyRoute) && !addressOnly && content !is androidx.car.app.model.SearchTemplate){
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
                }.apply{
                    isEnabled=row.isEnabled
                    if(this is TextView && !routePreview){
                        isAllCaps=false
                        maxLines=3
                        ellipsize=android.text.TextUtils.TruncateAt.END
                        minHeight=mp(82)
                        val label=android.text.SpannableString(text)
                        val split=label.toString().indexOf('\n')
                        if(split>=0 && split+1<label.length){
                            label.setSpan(android.text.style.ForegroundColorSpan(secondaryColor),split+1,label.length,33)
                            label.setSpan(android.text.style.RelativeSizeSpan(.85f),split+1,label.length,33)
                        }
                        text=label
                    }
                }
                else->note(title)
            }
            actions(read(row,"getActions"),menu)
            (read(row,"getAction") as? Action)?.let{action(it,menu)}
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
                background=tile(0xff383c44.toInt(),100)
                setPadding(mp(16),mp(10),mp(16),mp(10))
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
                menu.removeAllViews();searchBar.removeAllViews();searchBar.visibility=View.GONE
                note("Из текущего местоположения")
                note(point.label)
                key(menu,"Начать маршрут"){
                    destination=null
                    navigateTo?.invoke(point)
                    redrawChoices()
                }
                key(menu,"Изменить адрес"){destination=null;showKeyboard(true);redrawChoices()}
                addPageHeader("Маршрут")
                fullPage=true
                picture.visibility=View.INVISIBLE
                scroll.background=tile(screenColor,24)
                scroll.isFillViewport=true
                controls.visibility=View.GONE
                topControls.visibility=View.GONE
                scroll.visibility=View.VISIBLE
                scroll.scrollTo(0,0)
                layoutOverlays()
                return
            }
            menu.addView(field,0,LinearLayout.LayoutParams(-1,mp(54)).apply{bottomMargin=mp(6)})
            if(!fullPage)findButton=key(menu,"Найти"){submitSearch()}
            android.util.Log.i("CarLinkMaps","Результаты поиска: ${search?.itemList?.items?.size ?: 0}; загрузка: ${search?.isLoading==true}")
            if(search?.isLoading==false && !search?.itemList?.items.isNullOrEmpty() &&
                !searchDispatch.hasPendingChange()){
                waitingForSearchResult=false
                handler.removeCallbacks(clearSearchWaiting)
            }
            if(search?.itemList?.items.isNullOrEmpty() || searchDispatch.hasPendingChange()){
                if(query.isBlank())search?.itemList?.noItemsMessage?.let{note(it)}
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
                    val columns=if(panel.width>0 && panel.width<widgetUnit(540))2 else 3
                    if(i%columns==0){
                        line=LinearLayout(ctx).apply{weightSum=columns.toFloat()}
                        menu.addView(line,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=widgetUnit(8)})
                    }
                    val cell=LinearLayout(ctx).apply{orientation=LinearLayout.VERTICAL}
                    line.addView(cell,LinearLayout.LayoutParams(0,-2,1f).apply{marginStart=widgetUnit(4);marginEnd=widgetUnit(4)})
                    val title=listOfNotNull(row.title?.toString(),row.text?.toString()).joinToString("\n").ifBlank{"⋯"}
                    val click=row.onClickDelegate
                    val category=LinearLayout(ctx).apply{
                        orientation=LinearLayout.VERTICAL
                        gravity=Gravity.CENTER
                        minimumHeight=widgetUnit(116)
                        background=android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x24ffffff),null,tile(Color.WHITE,18))
                        isEnabled=click!=null
                        contentDescription=title
                        if(click!=null)setOnClickListener{click.sendClick(actionDone("Пункт меню"))}
                        alpha=if(click!=null)1f else .55f
                    }
                    val image=icon(row.image)
                    if(image!=null)category.addView(ImageView(ctx).apply{
                        setImageDrawable(image)
                        scaleType=ImageView.ScaleType.FIT_CENTER
                    },LinearLayout.LayoutParams(widgetUnit(46),widgetUnit(46)))
                    category.addView(TextView(ctx).apply{
                        text=mapLabel(title)
                        maxLines=2
                        ellipsize=android.text.TextUtils.TruncateAt.END
                        setTextColor(textColor)
                        gravity=Gravity.CENTER
                        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,widgetUnit(19).toFloat())
                        setPadding(widgetUnit(4),widgetUnit(6),widgetUnit(4),0)
                    },LinearLayout.LayoutParams(-1,-2))
                    cell.addView(category,LinearLayout.LayoutParams(-1,-2))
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
                    if(!yandexUi() && !emptyMessage && !emptyRoute && mapScreen && list.noItemsMessage!=null){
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
        if (!yandexUi() && !routePreview && navigate==null && search==null && !addressOnly &&
            (historyShown || favorites || (hasPlaces && mapScreen && !activeNavigation &&
                listsSeen.none { it.onSelectedDelegate!=null }))) collapsePlacesMenu()
        else historyExpanded=false
        if(addressOnly && !fullPage){
            fullPage=true
            picture.visibility=View.INVISIBLE
            scroll.background=tile(screenColor,24)
            scroll.isFillViewport=true
        }
        if(fullPage){
            addPageHeader(screenTitle.ifBlank{if(grid || search!=null || addressOnly)"Поиск" else ""},if(search!=null || addressOnly)searchField else null)
            val remaining=(0 until controls.childCount).map{controls.getChildAt(it)}
            if(remaining.isNotEmpty()){
                val actions=LinearLayout(ctx).apply{gravity=Gravity.END}
                for(button in remaining){
                    controls.removeView(button)
                    actions.addView(button,LinearLayout.LayoutParams(mp(56),mp(56)).apply{marginStart=mp(8)})
                }
                val strip=android.widget.HorizontalScrollView(ctx).apply{
                    isFillViewport=true
                    isHorizontalScrollBarEnabled=true
                    addView(actions,android.widget.FrameLayout.LayoutParams(-2,-2))
                }
                menu.addView(strip,if(searchBar.visibility==View.VISIBLE)0 else 1,LinearLayout.LayoutParams(-1,-2))
            }
            controls.visibility=View.GONE
            topControls.visibility=View.GONE
        }else{
            if(!collapsedMenu && menu.childCount>0 && screenTitle.isNotBlank() && routeTemplate==null){
                addPageHeader(screenTitle)
                if(yandexUi()){
                    for(group in listOf(controls,topControls)){
                        for(i in group.childCount-1 downTo 0){
                            val child=group.getChildAt(i)
                            if(child.tag=="chevron-left" || child.contentDescription?.toString() in setOf("Назад","‹","←"))group.removeViewAt(i)
                        }
                    }
                }
            }
            if(!yandexUi() && !hasBack && routeTemplate==null && controls.childCount>0)key(controls,"‹"){goBack()}
            controls.visibility=View.VISIBLE
            topControls.visibility=View.VISIBLE
            arrangeMapActions()
            displayControls()
        }
        scroll.visibility=if(menu.childCount>0)View.VISIBLE else View.GONE
        if(collapsedMenu)scroll.background=tile(Color.TRANSPARENT,24)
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
    private val restoreRetryBudget = Runnable {
        if (connection != null && !waitingForFirstFrame && panel.isAttachedToWindow) retriesLeft = 2
    }
    private var waitingForFirstFrame = false
    private val retryStartup = Runnable {
        if (panel.isAttachedToWindow && panel.width > 0) connectMap()
    }
    private val bindAfterLaunch=Runnable{if(panel.isAttachedToWindow)connectMap()}
    private val restart=Runnable{if(panel.isAttachedToWindow && panel.width>0)start()}
    private fun schedule(){handler.removeCallbacks(restart);handler.postDelayed(restart,250)}
    fun close(){
        handler.removeCallbacks(restoreRetryBudget)
        handler.removeCallbacks(bindAfterLaunch)
        waitingForFirstFrame = false
        cancelSurfaceRecovery()
        handler.removeCallbacks(retryStartup)
        handler.removeCallbacks(restart)
        handler.removeCallbacks(resize);resizeMap={};recoverSurface={}
        handler.removeCallbacks(mapAreaUpdate);publishMapAreas={}
        handler.removeCallbacks(resultRefresh);handler.removeCallbacks(resultRefreshLate)
        handler.removeCallbacks(clearSearchWaiting)
        stopPhoneLocation()
        speedBadge.text=""
        speedBadge.visibility=View.GONE
        handler.removeCallbacks(hideControls)
        handler.removeCallbacks(staleSpeed)
        moving=false
        hiddenForMotion=false
        handler.removeCallbacks(updateDetails)
        locationDetails.visibility=View.GONE
        providerLocation=null
        currentLocation=null;visibleMapArea=null;cancelAddressSearch();addressOnly=false;navigateTo=null;searchSubmitAfter=0L;waitingForSearchResult=false
        frameCheckSerial++;awaitingRouteFrame=false;picture.alpha=1f;panMode=false;activeNavigation=false;routeTrip=null;routeTemplate=null;lastScreenType=null
        routeCard.visibility=View.GONE
        routeFooter.visibility=View.GONE
        topControls.removeAllViews()
        controls.removeAllViews()
        menu.removeAllViews();searchBar.removeAllViews();searchBar.visibility=View.GONE
        scroll.visibility=View.GONE
        picture.visibility=View.VISIBLE
        fullPage=false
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
    private fun finish(message:String, disconnected:Boolean = false){
        android.util.Log.i("CarLinkMaps",message)
        loader.visibility=View.GONE;status.visibility=View.VISIBLE;status.text=message
        val retry = (waitingForFirstFrame || disconnected) && retriesLeft > 0 && panel.isAttachedToWindow
        close()
        if (retry) {
            retriesLeft--
            handler.postDelayed(retryStartup, if (retriesLeft == 0) 3600L else 1800L)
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
        val selectedMap=Dashboard.mapPackage(ctx)
        val provider=if(selectedMap=="ru.yandex.yandexmaps")"Яндекс Карты" else "2ГИС"
        android.util.Log.i("CarLinkMaps","Проверка: $provider")
        status.visibility=View.GONE;loader.visibility=View.VISIBLE;controls.removeAllViews();menu.removeAllViews();searchBar.removeAllViews();searchBar.visibility=View.GONE
        val intent=Intent("androidx.car.app.CarAppService")
            .setClassName(selectedMap,ctx.getSharedPreferences("navigation",0).getString("service","ru.dublgis.car.CarService") ?: "ru.dublgis.car.CarService")
        val client=object:ServiceConnection{
            override fun onServiceDisconnected(name:ComponentName){if(connection===this) finish("Сервис отключился", true)}
            override fun onBindingDied(name:ComponentName){
                if(connection === this) finish("Связь с сервисом $provider потеряна", true)
            }
            override fun onNullBinding(name:ComponentName){if(connection===this) finish("Сервис не предоставил Binder")}
            override fun onServiceConnected(name:ComponentName,binder:android.os.IBinder){
                val owner=this
                if(connection!==owner)return
                armMapTimeout(owner, 20_000L, "$provider не передал шаблон или кадр за 20 секунд")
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
                                    if(!fullPage && scroll.visibility==View.VISIBLE && menu.childCount>0 && !collapsedMenu)left=maxOf(left,scroll.right)
                                    if(!compactMap && routeCard.visibility==View.VISIBLE)left=maxOf(left,routeCard.right)
                                    val right=if(!fullPage && controls.visibility==View.VISIBLE && controls.childCount>0 && controlsView!=null && controlsView.left>0)controlsView.left else pw
                                    val top=if(compactMap && routeCard.visibility==View.VISIBLE)routeCard.bottom else 0
                                    val bottom=when{
                                        keyboardOpen && keyboard.top>0->keyboard.top
                                        compactMap && routeFooter.visibility==View.VISIBLE && routeFooter.top>top->routeFooter.top
                                        else->ph
                                    }
                                    if(right<=left)left=0
                                    val bounds=RectF(left.toFloat(),top.toFloat(),right.toFloat(),bottom.toFloat())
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
                                    val source=android.media.ImageReader.newInstance(w,h,if(selectedMap=="ru.yandex.yandexmaps")PixelFormat.RGBA_8888 else PixelFormat.RGBX_8888,3)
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
                                            if (waitingForFirstFrame) {
                                                waitingForFirstFrame = false
                                                handler.postDelayed(restoreRetryBudget, 60_000L)
                                            }
                                            frameSerial++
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
                                        else -> null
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
                                                val packageName=Dashboard.mapPackage(ctx)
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
                armMapTimeout(client, 15_000L, "Не удалось подключиться к сервису $provider за 15 секунд")
            }else finish("Android не подключил сервис: $provider")
        }catch(e:Exception){finish("Подключение: "+e.message)}
    }
}
