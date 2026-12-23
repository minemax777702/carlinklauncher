package dev.carlink.launcher

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import dev.caraalink.link.Session
import java.util.concurrent.Executors

/** Keeps the negotiated CarbitLink session alive when the phone dashboard is not visible. */
class UsbLinkService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var manager: UsbManager
    private lateinit var wakeLock: PowerManager.WakeLock
    private var session: Session? = null
    private var accessory: UsbAccessory? = null
    private var attempt = 0
    private var generation = 0L
    private var stopped = false
    private val detach = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == UsbManager.ACTION_USB_ACCESSORY_DETACHED &&
                (accessory == intent.accessory() || findAccessory(manager) == null)) stopSelf()
        }
    }

    override fun onCreate() {
        super.onCreate()
        manager = getSystemService(UsbManager::class.java)
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CarLink:USB").apply {
            setReferenceCounted(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "CarLink USB", NotificationManager.IMPORTANCE_LOW)
        )
        val filter = IntentFilter(UsbManager.ACTION_USB_ACCESSORY_DETACHED)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(detach, filter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(detach, filter)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        val device = intent?.accessory() ?: findAccessory(manager)
        if (device == null || !supported(device) || !manager.hasPermission(device)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (Build.VERSION.SDK_INT >= 29) run {
            val base = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            val location = checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
            try {
                startForeground(ID, notification("Подключение"), base or if (location) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0)
            } catch (_: SecurityException) {
                startForeground(ID, notification("Подключение"), base)
            }
        }
        if (!wakeLock.isHeld) wakeLock.acquire()
        if (session != null && accessory == device) return START_NOT_STICKY
        active = true
        accessory = device
        attempt = 0
        generation++
        main.removeCallbacksAndMessages(null)
        val old = session
        session = null
        if (old != null) worker.execute { old.close() }
        connect(device, generation)
        return START_NOT_STICKY
    }

    private fun connect(device: UsbAccessory, token: Long) {
        if (stopped || token != generation) return
        if (findAccessory(manager) != device || !manager.hasPermission(device)) { stopSelf(); return }
        update("CarbitLink: подключение")
        lateinit var current: Session
        current = Session(this, { message ->
            main.post { if (!stopped && session === current) { update(message); if (message.contains("видеопоток активен")) attempt = 0 } }
        }, { reason ->
            main.post { if (!stopped && session === current) { session = null; retry(device, token, reason) } }
        })
        session = current
        worker.execute {
            val opened = runCatching { current.start(device) }.getOrDefault(false)
            if (!opened) main.post {
                if (!stopped && session === current) {
                    session = null
                    retry(device, token, "USB недоступен")
                }
            }
        }
    }

    private fun retry(device: UsbAccessory, token: Long, reason: String) {
        if (stopped || token != generation) return
        if (findAccessory(manager) != device || !manager.hasPermission(device)) { stopSelf(); return }
        val delay = (1000L shl attempt.coerceAtMost(4)).coerceAtMost(10000L)
        attempt++
        update("Переподключение: $reason")
        main.postDelayed({ connect(device, token) }, delay)
    }

    private fun notification(message: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, Dashboard::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, UsbLinkService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_menu_manage)
            .setContentTitle("CarLink").setContentText(message).setContentIntent(open)
            .setOngoing(true).addAction(Notification.Action.Builder(null, "Отключить", stop).build()).build()
    }

    private fun update(message: String) {
        status = message
        if (message.contains("видеопоток активен")) streaming = true
        else if (message.startsWith("Переподключение") || message == "CarbitLink: подключение") streaming = false
        android.util.Log.i("CarLinkUSB", message)
        getSystemService(NotificationManager::class.java).notify(ID, notification(message))
    }

    override fun onDestroy() {
        active = false
        streaming = false
        status = "Отключено"
        stopped = true
        generation++
        main.removeCallbacksAndMessages(null)
        unregisterReceiver(detach)
        val old = session
        session = null
        worker.execute { old?.close() }
        worker.shutdown()
        if (wakeLock.isHeld) wakeLock.release()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        @Volatile var active = false
            private set
        @Volatile var streaming = false
            private set
        @Volatile var status = "Отключено"
            private set
        private const val CHANNEL = "carlink_usb"
        private const val ID = 10922
        private const val ACTION_STOP = "dev.carlink.launcher.STOP_USB"
        @JvmStatic fun supported(device: UsbAccessory) = device.manufacturer == "Carbit" && device.model == "CarbitDriverOversea"
        @JvmStatic fun findAccessory(manager: UsbManager?) = manager?.accessoryList?.firstOrNull(::supported)
        @Suppress("DEPRECATION")
        internal fun Intent.accessory(): UsbAccessory? = if (Build.VERSION.SDK_INT >= 33)
            getParcelableExtra(UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
        else getParcelableExtra(UsbManager.EXTRA_ACCESSORY)
    }
}

