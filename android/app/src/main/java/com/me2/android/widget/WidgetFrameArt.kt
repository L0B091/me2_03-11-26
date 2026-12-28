package com.me2.android.widget

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.min

/**
 * Widget circular ME2, calcado de me2-widget-demo.png.
 * - [renderOne]: solo el retrato circular (cuadro real del GIF) sobre fondo 100% transparente.
 *   El recorte circular se hace con clipPath + BitmapShader (nada de PorterDuff DST_IN).
 * - [renderOverlay]: capa FIJA encima del ViewFlipper con aura radial teal simétrica 360° que se desvanece
 *   a alfa 0 antes del borde, anillo teal nítido con halo fino y viñeta oscura solo en el ~30% inferior
 *   del círculo (legibilidad de hora y temperatura). Al ser fija, el anillo nunca parpadea entre cuadros.
 */
object WidgetFrameArt {
    /** Fracción del lado reservada como margen transparente alrededor del aura. */
    const val MARGIN = 0.075f
    private const val RING = 0xFF00E5C8.toInt()
    private const val BG = 0xFF05080A.toInt()

    private class Geometry(val s: Int) {
        val cx = s / 2f
        val cy = s / 2f
        val half = s / 2f
        val stroke = (s * 0.024f).coerceAtLeast(2.5f)
        val ringR = half * (1f - MARGIN) - stroke / 2f
        val portraitR = ringR - stroke / 2f - s * 0.004f
    }

    fun render(sources: List<Bitmap>, size: Int): List<Bitmap> {
        val s = size.coerceIn(96, 320)
        return sources.map { renderOne(it, s) }
    }

    /** Retrato circular centrado, transparente fuera del círculo. */
    fun renderOne(source: Bitmap, size: Int): Bitmap {
        val g = Geometry(size.coerceIn(96, 320))
        val out = Bitmap.createBitmap(g.s, g.s, Bitmap.Config.ARGB_8888)
        out.eraseColor(Color.TRANSPARENT)
        out.setHasAlpha(true)
        val c = Canvas(out)

        // Cuadrado fuente centrado, escalado al diámetro del retrato, ubicado en el centro.
        val srcSide = min(source.width, source.height)
        val sx = (source.width - srcSide) / 2
        val sy = (source.height - srcSide) / 2
        val square = if (sx == 0 && sy == 0 && srcSide == source.width && srcSide == source.height) source
        else Bitmap.createBitmap(source, sx, sy, srcSide, srcSide)
        val shader = BitmapShader(square, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val k = (2f * g.portraitR) / srcSide
        shader.setLocalMatrix(Matrix().apply {
            setScale(k, k)
            postTranslate(g.cx - g.portraitR, g.cy - g.portraitR)
        })
        // Base oscura por si el cuadro tuviera transparencia.
        c.drawCircle(g.cx, g.cy, g.portraitR, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = BG })
        c.drawCircle(g.cx, g.cy, g.portraitR, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { this.shader = shader })
        return out
    }

    /** Aura + anillo + viñeta inferior, todo sobre transparente. */
    fun renderOverlay(size: Int): Bitmap {
        val g = Geometry(size.coerceIn(96, 320))
        val out = Bitmap.createBitmap(g.s, g.s, Bitmap.Config.ARGB_8888)
        out.eraseColor(Color.TRANSPARENT)
        out.setHasAlpha(true)
        val c = Canvas(out)

        // 1) Aura radial simétrica: termina en alfa 0 (transparente), nunca en negro opaco.
        val auraAlpha = 0x96
        val ringFrac = g.ringR / g.half
        // El aura solo se pinta fuera del retrato (clip con hueco circular), así nunca lo tiñe.
        c.save()
        c.clipPath(Path().apply {
            fillType = Path.FillType.EVEN_ODD
            addRect(0f, 0f, g.s.toFloat(), g.s.toFloat(), Path.Direction.CW)
            addCircle(g.cx, g.cy, g.portraitR, Path.Direction.CW)
        })
        c.drawCircle(g.cx, g.cy, g.half, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                g.cx, g.cy, g.half,
                intArrayOf(withAlpha(RING, auraAlpha), withAlpha(RING, auraAlpha), withAlpha(RING, (auraAlpha * 0.42f).toInt()), withAlpha(RING, 0)),
                floatArrayOf(0f, ringFrac * 0.98f, (ringFrac + 1f) / 2f, 0.995f),
                Shader.TileMode.CLAMP
            )
        })
        c.restore()

        // 2) Viñeta inferior dentro del círculo, solo en el ~30% inferior.
        c.save()
        c.clipPath(Path().apply { addCircle(g.cx, g.cy, g.portraitR, Path.Direction.CW) })
        val vignetteTop = g.cy + g.portraitR * 0.40f
        c.drawRect(g.cx - g.portraitR, vignetteTop, g.cx + g.portraitR, g.cy + g.portraitR, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, vignetteTop, 0f, g.cy + g.portraitR, 0x00030506, 0xC8030506.toInt(), Shader.TileMode.CLAMP)
        })
        c.restore()

        // 3) Halo fino + anillo teal nítido.
        c.drawCircle(g.cx, g.cy, g.ringR + g.stroke * 0.9f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = g.stroke * 1.6f
            color = withAlpha(RING, 0x4A)
        })
        c.drawCircle(g.cx, g.cy, g.ringR, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = g.stroke
            color = RING
        })
        return out
    }

    private fun withAlpha(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)
}
