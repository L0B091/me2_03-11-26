package com.me2.android.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.me2.android.data.SessionStorage

/**
 * Motor de reproduccion del widget.
 * - Mientras la pantalla esta encendida: paginas de 30 cuadros a 6 fps; al terminar cada pagina una alarma
 *   ELAPSED_REALTIME (sin despertar el telefono) carga la siguiente. Orden fijo: entrada, var1..varN, salida, entrada...
 * - Pantalla apagada: se deja un cuadro fijo (el ViewFlipper del launcher deja de pasar cuadros) y no se programa nada
 *   que despierte el telefono.
 * - Pantalla encendida: ACTION_SCREEN_ON llega a un receiver registrado en tiempo de ejecucion (no se puede declarar en el
 *   manifest). Ademas, como respaldo si el proceso murio, la alarma de la pagina siguiente queda pendiente y se dispara al
 *   encender; si llega tarde (> 2,5 s) se toma como nuevo encendido y se cambia de accion.
 */
object WidgetPlayback {
    private const val PREFS = "me2_widget_playback"
    const val ACTION_STEP = "com.me2.android.widget.STEP"

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val actions get() = WidgetActionRegistry.ACTIONS

    fun isInteractive(c: Context): Boolean =
        (c.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true

    private fun action(id: String?): WidgetAction? = actions.firstOrNull { it.id == id } ?: actions.firstOrNull()

    /** Nuevo encendido de pantalla: accion distinta de la ultima (o la unica), desde su entrada. */
    @Synchronized
    fun onScreenOn(c: Context) {
        if (actions.isEmpty()) return
        val p = prefs(c)
        val pick = WidgetSequence.pickActionForScreenOn(actions.map { it.id }, p.getString("last_action", null))
        val now = SystemClock.elapsedRealtime()
        p.edit().putString("last_action", pick).putString("action", pick).putInt("clip", 0).putInt("page", 0)
            .putBoolean("screen_on", true).putLong("page_start", now).apply()
        show(c, animate = true)
        scheduleStep(c, now + WidgetSequence.pageDurationMs(action(pick)!!, WidgetSequence.start()))
    }

    /** Pantalla apagada: cuadro fijo y sin pasos. */
    @Synchronized
    fun onScreenOff(c: Context) {
        prefs(c).edit().putBoolean("screen_on", false).apply()
        // Alarma sin WAKEUP casi inmediata: si el proceso muere, se entrega al volver a encender la pantalla.
        scheduleStep(c, SystemClock.elapsedRealtime() + 1_000L)
        show(c, animate = false)
    }

    /** Alarma de fin de pagina. */
    @Synchronized
    fun onStep(c: Context) {
        if (actions.isEmpty()) return
        if (!isInteractive(c)) { onScreenOff(c); return }
        val p = prefs(c)
        val now = SystemClock.elapsedRealtime()
        if (p.getBoolean("screen_on", false) && now < p.getLong("expected", 0L) - 400L) return
        if (!p.getBoolean("screen_on", false) || WidgetSequence.looksLikeScreenWasOff(p.getLong("expected", 0L), now)) {
            onScreenOn(c); return
        }
        val a = action(p.getString("action", null)) ?: return
        val cur = WidgetCursor(p.getInt("clip", 0), p.getInt("page", 0))
        val n = WidgetSequence.next(a, cur)
        // Encadena desde el fin previsto para no acumular retrasos.
        val start = p.getLong("expected", now).let { if (now - it > 1_000L) now else it }
        p.edit().putString("action", a.id).putInt("clip", n.clip).putInt("page", n.page).putLong("page_start", start).apply()
        show(c, animate = true)
        scheduleStep(c, start + WidgetSequence.pageDurationMs(a, n))
    }

    /** Repintado pedido por el sistema (update, redimension, clima, arranque): no cambia la secuencia. */
    @Synchronized
    fun refresh(c: Context) {
        if (actions.isEmpty()) return
        if (!SessionStorage(c).isHomeWidgetEnabled()) { cancelStep(c); show(c, animate = false); return }
        val p = prefs(c)
        if (!isInteractive(c)) { onScreenOff(c); return }
        if (!p.getBoolean("screen_on", false) || p.getString("action", null) == null) { onScreenOn(c); return }
        show(c, animate = true)
        val a = action(p.getString("action", null)) ?: return
        val cur = WidgetCursor(p.getInt("clip", 0), p.getInt("page", 0))
        val end = p.getLong("page_start", SystemClock.elapsedRealtime()) + WidgetSequence.pageDurationMs(a, cur)
        scheduleStep(c, if (end <= SystemClock.elapsedRealtime()) SystemClock.elapsedRealtime() + 200 else end)
    }

    fun stop(c: Context) { cancelStep(c) }

    /** Cuadros a mostrar ahora y si deben animarse. */
    @Synchronized
    fun currentFrames(c: Context): Pair<IntArray, Boolean> {
        val p = prefs(c)
        val a = action(p.getString("action", null)) ?: return IntArray(0) to false
        val cur = WidgetCursor(p.getInt("clip", 0).coerceIn(0, a.clips.size - 1), p.getInt("page", 0))
        val animate = p.getBoolean("screen_on", false) && isInteractive(c)
        if (!animate) {
            // Cuadro fijo: el que tocaba al apagarse.
            val own = WidgetSequence.pageFrames(a, cur)
            val elapsed = SystemClock.elapsedRealtime() - p.getLong("page_start", 0L)
            val idx = (elapsed / WidgetSequence.FRAME_MS).toInt().coerceIn(0, own.size - 1)
            return intArrayOf(own[idx]) to false
        }
        return WidgetSequence.flipperFrames(a, cur) to true
    }

    private fun show(c: Context, animate: Boolean) = Me2HomeWidgetProvider.refreshAll(c)

    private fun stepIntent(c: Context) = PendingIntent.getBroadcast(
        c, 72, Intent(c, Me2HomeWidgetProvider::class.java).setAction(ACTION_STEP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun scheduleStep(c: Context, at: Long) {
        prefs(c).edit().putLong("expected", at).apply()
        runCatching {
            val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            // Sin WAKEUP: nunca despierta el telefono; si vence con la pantalla apagada, se entrega al encender.
            am.setExact(AlarmManager.ELAPSED_REALTIME, at, stepIntent(c))
        }
    }

    private fun cancelStep(c: Context) {
        runCatching { (c.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(stepIntent(c)) }
    }

    @Volatile private var registered = false

    /** Receiver en tiempo de ejecucion para SCREEN_ON / SCREEN_OFF (vive mientras viva el proceso de ME2). */
    fun registerScreenReceiver(app: Context) {
        if (registered) return
        registered = true
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val ctx = context.applicationContext
                val pending = goAsync()
                Thread {
                    try {
                        when (intent.action) {
                            Intent.ACTION_SCREEN_ON -> if (Me2HomeWidgetProvider.hasWidgets(ctx)) onScreenOn(ctx)
                            Intent.ACTION_SCREEN_OFF -> if (Me2HomeWidgetProvider.hasWidgets(ctx)) onScreenOff(ctx)
                        }
                    } catch (_: Throwable) {
                    } finally { pending.finish() }
                }.start()
            }
        }
        val f = IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF) }
        runCatching { ContextCompat.registerReceiver(app, r, f, ContextCompat.RECEIVER_NOT_EXPORTED) }
    }
}
