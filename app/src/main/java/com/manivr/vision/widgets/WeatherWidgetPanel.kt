package com.manivr.vision.widgets

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.manivr.vision.engine.SpatialPanel
import com.manivr.vision.engine.SpatialRenderer
import com.manivr.vision.ui.SpatialUiStyle
import com.manivr.vision.ui.VirtualPanelHost
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class WeatherWidgetPanel(
    private val context: Context,
    private val renderer: SpatialRenderer,
    private val onRequestLocationPermission: () -> Unit,
    private val onLayoutChanged: () -> Unit
) {
    val panel = SpatialPanel(
        id = PANEL_ID,
        yawDeg = 22f,
        pitchDeg = 16f,
        distanceM = 2.2f,
        widthM = 1.18f,
        heightM = 0.64f,
        curvatureDeg = 10f,
        visible = false,
        isTransparent = true
    )

    val host: VirtualPanelHost
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "WeatherIO") }

    private var allowLocationBtn: Button? = null
    private var cityTv: TextView? = null
    private var tempTv: TextView? = null
    private var detailsTv: TextView? = null
    private var statusTv: TextView? = null
    private var forecastRow: LinearLayout? = null

    private val refreshTicker = object : Runnable {
        override fun run() {
            if (panel.visible) {
                refreshWeather()
            }
            mainHandler.postDelayed(this, REFRESH_INTERVAL_MS)
        }
    }

    init {
        renderer.addSecondaryPanel(panel)
        host = VirtualPanelHost(
            appContext = context,
            panel = panel,
            virtualWidth = 760,
            virtualHeight = 420,
            densityDpi = 200,
            transparentBackground = true
        ) { ctx, _ -> buildView(ctx) }
    }

    fun attachIfReady() {
        if (panel.surface != null) {
            host.attach()
        }
        mainHandler.removeCallbacks(refreshTicker)
        mainHandler.post(refreshTicker)
    }

    fun toggleVisibility(): Boolean {
        panel.visible = !panel.visible
        if (panel.visible) {
            attachIfReady()
            refreshWeather()
        }
        onLayoutChanged()
        return panel.visible
    }

    fun show() {
        panel.visible = true
        attachIfReady()
        refreshWeather()
        onLayoutChanged()
    }

    fun onPermissionResult() {
        if (panel.visible) {
            refreshWeather()
        }
    }

    fun release() {
        mainHandler.removeCallbacks(refreshTicker)
        ioExecutor.shutdown()
        host.release()
    }

    private fun buildView(ctx: Context): View {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = SpatialUiStyle.glassPanelDrawable(
                fillColor = Color.argb(228, 12, 18, 32),
                strokeColor = Color.argb(145, 94, 224, 255),
                radiusPx = 24f
            )
            setPadding(18, 12, 18, 14)
        }

        val topBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val cTv = TextView(ctx).apply {
            text = "Weather"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(94, 224, 255))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        cityTv = cTv
        topBar.addView(cTv)
        topBar.addView(SpatialUiStyle.pillButton(ctx, "↻") { refreshWeather() })
        topBar.addView(SpatialUiStyle.pillButton(ctx, "−") {
            panel.resizeBy(0.88f)
            onLayoutChanged()
        })
        topBar.addView(SpatialUiStyle.pillButton(ctx, "+") {
            panel.resizeBy(1.14f)
            onLayoutChanged()
        })
        topBar.addView(SpatialUiStyle.pillButton(ctx, "✕") {
            panel.visible = false
            onLayoutChanged()
        })
        root.addView(topBar)

        val permBtn = SpatialUiStyle.pillButton(ctx, "Allow Location", accent = true) {
            onRequestLocationPermission()
        }.apply {
            visibility = View.GONE
        }
        allowLocationBtn = permBtn
        root.addView(permBtn)

        val tTv = TextView(ctx).apply {
            text = "--°C"
            textSize = 36f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(0, 4, 0, 2)
        }
        tempTv = tTv
        root.addView(tTv)

        val dTv = TextView(ctx).apply {
            text = "Waiting for location..."
            textSize = 14f
            setTextColor(Color.rgb(205, 224, 245))
            setPadding(0, 2, 0, 8)
        }
        detailsTv = dTv
        root.addView(dTv)

        val fRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 6, 0, 4)
        }
        forecastRow = fRow
        root.addView(fRow)

        val sTv = TextView(ctx).apply {
            text = ""
            textSize = 11f
            setTextColor(Color.rgb(150, 180, 210))
        }
        statusTv = sTv
        root.addView(sTv)

        loadCachedOfflineWeather()
        return root
    }

    private fun hasLocationPermission(): Boolean {
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        return coarse || fine
    }

    @SuppressLint("MissingPermission")
    fun refreshWeather() {
        if (!hasLocationPermission()) {
            mainHandler.post {
                allowLocationBtn?.visibility = View.VISIBLE
                cityTv?.text = "Location Required"
                detailsTv?.text = "Grant location permission to fetch local Open-Meteo weather."
                statusTv?.text = "No hardcoded city • Tap Allow Location"
            }
            return
        }

        mainHandler.post {
            allowLocationBtn?.visibility = View.GONE
            statusTv?.text = "Updating..."
        }

        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        if (lm == null) {
            showOfflineOrError("Location service unavailable")
            return
        }

        val bestLast = listOf(
            LocationManager.NETWORK_PROVIDER,
            LocationManager.GPS_PROVIDER,
            LocationManager.PASSIVE_PROVIDER
        ).mapNotNull { provider ->
            runCatching { lm.getLastKnownLocation(provider) }.getOrNull()
        }.maxByOrNull { it.time }

        if (bestLast != null) {
            fetchWeatherForLocation(bestLast.latitude, bestLast.longitude)
            return
        }

        val provider = when {
            lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            else -> null
        }
        if (provider == null) {
            showOfflineOrError("Enable Location/GPS on device")
            return
        }

        val listener = object : LocationListener {
            override fun onLocationChanged(loc: Location) {
                lm.removeUpdates(this)
                fetchWeatherForLocation(loc.latitude, loc.longitude)
            }
            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(p: String?, s: Int, b: Bundle?) = Unit
            override fun onProviderDisabled(p: String) = Unit
            override fun onProviderEnabled(p: String) = Unit
        }
        runCatching {
            lm.requestSingleUpdate(provider, listener, Looper.getMainLooper())
        }.onFailure {
            showOfflineOrError("Unable to acquire location fix")
        }
    }

    private fun fetchWeatherForLocation(lat: Double, lon: Double) {
        ioExecutor.execute {
            val cityName = reverseGeocodeCity(lat, lon)
            val urlStr = "https://api.open-meteo.com/v1/forecast" +
                "?latitude=${"%.4f".format(Locale.US, lat)}" +
                "&longitude=${"%.4f".format(Locale.US, lon)}" +
                "&current=temperature_2m,relative_humidity_2m,weather_code,wind_speed_10m" +
                "&hourly=temperature_2m,weather_code" +
                "&daily=temperature_2m_max,temperature_2m_min" +
                "&timezone=auto&forecast_days=2"

            try {
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 7000
                    readTimeout = 7000
                    requestMethod = "GET"
                }
                val code = conn.responseCode
                if (code !in 200..299) {
                    throw IllegalStateException("HTTP $code")
                }
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()

                prefs.edit()
                    .putString(KEY_CACHED_JSON, body)
                    .putString(KEY_CACHED_CITY, cityName)
                    .putLong(KEY_CACHED_TIME, System.currentTimeMillis())
                    .apply()

                parseAndDisplay(body, cityName, offline = false)
            } catch (_: Exception) {
                showOfflineOrError("Offline • showing cached forecast")
            }
        }
    }

    private fun reverseGeocodeCity(lat: Double, lon: Double): String {
        val fallback = "${"%.2f".format(Locale.US, lat)}, ${"%.2f".format(Locale.US, lon)}"
        if (!Geocoder.isPresent()) return fallback
        return try {
            val geocoder = Geocoder(context, Locale.getDefault())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                var resultName: String? = null
                val latch = java.util.concurrent.CountDownLatch(1)
                geocoder.getFromLocation(lat, lon, 1) { addrs ->
                    val a = addrs.firstOrNull()
                    resultName = a?.locality ?: a?.subAdminArea ?: a?.adminArea
                    latch.countDown()
                }
                latch.await(2500L, java.util.concurrent.TimeUnit.MILLISECONDS)
                resultName ?: fallback
            } else {
                @Suppress("DEPRECATION")
                val addrs = geocoder.getFromLocation(lat, lon, 1)
                val a = addrs?.firstOrNull()
                a?.locality ?: a?.subAdminArea ?: a?.adminArea ?: fallback
            }
        } catch (_: Exception) {
            fallback
        }
    }

    private fun parseAndDisplay(jsonRaw: String, cityName: String, offline: Boolean) {
        val root = JSONObject(jsonRaw)
        val current = root.getJSONObject("current")
        val temp = current.getDouble("temperature_2m").roundToInt()
        val humidity = current.getInt("relative_humidity_2m")
        val wind = current.getDouble("wind_speed_10m").roundToInt()
        val wmoCode = current.getInt("weather_code")
        val currentTimeIso = current.optString("time", "")

        val daily = root.getJSONObject("daily")
        val hi = daily.getJSONArray("temperature_2m_max").getDouble(0).roundToInt()
        val lo = daily.getJSONArray("temperature_2m_min").getDouble(0).roundToInt()

        val hourly = root.getJSONObject("hourly")
        val times = hourly.getJSONArray("time")
        val temps = hourly.getJSONArray("temperature_2m")
        val codes = hourly.getJSONArray("weather_code")

        var startIdx = 0
        val currentHourPrefix = currentTimeIso.take(13)
        for (i in 0 until times.length()) {
            if (times.getString(i).startsWith(currentHourPrefix)) {
                startIdx = i + 1
                break
            }
        }

        val strip = ArrayList<Triple<String, String, Int>>()
        for (k in 0 until 5) {
            val idx = startIdx + k
            if (idx < times.length()) {
                val tStr = times.getString(idx).substringAfter("T").take(5)
                val hTemp = temps.getDouble(idx).roundToInt()
                val hCode = codes.getInt(idx)
                strip.add(Triple(tStr, wmoIcon(hCode), hTemp))
            }
        }

        val (icon, cond) = wmoIcon(wmoCode) to wmoLabel(wmoCode)
        mainHandler.post {
            cityTv?.text = cityName
            tempTv?.text = "$icon $temp°C  •  $cond"
            detailsTv?.text = "H: $hi°  L: $lo°   •   💧 $humidity%   •   💨 $wind km/h"
            statusTv?.text = if (offline) "Offline (Cached Open-Meteo)" else "Live Open-Meteo • 15m auto-refresh"
            val row = forecastRow
            if (row != null) {
                row.removeAllViews()
                val ctx = row.context
                for ((hr, ic, ht) in strip) {
                    val cell = LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER
                        background = SpatialUiStyle.glassPanelDrawable(
                            fillColor = Color.argb(170, 24, 34, 56),
                            strokeColor = Color.argb(80, 94, 224, 255),
                            radiusPx = 14f
                        )
                        setPadding(12, 8, 12, 8)
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                            .apply { setMargins(4, 0, 4, 0) }
                    }
                    cell.addView(TextView(ctx).apply {
                        text = hr
                        textSize = 11f
                        setTextColor(Color.rgb(175, 200, 230))
                        gravity = Gravity.CENTER
                    })
                    cell.addView(TextView(ctx).apply {
                        text = ic
                        textSize = 20f
                        gravity = Gravity.CENTER
                    })
                    cell.addView(TextView(ctx).apply {
                        text = "$ht°"
                        textSize = 14f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(Color.WHITE)
                        gravity = Gravity.CENTER
                    })
                    row.addView(cell)
                }
            }
        }
    }

    private fun loadCachedOfflineWeather() {
        val cached = prefs.getString(KEY_CACHED_JSON, null) ?: return
        val city = prefs.getString(KEY_CACHED_CITY, "Saved Location") ?: "Saved Location"
        runCatching { parseAndDisplay(cached, city, offline = true) }
    }

    private fun showOfflineOrError(msg: String) {
        val cached = prefs.getString(KEY_CACHED_JSON, null)
        val city = prefs.getString(KEY_CACHED_CITY, "Saved Location") ?: "Saved Location"
        if (cached != null) {
            runCatching {
                parseAndDisplay(cached, city, offline = true)
                mainHandler.post { statusTv?.text = msg }
                return
            }
        }
        mainHandler.post {
            statusTv?.text = msg
        }
    }

    private fun wmoIcon(code: Int): String = when (code) {
        0 -> "☀"
        1, 2 -> "⛅"
        3 -> "☁"
        45, 48 -> "🌫"
        51, 53, 55, 56, 57 -> "🌦"
        61, 63, 65, 66, 67, 80, 81, 82 -> "🌧"
        71, 73, 75, 77, 85, 86 -> "❄"
        95, 96, 99 -> "⛈"
        else -> "🌤"
    }

    private fun wmoLabel(code: Int): String = when (code) {
        0 -> "Clear"
        1 -> "Mostly Clear"
        2 -> "Partly Cloudy"
        3 -> "Overcast"
        45, 48 -> "Fog"
        51, 53, 55 -> "Drizzle"
        56, 57 -> "Freezing Drizzle"
        61, 63, 65 -> "Rain"
        66, 67 -> "Freezing Rain"
        71, 73, 75, 77 -> "Snow"
        80, 81, 82 -> "Rain Showers"
        85, 86 -> "Snow Showers"
        95, 96, 99 -> "Thunderstorm"
        else -> "Fair"
    }

    companion object {
        const val PANEL_ID = "widget_weather"
        private const val PREFS_NAME = "mani_vr_weather_cache"
        private const val KEY_CACHED_JSON = "cached_json"
        private const val KEY_CACHED_CITY = "cached_city"
        private const val KEY_CACHED_TIME = "cached_time"
        private const val REFRESH_INTERVAL_MS = 15 * 60 * 1000L
    }
}
