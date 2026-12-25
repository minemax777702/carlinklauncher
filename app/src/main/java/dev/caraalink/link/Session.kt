package dev.caraalink.link

import android.content.Context
import android.hardware.usb.UsbAccessory
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import dev.caraalink.diagnostics.DiagnosticLogger
import dev.caraalink.usb.UsbAccessoryConnection
import dev.caraalink.video.CarVideoEncoder
import dev.carlink.launcher.CarDisplay
import org.json.JSONObject
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

interface CarTransport { fun stop(reason: String) }

/** One USB attachment. All input is dispatched only to the private launcher view. */
internal class Session(
    private val context: Context,
    private val status: (String) -> Unit,
    private val ended: (String) -> Unit
) : MirrorHost {
    private var wirelessChannel: PxcChannel? = null
    private val logger = DiagnosticLogger()
    private val main = Handler(Looper.getMainLooper())
    private val closed = AtomicBoolean(false)
    private val lifecycle = Any()
    private val generation = AtomicLong()
    private var pressed = 0
    private var interactive = false
    private val settleRate = Runnable {
        interactive = false
        encoder?.preferInteractiveRate(false)
    }

    private fun boostRate(action: Int, slot: Int) {
        val bit = 1 shl slot
        pressed = when (action) {
            android.view.MotionEvent.ACTION_DOWN -> pressed or bit
            android.view.MotionEvent.ACTION_UP -> pressed and bit.inv()
            android.view.MotionEvent.ACTION_CANCEL -> 0
            else -> pressed
        }
        val active = encoder ?: return
        if (!interactive) active.preferInteractiveRate(true)
        interactive = true
        main.removeCallbacks(settleRate)
        if (pressed == 0) main.postDelayed(settleRate, 3000L)
    }

    private val lastEncoded = AtomicLong()
    private val videoStarted = AtomicBoolean(false)
    private val watchdog = object : Runnable {
        override fun run() {
            if (closed.get() || !videoStarted.get()) return
            val age = android.os.SystemClock.elapsedRealtime() - lastEncoded.get()
            if (age >= 15000) {
                Thread { close("Encoder stalled") }.start()
                return
            }
            if (age >= 2000) { encoder?.requestKeyFrame(); display?.redraw() }
            main.postDelayed(this, 2000)
        }
    }
    @Volatile private var transport: CarTransport? = null
    @Volatile private var encoder: CarVideoEncoder? = null
    @Volatile private var config: CaptureConfig? = null
    // Access only on the main thread.
    private var display: CarDisplay? = null
    private val relay = FrameRelay(
        requestKey = { encoder?.requestKeyFrame() },
        firstFrame = { status("CarbitLink: видеопоток активен") }
    )

    fun start(device: UsbAccessory): Boolean = synchronized(lifecycle) {
        if (closed.get()) return false
        val connection = UsbAccessoryConnection.open(context, device) ?: return false
        transport = AdbTransport(connection, logger, channels(), ::finish).also { it.start() }
        true
    }

    fun startWireless(local: java.net.InetAddress, car: java.net.InetAddress): SocketTransport? = synchronized(lifecycle) {
        if (closed.get()) return null
        val socket = SocketTransport(logger, channels(), ::finish, local, car)
        transport = socket
        if (socket.start()) socket else null
    }

    private fun channels(): (String) -> AdbTransport.StreamHandler? {
        val pxc = PxcChannel(logger, { status("CarbitLink: ГУ подключено") }, ::featureReply)
        if (context is dev.carlink.launcher.WifiLinkService) wirelessChannel = pxc
        val control = MirrorControlChannel(logger, this)
        val data = MirrorDataChannel(logger, this)
        return { service -> when (service) {
            "tcp:10922" -> pxc
            "tcp:10921" -> control
            "tcp:10920" -> data
            else -> null
        } }
    }

    fun close(reason: String = "Отключено") {
        transport?.stop(reason) ?: finish(reason)
    }

    private fun finish(reason: String) {
        if (!closed.compareAndSet(false, true)) return
        synchronized(lifecycle) {
            generation.incrementAndGet()
            runCatching { relay.release() }.onFailure { logger.log("Relay release failed: $it") }
            runCatching { releaseVideo() }.onFailure { logger.log("Display release failed: $it") }
            main.removeCallbacksAndMessages(null)
        }
        ended(reason)
    }

    private fun releaseVideo() {
        main.removeCallbacks(settleRate)
        pressed = 0
        interactive = false
        val old = encoder
        encoder = null
        config = null
        try {
            onMain {
                val previous = display
                display = null
                previous?.close()
            }
        } finally {
            old?.release()
        }
    }

    // Only the USB worker waits here; the service's main thread never waits for USB.
    private fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == main.looper) return block()
        val task = FutureTask<T> { block() }
        check(main.post(task))
        while (true) {
            try { return task.get() } catch (_: InterruptedException) {
                // Complete the display transaction even if the transport is stopping.
            }
        }
    }

    override fun onCaptureConfig(config: CaptureConfig): Boolean = synchronized(lifecycle) {
        if (closed.get()) return false
        if (encoder != null && this.config == config) return true
        val epoch = generation.incrementAndGet()
        relay.configure(config.wantFps == 0, if (config.wantFps == 0) 30 else config.wantFps.coerceIn(1, 60))
        var candidate: CarVideoEncoder? = null
        try {
            releaseVideo()
            lastEncoded.set(android.os.SystemClock.elapsedRealtime())
            val fps = if (config.wantFps == 0) 30 else config.wantFps.coerceIn(1, 60)
            val rate = (if (config.bitRate == 0) 4_000_000 else config.bitRate).coerceIn(250_000, 20_000_000)
            val video = CarVideoEncoder(config.encodeWidth, config.encodeHeight, fps, rate,
                { bytes, codecConfig, key ->
                    if (!closed.get() && generation.get() == epoch) {
                        if (!codecConfig) lastEncoded.set(android.os.SystemClock.elapsedRealtime())
                        relay.encoded(bytes, codecConfig, key)
                    }
                }, logger::log, { error ->
                    logger.log(error)
                    if (!closed.get() && generation.get() == epoch) Thread { close(error) }.start()
                })
            candidate = video
            video.start()
            video.preferInteractiveRate(false)
            onMain { display = CarDisplay(context, video.inputSurface, config.encodeWidth, config.encodeHeight) }
            encoder = video
            this.config = config
            wirelessChannel?.let { dev.carlink.launcher.LinkProbe.attach(it, config.encodeWidth.toInt(), config.encodeHeight.toInt()) }
            status("CarbitLink: ${config.encodeWidth} × ${config.encodeHeight}")
            true
        } catch (e: Exception) {
            generation.incrementAndGet()
            videoStarted.set(false)
            main.removeCallbacks(watchdog)
            runCatching { relay.release() }
            val installed = encoder
            runCatching { releaseVideo() }
            if (candidate !== installed) candidate?.release()
            logger.log("Capture failed: $e")
            status("CarbitLink: ошибка запуска видео")
            false
        }
    }

    override fun onStartVideo(): Boolean {
        if (closed.get() || encoder == null) return false
        relay.start()
        if (videoStarted.compareAndSet(false, true)) {
            lastEncoded.set(android.os.SystemClock.elapsedRealtime())
            main.removeCallbacks(watchdog)
            main.postDelayed(watchdog, 2000)
        }
        encoder?.requestKeyFrame()
        main.post { display?.redraw() }
        return true
    }

    override fun onTouch(action: Int, x: Int, y: Int) = onTouch(action, x, y, 0)
    private val touchLock = Any()
    private class Moves(val owner: Any) {
        val points = linkedMapOf<Int, Pair<Int, Int>>()
    }
    private var pendingMoves: Moves? = null

    override fun onTouch(action: Int, x: Int, y: Int, slot: Int) {
        val capture = config ?: return
        if (closed.get() || slot !in 0..31) return
        synchronized(touchLock) {
            if (action == android.view.MotionEvent.ACTION_MOVE) {
                val current = pendingMoves
                if (current != null && current.owner === capture) {
                    current.points[slot] = x to y
                    return
                }
                val batch = Moves(capture)
                batch.points[slot] = x to y
                pendingMoves = batch
                if (!main.post {
                    synchronized(touchLock) {
                        if (pendingMoves === batch) pendingMoves = null
                    }
                    if (config === capture && !closed.get()) {
                        boostRate(action, slot)
                        for ((id, point) in batch.points) {
                            display?.touch(action, point.first, point.second, id, capture.width, capture.height)
                        }
                    }
                }) pendingMoves = null
            } else {
                pendingMoves = null
                main.post {
                    if (config === capture && !closed.get()) {
                        boostRate(action, slot)
                        display?.touch(action, x, y, slot, capture.width, capture.height)
                    }
                }
            }
        }
    }

    override fun onTouchCancel() {
        synchronized(touchLock) {
            pendingMoves = null
            main.post {
                pressed = 0
                display?.cancelTouch()
                if (interactive) {
                    main.removeCallbacks(settleRate)
                    main.postDelayed(settleRate, 3000L)
                }
            }
        }
    }

    private var lastMedia = -1
    private var lastMediaAt = 0L

    override fun onKey(key: Int) {
        if (key in intArrayOf(85, 87, 88, 126, 127)) {
            main.post {
                if (closed.get()) return@post
                val now = android.os.SystemClock.elapsedRealtime()
                if (key == lastMedia && now - lastMediaAt < 250L) return@post
                lastMedia = key
                lastMediaAt = now
                val target = runCatching {
                    context.getSystemService(android.media.session.MediaSessionManager::class.java)
                        .getActiveSessions(android.content.ComponentName(context, dev.carlink.launcher.NowPlayingService::class.java))
                        .firstOrNull { it.packageName == "ru.yandex.music" && it.playbackState != null }
                }.getOrNull()
                runCatching {
                    if (target != null) {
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
                        }
                        dev.carlink.launcher.HuTrace.note("MIRROR → Яндекс Музыка: $key")
                        return@post
                    }
                    val audio = context.getSystemService(android.media.AudioManager::class.java)
                    for (action in 0..1) {
                        audio.dispatchMediaKeyEvent(android.view.KeyEvent(now, android.os.SystemClock.elapsedRealtime(), action, key, 0))
                    }
                }.onSuccess { dev.carlink.launcher.HuTrace.note("MIRROR → Android: $key") }
                    .onFailure { dev.carlink.launcher.HuTrace.note("Ошибка медиакнопки: $key") }
            }
            return
        }
        if (key == MirrorControlChannel.KEY_HOME || key == MirrorControlChannel.KEY_BACK) {
            main.post { display?.home() }
        }
    }

    override fun onDataStreamOpen(stream: MirrorStream) {
        if (closed.get()) return
        relay.open(stream)
        main.post { display?.redraw() }
    }

    override fun onDataStreamClosed(stream: MirrorStream) { relay.close(stream) }

    override fun onFrameRequested(stream: MirrorStream) {
        val id = relay.request(stream) ?: return
        main.postDelayed({
            if (relay.expire(stream, id)) display?.redraw()
        }, 200)
    }

    private fun featureReply(cmd: Int): ByteArray? = when (cmd) {
        0x10430 -> JSONObject().put("status", false).toString().toByteArray()
        0x10750 -> {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            val online = cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
            JSONObject().put("status", if (online) 1 else 0).toString().toByteArray()
        }
        else -> null
    }
}
