package com.me2.android.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.graphics.PathParser

/**
 * Cerebrito cartoon rosa suave (~18dp) para la barra de estado en vivo del chat principal,
 * con un haz eléctrico cian (#00E5FF / #B8FBFF) que recorre un camino neuronal mientras ME2 trabaja,
 * y un movimiento vivo muy sutil del propio cerebro: respiración de escala 0.95..1.05, leve flotación (±1dp)
 * y una inclinación mínima (±4°).
 */
class NeuralBrainView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val brain = PathParser.createPathFromPathData(BRAIN)
    private val folds = PathParser.createPathFromPathData(FOLDS)
    private val neural = PathParser.createPathFromPathData(NEURAL)
    private val measure = PathMeasure(neural, false)
    private val segment = Path()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.parseColor("#E89AAE") }
    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.parseColor("#C46F87"); strokeWidth = 0.8f; strokeJoin = Paint.Join.ROUND
    }
    private val foldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.parseColor("#C46F87"); strokeWidth = 0.9f; strokeCap = Paint.Cap.ROUND
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.parseColor("#00E5FF"); alpha = 55; strokeWidth = 0.5f
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.parseColor("#00E5FF"); alpha = 150; strokeWidth = 1.9f
        strokeCap = Paint.Cap.ROUND
    }
    private val beamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.parseColor("#B8FBFF"); strokeWidth = 0.9f; strokeCap = Paint.Cap.ROUND
    }
    private val sparkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.WHITE }

    private var progress = 0f
    private var animator: ValueAnimator? = null
    private var lifeAnimator: ValueAnimator? = null
    private var life = 0f
    private val head = FloatArray(2)

    /** Arranca el haz viajero (idempotente). */
    fun startBeam() {
        if (animator?.isStarted == true) return
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1600L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { progress = it.animatedValue as Float; invalidate() }
            start()
        }
        lifeAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2600L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { life = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    /** Frena y libera los animadores (al ocultar, pausar o cerrar). */
    fun stopBeam() {
        animator?.cancel()
        animator = null
        lifeAnimator?.cancel()
        lifeAnimator = null
        life = 0f
        scaleX = 1f; scaleY = 1f; translationY = 0f; rotation = 0f
        progress = 0f
        invalidate()
    }

    fun isBeamRunning(): Boolean = animator?.isStarted == true && lifeAnimator?.isStarted == true

    override fun onDetachedFromWindow() {
        stopBeam()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // Margen interno para que la respiración (hasta 1.05) y la inclinación no se recorten.
        val scale = minOf(width, height) / 24f * 0.86f
        canvas.save()
        if (lifeAnimator?.isStarted == true) {
            // Respiración + flotación + inclinación suaves (ciclo completo cada 2.6 s).
            val wave = kotlin.math.sin(life * 2.0 * Math.PI).toFloat()
            val breathe = 1f + 0.05f * wave
            val density = resources.displayMetrics.density
            canvas.translate(width / 2f, height / 2f + wave * 1f * density)
            canvas.rotate(4f * kotlin.math.sin(life * 2.0 * Math.PI + Math.PI / 2).toFloat())
            canvas.scale(breathe, breathe)
            canvas.translate(-width / 2f, -height / 2f)
        }
        canvas.translate((width - 24f * scale) / 2f, (height - 24f * scale) / 2f)
        canvas.scale(scale, scale)
        canvas.drawPath(brain, fillPaint)
        canvas.drawPath(brain, outlinePaint)
        canvas.drawPath(folds, foldPaint)
        canvas.drawPath(neural, trackPaint)
        if (animator?.isStarted == true) {
            val len = measure.length
            val beam = len * 0.28f
            // El haz entra por un extremo y sale por el otro.
            val tip = progress * (len + beam)
            val end = tip.coerceAtMost(len)
            val start = (tip - beam).coerceAtLeast(0f)
            if (end > start) {
                segment.reset()
                measure.getSegment(start, end, segment, true)
                canvas.drawPath(segment, glowPaint)
                canvas.drawPath(segment, beamPaint)
                if (tip <= len && measure.getPosTan(end, head, null)) {
                    canvas.drawCircle(head[0], head[1], 0.75f, sparkPaint)
                }
            }
        }
        canvas.restore()
    }

    companion object {
        const val BRAIN = "M11.4,4.2 C10.6,2.9 8.4,2.7 7.5,3.9 C6.0,3.4 4.4,4.4 4.5,6.0 C3.0,6.7 2.6,8.7 3.6,9.9 " +
            "C2.5,11.2 2.8,13.2 4.1,14.0 C3.8,15.7 5.1,17.2 6.8,17.1 C7.6,18.3 9.3,18.6 10.4,17.8 L10.4,19.6 " +
            "C10.4,20.5 11.0,21.1 11.8,21.1 C12.6,21.1 13.1,20.5 13.1,19.7 L13.1,17.9 C14.3,18.6 15.9,18.3 16.7,17.1 " +
            "C18.4,17.2 19.7,15.7 19.4,14.0 C20.7,13.2 21.0,11.2 19.9,9.9 C20.9,8.7 20.5,6.7 19.0,6.0 " +
            "C19.1,4.4 17.5,3.4 16.0,3.9 C15.1,2.7 12.9,2.9 12.1,4.2 C11.9,4.5 11.6,4.5 11.4,4.2 Z"
        const val FOLDS = "M11.75,4.6 L11.75,17.4 " +
            "M9.6,6.2 C8.2,5.6 6.9,6.6 7.4,7.9 C6.0,8.2 5.8,9.9 7.0,10.5 M5.6,12.4 C6.4,11.6 7.9,11.8 8.2,12.9 C8.4,14.0 7.4,14.8 6.6,14.4 " +
            "M13.9,6.2 C15.3,5.6 16.6,6.6 16.1,7.9 C17.5,8.2 17.7,9.9 16.5,10.5 M17.9,12.4 C17.1,11.6 15.6,11.8 15.3,12.9 C15.1,14.0 16.1,14.8 16.9,14.4"
        const val NEURAL = "M5.4,11.6 L7.6,9.6 L9.4,11.4 L11.75,8.6 L13.9,11.3 L15.9,9.5 L18.4,11.5"
    }
}
