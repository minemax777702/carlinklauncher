package dev.carlink.launcher

import android.Manifest
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.telephony.TelephonyManager
import android.telephony.SubscriptionManager
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** The HUD reflects the phone, not an emulated head-unit status. */
internal class PhoneHud(context: Context, private val scale: Float) : LinearLayout(context) {
    private val hudInk = 0xffeaf0f4.toInt()
    private val active = 0xff9ee4c5.toInt()
    private val idle = 0xffa4afbf.toInt()
    private val disabled = 0xff56616d.toInt()
    private val warning = 0xffffc877.toInt()

    private fun px(value: Int) = (value * scale + 0.5f).toInt().coerceAtLeast(1)

    private enum class State { OFF, READY, ACTIVE, UNKNOWN }
    private data class Status(val state: State, val description: String, val label: String)
    private data class Snapshot(
        val battery: Int?, val charging: Boolean, val gps: Status,
        val bluetooth: Status, val wifi: Status, val cellular: Network
    )

    private class Indicator(val row: LinearLayout, val icon: ImageView, val label: TextView)
    private var previous: Snapshot? = null
    private val gps = indicator("locate-fixed", "GPS")
    fun onGpsClick(action: () -> Unit) { gps.row.setOnClickListener { action() } }
    private val bluetooth = indicator("bluetooth", "BT")
    private val wifi = indicator("wifi", "Wi-Fi")
    private val cellular = indicator("signal", "")
    private val batteryView = BatteryGauge(context)
    private val batteryText = text("—")

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(px(12), 0, px(10), 0)
        setBackgroundColor(0xff080b0f.toInt())
        addView(text("Статус телефона"), LayoutParams(-2, -1))
        addView(View(context), LayoutParams(0, 1, 1f))
        listOf(gps, bluetooth, wifi, cellular).forEach {
            addView(it.row, LayoutParams(-2, -1).apply { marginStart = px(15) })
        }
        addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(batteryView, LayoutParams(px(32), px(22)))
            addView(batteryText, LayoutParams(-2, -2).apply { marginStart = px(6) })
        }, LayoutParams(-2, -1).apply { marginStart = px(17) })
    }

    private fun text(value: String) = TextView(context).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 15f * scale)
        setTextColor(hudInk)
        typeface = android.graphics.Typeface.create("sans-serif-medium", 0)
        includeFontPadding = false
        maxLines = 1
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun indicator(glyph: String, title: String): Indicator {
        val image = ImageView(context).apply {
            setImageDrawable(Lucide(glyph, px(22)))
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val label = text(title).apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
            addView(image, LayoutParams(px(22), px(22)))
            addView(label, LayoutParams(-2, -2).apply { marginStart = px(5) })
        }
        return Indicator(row, image, label)
    }

    fun refresh(hasGpsFix: Boolean) {
        val snapshot = readState(hasGpsFix)
        if (snapshot == previous) return
        previous = snapshot
        update(gps, snapshot.gps)
        update(bluetooth, snapshot.bluetooth)
        update(wifi, snapshot.wifi)
        val network = snapshot.cellular
        val level = network.level
        cellular.icon.setImageDrawable(Lucide(when(level){
            null -> "signal"
            0 -> "signal-zero"
            1 -> "signal-low"
            2 -> "signal-medium"
            3 -> "signal-high"
            else -> "signal"
        },px(22)))
        update(cellular, Status(
            when {
                level == null -> State.READY
                level == 0 -> State.OFF
                else -> State.ACTIVE
            }, network.description, network.label
        ))
        cellular.icon.visibility = if (level == null) GONE else VISIBLE
        batteryView.level = snapshot.battery
        batteryView.charging = snapshot.charging
        batteryView.invalidate()
        batteryText.text = snapshot.battery?.let { "$it%" } ?: "—"
        batteryText.setTextColor(if ((snapshot.battery ?: 100) <= 15 && !snapshot.charging) warning else hudInk)
        batteryText.contentDescription = "Заряд смартфона: ${batteryText.text}" +
            if (snapshot.charging) ", заряжается" else ""
    }

    private fun update(indicator: Indicator, status: Status) {
        val color = when (status.state) {
            State.ACTIVE -> active
            State.READY -> idle
            State.OFF -> disabled
            State.UNKNOWN -> warning
        }
        indicator.icon.setColorFilter(color)
        indicator.label.text = status.label
        indicator.label.setTextColor(color)
        indicator.label.visibility = if (status.label.isEmpty()) GONE else VISIBLE
        indicator.row.contentDescription = status.description
    }

    fun onCellClick(action: () -> Unit) { cellular.row.setOnClickListener { action() } }

    fun showNetworkDetails() {
        android.widget.Toast.makeText(context, signalLevel().description, android.widget.Toast.LENGTH_LONG).show()
    }

    private data class Network(val level: Int?, val label: String, val description: String)
    private var subscribedId: Int? = null
    private var phoneAccess = false
    private var radio: TelephonyManager? = null
    private var latestLevel: Int? = null
    private var unregisterSignal: (() -> Unit)? = null
    private var retryAt = 0L
    private var lastProbe = -10000L
    private var cellLevel: Int? = null

    override fun onDetachedFromWindow() {
        clearSignal()
        super.onDetachedFromWindow()
    }

    private fun clearSignal() {
        runCatching { unregisterSignal?.invoke() }
        unregisterSignal = null
        subscribedId = null
        radio = null
        latestLevel = null
        lastProbe = -10000L
        cellLevel = null
    }

    @Suppress("DEPRECATION")
    private fun observe(manager: TelephonyManager) {
        radio = manager
        val receive: (android.telephony.SignalStrength) -> Unit = { signal ->
            if (radio === manager) latestLevel = signal.level.takeIf { it in 0..4 }
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= 31) {
                unregisterSignal = listenModern(manager, receive)
            } else {
                val listener = object : android.telephony.PhoneStateListener() {
                    override fun onSignalStrengthsChanged(signalStrength: android.telephony.SignalStrength) {
                        receive(signalStrength)
                    }
                }
                manager.listen(listener, android.telephony.PhoneStateListener.LISTEN_SIGNAL_STRENGTHS)
                unregisterSignal = { manager.listen(listener, android.telephony.PhoneStateListener.LISTEN_NONE) }
            }
        }.onFailure {
            retryAt = SystemClock.elapsedRealtime() + 30000L
            android.util.Log.w("CarLinkHud","Не удалось подписаться на уровень сети",it)
        }
    }

    private fun registeredLevel(cell: android.telephony.CellInfo): Int? {
        if (!cell.isRegistered) return null
        val age = SystemClock.elapsedRealtimeNanos() - cell.timeStamp
        if (age !in 0L..30000000000L) return null
        val strength = if (Build.VERSION.SDK_INT >= 30) cell.cellSignalStrength else when (cell) {
            is android.telephony.CellInfoLte -> cell.cellSignalStrength
            is android.telephony.CellInfoGsm -> cell.cellSignalStrength
            is android.telephony.CellInfoWcdma -> cell.cellSignalStrength
            is android.telephony.CellInfoTdscdma -> cell.cellSignalStrength
            is android.telephony.CellInfoCdma -> cell.cellSignalStrength
            is android.telephony.CellInfoNr -> cell.cellSignalStrength
            else -> return null
        }
        return strength.level.takeIf { it in 0..4 }
    }

    private fun signalLevel(): Network {
        val phone = context.applicationContext
        val base = phone.getSystemService(TelephonyManager::class.java)
            ?: return Network(null,"Нет модема","Телефония недоступна")
        val permitted = phone.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        val now = SystemClock.elapsedRealtime()
        val preferred = runCatching {
            val active = if (Build.VERSION.SDK_INT >= 30) SubscriptionManager.getActiveDataSubscriptionId() else -1
            if (active >= 0) active else SubscriptionManager.getDefaultDataSubscriptionId()
        }.getOrDefault(-1)
        val subscriptions = phone.getSystemService(SubscriptionManager::class.java)
        val activeIds = if (permitted) runCatching {
            subscriptions?.activeSubscriptionInfoList?.map { it.subscriptionId }
        }.getOrNull() else null
        val slots = runCatching {
            if (Build.VERSION.SDK_INT >= 30) base.activeModemCount else base.phoneCount
        }.getOrDefault(0)
        val states = (0 until slots).map { slot ->
            runCatching { base.getSimState(slot) }.getOrDefault(TelephonyManager.SIM_STATE_UNKNOWN)
        }
        val ids = linkedSetOf<Int>()
        fun remember(candidate: Int?) {
            if (candidate != null && candidate >= 0 && candidate != Int.MAX_VALUE) ids.add(candidate)
        }
        remember(preferred)
        activeIds?.forEach(::remember)
        for (slot in states.indices) {
            remember(runCatching {
                if (Build.VERSION.SDK_INT >= 34) SubscriptionManager.getSubscriptionId(slot)
                else if (permitted) subscriptions?.getActiveSubscriptionInfoForSimSlotIndex(slot)?.subscriptionId
                else null
            }.getOrNull())
        }
        remember(runCatching { SubscriptionManager.getDefaultVoiceSubscriptionId() }.getOrNull())
        remember(runCatching { SubscriptionManager.getDefaultSubscriptionId() }.getOrNull())
        val id = activeIds?.firstOrNull { it == preferred } ?: activeIds?.firstOrNull() ?: ids.firstOrNull() ?: -1
        if (isAttachedToWindow && (subscribedId != id || phoneAccess != permitted ||
                    (unregisterSignal == null && now >= retryAt))) {
            clearSignal()
            subscribedId = id
            phoneAccess = permitted
            observe(if (id >= 0) base.createForSubscriptionId(id) else base)
        }
        if (android.provider.Settings.Global.getInt(phone.contentResolver,
                android.provider.Settings.Global.AIRPLANE_MODE_ON,0) != 0) {
            latestLevel = null
            cellLevel = null
            return Network(null,"Авиарежим","Мобильная связь отключена")
        }
        var manager = radio ?: base
        fun readLevel(source: TelephonyManager) = runCatching { source.signalStrength?.level }.getOrNull()?.takeIf { it in 0..4 }
        var level = latestLevel ?: readLevel(manager)
        if (level == null) {
            for (other in ids) {
                if (other == id) continue
                val alternate = base.createForSubscriptionId(other)
                val available = readLevel(alternate) ?: continue
                manager = alternate
                level = available
                break
            }
        }
        if (level == null) {
            level = readLevel(base)
            if (level != null) manager = base
        }
        var fromCell = false
        if (level == null && phone.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            if (now - lastProbe >= 5000L) {
                lastProbe = now
                cellLevel = runCatching {
                    base.allCellInfo.orEmpty().firstNotNullOfOrNull(::registeredLevel)
                }.getOrNull()
            }
            level = cellLevel
            fromCell = level != null
        }
        val type = if (permitted && !fromCell) runCatching { manager.dataNetworkType }.getOrNull() else null
        val operator = if (fromCell) "" else runCatching { manager.networkOperatorName }.getOrNull().orEmpty()
        val cellularConnected = if (level == null && operator.isBlank()) runCatching {
            val cm = phone.getSystemService(ConnectivityManager::class.java)
            cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true }
        }.getOrDefault(false) else false
        val absent = states.isNotEmpty() && states.all { it == TelephonyManager.SIM_STATE_ABSENT } &&
            ids.isEmpty() && activeIds?.isEmpty() == true && !cellularConnected && operator.isBlank() && level == null
        val label = when(type) {
            TelephonyManager.NETWORK_TYPE_NR -> "5G"
            TelephonyManager.NETWORK_TYPE_LTE -> "4G"
            TelephonyManager.NETWORK_TYPE_UMTS, TelephonyManager.NETWORK_TYPE_EVDO_0,
            TelephonyManager.NETWORK_TYPE_EVDO_A, TelephonyManager.NETWORK_TYPE_EVDO_B,
            TelephonyManager.NETWORK_TYPE_HSDPA, TelephonyManager.NETWORK_TYPE_HSUPA,
            TelephonyManager.NETWORK_TYPE_HSPA, TelephonyManager.NETWORK_TYPE_HSPAP,
            TelephonyManager.NETWORK_TYPE_EHRPD, TelephonyManager.NETWORK_TYPE_TD_SCDMA -> "3G"
            TelephonyManager.NETWORK_TYPE_GPRS, TelephonyManager.NETWORK_TYPE_EDGE,
            TelephonyManager.NETWORK_TYPE_CDMA, TelephonyManager.NETWORK_TYPE_1xRTT,
            TelephonyManager.NETWORK_TYPE_IDEN, TelephonyManager.NETWORK_TYPE_GSM -> "2G"
            else -> when {
                operator.isNotBlank() -> operator.take(10)
                level != null -> "SIM"
                cellularConnected -> "Сотовая сеть"
                absent -> "Нет SIM"
                !permitted -> "Доступ к SIM"
                else -> "Нет данных"
            }
        }
        val strength = level?.let { "Сигнал $it из 4" } ?: "Модем не передал уровень сигнала"
        val slotStatus = states.mapIndexed { index, state ->
            val value = when (state) {
                TelephonyManager.SIM_STATE_READY -> "готова"
                TelephonyManager.SIM_STATE_ABSENT -> "пусто"
                TelephonyManager.SIM_STATE_PIN_REQUIRED, TelephonyManager.SIM_STATE_PUK_REQUIRED -> "заблокирована"
                else -> "нет данных"
            }
            "SIM ${index+1} · $value"
        }.joinToString("   ")
        val detail = listOf(operator, label, strength).filter { it.isNotBlank() }.distinct().joinToString(" · ") +
            "\n$slotStatus"
        return Network(level,label,detail)
    }

    @android.annotation.TargetApi(31)
    private fun listenModern(manager: TelephonyManager, receive: (android.telephony.SignalStrength) -> Unit): () -> Unit {
        val listener = object : android.telephony.TelephonyCallback(), android.telephony.TelephonyCallback.SignalStrengthsListener {
            override fun onSignalStrengthsChanged(signalStrength: android.telephony.SignalStrength) {
                receive(signalStrength)
            }
        }
        manager.registerTelephonyCallback(context.mainExecutor,listener)
        return { manager.unregisterTelephonyCallback(listener) }
    }

    private fun readState(hasGpsFix: Boolean): Snapshot {
        val batteryManager = context.getSystemService(BatteryManager::class.java)
        val battery = batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
        val charging = batteryManager?.isCharging == true
        val gpsEnabled = runCatching {
            context.getSystemService(android.location.LocationManager::class.java).isLocationEnabled
        }.getOrNull()
        val gps = when {
            gpsEnabled == false -> Status(State.OFF, "Геолокация выключена", "GPS")
            gpsEnabled == null -> Status(State.UNKNOWN, "Состояние геолокации неизвестно", "GPS?")
            hasGpsFix -> Status(State.ACTIVE, "Местоположение получено", "GPS")
            else -> Status(State.READY, "Геолокация включена, актуальной позиции нет", "GPS")
        }
        val bluetooth = readBluetooth()
        val wifi = readWifi()
        val cellular = signalLevel()
        return Snapshot(battery, charging, gps, bluetooth, wifi, cellular)
    }

    private fun readBluetooth(): Status {
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH))
            return Status(State.OFF, "Bluetooth отсутствует", "BT")
        if (Build.VERSION.SDK_INT >= 31 &&
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
            return Status(State.UNKNOWN, "Bluetooth: разрешите доступ к ближайшим устройствам", "BT?")
        return runCatching {
            val manager = context.getSystemService(BluetoothManager::class.java)
            val adapter = manager?.adapter ?: return Status(State.OFF, "Bluetooth отсутствует", "BT")
            if (!adapter.isEnabled) return Status(State.OFF, "Bluetooth выключен", "BT")
            val audioConnected = listOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET).any {
                adapter.getProfileConnectionState(it) == BluetoothProfile.STATE_CONNECTED
            }
            val bleConnected = runCatching { manager?.getConnectedDevices(BluetoothProfile.GATT)?.isNotEmpty() == true }.getOrDefault(false)
            if (audioConnected || bleConnected) Status(State.ACTIVE, "Bluetooth: устройство подключено", "BT")
            else Status(State.READY, "Bluetooth включён", "BT")
        }.getOrElse { Status(State.UNKNOWN, "Состояние Bluetooth неизвестно", "BT?") }
    }

    private fun readWifi(): Status {
        if (WifiLinkService.active && WifiLinkService.streaming)
            return Status(State.ACTIVE, "Wi-Fi Direct: соединение с головным устройством", "Direct")
        val enabled = runCatching {
            context.applicationContext.getSystemService(WifiManager::class.java)?.isWifiEnabled
        }.getOrNull()
        val connected = runCatching {
            val manager = context.getSystemService(ConnectivityManager::class.java)
            manager?.allNetworks?.any { network ->
                manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            } == true
        }.getOrDefault(false)
        return when {
            connected -> Status(State.ACTIVE, "Wi-Fi подключён", "Wi-Fi")
            WifiLinkService.active -> Status(State.READY, "Wi-Fi Direct: подключение", "Direct")
            enabled == true -> Status(State.READY, "Wi-Fi включён, сети нет", "Wi-Fi")
            enabled == false -> Status(State.OFF, "Wi-Fi выключен", "Wi-Fi")
            else -> Status(State.UNKNOWN, "Состояние Wi-Fi неизвестно", "Wi-Fi?")
        }
    }

    private class BatteryGauge(context: Context) : View(context) {
        var level: Int? = null
        var charging = false
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val bolt = Path().apply {
            moveTo(16f, 3f); lineTo(9f, 13f); lineTo(15f, 13f)
            lineTo(12f, 20f); lineTo(23f, 9f); lineTo(17f, 9f); close()
        }

        override fun onDraw(canvas: Canvas) {
            canvas.save()
            canvas.scale(width / 34f, height / 24f)
            paint.color = 0xffa4afbf.toInt()
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.8f
            canvas.drawRoundRect(1.5f, 5f, 29f, 19f, 3.5f, 3.5f, paint)
            paint.style = Paint.Style.FILL
            canvas.drawRoundRect(31f, 9f, 33.5f, 15f, 1f, 1f, paint)
            level?.let {
                paint.color = if (charging) 0xff9ee4c5.toInt() else if (it <= 15) 0xffffc877.toInt() else 0xffeaf0f4.toInt()
                if (it > 0) canvas.drawRoundRect(4.5f, 8f, 4.5f + 21.5f * it / 100f, 16f, 1.5f, 1.5f, paint)
            }
            if (charging) {
                paint.color = 0xff080b0f.toInt()
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 2.8f
                canvas.drawPath(bolt, paint)
                paint.style = Paint.Style.FILL
                paint.color = Color.WHITE
                canvas.drawPath(bolt, paint)
            }
            canvas.restore()
        }
    }
}
