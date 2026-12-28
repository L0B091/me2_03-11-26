package com.me2.android.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Movie
import com.me2.android.R
import com.me2.android.gallery.ClipPicker
import kotlin.random.Random

/**
 * GIFs/cuadros del widget circular en assets/widget_gifs/.
 * - Archivos sueltos: .gif (animado), .png/.webp/.jpg (imagen fija).
 * - Subcarpetas con cuadros numerados (p. ej. widget_gifs/saludo/01.png, 02.png...) = una animación.
 * En cada actualización del widget se elige una animación al azar, sin repetir la anterior si hay 2 o más
 * (la última queda guardada en SharedPreferences). RemoteViews no anima GIF: se decodifican sus cuadros y se
 * muestran con ViewFlipper dentro del círculo.
 */
object WidgetGifAssets {
    const val DIR = "widget_gifs"
    private const val PREFS = "me2_widget_frames"
    private const val KEY_LAST = "last_widget_gif"
    private const val KEY_CURRENT = "current_widget_gif"
    const val MAX_FRAMES = 12
    private val IMAGE_EXT = setOf("png", "webp", "jpg", "jpeg")

    data class Animation(val id: String, val paths: List<String>, val gif: Boolean)

    private fun ext(name: String) = name.substringAfterLast('.', "").lowercase()

    /** Lista las animaciones disponibles en assets/widget_gifs/. */
    fun listAnimations(context: Context): List<Animation> {
        val am = context.assets
        val entries = runCatching { am.list(DIR)?.toList() }.getOrNull().orEmpty().sorted()
        // Algunos entornos listan "carpeta/archivo"; se agrupa por el primer segmento para tratarlo como carpeta.
        val tops = entries.map { it.substringBefore('/') }.distinct()
        val folderFrames = LinkedHashMap<String, MutableList<String>>()
        for (t in tops) {
            val children = runCatching { am.list("$DIR/$t")?.toList() }.getOrNull().orEmpty()
            val nested = entries.filter { it.startsWith("$t/") }.map { it.substringAfter('/') }
            val frames = (children + nested).distinct().filter { ext(it) in IMAGE_EXT }.sorted().map { "$DIR/$t/$it" }
            if (frames.isNotEmpty() && (children.isNotEmpty() || nested.isNotEmpty())) folderFrames[t] = frames.toMutableList()
        }
        val out = mutableListOf<Animation>()
        for (t in tops) {
            val frames = folderFrames[t]
            if (frames != null) {
                out += Animation(t, frames, gif = false)
            } else if (ext(t) == "gif") {
                // Si existe la carpeta con los cuadros PNG del mismo clip (musica_01/ para musica_01.gif), se usa esa.
                if (t.substringBeforeLast('.') in folderFrames) continue
                out += Animation(t, listOf("$DIR/$t"), gif = true)
            } else if (ext(t) in IMAGE_EXT) {
                out += Animation(t, listOf("$DIR/$t"), gif = false)
            }
        }
        return out
    }

    /** Elige al azar sin repetir la anterior cuando hay 2 o más, y persiste la elegida. */
    fun pickNext(context: Context, animations: List<Animation>, random: Random = Random.Default): Animation? {
        if (animations.isEmpty()) return null
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val previousId = prefs.getString(KEY_LAST, null)
        val previous = animations.firstOrNull { it.id == previousId }
        val chosen = ClipPicker.pickRandom(animations, previous, random) ?: return null
        prefs.edit().putString(KEY_LAST, chosen.id).apply()
        return chosen
    }

    /** Índices de cuadros repartidos uniformemente (máximo [max]). */
    fun sampleIndices(total: Int, max: Int = MAX_FRAMES): List<Int> {
        if (total <= 0 || max <= 0) return emptyList()
        if (total <= max) return (0 until total).toList()
        return (0 until max).map { it * total / max }
    }

    /** Cuadros fuente del GIF/animación (sin componer). Vacío si no se pudo decodificar nada. */
    fun decodeFrames(context: Context, anim: Animation, sizePx: Int): List<Bitmap> {
        val size = sizePx.coerceIn(64, 320)
        val raw: List<Bitmap> = runCatching {
            if (anim.gif) decodeGif(context, anim.paths.first())
            else sampleIndices(anim.paths.size).mapNotNull { i ->
                context.assets.open(anim.paths[i]).use { BitmapFactory.decodeStream(it) }
            }
        }.getOrDefault(emptyList())
        return raw.map { scaleDown(it, size) }
    }

    /** Cuadros de un GIF repartidos a lo largo de su duración (Movie funciona desde API 24). */
    @Suppress("DEPRECATION")
    fun decodeGif(context: Context, path: String): List<Bitmap> {
        val bytes = context.assets.open(path).use { it.readBytes() }
        val movie = Movie.decodeByteArray(bytes, 0, bytes.size)
        if (movie != null && movie.width() > 0 && movie.height() > 0) {
            val duration = movie.duration().takeIf { it > 0 } ?: 1000
            return (0 until MAX_FRAMES).mapNotNull { i ->
                movie.setTime(duration * i / MAX_FRAMES)
                val bmp = Bitmap.createBitmap(movie.width(), movie.height(), Bitmap.Config.ARGB_8888)
                movie.draw(Canvas(bmp), 0f, 0f)
                bmp
            }
        }
        return listOfNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
    }

    private fun scaleDown(b: Bitmap, size: Int): Bitmap =
        if (b.width <= size && b.height <= size) b else {
            val k = size.toFloat() / maxOf(b.width, b.height)
            Bitmap.createScaledBitmap(b, (b.width * k).toInt().coerceAtLeast(1), (b.height * k).toInt().coerceAtLeast(1), true)
        }

    /** Animación que se está mostrando (la guardada), o una al azar la primera vez. */
    fun current(context: Context, animations: List<Animation>): Animation? {
        if (animations.isEmpty()) return null
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val id = prefs.getString(KEY_CURRENT, null) ?: prefs.getString(KEY_LAST, null)
        animations.firstOrNull { it.id == id }?.let { return it }
        val chosen = animations.random()
        prefs.edit().putString(KEY_CURRENT, chosen.id).putString(KEY_LAST, chosen.id).apply()
        return chosen
    }

    /** Pasa a la siguiente animación (en orden, sin repetir la actual si hay 2 o más) y la guarda. */
    fun advance(context: Context, animations: List<Animation>): Animation? {
        if (animations.isEmpty()) return null
        val cur = current(context, animations) ?: return null
        if (animations.size == 1) return cur
        val idx = animations.indexOfFirst { it.id == cur.id }
        val next = animations[(idx + 1) % animations.size]
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_CURRENT, next.id).putString(KEY_LAST, next.id).apply()
        return next
    }

    /**
     * Cuadros cuadrados listos para el ViewFlipper: animación actual (o la siguiente si [advance]),
     * con aura + anillo + movimiento dibujados por [WidgetFrameArt]. Si no hay GIFs o falla, el avatar por defecto animado.
     */
    fun framesForWidget(context: Context, sizePx: Int, advance: Boolean): List<Bitmap> {
        val anims = listAnimations(context)
        val chosen = if (advance) advance(context, anims) else current(context, anims)
        val frames = chosen?.let { decodeFrames(context, it, sizePx) }.orEmpty()
        val sources = frames.ifEmpty { listOf(defaultFrame(context, sizePx)) }
        return WidgetFrameArt.render(sources, sizePx)
    }

    /** Compatibilidad: cuadros de una animación al azar (sin repetir la anterior). */
    fun nextFrames(context: Context, sizePx: Int): List<Bitmap> {
        val anims = listAnimations(context)
        val chosen = pickNext(context, anims)
        chosen?.let { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_CURRENT, it.id).apply() }
        val frames = chosen?.let { decodeFrames(context, it, sizePx) }.orEmpty()
        return frames.ifEmpty { listOf(defaultFrame(context, sizePx)) }
    }

    /** Cuadro por defecto: la morocha con mechón verde (NEUTRAL_001), ya circular, 224×224. */
    fun defaultFrame(context: Context, sizePx: Int): Bitmap {
        val src = BitmapFactory.decodeResource(context.resources, R.drawable.widget_avatar_default)
        return WidgetClipFrames.circleCrop(src, sizePx.coerceIn(64, 256))
    }
}
