package com.me2.android.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.me2.android.config.ApiConfig
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * ¿Responde el backend de ME2? (distinto de "el teléfono tiene red": con Wi-Fi pero el servidor apagado hay red
 * pero no backend). Sondea GET /health con timeouts cortos, reintenta con backoff y vuelve a sondear al cambiar la red.
 * La UI muestra "Sin conexión · reintentando…" mientras [reachable] es false. Nunca bloquea el arranque.
 */
object BackendReachability {
    private const val TAG = "Me2Reachability"
    const val PROBE_TIMEOUT_MS = 3_000
    private val BACKOFF_MS = longArrayOf(3_000, 6_000, 12_000, 24_000, 30_000)

    /** null = todavía no se sondeó; true/false = último resultado. */
    @Volatile var reachable: Boolean? = null
        private set

    private val listeners = CopyOnWriteArraySet<(Boolean) -> Unit>()
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "me2-reachability").apply { isDaemon = true } }
    private val probing = AtomicBoolean(false)
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var appContext: Context? = null
    private var failures = 0
    private var started = false
    private val retry = Runnable { probeNow() }

    /** Backoff puro (testeable): 3 s, 6 s, 12 s, 24 s y luego 30 s como máximo. */
    fun backoffMs(consecutiveFailures: Int): Long = BACKOFF_MS[(consecutiveFailures - 1).coerceIn(0, BACKOFF_MS.size - 1)]

    @Synchronized
    fun start(context: Context) {
        appContext = context.applicationContext
        if (!started) {
            started = true
            val cm = appContext!!.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            runCatching {
                cm?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) { failures = 0; probeNow() }
                })
            }
        }
        probeNow()
    }

    fun addListener(l: (Boolean) -> Unit) { listeners += l; reachable?.let { r -> main.post { l(r) } } }
    fun removeListener(l: (Boolean) -> Unit) { listeners -= l }

    /** Sondeo inmediato (p. ej. al volver al frente o tras un fallo de envío). */
    fun probeNow() {
        val ctx = appContext ?: return
        main.removeCallbacks(retry)
        if (!probing.compareAndSet(false, true)) return
        executor.execute {
            val ok = probe(ctx)
            probing.set(false)
            val changed = reachable != ok
            reachable = ok
            if (ok) failures = 0 else failures++
            if (changed) main.post { listeners.forEach { runCatching { it(ok) } } }
            if (!ok) main.postDelayed(retry, backoffMs(failures))
        }
    }

    private fun probe(ctx: Context): Boolean {
        val base = ApiConfig.backendBaseUrl.trimEnd('/')
        if (base.isBlank()) return false
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(base + "/health").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = PROBE_TIMEOUT_MS
                readTimeout = PROBE_TIMEOUT_MS
                useCaches = false
            }
            conn.responseCode in 200..499
        } catch (e: Exception) {
            Log.i(TAG, "backend no responde (" + e.javaClass.simpleName + ")")
            false
        } finally {
            conn?.disconnect()
        }
    }

    /** Para tests. */
    internal fun setForTest(value: Boolean?) { reachable = value; failures = 0 }
}
