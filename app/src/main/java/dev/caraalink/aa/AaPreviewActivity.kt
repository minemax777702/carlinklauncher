package dev.caraalink.aa

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.FrameLayout

/** On-phone stand-in for the car screen: a live, interactive Android Auto session for testing without the car. */
class AaPreviewActivity : Activity() {

    private var decoder: AaVideoDecoder? = null
    private var probe: AaSessionProbe? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (AaSessionProbe.active != null) {
            android.widget.Toast.makeText(this, "Завершите текущую сессию Android Auto", android.widget.Toast.LENGTH_LONG).show()
            finish()
            return
        }
        val metrics = resources.displayMetrics
        val shortSide = minOf(metrics.widthPixels, metrics.heightPixels)
        val longSide = maxOf(metrics.widthPixels, metrics.heightPixels)
        val resolution = if (shortSide >= 720 && longSide >= 1280)
            AaServiceDiscovery.AaResolution.R1280X720
        else AaServiceDiscovery.AaResolution.R800X480
        showAaSession(resolution)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showAaSession(resolution: AaServiceDiscovery.AaResolution) {
        // Must match what AaSessionProbe actually negotiates with the phone
        // (also configFromSettings) -- a decoder configured for a different
        // size than what's really arriving silently fails to produce frames.
        val config = AaServiceDiscovery.configFromSettings(this, preview = true).copy(
            resolution = resolution, touchWidth = resolution.width, touchHeight = resolution.height,
            widthMargin = 0, heightMargin = 0, density = 160,
        )

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val surfaceView = SurfaceView(this)
        root.addView(surfaceView, FrameLayout.LayoutParams(1, 1, Gravity.CENTER))

        // AA only offers 16:9-family resolutions, but a modern phone's own
        // screen is nowhere close to 16:9 in either orientation -- FIT
        // (honouring the owner's car setting, meant for the car's own
        // panel) made that mismatch visible as letterbox bars, worse-looking
        // in landscape even though the actual proportional mismatch is the
        // same in both orientations. Car Preview always crops to fill
        // instead, same tradeoff FILL mode already makes for a real car's
        // odd-aspect panel -- this is a dev preview tool, not meant to
        // reproduce the car's exact letterboxing.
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

        val status = android.widget.Button(this).apply {
            text = "Подключение к Android Auto…"
            isEnabled = false
            setOnClickListener { recreate() }
        }
        root.addView(status, FrameLayout.LayoutParams(-2,-2,Gravity.CENTER))
        surfaceView.holder.setFixedSize(resolution.width,resolution.height)
        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                val dec = AaVideoDecoder(config.resolution.width, config.resolution.height)
                try { dec.start(holder.surface) } catch (error: Exception) {
                    runCatching { dec.stop() }
                    status.text = "Декодер недоступен · Повторить"
                    status.isEnabled = true
                    return
                }
                decoder = dec

                if (AaSessionProbe.active != null) {
                    finish()
                    return
                }
                val target = AaSessionProbe(this@AaPreviewActivity, AaSessionProbe.Config(preview = true, previewDiscovery = config))
                target.attachVideoSink { ts, nal -> decoder?.feed(ts, nal) }
                probe = target
                target.start()
                status.visibility = android.view.View.VISIBLE
                val started = android.os.SystemClock.elapsedRealtime()
                status.post(object:Runnable {
                    override fun run(){
                        if(isFinishing || isDestroyed || probe !== target)return
                        if(target.hasReceivedVideo){
                            status.visibility = android.view.View.GONE
                            return
                        }
                        if(android.os.SystemClock.elapsedRealtime()-started >= 12000){
                            status.text = "Нет видео. Проверьте сервер ГУ · Повторить"
                            status.isEnabled = true
                        }
                        status.postDelayed(this,500)
                    }
                })
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {}

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                // Same fix as CarSession's real-car path: actually end the
                // session instead of just detaching the sink, so backing
                // out of the preview disconnects from the phone's own
                // head-unit-server mode instead of leaving it connected.
                probe?.stop()
                probe?.videoSink = null
                probe = null
                decoder?.stop()
                decoder = null
            }
        })


        setContentView(root)
    }

    override fun onBackPressed() {
        finish()
    }
}
