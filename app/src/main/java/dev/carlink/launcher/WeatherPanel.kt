package dev.carlink.launcher

import android.app.ActivityOptions
import androidx.car.app.*
import androidx.car.app.constraints.IConstraintHost
import androidx.car.app.serialization.Bundleable
import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.navigation.model.TravelEstimate
import androidx.car.app.navigation.model.Trip
import androidx.car.app.navigation.model.PanModeDelegate
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.TemplateWrapper
import android.os.IBinder
import android.os.Parcel
import android.content.*
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadata
import android.media.Rating
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.BatteryManager
import android.view.*
import android.widget.*

internal class WeatherPanel(
    ctx: Context,
    private val scale: Float,
    private val onWeatherChanged: (Boolean, String, String) -> Unit
) : LinearLayout(ctx) {
    private val preferences = context.getSharedPreferences("weather", Context.MODE_PRIVATE)
    private val white = 0xfff1f7ff.toInt()
    private val muted = 0xffa3bbd8.toInt()
    private val blue = 0xff73baff.toInt()
    private val content = LinearLayout(context).apply { orientation = VERTICAL }
    @Volatile private var forecastAllowed = preferences.getBoolean("enabled", true)
    private var weatherJob: java.util.concurrent.Future<*>? = null
    private var loading = false
    @Volatile private var requestId = 0
    private var lastLoadedAt = 0L
    private var data: org.json.JSONObject? = null
    private var place = "По местоположению"
    private var status = ""
    private var expanded = false
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var running = false
    private var lastAttemptAt = -60_000L
    private var locationListener: android.location.LocationListener? = null
    private var locationTimeout: Runnable? = null
    private val requestLock = Any()
    private var activeConnection: java.net.HttpURLConnection? = null
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "enabled") applyPreference()
    }
    private val autoUpdate = object : Runnable {
        override fun run() {
            if (!running) return
            maybeRefresh()
            main.postDelayed(this, 30_000L)
        }
    }

    init {
        orientation = VERTICAL
        addView(ScrollView(context).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            addView(content, FrameLayout.LayoutParams(-1, -2))
        }, LayoutParams(-1, -1))
        render()
    }

    fun start() {
        if (running) return
        running = true
        preferences.registerOnSharedPreferenceChangeListener(preferenceListener)
        applyPreference()
        autoUpdate.run()
    }

    fun stop() {
        weatherJob?.cancel(true)
        weatherJob = null
        requestId++
        loading = false
        if (!running) return
        running = false
        preferences.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        main.removeCallbacks(autoUpdate)
        cancelWork()
    }

    fun onShown() = maybeRefresh()

    private fun maybeRefresh() {
        if (!running || !forecastAllowed || loading) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastAttemptAt < 60_000L) return
        if (data == null || status.isNotEmpty() || now - lastLoadedAt >= 900_000L) loadForecast()
    }

    private fun cancelWork() {
        synchronized(requestLock) {
            requestId++
            activeConnection?.disconnect()
            activeConnection = null
        }
        stopLocationRequest()
        loading = false
    }

    private fun applyPreference() {
        val allowed = preferences.getBoolean("enabled", true)
        if (forecastAllowed != allowed) {
            forecastAllowed = allowed
            if (!allowed) {
                cancelWork()
                data = null
                place = "По местоположению"
                status = ""
                expanded = false
                lastLoadedAt = 0L
            } else {
                lastAttemptAt = -60_000L
            }
        }
        render()
        maybeRefresh()
    }

    private fun px(value: Int) = (value * scale + 0.5f).toInt().coerceAtLeast(if (value == 0) 0 else 1)

    private fun text(value: String, size: Int, color: Int = white, bold: Boolean = false) = TextView(context).apply {
        text = value
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, size * scale)
        setTextColor(color)
        includeFontPadding = false
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun row() = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun column() = LinearLayout(context).apply { orientation = VERTICAL }

    private fun shape(top: Int, bottom: Int, stroke: Int, radius: Int) =
        GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(top, bottom)).apply {
            cornerRadius = px(radius).toFloat()
            setStroke(px(1), stroke)
        }

    private fun card() = column().apply {
        background = shape(0xff1a3457.toInt(), 0xff0a192e.toInt(), 0xff385477.toInt(), 14)
        setPadding(px(8), px(8), px(8), px(8))
    }

    private fun action(icon: String, title: String, callback: () -> Unit) =
        ImageButton(context).apply {
            contentDescription = title
            setImageDrawable(Lucide(icon, px(30)))
            setColorFilter(white)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(px(12), px(12), px(12), px(12))
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x33ffffff),
                GradientDrawable().apply {
                    setColor(0xff273542.toInt())
                    cornerRadius = px(15).toFloat()
                }, null
            )
            isFocusable = true
            setOnClickListener { callback() }
        }

    private fun render() {
        content.removeAllViews()
        content.setPadding(0, 0, 0, 0)
        val root = column().apply {
            background = shape(0xff183c68.toInt(), 0xff09182c.toInt(), 0xff548bca.toInt(), 20)
            setPadding(px(12), px(12), px(12), px(10))
        }
        content.addView(root, LayoutParams(-1, -2, 1f))
        val heading = row()
        root.addView(heading, LayoutParams(-1, -2))
        val titles = column()
        titles.addView(text(if (forecastAllowed && data != null) place else "Погода", 24, white, true))
        val json = data
        val current = json?.optJSONObject("current")
        onWeatherChanged(forecastAllowed, degrees(current?.optDouble("temperature_2m") ?: Double.NaN), weatherIcon(current?.optInt("weather_code", -1) ?: -1, current?.optInt("is_day", 1) != 0))
        val subtitle = when {
            loading -> "Обновление…"
            status.isNotEmpty() -> status
            current != null -> "Данные на " + current.optString("time").takeLast(5)
            forecastAllowed -> "Нет данных"
            else -> "Прогноз отключён"
        }
        titles.addView(text(subtitle, 13, muted).apply { setPadding(0, px(4), 0, 0) })
        heading.addView(titles, LayoutParams(0, -2, 1f))
        if (forecastAllowed) {
            heading.addView(action("refresh-cw", "Обновить погоду") { loadForecast() }.apply {
                isEnabled = !loading
                alpha = if (loading) 0.55f else 1f
            }, LayoutParams(px(56), px(56)))
        }
        if (!forecastAllowed || current == null) {
            val empty = column().apply {
                gravity = Gravity.CENTER
                setPadding(px(14), px(35), px(14), px(35))
                addView(WeatherSymbol(context, 2, true), LayoutParams(px(112), px(82)))
                addView(text(if (!forecastAllowed) "Погода по местоположению" else if (loading) "Получаем прогноз" else "Прогноз недоступен", 22, white, true).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, px(12), 0, px(8))
                })
                if (!forecastAllowed) {
                    addView(text("Погода отключена в настройках", 15, muted).apply { gravity = Gravity.CENTER })
                } else if (loading) {
                    addView(ProgressBar(context), LayoutParams(px(28), px(28)).apply { topMargin = px(8) })
                }
            }
            root.addView(empty, LayoutParams(-1, -2, 1f))
            return
        }

        val forecastData = requireNotNull(json)
        val hourly = forecastData.optJSONObject("hourly") ?: org.json.JSONObject()
        val daily = forecastData.optJSONObject("daily") ?: org.json.JSONObject()
        val times = hourly.optJSONArray("time")
        val hour = current.optString("time").take(13)
        val index = (0 until (times?.length() ?: 0)).firstOrNull { times?.optString(it)?.take(13) == hour } ?: 0

        fun hourlyValue(key: String) = valueAt(hourly, key, index)
        val hero = row()
        root.addView(hero, LayoutParams(-1, -2, 1f).apply { topMargin = px(8); bottomMargin = px(12) })
        hero.addView(WeatherSymbol(context, current.optInt("weather_code", -1), current.optInt("is_day", 1) == 1), LayoutParams(0, px(148), 1.05f))
        val temperatures = column().apply { gravity = Gravity.CENTER_VERTICAL }
        temperatures.addView(text(degrees(current.optDouble("temperature_2m")), 74, white, true))
        temperatures.addView(text(description(current.optInt("weather_code", -1)), 20, white, true))
        temperatures.addView(text("Ощущается как " + degrees(current.optDouble("apparent_temperature")), 16, muted).apply { setPadding(0, px(5), 0, 0) })
        val low = valueAt(daily, "temperature_2m_min", 0)
        val high = valueAt(daily, "temperature_2m_max", 0)
        temperatures.addView(text("Макс. " + degrees(high) + "   Мин. " + degrees(low), 13, muted).apply { setPadding(0, px(6), 0, 0) })
        hero.addView(temperatures, LayoutParams(0, -2, 1.4f))
        hero.addView(View(context).apply { setBackgroundColor(0xff436182.toInt()) }, LayoutParams(px(1), px(126)).apply { marginStart = px(8); marginEnd = px(12) })
        val metrics = column()
        metric(metrics, "Ветер", speed(current.optDouble("wind_speed_10m")) + " " + direction(current.optDouble("wind_direction_10m")))
        metric(metrics, "Влажность", number(current.optDouble("relative_humidity_2m"), " %"))
        metric(metrics, "Давление", number(current.optDouble("pressure_msl") * 0.750061683, " мм рт. ст."))
        metric(metrics, "Осадки", number(hourlyValue("precipitation_probability"), " %"))
        hero.addView(metrics, LayoutParams(0, -2, 1.6f))

        val forecast = row().apply { gravity = Gravity.TOP }
        root.addView(forecast, LayoutParams(-1, -2))
        val hoursCard = card()
        hoursCard.addView(text("По часам", 13, muted, true).apply { setPadding(px(4), 0, 0, px(6)) })
        val hours = row()
        hours.addView(forecastCell("Сейчас", current.optInt("weather_code", -1), current.optInt("is_day", 1) == 1, degrees(current.optDouble("temperature_2m")), true), LayoutParams(px(64), -2))
        for (i in index + 1 until minOf((times?.length() ?: 0), index + 24)) {
            hours.addView(forecastCell(times?.optString(i)?.takeLast(5).orEmpty(), valueAt(hourly, "weather_code", i).takeIf { it.isFinite() }?.toInt() ?: -1, valueAt(hourly, "is_day", i) != 0.0, degrees(valueAt(hourly, "temperature_2m", i))), LayoutParams(px(64), -2))
        }
        hoursCard.addView(horizontalScroll(hours), LayoutParams(-1, -2))
        forecast.addView(hoursCard, LayoutParams(0, -2, 1.42f).apply { marginEnd = px(8) })
        val daysCard = card()
        daysCard.addView(text("На неделю", 13, muted, true).apply { setPadding(px(4), 0, 0, px(6)) })
        val days = row()
        val dates = daily.optJSONArray("time")
        for (i in 0 until (dates?.length() ?: 0)) {
            val date = dates?.optString(i).orEmpty()
            val title = if (i == 0) "Сегодня" else runCatching {
                java.time.LocalDate.parse(date).format(java.time.format.DateTimeFormatter.ofPattern("EEE, d MMM", java.util.Locale("ru")))
            }.getOrDefault(date)
            days.addView(forecastCell(title, valueAt(daily, "weather_code", i).takeIf { it.isFinite() }?.toInt() ?: -1, true,
                degrees(valueAt(daily, "temperature_2m_max", i)) + " / " + degrees(valueAt(daily, "temperature_2m_min", i))), LayoutParams(px(103), -2))
        }
        daysCard.addView(horizontalScroll(days), LayoutParams(-1, -2))
        forecast.addView(daysCard, LayoutParams(0, -2, 1f))
        val bottom = row()
        bottom.addView(text("Open-Meteo", 12, muted), LayoutParams(0, -2, 1f))
        bottom.addView(text(if (expanded) "Свернуть" else "Подробнее", 15, muted).apply { setOnClickListener { expanded = !expanded; render() } }, LayoutParams(-2, -2))
        bottom.addView(action(if (expanded) "chevron-up" else "chevron-down", if (expanded) "Свернуть подробности" else "Подробнее") { expanded = !expanded; render() }, LayoutParams(px(56), px(56)).apply { marginStart = px(8) })
        root.addView(bottom, LayoutParams(-1, -2).apply { topMargin = px(8) })

        if (expanded) {
            val detail = card()
            detail.addView(text("Условия и дополнительные показатели", 19, white, true).apply { setPadding(px(8), px(6), px(8), px(8)) })
            val metricsList = listOf(
                "Порывы ветра" to speed(current.optDouble("wind_gusts_10m")),
                "Видимость" to number(hourlyValue("visibility") / 1000, " км", 1),
                "Облачность" to number(current.optDouble("cloud_cover"), " %"),
                "Низкие / средние / высокие облака" to listOf("cloud_cover_low", "cloud_cover_mid", "cloud_cover_high").joinToString(" / ") { number(hourlyValue(it), "%") },
                "Точка росы" to degrees(hourlyValue("dew_point_2m")),
                "Температура влажного термометра" to degrees(hourlyValue("wet_bulb_temperature_2m")),
                "Давление на поверхности" to number(current.optDouble("surface_pressure") * 0.750061683, " мм рт. ст."),
                "Глубина снега" to number(hourlyValue("snow_depth") * 100, " см", 1),
                "Дождь за текущий интервал" to number(current.optDouble("rain"), " мм", 1),
                "Ливни за текущий интервал" to number(current.optDouble("showers"), " мм", 1),
                "Снег за текущий интервал" to number(current.optDouble("snowfall"), " см", 1),
                "Все осадки за текущий интервал" to number(current.optDouble("precipitation"), " мм", 1),
                "Ультрафиолетовый индекс" to number(hourlyValue("uv_index"), "", 1),
                "Ультрафиолет при ясном небе" to number(hourlyValue("uv_index_clear_sky"), "", 1),
                "Высота нулевой изотермы" to number(hourlyValue("freezing_level_height"), " м"),
                "Температура поверхности земли" to degrees(hourlyValue("soil_temperature_0cm")),
                "Восход" to timeAt(daily, "sunrise", 0),
                "Закат" to timeAt(daily, "sunset", 0),
                "Световой день" to duration(valueAt(daily, "daylight_duration", 0)),
                "Солнечные часы сегодня" to duration(valueAt(daily, "sunshine_duration", 0)),
                "Осадки сегодня" to number(valueAt(daily, "precipitation_sum", 0), " мм", 1),
                "Снег сегодня" to number(valueAt(daily, "snowfall_sum", 0), " см", 1),
                "Дождь сегодня" to number(valueAt(daily, "rain_sum", 0), " мм", 1),
                "Ливни сегодня" to number(valueAt(daily, "showers_sum", 0), " мм", 1),
                "Продолжительность осадков сегодня" to number(valueAt(daily, "precipitation_hours", 0), " ч", 1),
                "Вероятность осадков сегодня" to number(valueAt(daily, "precipitation_probability_max", 0), " %"),
                "Максимальный ветер сегодня" to speed(valueAt(daily, "wind_speed_10m_max", 0)),
                "Максимальные порывы сегодня" to speed(valueAt(daily, "wind_gusts_10m_max", 0)),
                "Преобладающий ветер сегодня" to direction(valueAt(daily, "wind_direction_10m_dominant", 0)),
                "Максимальный ультрафиолет сегодня" to number(valueAt(daily, "uv_index_max", 0), "", 1),
                "Ультрафиолет при ясном небе сегодня" to number(valueAt(daily, "uv_index_clear_sky_max", 0), "", 1),
                "Макс. ощущаемая температура" to degrees(valueAt(daily, "apparent_temperature_max", 0)),
                "Мин. ощущаемая температура" to degrees(valueAt(daily, "apparent_temperature_min", 0)),
                "Солнечное излучение" to number(valueAt(daily, "shortwave_radiation_sum", 0), " МДж/м²", 1),
                "Высота местности" to number(forecastData.optDouble("elevation"), " м")
            )
            metricsList.chunked(2).forEach { pair ->
                val line = row()
                pair.forEach { (name, value) ->
                    val tile = column().apply {
                        setPadding(px(9), px(9), px(9), px(9))
                        addView(text(name, 13, muted))
                        addView(text(value, 20, white, true).apply { setPadding(0, px(3), 0, 0) })
                    }
                    line.addView(tile, LayoutParams(0, -2, 1f))
                }
                if (pair.size == 1) line.addView(View(context), LayoutParams(0, 1, 1f))
                detail.addView(line, LayoutParams(-1, -2))
            }
            root.addView(detail, LayoutParams(-1, -2).apply { topMargin = px(10) })
        }
    }

    private fun metric(parent: LinearLayout, title: String, value: String) {
        val line = row().apply { setPadding(0, px(7), 0, px(7)) }
        line.addView(ImageView(context).apply {
            setImageDrawable(Lucide(when(title) {
                "Ветер" -> "wind"
                "Влажность" -> "droplet"
                "Давление" -> "gauge"
                else -> "umbrella"
            }, px(24)))
            setColorFilter(white)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, LayoutParams(px(24), px(24)).apply { marginEnd = px(8) })
        line.addView(text(title, 15, muted), LayoutParams(0, -2, 1f))
        line.addView(text(value.trim(), 17, white, true).apply { gravity = Gravity.END }, LayoutParams(-2, -2))
        parent.addView(line, LayoutParams(-1, -2))
    }

    private fun horizontalScroll(child: View) = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(child, FrameLayout.LayoutParams(-2, -2))
    }

    private fun forecastCell(title: String, code: Int, day: Boolean, temperature: String, active: Boolean = false) =
        column().apply {
            gravity = Gravity.CENTER
            setPadding(px(3), px(8), px(3), px(8))
            if (active) background = shape(0xff1c64d6.toInt(), 0xff103d79.toInt(), 0xff559bff.toInt(), 10)
            addView(text(title, 13, white).apply { gravity = Gravity.CENTER; maxLines = 1 }, LayoutParams(-1, -2))
            addView(WeatherSymbol(context, code, day), LayoutParams(px(49), px(43)).apply { topMargin = px(4) })
            addView(text(temperature, 19, white, true).apply { gravity = Gravity.CENTER; maxLines = 1 }, LayoutParams(-1, -2))
            contentDescription = title + ", " + description(code) + ", " + temperature
        }

    private fun valueAt(json: org.json.JSONObject, key: String, index: Int): Double =
        json.optJSONArray(key)?.optDouble(index, Double.NaN) ?: Double.NaN

    private fun timeAt(json: org.json.JSONObject, key: String, index: Int): String =
        json.optJSONArray(key)?.optString(index)?.takeIf { it.contains('T') }?.takeLast(5) ?: "—"

    private fun number(value: Double, unit: String, precision: Int = 0): String =
        if (value.isFinite()) String.format(java.util.Locale("ru"), "%." + precision + "f", value) + unit else "—"

    private fun degrees(value: Double) = number(value, "°").replace('-', '−')
    private fun speed(value: Double) = number(value, " м/с", 1)

    private fun duration(seconds: Double): String {
        if (!seconds.isFinite() || seconds < 0) return "—"
        val minutes = (seconds / 60).toInt()
        return (minutes / 60).toString() + " ч " + (minutes % 60) + " мин"
    }

    private fun direction(value: Double): String {
        if (!value.isFinite()) return ""
        val directions = listOf("С", "СВ", "В", "ЮВ", "Ю", "ЮЗ", "З", "СЗ")
        return directions[((value + 22.5) / 45).toInt().mod(8)]
    }

    private fun stopLocationRequest() {
        locationTimeout?.let(main::removeCallbacks)
        locationTimeout = null
        locationListener?.let { listener ->
            runCatching { context.getSystemService(android.location.LocationManager::class.java).removeUpdates(listener) }
        }
        locationListener = null
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun requestLocation(manager: android.location.LocationManager) {
        val fine = context.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val coarse = context.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) {
            status = "Нет доступа к геолокации"
            render()
            return
        }
        val providers = if (fine) listOf(android.location.LocationManager.NETWORK_PROVIDER, android.location.LocationManager.GPS_PROVIDER)
            else listOf(android.location.LocationManager.NETWORK_PROVIDER)
        val listener = object : android.location.LocationListener {
            override fun onLocationChanged(location: android.location.Location) {
                if (locationListener !== this || !running || !forecastAllowed) return
                stopLocationRequest()
                loading = false
                loadForecast(location)
            }
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
            override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
        }
        locationListener = listener
        loading = true
        status = ""
        var registered = false
        for (provider in providers) runCatching {
            if (manager.isProviderEnabled(provider)) {
                manager.requestLocationUpdates(provider, 1000L, 0f, listener, main.looper)
                registered = true
            }
        }
        if (!registered) {
            stopLocationRequest()
            loading = false
            status = "Включите геолокацию"
        } else {
            val timeout = Runnable {
                if (locationListener !== listener) return@Runnable
                stopLocationRequest()
                loading = false
                status = "Ожидаем местоположение"
                render()
            }
            locationTimeout = timeout
            main.postDelayed(timeout, 20_000L)
        }
        render()
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun loadForecast(freshPoint: android.location.Location? = null) {
        if (!running || !forecastAllowed || loading) return
        lastAttemptAt = android.os.SystemClock.elapsedRealtime()
        val manager = context.getSystemService(android.location.LocationManager::class.java)
        val point = freshPoint ?: runCatching {
            manager.getProviders(true).mapNotNull { provider ->
                runCatching { manager.getLastKnownLocation(provider) }.getOrNull()
            }.maxByOrNull { it.elapsedRealtimeNanos }
        }.getOrNull()
        if (point == null || android.os.SystemClock.elapsedRealtimeNanos() - point.elapsedRealtimeNanos > 900_000_000_000L) {
            requestLocation(manager)
            return
        }
        val latitude = String.format(java.util.Locale.US, "%.2f", point.latitude)
        val longitude = String.format(java.util.Locale.US, "%.2f", point.longitude)
        val serial = ++requestId
        loading = true
        status = ""
        render()
        weatherJob?.cancel(true)
        weatherJob = LauncherWorkers.submit {
            val result = runCatching {
                val current = "temperature_2m,relative_humidity_2m,apparent_temperature,is_day,precipitation,rain,showers,snowfall,weather_code,cloud_cover,pressure_msl,surface_pressure,wind_speed_10m,wind_direction_10m,wind_gusts_10m"
                val hourly = "temperature_2m,dew_point_2m,precipitation_probability,snow_depth,weather_code,cloud_cover_low,cloud_cover_mid,cloud_cover_high,visibility,uv_index,uv_index_clear_sky,is_day,wet_bulb_temperature_2m,freezing_level_height,soil_temperature_0cm"
                val daily = "weather_code,temperature_2m_max,temperature_2m_min,apparent_temperature_max,apparent_temperature_min,sunrise,sunset,daylight_duration,sunshine_duration,uv_index_max,uv_index_clear_sky_max,precipitation_sum,rain_sum,showers_sum,snowfall_sum,precipitation_hours,precipitation_probability_max,wind_speed_10m_max,wind_gusts_10m_max,wind_direction_10m_dominant,shortwave_radiation_sum"
                val url = java.net.URL("https://api.open-meteo.com/v1/forecast?latitude=" + latitude + "&longitude=" + longitude + "&current=" + current + "&hourly=" + hourly + "&daily=" + daily + "&wind_speed_unit=ms&forecast_days=7&timezone=auto")
                val connection = url.openConnection() as java.net.HttpURLConnection
                try {
                    synchronized(requestLock) {
                        check(serial == requestId && forecastAllowed)
                        activeConnection = connection
                    }
                    connection.connectTimeout = 6000
                    connection.readTimeout = 8000
                    check(serial == requestId && forecastAllowed)
                    check(connection.responseCode == 200)
                    org.json.JSONObject(connection.inputStream.bufferedReader().use { it.readText() }).apply {
                        check(optJSONObject("current") != null)
                    }
                } finally {
                    connection.disconnect()
                    synchronized(requestLock) {
                        if (activeConnection === connection) activeConnection = null
                    }
                }
            }
            main.post {
                if (serial != requestId || !forecastAllowed || !running) return@post
                loading = false
                result.onSuccess {
                    data = it
                    lastLoadedAt = android.os.SystemClock.elapsedRealtime()
                    status = ""
                    place = "По местоположению"
                }.onFailure {
                    status = if (data == null) "Не удалось получить прогноз. Проверьте интернет." else "Нет связи · показаны предыдущие данные"
                }
                render()
            }
            if (result.isSuccess && serial == requestId && android.location.Geocoder.isPresent()) {
                @Suppress("DEPRECATION")
                val city = runCatching {
                    android.location.Geocoder(context, java.util.Locale("ru"))
                        .getFromLocation(latitude.toDouble(), longitude.toDouble(), 1)
                        ?.firstOrNull()?.let { it.locality ?: it.subAdminArea ?: it.adminArea }
                }.getOrNull()
                if (!city.isNullOrBlank()) main.post {
                    if (serial == requestId && forecastAllowed && running) { place = city; render() }
                }
            }
        } ?: run { loading = false; status = "Повторите позже"; render(); null }
    }

    private fun description(code: Int): String = when (code) {
        0 -> "Ясно"
        1 -> "Преимущественно ясно"
        2 -> "Облачно с прояснениями"
        3 -> "Пасмурно"
        45, 48 -> "Туман"
        51, 53, 55 -> "Морось"
        56, 57 -> "Ледяная морось"
        61, 63, 65 -> "Дождь"
        66, 67 -> "Ледяной дождь"
        71, 73, 75, 77 -> "Снег"
        80, 81, 82 -> "Ливни"
        85, 86 -> "Снегопад"
        95 -> "Гроза"
        96, 99 -> "Гроза с градом"
        else -> "Нет данных"
    }
}

internal fun weatherIcon(code: Int, day: Boolean): String = when(code) {
    0 -> if(day) "sun" else "moon"
    1, 2 -> if(day) "cloud-sun" else "cloud-moon"
    3 -> "cloud"
    45, 48 -> "cloud-fog"
    51, 53, 55, 56, 57 -> "cloud-drizzle"
    61, 63, 65, 66, 67, 80, 81, 82 -> "cloud-rain"
    71, 73, 75, 77, 85, 86 -> "cloud-snow"
    95, 96, 99 -> "cloud-lightning"
    else -> "cloud-off"
}

internal class WeatherSymbol(context: Context, code: Int, day: Boolean) : ImageView(context) {
    init {
        scaleType = ScaleType.FIT_CENTER
        setImageDrawable(Lucide(weatherIcon(code, day), 24))
        setColorFilter(0xffd5ecff.toInt())
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
}
