package dev.carlink.launcher

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.os.*

import dev.caraalink.link.Session
import dev.caraalink.wireless.*
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.Executors

class WifiLinkService : Service(), WirelessLink.Listener {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var link: WirelessLink? = null
    private var session: Session? = null
    private var selected: String? = null
    private var connecting = false
    private var stopped = false
    private var epoch = 0L
    private val searchTimer = android.os.Handler(android.os.Looper.getMainLooper())
    private var searching = false

    private fun beginSearch() {
        if (searching) return
        searching = true
        val seconds = getSharedPreferences("wireless", MODE_PRIVATE).getInt("searchSeconds", 120).coerceIn(30, 300)
        searchTimer.postDelayed({
            if (!streaming && !stopped) {
                stopped = true
                stopSelf()
            }
        }, seconds * 1000L)
    }

    private fun endSearch() {
        searching = false
        searchTimer.removeCallbacksAndMessages(null)
    }

    private var retryPending = false
    private val recovery = WifiRecoveryPolicy()
    private var lastCarHost: String? = null
    private var lastLocalAddress: InetAddress? = null
    private var hello: Thread? = null
    private lateinit var wake: PowerManager.WakeLock
    private val timeout = Runnable { if (connecting) retry("ГУ не ответило") }
    private val stableConnection = Runnable {
        if (streaming && !stopped) {
            recovery.connectionStable()
        }
    }

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("car_wifi", "CarLink Wi-Fi", NotificationManager.IMPORTANCE_LOW))
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CarLink:WiFi").apply { setReferenceCounted(false) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {

        if (intent?.action == "stop") { getSharedPreferences("wireless", MODE_PRIVATE).edit().putBoolean("enabled", false).apply(); stopSelf(); return START_NOT_STICKY }
        run {
            val base = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            val location = checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
            try {
                startForeground(10930, notification("Поиск ГУ"), base or if (location) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0)
            } catch (_: SecurityException) {
                startForeground(10930, notification("Поиск ГУ"), base)
            }
        }
        active = true
        stopService(Intent(this, UsbLinkService::class.java))
        val address = intent?.getStringExtra("address")
        if (intent?.getBooleanExtra("chooseAnother",false)==true && !streaming) {
            selected=null
            targetName=null
            restartDiscovery()
            return START_NOT_STICKY
        }
        if (address != null) {
            if(streaming || selected!=null) return START_NOT_STICKY
            targetName=peers.firstOrNull{it.address.equals(address,true)}?.name?.takeIf{it.isNotBlank()} ?: address
            endSearch()
            bluetoothAbsent = false
            selected = address
            getSharedPreferences("wireless", MODE_PRIVATE).edit().putString("address", address).putBoolean("enabled", true).apply()
            if(link!=null && peers.any{it.address.equals(address,true)}) onPeers(peers) else restartDiscovery()
        } else if (link == null) {
            selected = if(intent?.getBooleanExtra("manual",false)==true) null else getSharedPreferences("wireless", MODE_PRIVATE).getString("address", null)
            targetName=selected
            restartDiscovery()
        }
        return START_NOT_STICKY
    }

    private fun restartDiscovery() {
        beginSearch()
        retryPending = true
        if (wake.isHeld) wake.release()
        streaming = false
        epoch++
        main.removeCallbacksAndMessages(null)
        hello?.interrupt()
        hello = null
        val old = session
        session = null
        if (old != null) worker.execute { old.close() }
        link?.disconnect()
        link?.close()
        lastCarHost = null
        lastLocalAddress = null
        recovery.newGroup()
        connecting = false
        peers = emptyList()
        retryPending = false
        report("Поиск ГУ")
        try {
            link = WirelessLink(this, this).also { it.scan() }
        } catch (e: Exception) { report("Wi-Fi Direct: ${e.message}"); stopSelf() }
    }

    override fun onPeers(peers: List<NearbyDevice>) {
        if (stopped || retryPending) return
        Companion.peers = peers
        val target = selected ?: return
        if (connecting || session != null || peers.none { it.address.equals(target, true) }) return
        if (!wake.isHeld) wake.acquire()
        targetName=peers.firstOrNull{it.address.equals(target,true)}?.name?.takeIf{it.isNotBlank()} ?: target
        connecting = true
        report("Подключение к ГУ")
        link?.connect(target)
        main.postDelayed(timeout, 45000)
    }

    override fun onCarReachable(host: String, local: InetAddress?) {
        if (stopped || !connecting || session != null) return
        val address = local ?: WirelessLink.p2pAddress() ?: run { retry("Нет адреса Wi-Fi Direct"); return }
        val car = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return
        if (car.isLoopbackAddress || car.isAnyLocalAddress || car == address ||
            NetworkInterface.getByInetAddress(address)?.name?.startsWith("p2p") != true) {
            retry("Неверная сеть ГУ"); return
        }
        lastCarHost = host
        lastLocalAddress = address
        val token = epoch
        lateinit var current: Session
        current = Session(this, { message -> main.post {
            if (!stopped && session === current) {
                report(message)
                if (message.contains("видеопоток активен")) {
                    endSearch()
                    streaming = true
                    connecting = false
                    main.removeCallbacks(timeout)
                    main.removeCallbacks(stableConnection)
                    main.postDelayed(stableConnection, 60_000L)
                }
            }
        } }, { reason -> main.post { if (!stopped && session === current) retry(reason) } })
        session = current
        worker.execute {
            val transport = runCatching { current.startWireless(address, car) }.getOrNull()
            main.post {
                if (stopped || epoch != token || session !== current) return@post
                if (transport == null) { retry("Порты CarbitLink заняты"); return@post }
                hello = Thread({
                    try {
                        for (pkg in listOf(packageName, CarHello.CARBITLINK_PACKAGE)) {
                            if (Thread.currentThread().isInterrupted || transport.accepted.get() > 0) return@Thread
                            CarHello.send(host, address, pkg)
                            if (pkg == packageName) Thread.sleep(3000L)
                        }
                    } catch (_: InterruptedException) {
                    }
                }, "CarLink-hello").also { it.start() }
            }
        }
    }

    private fun retry(reason: String, reuseGroup: Boolean = true) {

        if (stopped || retryPending) return
        if (bluetoothAbsent && getSharedPreferences("wireless", MODE_PRIVATE).getString("carTarget", null) == selected && selected != null) {
            stopped = true
            stopSelf()
            return
        }
        retryPending = true
        epoch++
        if (wake.isHeld) wake.release()
        streaming = false
        beginSearch()
        report("Переподключение: $reason")
        connecting = false
        val old = session
        session = null
        if (old != null) worker.execute { old.close() }
        hello?.interrupt()
        main.removeCallbacksAndMessages(null)
        val currentLink = link
        val host = lastCarHost
        val address = lastLocalAddress
        val tryExistingGroup = recovery.tryExistingGroup(reuseGroup && currentLink != null && host != null && address != null)
        val token = epoch
        val delay = recovery.nextDelay()
        main.postDelayed({
            if (stopped || epoch != token) return@postDelayed
            if (!tryExistingGroup) {
                restartDiscovery()
            } else {
                val groupCheckTimeout = Runnable {
                    if (!stopped && epoch == token && retryPending) restartDiscovery()
                }
                main.postDelayed(groupCheckTimeout, 5000L)
                currentLink!!.hasSelectedGroup { valid ->
                    if (stopped || epoch != token || link !== currentLink) return@hasSelectedGroup
                    main.removeCallbacks(groupCheckTimeout)
                    if (!valid || WirelessLink.p2pAddress() != address) {
                        restartDiscovery()
                    } else {
                        retryPending = false
                        connecting = true
                        if (!wake.isHeld) wake.acquire()
                        report("Подключение к ГУ")
                        main.postDelayed(timeout, 45000L)
                        onCarReachable(host!!, address)
                    }
                }
            }
        }, delay)
    }

    override fun onGroupLost() = retry("Соединение потеряно", reuseGroup = false)
    override fun onWifiOff() { report("Wi-Fi выключен"); stopSelf() }

    private fun report(message: String) {
        status = message
        android.util.Log.i("CarLinkUSB", message)
        getSystemService(NotificationManager::class.java).notify(10930, notification(message))
    }

    private fun notification(message: String): Notification {
        val open = PendingIntent.getActivity(this, 10, Intent(this, WifiLinkActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 11, Intent(this, WifiLinkService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "car_wifi").setSmallIcon(android.R.drawable.ic_menu_manage)
            .setContentTitle("CarLink Wi-Fi").setContentText(message).setOngoing(true)
            .setContentIntent(open).addAction(Notification.Action.Builder(null, "Отключить", stop).build()).build()
    }

    override fun onDestroy() {

        endSearch()
        stopped = true
        targetName=null
        active = false
        streaming = false
        status = "Отключено"
        peers = emptyList()
        main.removeCallbacksAndMessages(null)
        hello?.interrupt()
        link?.disconnect()
        link?.close()
        val old = session
        worker.execute { old?.close() }
        worker.shutdown()
        if (wake.isHeld) wake.release()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        @Volatile internal var bluetoothAbsent = false
        @Volatile var targetName:String?=null
            private set
        @Volatile var active = false
            private set
        @Volatile var streaming = false
            private set
        @Volatile var peers: List<NearbyDevice> = emptyList()
            private set
        @Volatile var status = "Отключено"
            private set
    }
}

