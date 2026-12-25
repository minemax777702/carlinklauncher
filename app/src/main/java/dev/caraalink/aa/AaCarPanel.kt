package dev.caraalink.aa

import android.content.Context
import android.view.*
import android.widget.FrameLayout

class AaCarPanel(context:Context):FrameLayout(context),SurfaceHolder.Callback {
    private val config=AaServiceDiscovery.configFromSettings(context)
    private val surfaceView=SurfaceView(context)
    private var probe:AaSessionProbe?=null
    private var decoder:AaVideoDecoder?=null
    init {
        setBackgroundColor(android.graphics.Color.BLACK)
        addView(surfaceView,LayoutParams(-1,-1,Gravity.CENTER))
        surfaceView.holder.addCallback(this)
        val root=this
        root.clipChildren = true
        root.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val targetW = config.resolution.width.toFloat()
            val targetH = config.resolution.height.toFloat()
            val availW = v.width
            val availH = v.height
            if (availW <= 0 || availH <= 0) return@addOnLayoutChangeListener
            val scale = minOf(availW / targetW, availH / targetH)
            val lp = surfaceView.layoutParams as FrameLayout.LayoutParams
            val newW = (targetW * scale).toInt()
            val newH = (targetH * scale).toInt()
            if (lp.width != newW || lp.height != newH) {
                lp.width = newW
                lp.height = newH
                surfaceView.layoutParams = lp
            }
        }

        // Map this view's own pixels onto the AA video's coordinate space
        // (the resolution we told the phone we're rendering at) and forward
        // as touch events on the input channel -- lets this screen stand in
        // for the car head unit's touchscreen. ACTION_MOVE is coalesced to
        // one send per frame tick rather than one per raw pointer-move
        // event: at full rate a swipe can fire dozens of MotionEvents before
        // the previous send even reaches the phone, which is what made touch
        // feel laggy (on top of the logging fix in AaTlsChannel).
        // Multi-touch (pinch/rotate in Maps etc.): AA's TouchEvent.touch_location
        // is a repeated field (confirmed from mrmees/open-android-auto's
        // docs/protocol-reference.md, GPL-3.0, field numbers only) -- every
        // currently-down finger goes in one message, with actionIndex saying
        // which one triggered this particular down/up/move.
        var lastMoveAt = 0L
        surfaceView.setOnTouchListener { view, event ->
            val action = when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN,
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP,
                MotionEvent.ACTION_CANCEL -> event.actionMasked
                MotionEvent.ACTION_MOVE -> {
                    val now = System.currentTimeMillis()
                    if (now - lastMoveAt < 30) return@setOnTouchListener true
                    lastMoveAt = now
                    MotionEvent.ACTION_MOVE
                }
                else -> return@setOnTouchListener false
            }
            val pointers = (0 until event.pointerCount).map { i ->
                val x = (event.getX(i) / view.width * config.resolution.width).toInt().coerceIn(0, config.resolution.width - 1)
                val y = (event.getY(i) / view.height * config.resolution.height).toInt().coerceIn(0, config.resolution.height - 1)
                Triple(x, y, event.getPointerId(i))
            }
            probe?.sendTouch(pointers, event.actionIndex, action)
            true
        }

        
    }
    override fun surfaceCreated(holder:SurfaceHolder){
        if(probe!=null)return
        val dec=AaVideoDecoder(config.resolution.width,config.resolution.height)
        dec.start(holder.surface)
        decoder=dec
        val target=AaSessionProbe(context.applicationContext)
        probe=target
        target.attachVideoSink { ts,nal -> if(decoder===dec)dec.feed(ts,nal) }
        target.start()
    }
    override fun surfaceChanged(holder:SurfaceHolder,format:Int,width:Int,height:Int)=Unit
    override fun surfaceDestroyed(holder:SurfaceHolder){
        val old=probe
        probe=null
        old?.videoSink=null
        old?.stop()
        val dec=decoder
        decoder=null
        dec?.stop()
    }
}