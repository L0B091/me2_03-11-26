package com.me2.android.widget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.min

/**
 * Compone cada cuadro del widget en un bitmap CUADRADO 1:1 que ya incluye:
 * - aura radial teal simétrica 360° que se desvanece antes del borde (nunca se recorta),
 * - retrato circular (el cuadro real del GIF, sin deformarlo),
 * - anillo teal nítido con halo fino,
 * - degradé inferior para leer hora y temperatura.
 * Como todo está en el bitmap y el ImageView usa fitCenter, el círculo y el aura quedan perfectamente
 * circulares y parejos aunque la celda del launcher no sea cuadrada (HyperOS incluido).
 * El movimiento viene de los cuadros del GIF; acá no se agregan transformaciones sintéticas.
 */
object WidgetFrameArt {
    /** Fracción del lado reservada como margen transparente alrededor del aura. */
    const val MARGIN = 0.075f
    private const val RING = 0xFF00E5C8.toInt()
    private const val BG = 0xFF05080A.toInt()

    fun render(sources: List<Bitmap>, size: Int): List<Bitmap> {
        val s = size.coerceIn(96, 320)
        return sources.map { renderOne(it, s) }
    }

    fun renderOne(source: Bitmap, s: Int): Bitmap {
        val out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val cx = s / 2f
        val cy = s / 2f
        val half = s / 2f
        val stroke = (s * 0.024f).coerceAtLeast(2.5f)
        val ringR = half * (1f - MARGIN) - stroke / 2f
        val portraitR = ringR - stroke / 2f - s * 0.004f

        // 1) Aura radial simétrica.
        val auraAlpha = 0x96
        val ringFrac = ringR / half
        c.drawCircle(cx, cy, half, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cx, cy, half,
                intArrayOf(withAlpha(RING, auraAlpha), withAlpha(RING, auraAlpha), withAlpha(RING, (auraAlpha * 0.42f).toInt()), withAlpha(RING, 0)),
                floatArrayOf(0f, ringFrac * 0.98f, (ringFrac + 1f) / 2f, 0.995f),
                Shader.TileMode.CLAMP
            )
        })

        // 2) Retrato circular.
        val layer = c.saveLayer(cx - portraitR - 1, cy - portraitR - 1, cx + portraitR + 1, cy + portraitR + 1, null)
        c.drawCircle(cx, cy, portraitR, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = BG })
        val srcSide = min(source.width, source.height)
        val sx = (source.width - srcSide) / 2
        val sy = (source.height - srcSide) / 2
        c.drawBitmap(
            source, Rect(sx, sy, sx + srcSide, sy + srcSide),
            RectF(cx - portraitR, cy - portraitR, cx + portraitR, cy + portraitR),
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        )
        c.drawCircle(cx, cy, portraitR, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        })
        c.save()
        c.clipPath(Path().apply { addCircle(cx, cy, portraitR, Path.Direction.CW) })
        c.drawRect(cx - portraitR, cy, cx + portraitR, cy + portraitR, Paint().apply {
            shader = LinearGradient(0f, cy + portraitR * 0.05f, 0f, cy + portraitR, 0x00030506, 0xD9030506.toInt(), Shader.TileMode.CLAMP)
        })
        c.restore()
        c.restoreToCount(layer)

        // 3) Halo fino + anillo teal nítido.
        c.drawCircle(cx, cy, ringR + stroke * 0.9f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = stroke * 1.6f
            color = withAlpha(RING, 0x4A)
        })
        c.drawCircle(cx, cy, ringR, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = stroke
            color = RING
        })
        return out
    }

    private fun withAlpha(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)
}
