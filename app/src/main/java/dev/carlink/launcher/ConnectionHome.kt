package dev.carlink.launcher

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.hardware.usb.UsbManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.*
import dev.caraalink.wireless.listOrder

class CarPreviewActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(Dashboard.createPanel(this))
    }
}

class ConnectionHome(private val host: Activity, private val picker: Boolean = false) : ScrollView(host) {
    private val ink = 0xffeff7ff.toInt()
    private val soft = 0xffa4bac8.toInt()
    private val blue = 0xff91d8ff.toInt()
    private val mint = 0xff71edc6.toInt()
    private val dark = 0xff09131c.toInt()
    private val root = column()
    private val cards = LinearLayout(host).apply { isBaselineAligned = false }
    private val usb = Method("USB", "usb", blue)
    private val wifi = Method("Wi-Fi Direct", "wifi", mint)
    private val devices = column()
    private val state = label("", 13, soft)
    private val manager = host.getSystemService(UsbManager::class.java)
    private var deviceKey: String? = null
    private var permissionDenied = false
    private var requestAddress: String? = null
    private val tick = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow || windowVisibility != VISIBLE) return
            refresh()
            postDelayed(this, 800)
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
    private fun column() = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
    private fun box(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }
    private fun label(value: String, size: Int, tint: Int) = TextView(host).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(tint)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        includeFontPadding = false
        gravity = Gravity.CENTER_VERTICAL
    }
    private fun row(top: Int = 0) = LinearLayout.LayoutParams(-1,-2).apply { topMargin = dp(top) }
    private fun pill(title: String, action: () -> Unit) = label(title,15,ink).apply {
        gravity = Gravity.CENTER
        isFocusable = true
        minimumHeight = dp(48)
        setPadding(dp(13),dp(10),dp(13),dp(10))
        background = RippleDrawable(ColorStateList.valueOf(0x33ffffff),box(0xff203341.toInt(),14),null)
        setOnClickListener { action() }
    }

    private inner class Method(title: String, glyph: String, val tint: Int) {
        val panel = column().apply {
            background = box(0xff13232f.toInt(),22).apply { setStroke(dp(1),0xff243946.toInt()) }
            setPadding(dp(18),dp(16),dp(18),dp(16))
        }
        val description = label("",14,soft).apply {
            typeface = Typeface.DEFAULT
            minLines = 2
            setLineSpacing(dp(2).toFloat(),1f)
        }
        val action = pill("") {}
        private var lastActive: Boolean? = null
        init {
            val heading = label(title,if(picker)20 else 16,ink).apply {
                val icon = Lucide(glyph,dp(24)).apply { colorFilter = android.graphics.PorterDuffColorFilter(tint, android.graphics.PorterDuff.Mode.SRC_IN) }
                setCompoundDrawablesWithIntrinsicBounds(icon,null,null,null)
                compoundDrawablePadding = dp(10)
                minimumHeight = dp(30)
            }
            panel.addView(heading,row())
            panel.addView(description,LinearLayout.LayoutParams(-1,-2,1f).apply { topMargin = dp(9) })
            panel.addView(action,row(15))
        }
        fun display(message: String, button: String, active: Boolean) {
            if (description.text.toString() != message) description.text = message
            if (action.text.toString() != button) action.text = button
            if (lastActive == active) return
            lastActive = active
            action.setTextColor(if(active) 0xffffbdbd.toInt() else dark)
            action.background = RippleDrawable(ColorStateList.valueOf(0x33000000),
                box(if(active) 0xff462a32.toInt() else tint,14),null)
        }
    }

    init {
        isFillViewport = true
        setBackgroundColor(dark)
        addView(root,FrameLayout.LayoutParams(-1,-2))
        root.gravity = Gravity.CENTER_VERTICAL
        if (picker) root.setPadding(dp(16),dp(16),dp(16),dp(16))
        val header = LinearLayout(host).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(ImageView(host).apply { setImageResource(R.mipmap.ic_launcher) },
            LinearLayout.LayoutParams(dp(46),dp(46)))
        header.addView(label("Экран автомобиля",21,ink),LinearLayout.LayoutParams(0,-2,1f).apply { marginStart=dp(9) })
        state.gravity=Gravity.END or Gravity.CENTER_VERTICAL
        if(picker)header.addView(state,LinearLayout.LayoutParams(-2,-2))
        root.addView(header,row())
        if(!picker){
            state.gravity=Gravity.START or Gravity.CENTER_VERTICAL
            root.addView(state,row(8))
        }
        layoutCards(picker && resources.configuration.screenWidthDp >= 550)
        root.addView(cards,row(12))
        root.addView(devices,row())
        val footer = LinearLayout(host).apply { isBaselineAligned=false }
        if (picker) footer.addView(pill("Назад"){ host.finish() },LinearLayout.LayoutParams(-1,-2))
        if(picker)root.addView(footer,row(14))
        usb.action.setOnClickListener {
            if (UsbLinkService.active) host.stopService(Intent(host,UsbLinkService::class.java))
            else if (UsbLinkService.findAccessory(manager) == null) {
                AlertDialog.Builder(host).setTitle("Подключение по USB")
                    .setMessage("Откройте CarbitLink на экране автомобиля. Подключите телефон кабелем с передачей данных и разрешите доступ к USB на смартфоне.")
                    .setPositiveButton("Понятно",null).show()
            } else switchFrom(WifiLinkService.active,"Wi-Fi Direct") {
                host.startActivity(Intent(host,UsbProbe::class.java))
            }
        }
        wifi.action.setOnClickListener {
            if (WifiLinkService.active) {
                host.getSharedPreferences("wireless",Context.MODE_PRIVATE).edit().putBoolean("enabled",false).apply()
                host.stopService(Intent(host,WifiLinkService::class.java))
            } else switchFrom(UsbLinkService.active,"USB") { discover() }
        }
        if (picker && !WifiLinkService.active && !UsbLinkService.active) post { discover() }
    }

    private fun switchFrom(active: Boolean, name: String, proceed: () -> Unit) {
        if (!active) return proceed()
        AlertDialog.Builder(host).setTitle("Сменить подключение?")
            .setMessage("Текущее соединение $name будет отключено.")
            .setPositiveButton("Продолжить"){ _,_ -> proceed() }.setNegativeButton("Отмена",null).show()
    }

    private fun layoutCards(wide: Boolean) {
        if(!picker){
            listOf(usb,wifi).forEach { method ->
                val panel=method.panel
                val heading=panel.getChildAt(0)
                panel.removeAllViews()
                panel.setPadding(dp(16),dp(12),dp(16),dp(12))
                val line=LinearLayout(host).apply { gravity=Gravity.CENTER_VERTICAL }
                line.addView(heading,LinearLayout.LayoutParams(0,-2,1f))
                method.action.textSize=13f
                method.action.setPadding(dp(10),dp(6),dp(10),dp(6))
                method.action.minimumHeight = dp(48)
                line.addView(method.action,LinearLayout.LayoutParams(-2,-2))
                panel.addView(line,row())
                method.description.minLines=0
                method.description.textSize=13f
                panel.addView(method.description,row(4))
                method.description.addTextChangedListener(object:android.text.TextWatcher{
                    override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int)=Unit
                    override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){method.description.visibility=if(s.isNullOrBlank()) GONE else VISIBLE}
                    override fun afterTextChanged(s:android.text.Editable?)=Unit
                })
                method.description.visibility=if(method.description.text.isBlank()) GONE else VISIBLE
            }
        }
        cards.orientation=if(wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        listOf(usb,wifi).forEachIndexed { index, method ->
            val lp=if(wide) LinearLayout.LayoutParams(0,-1,1f) else row()
            if(index>0) { if(wide) lp.marginStart=dp(12) else lp.topMargin=dp(12) }
            cards.addView(method.panel,lp)
        }

    }

    private var waitingWifi=false
    override fun onWindowFocusChanged(hasWindowFocus:Boolean){
        super.onWindowFocusChanged(hasWindowFocus)
        if(hasWindowFocus && waitingWifi){
            waitingWifi=false
            if(host.applicationContext.getSystemService(WifiManager::class.java)?.isWifiEnabled==true) discover(requestAddress)
        }
    }
    private fun discover(address: String? = null) {
        if (host.isFinishing || host.isDestroyed) return
        val radio=host.applicationContext.getSystemService(WifiManager::class.java)
        if (radio?.isWifiEnabled == false) {
            requestAddress=address; waitingWifi=true; host.startActivity(Intent(if(Build.VERSION.SDK_INT>=29) Settings.Panel.ACTION_WIFI else Settings.ACTION_WIFI_SETTINGS))
            return
        }
        val permission=if(Build.VERSION.SDK_INT>=33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
        if(host.checkSelfPermission(permission)!=PackageManager.PERMISSION_GRANTED){
            requestAddress=address
            host.requestPermissions(if(Build.VERSION.SDK_INT in 31..32) arrayOf(permission,Manifest.permission.ACCESS_COARSE_LOCATION) else arrayOf(permission),42)
            return
        }
        permissionDenied=false
        val intent=Intent(host,WifiLinkService::class.java)
        if(address!=null) intent.putExtra("address",address) else intent.putExtra("manual",true)
        host.startForegroundService(intent)
    }

    fun permissionResult(granted:Boolean) {
        permissionDenied=!granted
        if(granted) discover(requestAddress)
        requestAddress=null
        refresh()
    }

    private fun refresh() {
        val cable=UsbLinkService.findAccessory(manager)!=null
        val wired=UsbLinkService.active
        val wireless=WifiLinkService.active
        val streaming=UsbLinkService.streaming || WifiLinkService.streaming
        val title=when {
            streaming -> "●  Подключено"
            wired -> "●  USB"
            wireless -> "●  Wi-Fi Direct"
            cable -> "●  Кабель подключён"
            else -> "Нет подключения"
        }
        if(state.text.toString()!=title) state.text=title
        state.setTextColor(if(streaming) mint else if(wired || wireless || cable) blue else soft)
        usb.display(when {
            wired -> UsbLinkService.status
            cable -> "CarbitLink обнаружен. Подтвердите доступ на телефоне."
            else -> ""
        },if(wired) "Отключить" else if(cable) "Подключить" else "Помощь",wired)
        val target=WifiLinkService.targetName
        val live=WifiLinkService.streaming
        wifi.display(when {
            live -> "Подключено: ${target ?: "автомобиль"}. Изображение передаётся."
            wireless && target!=null -> "Подключаемся: $target\n${WifiLinkService.status}. Подтвердите запрос, если он появится."
            wireless && WifiLinkService.peers.isNotEmpty() -> "Выберите автомобиль из списка ниже."
            wireless && WifiLinkService.status=="Поиск ГУ" -> "Ищем автомобили… Откройте CarbitLink на экране автомобиля."
            wireless -> WifiLinkService.status
            permissionDenied -> "Разрешите поиск устройств в настройках телефона."
            else -> ""
        },when { live -> "Отключить"; wireless && target!=null -> "Отменить подключение"; wireless -> "Остановить поиск"; else -> "Найти авто" },wireless)

        val peers=if(wireless && !streaming && target==null) listOrder(WifiLinkService.peers.distinctBy{it.address.lowercase()},null) else emptyList()
        val key="$wireless:$live:$target:" + peers.joinToString { it.address + it.name }
        if(deviceKey==key)return
        deviceKey=key
        devices.removeAllViews()
        if(wireless && !live && target!=null)devices.addView(pill("Выбрать другой автомобиль"){
            devices.removeAllViews()
            host.startForegroundService(Intent(host,WifiLinkService::class.java).putExtra("chooseAnother",true))
        },row(8))
        if(peers.isNotEmpty())devices.addView(label("Выберите автомобиль",16,soft),row(16))
        peers.forEach { peer ->
            devices.addView(pill(peer.name.ifBlank { "CarbitLink" }) {
                if(WifiLinkService.targetName==null && WifiLinkService.active){
                    devices.removeAllViews()
                    devices.addView(label("Подключаемся: ${peer.name}",16,blue),row(8))
                    postDelayed({deviceKey="";refresh()},1500L)
                    discover(peer.address)
                }
            },row(8))
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        removeCallbacks(tick)
        post(tick)
    }
    override fun onWindowVisibilityChanged(visibility:Int) {
        super.onWindowVisibilityChanged(visibility)
        removeCallbacks(tick)
        if(visibility==VISIBLE && isAttachedToWindow)post(tick)
    }
    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }
}
