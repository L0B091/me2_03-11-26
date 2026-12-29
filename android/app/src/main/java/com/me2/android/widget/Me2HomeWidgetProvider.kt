package com.me2.android.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import com.me2.android.MainActivity
import com.me2.android.R
import com.me2.android.data.SessionStorage
import kotlin.concurrent.thread
import kotlin.math.sqrt

/**
 * Widget circular ME2: acciones aprobadas (musica y las que se agreguen) reproducidas en orden fijo
 * entrada, var1..varN, salida, en bucle a 6 fps mientras la pantalla esta encendida. Ver [WidgetPlayback].
 * Encima, capa fija con anillo teal + aura + vinieta inferior; abajo, hora (TextClock) y temperatura.
 */
class Me2HomeWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        WidgetPlayback.registerScreenReceiver(context.applicationContext)
        appWidgetIds.forEach { id -> updateOne(context, appWidgetManager, id) }
        WidgetPlayback.refresh(context)
        refreshWeatherAsync(context, null)
    }

    override fun onEnabled(context: Context) {
        WidgetPlayback.registerScreenReceiver(context.applicationContext)
    }

    override fun onDisabled(context: Context) {
        WidgetPlayback.stop(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == AppWidgetManager.ACTION_APPWIDGET_UPDATE) return
        when (intent.action) {
            ACTION_PINNED -> { WidgetPlayback.refresh(context); refreshWeatherAsync(context, null) }
            WidgetPlayback.ACTION_STEP -> WidgetPlayback.onStep(context)
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                if (placedIds(context).isNotEmpty()) {
                    WidgetPlayback.registerScreenReceiver(context.applicationContext)
                    WidgetPlayback.refresh(context); refreshWeatherAsync(context, null)
                }
            }
        }
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) {
        updateOne(context, manager, appWidgetId)
    }

    companion object {
        const val ACTION_PINNED = "com.me2.android.widget.PINNED"
        const val EXTRA_FROM_WIDGET = "com.me2.android.widget.FROM_WIDGET"

        /** Llamar desde MainActivity cuando se abre desde el widget: avanza al siguiente clip HD. */
        fun onOpenedFromWidget(activity: android.app.Activity, intent: Intent?) {
            if (intent?.getBooleanExtra(EXTRA_FROM_WIDGET, false) != true) return
            intent.removeExtra(EXTRA_FROM_WIDGET)
            val app = activity.applicationContext
            // El toque abre ME2; la secuencia del widget sigue su curso sin saltos.
        }

        /** Presupuesto de referencia para bitmaps sobre Binder (< 1 MB). */
        const val BITMAP_BUDGET_BYTES = 780_000

        val FRAME_IDS = intArrayOf(
            R.id.widgetFrame0, R.id.widgetFrame1, R.id.widgetFrame2, R.id.widgetFrame3, R.id.widgetFrame4, R.id.widgetFrame5,
            R.id.widgetFrame6, R.id.widgetFrame7, R.id.widgetFrame8, R.id.widgetFrame9, R.id.widgetFrame10, R.id.widgetFrame11,
            R.id.widgetFrame12, R.id.widgetFrame13, R.id.widgetFrame14, R.id.widgetFrame15, R.id.widgetFrame16, R.id.widgetFrame17,
            R.id.widgetFrame18, R.id.widgetFrame19, R.id.widgetFrame20, R.id.widgetFrame21, R.id.widgetFrame22, R.id.widgetFrame23,
            R.id.widgetFrame24, R.id.widgetFrame25, R.id.widgetFrame26, R.id.widgetFrame27, R.id.widgetFrame28, R.id.widgetFrame29
        )

        fun hasWidgets(context: Context) = placedIds(context).isNotEmpty()

        private fun placedIds(context: Context): IntArray =
            runCatching { AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, Me2HomeWidgetProvider::class.java)) }
                .getOrDefault(IntArray(0))

        fun refreshAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            placedIds(context).forEach { updateOne(context, manager, it) }
        }

        /** Refresca la temperatura en segundo plano si falta o tiene mas de 30 min, y repinta el widget. */
        fun refreshWeatherAsync(context: Context, pending: android.content.BroadcastReceiver.PendingResult?) {
            val app = context.applicationContext
            if (!WidgetWeather.needsRefresh(app)) { pending?.finish(); return }
            thread(name = "me2-widget-weather") {
                try {
                    if (WidgetWeather.refresh(app) != null) refreshAll(app)
                } finally {
                    pending?.finish()
                }
            }
        }

        /** Garantiza que el receiver este habilitado. */
        fun ensureReceiverEnabled(context: Context) {
            runCatching {
                val pm = context.packageManager
                val cn = ComponentName(context, Me2HomeWidgetProvider::class.java)
                val state = pm.getComponentEnabledSetting(cn)
                if (state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
                    state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
                ) {
                    pm.setComponentEnabledSetting(cn, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
                }
            }
        }

        fun requestPin(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
            return runCatching {
                val manager = AppWidgetManager.getInstance(context)
                if (!manager.isRequestPinAppWidgetSupported) return false
                val callback = PendingIntent.getBroadcast(
                    context, 0,
                    Intent(context, Me2HomeWidgetProvider::class.java).setAction(ACTION_PINNED),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                manager.requestPinAppWidget(ComponentName(context, Me2HomeWidgetProvider::class.java), null, callback)
            }.getOrDefault(false)
        }

        fun isXiaomiFamily(manufacturer: String = Build.MANUFACTURER, brand: String = Build.BRAND): Boolean {
            val s = (manufacturer + " " + brand).lowercase()
            return listOf("xiaomi", "poco", "redmi").any { it in s }
        }

        /** Temperatura a mostrar, o null si no hay dato guardado (se oculta hasta que llegue). */
        fun temperatureLabel(raw: String?): String? {
            val t = raw?.trim().orEmpty()
            if (t.isEmpty() || t.none { it.isDigit() }) return null
            val m = Regex("-?\\d+\\s*°\\s*[CF]?").find(t)?.value?.replace(" ", "")
            return m ?: t
        }

        /** Lado del bitmap cuadrado para [frames] cuadros (+1 capa fija) sin pasar el presupuesto del Binder. */
        fun bitmapSide(frames: Int, wantedPx: Int): Int {
            val n = frames.coerceAtLeast(1) + 1
            val maxSide = sqrt(BITMAP_BUDGET_BYTES.toDouble() / (4.0 * n)).toInt()
            return minOf(wantedPx, maxSide, 220).coerceAtLeast(96)
        }

        fun updateOne(context: Context, manager: AppWidgetManager, appWidgetId: Int) {
            val storage = SessionStorage(context)
            val views = RemoteViews(context.packageName, R.layout.widget_me2_home)
            if (!storage.isHomeWidgetEnabled()) {
                views.setViewVisibility(R.id.widgetRoot, View.INVISIBLE)
                manager.updateAppWidget(appWidgetId, views)
                return
            }
            views.setViewVisibility(R.id.widgetRoot, View.VISIBLE)
            val temp = WidgetWeather.displayLabel(context)
            if (temp == null) {
                views.setViewVisibility(R.id.widgetTemp, View.GONE)
            } else {
                views.setTextViewText(R.id.widgetTemp, temp)
                views.setViewVisibility(R.id.widgetTemp, View.VISIBLE)
            }
            val square = squareFor(context, manager, appWidgetId)
            val density = context.resources.displayMetrics.density
            views.setViewPadding(
                R.id.widgetRoot,
                (square.padH * density).toInt(), (square.padV * density).toInt(),
                (square.padH * density).toInt(), (square.padV * density).toInt()
            )
            val (frameResIds, animate) = WidgetPlayback.currentFrames(context)
            applyFrameResources(views, frameResIds)
            views.setBoolean(R.id.widgetFlipper, "setAutoStart", animate)
            val overlaySide = (square.side * density).toInt().coerceIn(160, 320)
            views.setImageViewBitmap(R.id.widgetOverlay, WidgetFrameArt.renderOverlay(overlaySide))
            positionInfo(context, views, square.side)

            val open = PendingIntent.getActivity(
                context,
                1000 + appWidgetId,
                Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    .putExtra(EXTRA_FROM_WIDGET, true),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widgetRoot, open)
            manager.updateAppWidget(appWidgetId, views)
        }

        /** Margen inferior del bloque hora+temperatura (dp) para apoyarlo en el arco inferior dentro del circulo. */
        fun infoBottomMarginDp(widthDp: Int, heightDp: Int): Float {
            val side = minOf(widthDp, heightDp).coerceAtLeast(1)
            val letterboxV = ((heightDp - side) / 2f).coerceAtLeast(0f)
            return letterboxV + side * 0.085f
        }

        private fun positionInfo(context: Context, views: RemoteViews, sideDp: Int) {
            val marginDp = infoBottomMarginDp(sideDp, sideDp)
            val px = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, marginDp, context.resources.displayMetrics).toInt()
            views.setViewPadding(R.id.widgetInfoHost, 0, 0, 0, px)
            val k = (sideDp / 150f).coerceIn(0.8f, 1.35f)
            views.setTextViewTextSize(R.id.widgetTime, TypedValue.COMPLEX_UNIT_SP, 14f * k)
            views.setTextViewTextSize(R.id.widgetTemp, TypedValue.COMPLEX_UNIT_SP, 10f * k)
        }

        /** Aplica los 30 recursos nativos HD al ViewFlipper (4 bytes por cuadro sobre Binder). */
        fun applyFrameResources(views: RemoteViews, resIds: IntArray) {
            if (resIds.isEmpty()) return
            FRAME_IDS.forEachIndexed { i, id ->
                views.setImageViewResource(id, resIds[i % resIds.size])
                views.setViewVisibility(id, View.VISIBLE)
            }
        }

        private fun squareFor(context: Context, manager: AppWidgetManager, appWidgetId: Int): WidgetSizing.Square {
            val o = manager.getAppWidgetOptions(appWidgetId)
            val portrait = context.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
            return WidgetSizing.fromOptions(
                o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 110), o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 110),
                o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 110), o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 110),
                portrait
            )
        }
    }
}
