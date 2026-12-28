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
 * Widget circular ME2: cada cuadro es un bitmap cuadrado 1:1 con retrato, anillo teal y aura radial pareja;
 * los 12 cuadros del GIF actual se animan con un ViewFlipper de ImageView fijos. Abajo, dentro del círculo:
 * hora (TextClock) y temperatura (Open-Meteo / caché de ME2).
 * Rota entre los 4 GIFs cada ~2 min (alarma inexacta mientras el widget está colocado), al tocar el widget
 * (que además abre ME2) y en cada actualización del sistema.
 * El switch de la bitácora solo oculta/muestra el contenido; nunca deshabilita el receiver.
 */
class Me2HomeWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        // Actualización del sistema (mínimo 30 min): pasa al siguiente GIF.
        appWidgetIds.forEach { id -> updateOne(context, appWidgetManager, id, advance = true) }
        scheduleRotation(context)
        refreshWeatherAsync(context, null)
    }

    override fun onEnabled(context: Context) {
        scheduleRotation(context)
    }

    override fun onDisabled(context: Context) {
        cancelRotation(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == AppWidgetManager.ACTION_APPWIDGET_UPDATE) return
        when (intent.action) {
            ACTION_PINNED -> { refreshAll(context); scheduleRotation(context); refreshWeatherAsync(context, null) }
            ACTION_ROTATE -> {
                rotateAll(context)
                refreshWeatherAsync(context, null)
            }
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                if (placedIds(context).isNotEmpty()) { scheduleRotation(context); refreshAll(context); refreshWeatherAsync(context, null) }
            }
        }
    }

    // Al redimensionar: el bitmap cuadrado con fitCenter mantiene el círculo; solo se reajusta el texto.
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) {
        updateOne(context, manager, appWidgetId, advance = false)
    }

    companion object {
        const val ACTION_PINNED = "com.me2.android.widget.PINNED"
        const val ACTION_ROTATE = "com.me2.android.widget.ROTATE_GIF"
        const val EXTRA_FROM_WIDGET = "com.me2.android.widget.FROM_WIDGET"

        /** Llamar desde MainActivity cuando se abre desde el widget: pasa al siguiente GIF. */
        fun onOpenedFromWidget(activity: android.app.Activity, intent: Intent?) {
            if (intent?.getBooleanExtra(EXTRA_FROM_WIDGET, false) != true) return
            intent.removeExtra(EXTRA_FROM_WIDGET)
            val app = activity.applicationContext
            thread(name = "me2-widget-rotate") { runCatching { rotateAll(app) } }
        }
        const val ROTATE_EVERY_MS = 2 * 60 * 1000L
        /** Presupuesto total de píxeles ARGB para los cuadros (≈780 KB < límite de 1 MB del Binder). */
        const val BITMAP_BUDGET_BYTES = 780_000

        val FRAME_IDS = intArrayOf(
            R.id.widgetFrame0, R.id.widgetFrame1, R.id.widgetFrame2, R.id.widgetFrame3,
            R.id.widgetFrame4, R.id.widgetFrame5, R.id.widgetFrame6, R.id.widgetFrame7,
            R.id.widgetFrame8, R.id.widgetFrame9, R.id.widgetFrame10, R.id.widgetFrame11
        )

        private fun placedIds(context: Context): IntArray =
            runCatching { AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, Me2HomeWidgetProvider::class.java)) }
                .getOrDefault(IntArray(0))

        fun refreshAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            placedIds(context).forEach { updateOne(context, manager, it, advance = false) }
        }

        fun rotateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = placedIds(context)
            if (ids.isEmpty()) { cancelRotation(context); return }
            ids.forEachIndexed { i, id -> updateOne(context, manager, id, advance = i == 0) }
        }

        private fun rotationIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context, 71,
            Intent(context, Me2HomeWidgetProvider::class.java).setAction(ACTION_ROTATE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        /** Alarma inexacta cada ~2 min (no despierta el teléfono dormido); solo mientras haya widget colocado. */
        fun scheduleRotation(context: Context) {
            runCatching {
                if (placedIds(context).isEmpty()) return
                val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
                am.setInexactRepeating(
                    AlarmManager.ELAPSED_REALTIME,
                    SystemClock.elapsedRealtime() + ROTATE_EVERY_MS,
                    ROTATE_EVERY_MS,
                    rotationIntent(context)
                )
            }
        }

        fun cancelRotation(context: Context) {
            runCatching { (context.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(rotationIntent(context)) }
        }

        /** Refresca la temperatura en segundo plano si falta o tiene más de 30 min, y repinta el widget. */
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
            // Solo la parte breve "31°C" aunque el texto guardado traiga más datos.
            val m = Regex("-?\\d+\\s*°\\s*[CF]?").find(t)?.value?.replace(" ", "")
            return m ?: t
        }

        /** Lado del bitmap cuadrado para [frames] cuadros (+1 capa fija de anillo) sin pasar el presupuesto del Binder. */
        fun bitmapSide(frames: Int, wantedPx: Int): Int {
            val n = frames.coerceAtLeast(1) + 1
            val maxSide = sqrt(BITMAP_BUDGET_BYTES.toDouble() / (4.0 * n)).toInt()
            return minOf(wantedPx, maxSide, 220).coerceAtLeast(96)
        }

        fun updateOne(context: Context, manager: AppWidgetManager, appWidgetId: Int, advance: Boolean = false) {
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
            // Área cuadrada centrada: el texto inferior queda alineado con el círculo aunque la celda no sea cuadrada.
            views.setViewPadding(
                R.id.widgetRoot,
                (square.padH * density).toInt(), (square.padV * density).toInt(),
                (square.padH * density).toInt(), (square.padV * density).toInt()
            )
            val wanted = (square.side * density).toInt().coerceIn(96, 220)
            val frames = runCatching { WidgetGifAssets.framesForWidget(context, bitmapSide(FRAME_IDS.size, wanted), advance) }
                .getOrDefault(emptyList())
                .ifEmpty { WidgetFrameArt.render(listOf(WidgetGifAssets.defaultFrame(context, 160)), bitmapSide(FRAME_IDS.size, wanted)) }
            applyFrames(views, frames)
            val overlaySide = frames.firstOrNull()?.width ?: bitmapSide(FRAME_IDS.size, wanted)
            views.setImageViewBitmap(R.id.widgetOverlay, WidgetFrameArt.renderOverlay(overlaySide))
            positionInfo(context, views, square.side)

            // Tap: abre ME2 directo (PendingIntent de actividad, permitido siempre desde el launcher)
            // y avisa al provider para dejar listo el siguiente GIF.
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

        /**
         * Hora + temperatura apoyadas en el arco inferior del círculo, como me2-widget-demo.png: la base del bloque
         * queda a ~8,5% del lado del bitmap por encima del borde inferior (el anillo termina a ~3,75% del borde,
         * así que el texto queda ~5% del lado / ~6-7% del diámetro por encima del borde interior del anillo).
         * El bitmap cuadrado se muestra fitCenter: si el área no es cuadrada hay bandas (letterbox).
         */
        const val INFO_BOTTOM_FRACTION = 0.085f

        fun infoBottomMarginDp(widthDp: Int, heightDp: Int): Float {
            val side = minOf(widthDp, heightDp).toFloat()
            val letterbox = (heightDp - side) / 2f
            return letterbox + side * INFO_BOTTOM_FRACTION
        }

        private fun positionInfo(context: Context, views: RemoteViews, sideDp: Int) {
            val marginDp = infoBottomMarginDp(sideDp, sideDp)
            val px = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, marginDp, context.resources.displayMetrics).toInt()
            // Padding del contenedor (no del bloque de texto): antes se aplicaba como paddingBottom del propio
            // LinearLayout y, sumado a su margen, subía la hora hasta la boca/mentón.
            views.setViewPadding(R.id.widgetInfoHost, 0, 0, 0, px)
            // Escala suave del texto con el tamaño del widget (14sp / 10sp como la demo).
            val k = (sideDp / 150f).coerceIn(0.8f, 1.35f)
            views.setTextViewTextSize(R.id.widgetTime, TypedValue.COMPLEX_UNIT_SP, 14f * k)
            views.setTextViewTextSize(R.id.widgetTemp, TypedValue.COMPLEX_UNIT_SP, 10f * k)
        }

        /** Pone los cuadros en los ImageView fijos; si hay menos cuadros que vistas, se repiten en ciclo. */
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
