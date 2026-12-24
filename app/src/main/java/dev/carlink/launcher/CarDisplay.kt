package dev.carlink.launcher

import android.app.Presentation
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import dev.caraalink.video.TouchContacts

/** Main-thread-owned private display; no screen recording or permission to inject system input. */
internal class CarDisplay(context: Context, surface: Surface, width: Int, height: Int) : AutoCloseable {
    private val contacts = TouchContacts()
    private val app = context.applicationContext
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val refresh = Runnable { redraw() }
    private fun refreshAfterTransition() {
        if (closed) return
        main.removeCallbacks(refresh)
        redraw()
        main.postDelayed(refresh, 350L)
    }

    private val screenEvents = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: android.content.Intent) {
            refreshAfterTransition()
        }
    }

    private val display = context.getSystemService(DisplayManager::class.java).createVirtualDisplay(
        "CarLink", width, height, 160, surface,
        DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
        object : android.hardware.display.VirtualDisplay.Callback() {
            override fun onResumed() = refreshAfterTransition()
        }, main
    ) ?: error("VirtualDisplay unavailable")
    private val window = try {
        Presentation(context, display.display, android.R.style.Theme_Material_NoActionBar_Fullscreen)
    } catch (failure: Throwable) {
        runCatching { display.release() }
        throw failure
    }
    private val panel: View
    private var downTime = 0L
    private var closed = false

    init {
        try {
            panel = Dashboard.createPanel(window.context)
            window.setContentView(panel)
            // Applies only to this private, own-content virtual display.
            window.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
            window.show()
            val filter = android.content.IntentFilter().apply {
                addAction(android.content.Intent.ACTION_SCREEN_OFF)
                addAction(android.content.Intent.ACTION_SCREEN_ON)
                addAction(android.content.Intent.ACTION_USER_PRESENT)
            }
            androidx.core.content.ContextCompat.registerReceiver(
                app, screenEvents, filter, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
            )
        } catch (e: Exception) {
            closed = true
            main.removeCallbacks(refresh)
            runCatching { app.unregisterReceiver(screenEvents) }
            runCatching { window.dismiss() }
            display.release()
            throw e
        }
    }

    fun touch(action: Int, x: Int, y: Int, slot: Int, width: Int, height: Int) {
        if (closed || !panel.isLaidOut || width <= 0 || height <= 0) return
        val frame = contacts.update(action, slot,
            x.coerceIn(0, width - 1) * panel.width.toFloat() / width,
            y.coerceIn(0, height - 1) * panel.height.toFloat() / height) ?: return
        if (frame.action == MotionEvent.ACTION_MOVE) {
            val schedule = pendingMove == null
            pendingMove = frame
            if (schedule) android.view.Choreographer.getInstance().postFrameCallback(moveCallback)
            return
        }
        clearMove(true)
        dispatch(frame)
    }

    private var pendingMove: dev.caraalink.video.TouchFrame? = null
    private val moveCallback = android.view.Choreographer.FrameCallback {
        val frame = pendingMove
        pendingMove = null
        if (!closed && frame != null) dispatch(frame)
    }

    private fun clearMove(deliver: Boolean) {
        val frame = pendingMove ?: return
        pendingMove = null
        android.view.Choreographer.getInstance().removeFrameCallback(moveCallback)
        if (deliver && !closed) dispatch(frame)
    }

    private fun dispatch(frame: dev.caraalink.video.TouchFrame) {
        val now = SystemClock.uptimeMillis()
        if (frame.action == MotionEvent.ACTION_DOWN) downTime = now
        val properties = frame.contacts.map { contact ->
            MotionEvent.PointerProperties().apply { id = contact.id; toolType = MotionEvent.TOOL_TYPE_FINGER }
        }.toTypedArray()
        val coords = frame.contacts.map { contact ->
            MotionEvent.PointerCoords().apply { x = contact.x; y = contact.y; pressure = 1f; size = 1f }
        }.toTypedArray()
        val event = MotionEvent.obtain(downTime, now, frame.androidAction, properties.size,
            properties, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        try { panel.dispatchTouchEvent(event) } finally { event.recycle() }
    }

    fun cancelTouch() { clearMove(false); if (!closed) contacts.cancel()?.let(::dispatch) }
    fun home() { cancelTouch(); Dashboard.resetPanel(panel) }
    fun redraw() { if (!closed) panel.invalidate() }

    override fun close() {
        if (closed) return
        runCatching { cancelTouch() }
        closed = true
        main.removeCallbacks(refresh)
        runCatching { app.unregisterReceiver(screenEvents) }
        try { window.dismiss() } finally { display.release() }
    }
}
