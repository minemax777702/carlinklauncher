package dev.carlink.launcher

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.graphics.Color
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.sources.GeoJsonSource
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

internal object NavigatorNative {
    init { System.loadLibrary("carlink_navigator") }
    @JvmStatic external fun route(file: String, startLat: Double, startLon: Double, endLat: Double, endLon: Double): DoubleArray?
}

internal class CarLinkNavigator(context: Context) : FrameLayout(context), LocationListener {
    private data class Address(val label: String, val point: LatLng)
    private var worker = Executors.newSingleThreadExecutor()
    private val locationManager = context.getSystemService(LocationManager::class.java)
    private var mapView: MapView? = null
    private var map: MapLibreMap? = null
    private var region: File? = null
    private var online = false
    private fun connected(): Boolean {
        val manager = context.getSystemService(android.net.ConnectivityManager::class.java)
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
    private fun requestJson(url: String): JSONObject {
        val connection = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        try {
            connection.connectTimeout = 8000
            connection.readTimeout = 12000
            connection.setRequestProperty("User-Agent", "CarLinkNavigator/1.0 (https://github.com/minemax777702/carlinklauncher)")
            return connection.inputStream.bufferedReader().use { JSONObject(it.readText()) }
        } finally { connection.disconnect() }
    }
    private var gps: Location? = null
    private var destination: Address? = null
    private data class Maneuver(val index: Int, val instruction: String, val type: Int)
    private data class NavigationRoute(val points: List<LatLng>, val maneuvers: List<Maneuver> = emptyList(), val seconds: Double? = null, val meters: Double? = null)
    private var navigationRoute: NavigationRoute? = null
    private var route = emptyList<LatLng>()
    private var routeIndex = 0
    private var generation = 0
    private var computing = false
    private var lastRebuild = 0L
    private var follow = true
    private var speaker: TextToSpeech? = null
    private var voiceReady = false
    private var spoken = ""
    private var searchOverlay: LinearLayout? = null
    private var closeSearch: (() -> Unit)? = null
    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
    private fun hudBackground() = android.graphics.drawable.GradientDrawable().apply {
        setColor(0xf210191f.toInt())
        cornerRadius = dp(12).toFloat()
    }
    private fun hudText(size: Float) = TextView(context).apply {
        textSize = size
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER_VERTICAL
    }
    private val maneuverArrow = hudText(36f)
    private val maneuverDistance = hudText(24f)
    private val maneuverInstruction = hudText(14f)
    private val maneuverCard = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = hudBackground()
        setPadding(dp(12),dp(8),dp(12),dp(8))
        addView(maneuverArrow, LinearLayout.LayoutParams(dp(54),-2))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(maneuverDistance)
            addView(maneuverInstruction)
        }, LinearLayout.LayoutParams(0,-2,1f))
        visibility = GONE
    }
    private val speedValue = hudText(28f).apply { gravity = Gravity.CENTER; text = "—" }
    private val speedCard = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = hudBackground()
        setPadding(dp(8),dp(4),dp(8),dp(4))
        addView(speedValue)
        addView(hudText(11f).apply { text="км/ч"; gravity=Gravity.CENTER })
    }
    private val remainingValue = hudText(22f)
    private val routeFooter = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = hudBackground()
        setPadding(dp(12),dp(6),dp(8),dp(6))
        addView(remainingValue, LinearLayout.LayoutParams(0,-2,1f))
        addView(button("Завершить") { stopRoute() })
        visibility = GONE
    }
    private fun updateHudVisibility() {
        val searching = searchOverlay != null
        val navigating = destination != null && route.size >= 2
        maneuverCard.visibility = if (!searching && navigating) VISIBLE else GONE
        routeFooter.visibility = if (!searching && navigating) VISIBLE else GONE
        speedCard.visibility = if (!searching) VISIBLE else GONE
        status.visibility = if (!searching && !navigating) VISIBLE else GONE
        cancel.visibility = if (!searching && !navigating && destination != null) VISIBLE else GONE
    }
    private val status = TextView(context).apply {
        setTextColor(Color.WHITE)
        textSize = 15f
        setPadding(12, 8, 12, 8)
        setBackgroundColor(0xe6192733.toInt())
        text = "CarLink Navigator"
    }
    private val panel = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private fun button(title: String, action: () -> Unit) = Button(context).apply {
        text = title
        isAllCaps = false
        setOnClickListener { action() }
    }
    private fun mapControl(symbol: String, description: String, action: () -> Unit) = Button(context).apply {
        text = symbol
        contentDescription = description
        textSize = 22f
        setTextColor(Color.WHITE)
        isAllCaps = false
        minWidth = 0
        minimumWidth = 0
        minHeight = 0
        minimumHeight = 0
        setPadding(0,0,0,0)
        background = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x44ffffff),
            hudBackground(), null)
        layoutParams = LinearLayout.LayoutParams(dp(42),dp(42)).apply { marginStart = dp(4) }
        setOnClickListener { action() }
    }
    private val search = mapControl("⌕", "Поиск") { showSearch() }
    private val cancel = mapControl("×", "Остановить маршрут") { stopRoute() }

    init {
        setBackgroundColor(0xff15232d.toInt())
        panel.addView(search)
        panel.addView(mapControl("◎", "Моё местоположение") { center() })
        panel.addView(cancel)
        panel.addView(mapControl("⚙", "Настройки карт") {
            val intent = android.content.Intent(context, NavigatorImportActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
        })
        addView(panel, LayoutParams(-2,-2,Gravity.TOP or Gravity.END).apply { topMargin=dp(18); rightMargin=dp(8) })
        addView(status, LayoutParams(-1,-2,Gravity.BOTTOM))
        addView(TextView(context).apply {
            text="© OpenStreetMap contributors"
            setTextColor(Color.WHITE)
            textSize=10f
            setBackgroundColor(0xa0192733.toInt())
        }, LayoutParams(-2,-2,Gravity.TOP or Gravity.START))
        addView(maneuverCard, LayoutParams(-1,-2,Gravity.TOP or Gravity.START).apply { leftMargin=dp(8); rightMargin=dp(80); topMargin=dp(68) })
        addView(speedCard, LayoutParams(dp(64),-2,Gravity.TOP or Gravity.END).apply { rightMargin=dp(8); topMargin=dp(68) })
        addView(routeFooter, LayoutParams(-1,-2,Gravity.BOTTOM).apply { setMargins(dp(8),0,dp(8),dp(8)) })
        cancel.isEnabled = false
        cancel.visibility = GONE
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (worker.isShutdown) worker = Executors.newSingleThreadExecutor()
        if (searchWorker.isShutdown) searchWorker = Executors.newSingleThreadExecutor()
        region = NavigatorPackages.active(context)
        online = connected()
        startMap()
        if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            for (provider in providers) {
                if (runCatching { locationManager.isProviderEnabled(provider) }.getOrDefault(false)) {
                    runCatching { locationManager.requestLocationUpdates(provider, 1000L, 0f, this) }
                }
            }
            providers.mapNotNull { provider ->
                runCatching { locationManager.getLastKnownLocation(provider) }.getOrNull()
            }.filter(::fresh).maxByOrNull { it.elapsedRealtimeNanos }?.let(::onLocationChanged)
        } else status.text = "Разрешите точную геолокацию CarLink"
        if (region == null && gps == null && context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) status.text = "Ожидание местоположения"
        speaker = TextToSpeech(context.applicationContext) { code ->
            post {
                if (isAttachedToWindow && code == TextToSpeech.SUCCESS) {
                    val voice = speaker?.voices?.firstOrNull { it.locale.language == "ru" && !it.isNetworkConnectionRequired }
                    if (voice != null) {
                        speaker?.voice=voice
                        voiceReady=true
                    }
                }
            }
        }
        postDelayed(checkPackage, 1000)
    }

    private var selectingRegion = false
    private var lastRegionCheck = 0L

    private fun selectRegionForLocation(fix: Location) {
        val now = SystemClock.elapsedRealtime()
        if (selectingRegion || now - lastRegionCheck < 5000L) return
        lastRegionCheck = now
        selectingRegion = true
        val current = region
        worker.execute {
            val selected = runCatching { NavigatorPackages.forLocation(context, fix.latitude, fix.longitude, current) }.getOrNull()
            post {
                selectingRegion = false
                if (!isAttachedToWindow || selected == null || selected == region) return@post
                NavigatorPackages.select(context, selected)
                region = selected
                if (!online) {
                    updateStyle()
                    if (destination != null) calculate()
                    else status.text = "CarLink Navigator · офлайн"
                }
            }
        }
    }

    private val checkPackage = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            val installed = NavigatorPackages.active(context)
            val available = connected()
            if (installed != region || available != online) {
                region = installed
                online = available
                updateStyle()
                if (destination == null) status.text = if (online) "CarLink Navigator · онлайн" else if (installed != null) "CarLink Navigator · офлайн" else "Нет сети и сохранённой карты"
            }
            gps?.takeIf(::fresh)?.let(::selectRegionForLocation)
            postDelayed(this, 1000)
        }
    }

    private fun startMap() {
        MapLibre.getInstance(context.applicationContext)
        val view = MapView(context, MapLibreMapOptions.createFromAttributes(context,null).textureMode(true))
        mapView = view
        addView(view,0,LayoutParams(-1,-1))
        view.onCreate(Bundle())
        view.onStart()
        view.onResume()
        view.getMapAsync { ready ->
            if (mapView !== view) return@getMapAsync
            map=ready
            ready.addOnMoveListener(object : MapLibreMap.OnMoveListener {
                override fun onMoveBegin(detector: org.maplibre.android.gestures.MoveGestureDetector) { follow=false }
                override fun onMove(detector: org.maplibre.android.gestures.MoveGestureDetector) {}
                override fun onMoveEnd(detector: org.maplibre.android.gestures.MoveGestureDetector) {}
            })
            updateStyle()
            gps?.let { updatePosition(it) }
        }
    }

    private fun collection() = "{\"type\":\"FeatureCollection\",\"features\":[]}"
    private fun updateStyle() {
        val installed = region
        if (online) {
            map?.setStyle(Style.Builder().fromUri("https://tiles.openfreemap.org/styles/liberty")) { loaded ->
                loaded.addSource(GeoJsonSource("route", collection()))
                loaded.addSource(GeoJsonSource("gps", collection()))
                loaded.addLayer(org.maplibre.android.style.layers.LineLayer("carlink-route", "route").withProperties(
                    org.maplibre.android.style.layers.PropertyFactory.lineColor(Color.rgb(66, 170, 255)),
                    org.maplibre.android.style.layers.PropertyFactory.lineWidth(6f)))
                loaded.addLayer(org.maplibre.android.style.layers.CircleLayer("carlink-gps", "gps").withProperties(
                    org.maplibre.android.style.layers.PropertyFactory.circleColor(Color.rgb(82, 195, 255)),
                    org.maplibre.android.style.layers.PropertyFactory.circleRadius(8f),
                    org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor(Color.WHITE),
                    org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth(2f)))
                gps?.takeIf(::fresh)?.let(::updatePosition)
                drawRoute()
            }
            return
        }
        val style = JSONObject("""{"version":8,"sources":{"roads":{"type":"geojson","data":${collection()}},"route":{"type":"geojson","data":${collection()}},"gps":{"type":"geojson","data":${collection()}}},"layers":[{"id":"background","type":"background","paint":{"background-color":"#172631"}},{"id":"land","type":"fill","source":"roads","filter":["==","kind","area"],"paint":{"fill-color":"#293e43","fill-opacity":0.8}},{"id":"water","type":"line","source":"roads","filter":["==","kind","water"],"paint":{"line-color":"#456c80","line-width":2}},{"id":"roads","type":"line","source":"roads","filter":["==","kind","road"],"paint":{"line-color":"#82929a","line-width":["interpolate",["linear"],["zoom"],9,0.5,17,5]}},{"id":"route","type":"line","source":"route","paint":{"line-color":"#42aaff","line-width":6}},{"id":"gps","type":"circle","source":"gps","paint":{"circle-color":"#52c3ff","circle-radius":8,"circle-stroke-color":"#ffffff","circle-stroke-width":2}}]}""")
        if (installed != null) style.getJSONObject("sources").getJSONObject("roads")
            .put("data",android.net.Uri.fromFile(File(installed,"map.geojson")).toString())
            .put("attribution","© OpenStreetMap contributors")
        map?.setStyle(Style.Builder().fromJson(style.toString())) {
            val fix=gps?.takeIf(::fresh)
            if (fix!=null) updatePosition(fix) else if(installed!=null) {
                runCatching {
                    java.io.RandomAccessFile(File(installed,"graph.bin"),"r").use { file ->
                        file.seek(20)
                        LatLng(Integer.reverseBytes(file.readInt())/1e7,Integer.reverseBytes(file.readInt())/1e7)
                    }
                }.getOrNull()?.let { map?.moveCamera(CameraUpdateFactory.newLatLngZoom(it,12.0)) }
            }
            drawRoute()
        }
    }

    private fun source(id: String) = map?.style?.getSourceAs<GeoJsonSource>(id)
    private fun coordinate(point: LatLng) = JSONArray().put(point.longitude).put(point.latitude)
    private fun drawRoute() {
        if (route.size < 2) { source("route")?.setGeoJson(collection()); return }
        val points=JSONArray()
        route.forEach { points.put(coordinate(it)) }
        val feature=JSONObject().put("type","Feature").put("properties",JSONObject())
            .put("geometry",JSONObject().put("type","LineString").put("coordinates",points))
        source("route")?.setGeoJson(feature.toString())
    }

    private fun fresh(fix: Location) = SystemClock.elapsedRealtimeNanos()-fix.elapsedRealtimeNanos in 0..15_000_000_000L &&
        fix.hasAccuracy() && fix.accuracy <= 200
    fun hasFreshLocation() = gps?.let(::fresh) == true
    fun center() {
        follow=true
        gps?.takeIf(::fresh)?.let { map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(it.latitude,it.longitude),16.0)) }
    }
    private fun updatePosition(fix: Location) {
        val point=snappedPosition(fix)
        val feature=JSONObject().put("type","Feature").put("properties",JSONObject())
            .put("geometry",JSONObject().put("type","Point").put("coordinates",coordinate(point)))
        source("gps")?.setGeoJson(feature.toString())
        if (follow) {
            val zoom=(map?.cameraPosition?.zoom ?: 0.0).coerceAtLeast(15.0)
            map?.moveCamera(CameraUpdateFactory.newCameraPosition(org.maplibre.android.camera.CameraPosition.Builder().target(point).zoom(zoom).tilt(if(destination!=null) 45.0 else 0.0).bearing(if(destination!=null && fix.hasBearing() && fix.speed>2f) fix.bearing.toDouble() else map?.cameraPosition?.bearing ?: 0.0).build()))
        }
    }

    override fun onLocationChanged(location: Location) {
        if (!fresh(location)) return
        val previous = gps
        if (previous != null && fresh(previous) && location.accuracy > previous.accuracy * 2 && location.elapsedRealtimeNanos - previous.elapsedRealtimeNanos < 5_000_000_000L) return
        gps=location
        speedValue.text = if(location.hasSpeed()) (location.speed*3.6f).toInt().toString() else "—"
        if (destination == null) status.text = if (online) "CarLink Navigator · онлайн" else "CarLink Navigator · офлайн"
        updatePosition(location)
        if (destination != null && !computing) {
            if (route.isEmpty()) {
                if (SystemClock.elapsedRealtime()-lastRebuild>10000) calculate()
            } else progress(location)
        }
    }

    private var searchWorker = Executors.newSingleThreadExecutor()

    private fun showSearch() {
        closeSearch?.invoke()
        val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(8, 4, 8, 4); setBackgroundColor(0xff192733.toInt()); isClickable = true }
        val field = EditText(context).apply { hint = "Улица, дом или место"; isSingleLine = true; showSoftInputOnFocus = false }
        val message = TextView(context).apply { text = "Введите адрес" }
        val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val scroll = android.widget.ScrollView(context).apply { addView(rows) }
        val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(field, LinearLayout.LayoutParams(0,-2,1f))
        header.addView(button("×") { closeSearch?.invoke() })
        content.addView(header)
        message.setTextColor(Color.WHITE)
        content.addView(message)
        content.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val keyboard = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        content.addView(keyboard)
        searchOverlay = content
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        var revision = 0
        var pending: java.util.concurrent.Future<*>? = null
        var alphabet = 0
        val density = resources.displayMetrics.density
        val keyHeight = (height * 0.105f).toInt().coerceIn((24*density).toInt(), (48*density).toInt())
        closeSearch = {
            revision++
            handler.removeCallbacksAndMessages(null)
            pending?.cancel(true)
            removeView(content)
            searchOverlay = null
            closeSearch = null
            panel.visibility = VISIBLE
            updateHudVisibility()
        }
        fun insert(value: String) {
            val from = field.selectionStart.coerceAtLeast(0)
            val to = field.selectionEnd.coerceAtLeast(0)
            field.text.replace(minOf(from,to), maxOf(from,to), value)
        }
        fun renderKeyboard() {
            keyboard.removeAllViews()
            val keys = when (alphabet) {
                1 -> listOf("QWERTYUIOP", "ASDFGHJKL", "ZXCVBNM")
                2 -> listOf("1234567890", "-/,.")
                else -> listOf("ЙЦУКЕНГШЩЗХ", "ФЫВАПРОЛДЖЭ", "ЯЧСМИТЬБЮЪЁ")
            }
            fun row(labels: List<String>, action: (String) -> Unit) {
                val line = LinearLayout(context)
                labels.forEach { label ->
                    line.addView(button(label) { action(label) }.apply { minWidth=0; minimumWidth=0; setPadding(0,0,0,0); minHeight=0; minimumHeight=0; textSize=12f }, LinearLayout.LayoutParams(0,keyHeight,1f))
                }
                keyboard.addView(line)
            }
            keys.forEach { row(it.map(Char::toString)) { key -> insert(key.lowercase(Locale.ROOT)) } }
            row(listOf("РУС","ENG","123","Пробел","⌫")) { key ->
                when (key) {
                    "РУС" -> { alphabet=0; renderKeyboard() }
                    "ENG" -> { alphabet=1; renderKeyboard() }
                    "123" -> { alphabet=2; renderKeyboard() }
                    "Пробел" -> insert(" ")
                    else -> { val a=field.selectionStart.coerceAtLeast(0); val b=field.selectionEnd.coerceAtLeast(0); if(a!=b) field.text.delete(minOf(a,b),maxOf(a,b)) else if(a>0) field.text.delete(a-1,a) }
                }
            }
        }
        renderKeyboard()
        field.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val ticket=++revision
                handler.removeCallbacksAndMessages(null)
                pending?.cancel(true)
                rows.removeAllViews()
                val query=s.toString().trim().lowercase(Locale.ROOT)
                if(query.length<2) { message.text="Введите минимум два символа"; return }
                message.text="Поиск…"
                handler.postDelayed({
                    val installed=region
                    val fix=gps?.takeIf(::fresh)
                    val terms=query.split(Regex("\\s+")).take(8)
                    val conditions=terms.joinToString(" AND ") { "instr(normalized, ?) > 0" }
                    pending=searchWorker.submit {
                    val localResults=if (installed == null) emptyList() else runCatching {
                        SQLiteDatabase.openDatabase(File(installed,"addresses.sqlite").path,null,SQLiteDatabase.OPEN_READONLY).use { db ->
                            db.rawQuery("SELECT label,lat,lon FROM addresses WHERE $conditions LIMIT 30",terms.toTypedArray()).use { cursor ->
                                buildList { while(cursor.moveToNext()) add(Address(cursor.getString(0),LatLng(cursor.getDouble(1),cursor.getDouble(2)))) }
                            }
                        }
                    }.getOrDefault(emptyList())
                    val networkAvailable = connected()
                    val remote: Result<List<Address>>? = if (networkAvailable) runCatching<List<Address>> {
                        val encoded = java.net.URLEncoder.encode(query, "UTF-8")
                        val bias = fix?.let { "&lat=${it.latitude}&lon=${it.longitude}" }.orEmpty()
                        val features = requestJson("https://photon.komoot.io/api/?q=$encoded&limit=15$bias").getJSONArray("features")
                        buildList<Address> {
                            for (i in 0 until features.length()) {
                                val feature = features.getJSONObject(i)
                                val properties = feature.getJSONObject("properties")
                                val coordinates = feature.getJSONObject("geometry").getJSONArray("coordinates")
                                val label = listOf("name", "street", "housenumber", "city", "country").map { properties.optString(it) }.filter { it.isNotBlank() }.distinct().joinToString(", ")
                                if (label.isNotBlank()) add(Address(label, LatLng(coordinates.getDouble(1), coordinates.getDouble(0))))
                            }
                        }
                    } else null
                    val results = (localResults + remote?.getOrDefault(emptyList()).orEmpty()).distinctBy { it.label.lowercase(Locale.ROOT) }.let { items -> fix?.let { location -> items.sortedBy { distance(LatLng(location.latitude,location.longitude),it.point) } } ?: items }.take(30)

                        post {
                            if(searchOverlay !== content || ticket!=revision) return@post
                            message.text=if(results.isNotEmpty()) "Найдено: ${results.size}" else if(remote?.isFailure==true) "Ошибка онлайн-поиска" else "Ничего не найдено"
                            results.forEach { address ->
                                rows.addView(button(address.label) { destination=address; cancel.isEnabled=true; closeSearch?.invoke(); calculate() })
                            }
                        }
                    }
                },350)
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        panel.visibility = GONE
        updateHudVisibility()
        val overlayWidth = if (width >= 640*density) (width*0.58).toInt() else width
        addView(content, LayoutParams(overlayWidth,-1,Gravity.START or Gravity.TOP))
        field.requestFocus()
    }

    private fun decodeShape(shape: String): List<LatLng> {
        var index = 0
        var latitude = 0L
        var longitude = 0L
        fun component(): Long {
            var value = 0L
            var shift = 0
            while (true) {
                require(index < shape.length && shift <= 30)
                val part = shape[index++].code - 63
                require(part in 0..63)
                value = value or ((part and 31).toLong() shl shift)
                if (part < 32) return if (value and 1L != 0L) (value shr 1).inv() else value shr 1
                shift += 5
            }
        }
        return buildList {
            while (index < shape.length) {
                latitude += component()
                longitude += component()
                add(LatLng(latitude / 1e6, longitude / 1e6))
            }
        }
    }

    private fun valhallaRoute(fix: Location, target: LatLng): NavigationRoute {
        val origin = JSONObject().put("lat",fix.latitude).put("lon",fix.longitude)
        if (fix.hasBearing() && fix.speed > 2f) origin.put("heading",fix.bearing.toDouble()).put("heading_tolerance",60)
        val payload = JSONObject().put("locations",JSONArray().put(origin)
            .put(JSONObject().put("lat",target.latitude).put("lon",target.longitude)))
            .put("costing","auto").put("units","kilometers").put("language","ru-RU")
        val encoded = java.net.URLEncoder.encode(payload.toString(),"UTF-8")
        val trip = requestJson("https://valhalla1.openstreetmap.de/route?json=$encoded").getJSONObject("trip")
        val legs = trip.getJSONArray("legs")
        val geometry = mutableListOf<LatLng>()
        val maneuvers = mutableListOf<Maneuver>()
        for (i in 0 until legs.length()) {
            val leg = legs.getJSONObject(i)
            val points = decodeShape(leg.getString("shape"))
            val offset = if (geometry.isEmpty()) 0 else geometry.size - 1
            geometry.addAll(if (geometry.isEmpty()) points else points.drop(1))
            val instructions = leg.optJSONArray("maneuvers") ?: continue
            for (j in 0 until instructions.length()) {
                val item = instructions.getJSONObject(j)
                val index = offset + item.getInt("begin_shape_index")
                if (index in geometry.indices) maneuvers.add(Maneuver(index,item.optString("instruction"),item.optInt("type")))
            }
        }
        val summary = trip.getJSONObject("summary")
        return NavigationRoute(geometry,maneuvers,summary.getDouble("time"),summary.getDouble("length")*1000)

    }

    private fun snappedPosition(fix: Location): LatLng {
        val point = LatLng(fix.latitude,fix.longitude)
        if (route.size < 2) return point
        val scale = kotlin.math.cos(Math.toRadians(point.latitude)).coerceAtLeast(0.01)
        var best = point
        var bestDistance = minOf(35.0, maxOf(12.0, fix.accuracy.toDouble()))
        for (i in maxOf(0,routeIndex-3)..minOf(route.lastIndex-1,routeIndex+20)) {
            val a = route[i]; val b = route[i+1]
            val x = (b.longitude-a.longitude)*scale; val y = b.latitude-a.latitude
            val length = x*x+y*y
            if (length == 0.0) continue
            val t = (((point.longitude-a.longitude)*scale*x+(point.latitude-a.latitude)*y)/length).coerceIn(0.0,1.0)
            val candidate = LatLng(a.latitude+t*(b.latitude-a.latitude),a.longitude+t*(b.longitude-a.longitude))
            val d = distance(point,candidate).toDouble()
            if (d < bestDistance) { bestDistance=d; best=candidate }
        }
        return best
    }

    private fun calculate() {
        val target=destination ?: return
        val fix=gps?.takeIf(::fresh) ?: run { status.text="Ожидание GPS"; return }
        val installed=region
        val ticket=++generation
        computing=true
        lastRebuild=SystemClock.elapsedRealtime()
        status.text="Построение маршрута…"
        worker.execute {
            val remote = if (connected()) runCatching { valhallaRoute(fix, target.point) }.getOrNull() else null
            val result = remote?.takeIf { it.points.size >= 2 } ?: run {
                val data = if (installed == null) null else runCatching {
                    NavigatorNative.route(File(installed,"graph.bin").path,fix.latitude,fix.longitude,target.point.latitude,target.point.longitude)
                }.getOrNull()
                NavigationRoute(data?.asList()?.chunked(2)?.filter { it.size==2 }?.map { LatLng(it[0],it[1]) }.orEmpty())
            }
            val points = result.points.takeIf { it.size >= 2 }.orEmpty()
            post {
                if(ticket!=generation || !isAttachedToWindow) return@post
                computing=false; navigationRoute=result; route=points; routeIndex=0; spoken=""
                drawRoute()
                updateHudVisibility()
                if(points.isEmpty()) status.text="Маршрут не найден"
                else { status.text="Маршрут: ${target.label}"; say("Маршрут построен"); gps?.let(::progress) }
            }
        }
    }

    private fun distance(a: LatLng,b: LatLng): Float {
        val result=FloatArray(1)
        Location.distanceBetween(a.latitude,a.longitude,b.latitude,b.longitude,result)
        return result[0]
    }

    private fun bearing(a: LatLng,b: LatLng): Float {
        val result=FloatArray(2)
        Location.distanceBetween(a.latitude,a.longitude,b.latitude,b.longitude,result)
        return result[1]
    }

    private fun segmentDistance(p: LatLng,a: LatLng,b: LatLng): Double {
        val scale=kotlin.math.cos(Math.toRadians(p.latitude))
        val x=(b.longitude-a.longitude)*scale; val y=b.latitude-a.latitude
        val dx=(p.longitude-a.longitude)*scale; val dy=p.latitude-a.latitude
        val t=if(x*x+y*y==0.0) 0.0 else ((dx*x+dy*y)/(x*x+y*y)).coerceIn(0.0,1.0)
        return kotlin.math.hypot(dx-x*t,dy-y*t)*111195
    }

    private fun progress(fix: Location) {
        if (route.isEmpty()) return
        val point=LatLng(fix.latitude,fix.longitude)
        if(distance(point,route.last())<35f) {
            val gap=destination?.let { distance(point,it.point) } ?: 0f
            stopRoute()
            val message=if(gap<=50f) "Вы прибыли" else "Конец маршрута. До адреса примерно ${gap.toInt()} м"
            say(message); status.text=message; return
        }
        if(route.size<2) { status.text="Вы рядом с точкой назначения"; return }
        val from=(routeIndex-2).coerceAtLeast(0)
        val to=(routeIndex+80).coerceAtMost(route.lastIndex-1)
        var best=Double.POSITIVE_INFINITY
        var nearest=routeIndex
        for(i in from..to) {
            val d=segmentDistance(point,route[i],route[i+1])
            if(d<best) { best=d; nearest=i }
        }
        if(best>maxOf(60.0,fix.accuracy.toDouble()*2) && SystemClock.elapsedRealtime()-lastRebuild>10000) {
            calculate(); return
        }
        routeIndex=maxOf(routeIndex,nearest)
        var remaining=distance(point,route[routeIndex+1]).toDouble()
        var nextTurn=-1
        var turnText=""
        var turnDistance=remaining
        for(i in routeIndex+1 until route.lastIndex) {
            val angle=((bearing(route[i],route[i+1])-bearing(route[i-1],route[i])+540)%360)-180
            if(nextTurn<0 && abs(angle)>45) {
                nextTurn=i; turnText=if(abs(angle)>150) "Развернитесь" else if(angle>0) "Поверните направо" else "Поверните налево"
                turnDistance=remaining
            }
            remaining+=distance(route[i],route[i+1])
        }
        val official = navigationRoute?.maneuvers?.firstOrNull { it.index > routeIndex }
        if (navigationRoute?.maneuvers?.isNotEmpty() == true) {
            nextTurn = official?.index ?: -1
            turnText = official?.instruction.orEmpty()
            turnDistance = distance(point,route[routeIndex+1]).toDouble()
            if (official != null) for (i in routeIndex+1 until official.index) turnDistance += distance(route[i],route[i+1])
        }
        val left=if(remaining>=1000) String.format(Locale.ROOT,"%.1f км",remaining/1000) else "${remaining.toInt()} м"
        maneuverArrow.text = when {
            nextTurn < 0 -> "↑"
            turnText.contains("Развернитесь") -> "↶"
            turnText.contains("направо") -> "↱"
            else -> "↰"
        }
        maneuverDistance.text = if(nextTurn>=0) if(turnDistance>=1000) String.format(Locale.ROOT,"%.1f км",turnDistance/1000) else "${turnDistance.toInt()} м" else left
        maneuverInstruction.text = if(nextTurn>=0) turnText else "Прямо"
        val estimate = navigationRoute?.let { result ->
            val seconds = result.seconds
            val meters = result.meters
            if (seconds != null && meters != null && meters > 0) {
                val minutes = kotlin.math.ceil(seconds * (remaining/meters).coerceIn(0.0,1.0)/60).toLong()
                val arrival = java.text.SimpleDateFormat("HH:mm",Locale.getDefault()).format(java.util.Date(System.currentTimeMillis()+minutes*60000))
                " · $minutes мин · $arrival"
            } else ""
        }.orEmpty()
        remainingValue.text = "Осталось $left$estimate"
        status.text=if(nextTurn>=0) "$turnText через ${turnDistance.toInt()} м · осталось $left" else "Прямо · осталось $left"
        if(nextTurn>=0 && turnDistance<180) {
            val phase=if(turnDistance<35) "now" else "soon"
            val key="$generation:$nextTurn:$phase"
            if(key!=spoken) { spoken=key; say(if(phase=="now") turnText else "Через ${(turnDistance/10).toInt()*10} метров. $turnText") }
        }
    }
    private fun say(text: String) {
        if(voiceReady) speaker?.speak(text,TextToSpeech.QUEUE_FLUSH,null,"carlink-navigation")
    }
    private fun stopRoute() {
        generation++; computing=false; destination=null; navigationRoute=null; route=emptyList(); cancel.isEnabled=false
        updateHudVisibility()
        speaker?.stop(); drawRoute(); status.text="CarLink Navigator · © OpenStreetMap contributors"
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(checkPackage)
        generation++; computing=false
        closeSearch?.invoke()
        worker.shutdownNow()
        searchWorker.shutdownNow()
        locationManager.removeUpdates(this)
        speaker?.stop(); speaker?.shutdown(); speaker=null; voiceReady=false
        mapView?.let { it.onPause(); it.onStop(); it.onDestroy(); removeView(it) }
        mapView=null; map=null
        super.onDetachedFromWindow()
    }
}
