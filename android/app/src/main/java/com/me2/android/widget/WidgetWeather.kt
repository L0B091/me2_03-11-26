package com.me2.android.widget

import android.content.Context
import com.me2.android.data.SessionStorage
import com.me2.android.location.DeviceLocationProvider
import com.me2.android.location.DeviceLocationStore
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Temperatura breve del widget ("31°C"), debajo de la hora.
 * Orden: caché propia del widget → último clima guardado por ME2 → Open-Meteo (gratis, sin clave) con la última
 * ubicación del teléfono (si hay permiso) o, si no, la ubicación aproximada por IP; último recurso Buenos Aires.
 * Se refresca si el dato tiene más de 30 min. Las llamadas de red van SIEMPRE desde un hilo de fondo.
 */
object WidgetWeather {
    private const val PREFS = "me2_widget_weather"
    private const val KEY_LABEL = "label"
    private const val KEY_AT = "at"
    const val STALE_MS = 30 * 60 * 1000L
    val FALLBACK_BA = doubleArrayOf(-34.6037, -58.3816)

    fun cached(context: Context): String? {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return Me2HomeWidgetProvider.temperatureLabel(p.getString(KEY_LABEL, null))
    }

    fun cachedAt(context: Context): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_AT, 0L)

    /** Lo que se muestra ya mismo: caché del widget o el último clima que guardó ME2. */
    fun displayLabel(context: Context): String? =
        cached(context) ?: Me2HomeWidgetProvider.temperatureLabel(
            runCatching { SessionStorage(context).loadLastTemperature() }.getOrNull()
        )

    fun isStale(at: Long, now: Long): Boolean = at <= 0L || now < at || now - at > STALE_MS

    fun needsRefresh(context: Context, now: Long = System.currentTimeMillis()): Boolean =
        cached(context) == null || isStale(cachedAt(context), now)

    fun save(context: Context, label: String, now: Long = System.currentTimeMillis()) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_LABEL, label).putLong(KEY_AT, now).apply()
        runCatching { SessionStorage(context).saveLastTemperature(label) }
    }

    /** Busca la temperatura actual y la guarda. Devuelve la etiqueta nueva o null si falló. */
    fun refresh(context: Context): String? {
        val loc = locate(context)
        val body = get(openMeteoUrl(loc[0], loc[1])) ?: return null
        val label = parseOpenMeteo(body) ?: return null
        save(context, label)
        return label
    }

    fun openMeteoUrl(lat: Double, lon: Double): String =
        "https://api.open-meteo.com/v1/forecast?latitude=${fmt(lat)}&longitude=${fmt(lon)}&current=temperature_2m&timezone=auto"

    private fun fmt(v: Double) = String.format(Locale.US, "%.4f", v)

    fun parseOpenMeteo(body: String): String? = runCatching {
        val cur = JSONObject(body).optJSONObject("current") ?: return null
        if (!cur.has("temperature_2m") || cur.isNull("temperature_2m")) return null
        val t = cur.optDouble("temperature_2m", Double.NaN)
        if (t.isNaN()) null else "${t.roundToInt()}°C"
    }.getOrNull()

    fun parseIpLocation(body: String): DoubleArray? = runCatching {
        val o = JSONObject(body)
        if (!o.has("latitude") || !o.has("longitude")) return null
        val lat = o.optDouble("latitude", Double.NaN)
        val lon = o.optDouble("longitude", Double.NaN)
        if (lat.isNaN() || lon.isNaN() || lat !in -90.0..90.0 || lon !in -180.0..180.0) null else doubleArrayOf(lat, lon)
    }.getOrNull()

    private fun locate(context: Context): DoubleArray {
        val device = runCatching {
            val provider = DeviceLocationProvider(context)
            if (!provider.hasPermission()) null
            else provider.refreshIfNeeded() ?: DeviceLocationStore(context).load()
        }.getOrNull()
        if (device != null) return doubleArrayOf(device.lat, device.lon)
        val ip = get("https://ipwho.is/")?.let(::parseIpLocation)
        return ip ?: FALLBACK_BA
    }

    private fun get(url: String): String? = runCatching {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 8000
            requestMethod = "GET"
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "ME2-Android")
        }
        try {
            if (conn.responseCode !in 200..299) null else conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }.getOrNull()
}
