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
    const val MAX_FRAMES = 6
    private val IMAGE_EXT = setOf("png", "webp", "jpg", "jpeg")

    data class Animation(val id: String, val paths: List<String>, val gif: Boolean)

    private fun ext(name: String) = name.substringAfterLast('.', "").lowercase()

    /** Lista las animaciones disponibles en assets/widget_gifs/. */
    fun listAnimations(context: Context): List<Animation> {
        val am = context.assets
        val entries = runCatching { am.list(DIR)?.toList() }.getOrNull().orEmpty().sorted()
        val out = mutableListOf<Animation>()
        for (e in entries) {
            val path = "$DIR/$e"
            val children = runCatching { am.list(path)?.toList() }.getOrNull().orEmpty()
            if (children.isNotEmpty()) {
                val frames = children.filter { ext(it) in IMAGE_EXT }.sorted().map { "$path/$it" }
                if (frames.isNotEmpty()) out += Animation(e, frames, gif = false)
            } else if (ext(e) == "gif") {
                out += Animation(e, listOf(path), gif = true)
            } else if (ext(e) in IMAGE_EXT) {
                out += Animation(e, listOf(path), gif = false)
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

    /** Cuadros recortados en círculo y escalados a [sizePx]. Vacío si no se pudo decodificar nada. */
    fun decodeFrames(context: Context, anim: Animation, sizePx: Int): List<Bitmap> {
        val size = sizePx.coerceIn(64, 256)
        val raw: List<Bitmap> = runCatching {
            if (anim.gif) decodeGif(context, anim.paths.first())
            else sampleIndices(anim.paths.size).mapNotNull { i ->
                context.assets.open(anim.paths[i]).use { BitmapFactory.decodeStream(it) }
            }
        }.getOrDefault(emptyList())
        return raw.map { WidgetClipFrames.circleCrop(it, size) }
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

    /** Cuadros para mostrar: GIF al azar de assets/widget_gifs, o el cuadro por defecto si no hay o falla. */
    fun nextFrames(context: Context, sizePx: Int): List<Bitmap> {
        val anims = listAnimations(context)
        val chosen = pickNext(context, anims)
        val frames = chosen?.let { decodeFrames(context, it, sizePx) }.orEmpty()
        return frames.ifEmpty { listOf(defaultFrame(context, sizePx)) }
    }

    /** Cuadro por defecto: la morocha con mechón verde (NEUTRAL_001), ya circular, 224×224. */
    fun defaultFrame(context: Context, sizePx: Int): Bitmap {
        val src = BitmapFactory.decodeResource(context.resources, R.drawable.widget_avatar_default)
        return WidgetClipFrames.circleCrop(src, sizePx.coerceIn(64, 256))
    }
}
