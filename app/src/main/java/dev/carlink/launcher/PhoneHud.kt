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
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextClock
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
        val bluetooth: Status, val wifi: Status, val cellular: Int?
    )

    private class Indicator(val row: LinearLayout, val icon: ImageView, val label: TextView)
    private var previous: Snapshot? = null
    private val clock = TextClock(context).apply {
        format12Hour = "HH:mm"
        format24Hour = "HH:mm"
        setTextColor(hudInk)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 25f * scale)
        typeface = android.graphics.Typeface.create("sans-serif-medium", 0)
        includeFontPadding = false
        gravity = Gravity.CENTER_VERTICAL
    }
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
        addView(clock, LayoutParams(-2, -1))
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
        val level = snapshot.cellular
        cellular.icon.setImageDrawable(Lucide(when(level){
            1 -> "signal-low"
            2 -> "signal-medium"
            3 -> "signal-high"
            else -> "signal"
        },px(22)))
        update(cellular, Status(
            if(level == null) State.READY else if(level == 0) State.OFF else State.ACTIVE,
            level?.let { "Мобильный сигнал: $it из 4" } ?: "Уровень мобильного сигнала неизвестен",
            when(level){ null -> "Сеть —"; 0 -> "Нет сети"; else -> "" }
        ))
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

    private var subscribedId: Int? = null
    private var radio: TelephonyManager? = null
    private var latestLevel: Int? = null
    private var unregisterSignal: (() -> Unit)? = null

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
    }

    @Suppress("DEPRECATION")
    private fun signalLevel(): Int? {
        val base = context.getSystemService(TelephonyManager::class.java) ?: return null
        val id = runCatching { android.telephony.SubscriptionManager.getDefaultDataSubscriptionId() }.getOrDefault(-1)
        if (isAttachedToWindow && subscribedId != id) {
            clearSignal()
            subscribedId = id
            val manager = if (id >= 0) base.createForSubscriptionId(id) else base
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
            }.onFailure { android.util.Log.w("CarLinkHud","Не удалось подписаться на уровень сети",it) }
        }
        return latestLevel ?: runCatching { (radio ?: base).signalStrength?.level ?: base.signalStrength?.level }
            .getOrNull()?.takeIf { it in 0..4 }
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
