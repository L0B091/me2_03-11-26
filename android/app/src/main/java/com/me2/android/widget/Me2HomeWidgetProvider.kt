package com.me2.android.widget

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
import android.view.View
import android.widget.RemoteViews
import com.me2.android.MainActivity
import com.me2.android.R
import com.me2.android.data.SessionStorage

/**
 * Widget circular ME2: anillo luminoso, GIF aleatorio de assets/widget_gifs animado con ViewFlipper,
 * hora (TextClock) y temperatura abajo dentro del círculo. Tap → abre ME2.
 * El switch de la bitácora solo oculta/muestra el contenido; nunca deshabilita el receiver,
 * así el widget siempre figura en el selector de widgets del teléfono.
 */
class Me2HomeWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        appWidgetIds.forEach { id -> updateOne(context, appWidgetManager, id) }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_PINNED) refreshAll(context)
    }

    // Al redimensionar: recalcular el cuadrado 1:1 (sin deformar el anillo).
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) {
        updateOne(context, manager, appWidgetId)
    }

    companion object {
        const val ACTION_PINNED = "com.me2.android.widget.PINNED"
        val FRAME_IDS = intArrayOf(
            R.id.widgetFrame0, R.id.widgetFrame1, R.id.widgetFrame2,
            R.id.widgetFrame3, R.id.widgetFrame4, R.id.widgetFrame5
        )

        fun refreshAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, Me2HomeWidgetProvider::class.java))
            if (ids.isEmpty()) return
            ids.forEach { updateOne(context, manager, it) }
        }

        /** Garantiza que el receiver esté habilitado (por si alguna versión anterior lo hubiera deshabilitado). */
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

        /**
         * Pide al launcher anclar el widget (Android 8+). Devuelve true si el pedido fue aceptado por el sistema.
         * En Xiaomi/POCO/HyperOS puede devolver true y no mostrar nada, o fallar en silencio si falta el permiso
         * "Accesos directos en la pantalla de inicio": por eso la app siempre explica dónde encontrarlo.
         */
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

        /** Temperatura a mostrar, o null si no hay dato guardado (se oculta). */
        fun temperatureLabel(raw: String?): String? {
            val t = raw?.trim().orEmpty()
            if (t.isEmpty() || t.none { it.isDigit() }) return null
            return t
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
            val temp = temperatureLabel(storage.loadLastTemperature())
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
            val sidePx = (square.side * density).toInt().coerceIn(96, 256)
            val frames = runCatching { WidgetGifAssets.nextFrames(context, sidePx) }
                .getOrElse { listOf(WidgetGifAssets.defaultFrame(context, sidePx)) }
            applyFrames(views, frames)

            val openApp = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pending = PendingIntent.getActivity(
                context,
                appWidgetId,
                openApp,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widgetRoot, pending)
            manager.updateAppWidget(appWidgetId, views)
        }

        /** Pone los cuadros en los ImageView del ViewFlipper; si hay menos de 6, se repiten en ciclo para no dejar huecos. */
        fun applyFrames(views: RemoteViews, frames: List<android.graphics.Bitmap>) {
            if (frames.isEmpty()) return
            FRAME_IDS.forEachIndexed { i, id ->
                views.setImageViewBitmap(id, frames[i % frames.size])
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
