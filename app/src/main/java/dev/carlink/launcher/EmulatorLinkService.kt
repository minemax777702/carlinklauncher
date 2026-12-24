package dev.carlink.launcher

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Debug-only, ADB-forwarded independent display. Never captures the phone's screen. */
class EmulatorLinkService : Service() {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var stopped = false
    @Volatile private var listener: ServerSocket? = null
    @Volatile private var peer: Socket? = null
    private var worker: Thread? = null
    private lateinit var wake: PowerManager.WakeLock

    override fun onCreate() {
        super.onCreate()
        wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CarLink:Emulator")
            .apply { setReferenceCounted(false) }
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "CarLink · эмулятор ГУ", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP || applicationInfo.flags and
            android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0) {
            stopSelf()
            return START_NOT_STICKY
        }
        val hasLocation = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val baseType = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        val notification = notification()
        try {
            startForeground(ID, notification, baseType or if (hasLocation) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0)
        } catch (error: SecurityException) {
            Log.w(TAG, "Фоновый доступ к GPS недоступен", error)
            startForeground(ID, notification, baseType)
        }
        if (worker == null) worker = Thread(::serve, "CarLink-emulator").also { it.start() }
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val stop = PendingIntent.getService(this, ID, Intent(this, EmulatorLinkService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setContentTitle("CarLink · эмулятор ГУ")
            .setContentText("Независимый экран автомобиля")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Отключить", stop).build())
            .build()
    }

    private fun serve() {
        try {
            ServerSocket(PORT, 1, InetAddress.getByName("127.0.0.1")).use { server ->
                listener = server
                if (stopped) return
                while (!stopped) {
                    server.accept().use { client ->
                        peer = client
                        if (stopped) return
                        try {
                            synchronized(wake) { if (!wake.isHeld) wake.acquire() }
                            Log.i(TAG, "Эмулятор подключён; собственный виртуальный экран")
                            stream(client)
                        } catch (error: Exception) {
                            if (!stopped) Log.w(TAG, "Сеанс эмулятора завершён", error)
                        } finally {
                            peer = null
                            synchronized(wake) { if (wake.isHeld) wake.release() }
                        }
                    }
                }
            }
        } catch (error: IOException) {
            if (!stopped) Log.e(TAG, "Сервер эмулятора", error)
        } finally {
            listener = null
            main.post { if (!stopped) stopSelf() }
        }
    }

    private fun <T> onMain(block: () -> T): T {
        val task = FutureTask<T> { block() }
        main.post(task)
        return try {
            task.get(10, TimeUnit.SECONDS)
        } catch (error: Exception) {
            task.cancel(false)
            throw error
        }
    }

    private fun stream(client: Socket) {
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        var surface: android.view.Surface? = null
        var display: CarDisplay? = null
        try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, WIDTH, HEIGHT).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, 3_000_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
                setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L)
            }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val target = codec.createInputSurface()
            surface = target
            codec.start()
            val activeDisplay = onMain {
                check(!stopped)
                CarDisplay(this, target, WIDTH, HEIGHT)
            }
            display = activeDisplay
            val reader = Thread({ readTouches(client, activeDisplay) }, "CarLink-emulator-input").apply {
                isDaemon = true
                start()
            }
            val out = DataOutputStream(client.getOutputStream())
            val packet = object : ByteArrayOutputStream(64 * 1024) {
                fun append(source: java.nio.ByteBuffer) {
                    val length = source.remaining()
                    if (length > 8_388_608 - count) throw IOException("Слишком большой кадр H.264")
                    val required = count + length
                    if (required > buf.size) {
                        buf = buf.copyOf(maxOf(required, buf.size * 2).coerceAtMost(8_388_608))
                    }
                    source.get(buf, count, length)
                    count = required
                }
            }
            val info = MediaCodec.BufferInfo()
            try {
                while (!stopped && !client.isClosed) {
                    val index = codec.dequeueOutputBuffer(info, 100_000L)
                    if (index < 0) continue
                    val flags = info.flags
                    try {
                        if (info.size > 0) {
                            val buffer = codec.getOutputBuffer(index) ?: throw IOException("Нет буфера H.264")
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            packet.append(buffer)
                        }
                    } finally {
                        codec.releaseOutputBuffer(index, false)
                    }
                    if (flags and (MediaCodec.BUFFER_FLAG_CODEC_CONFIG or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME) != 0 ||
                        packet.size() == 0) continue
                    out.writeInt(packet.size())
                    packet.writeTo(out)
                    packet.reset()
                }
            } finally {
                runCatching { client.close() }
                reader.interrupt()
            }
        } finally {
            runCatching { onMain { display?.close() } }
            runCatching { codec.stop() }
            runCatching { codec.release() }
            runCatching { surface?.release() }
        }
    }

    private fun readTouches(client: Socket, display: CarDisplay) {
        try {
            client.getInputStream().bufferedReader().useLines { lines ->
                for (line in lines) {
                    val parts = line.trim().split(' ')
                    if (parts.size != 3) continue
                    val action = parts[0].toIntOrNull() ?: continue
                    val x = parts[1].toIntOrNull() ?: continue
                    val y = parts[2].toIntOrNull() ?: continue
                    if (action !in 0..2 || x !in 0 until WIDTH || y !in 0 until HEIGHT) continue
                    main.post { if (!stopped) display.touch(action, x, y, 0, WIDTH, HEIGHT) }
                }
            }
        } catch (error: IOException) {
            Log.d(TAG, "Канал управления закрыт", error)
        } finally {
            main.post { display.cancelTouch() }
            runCatching { client.close() }
        }
    }

    override fun onDestroy() {
        stopped = true
        runCatching { listener?.close() }
        runCatching { peer?.close() }
        synchronized(wake) { if (wake.isHeld) wake.release() }
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "CarLinkEmulator"
        private const val CHANNEL = "car_emulator"
        private const val ACTION_STOP = "dev.carlink.launcher.STOP_EMULATOR"
        private const val ID = 10931
        private const val PORT = 38765
        private const val WIDTH = 1280
        private const val HEIGHT = 720
    }
}
