package com.me2.android.projects

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.AttributeSet
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Contenedor dedicado de avatar animado para cada uno de los 4 agentes de Proyectos:
 *   - orquestador | backend | frontend | publicidad
 *
 * Busca automáticamente assets personalizados en assets/agent_avatars/:
 *   WORKING: <rol>_working.webp -> <rol>_working.gif -> <rol>_idle.webp -> <rol>_idle.gif -> <rol>.webp -> <rol>.gif -> <rol>.png
 *   IDLE:    <rol>_idle.webp -> <rol>_idle.gif -> <rol>.webp -> <rol>.gif -> <rol>.png
 *
 * Si todavía no hay archivo en assets/agent_avatars/, renderiza un ícono Canvas animado liviano estilo Grok Bot
 * (carita mínima expresiva: respira/flota, parpadea y mira a los costados en IDLE; expresiones animadas
 * propias de cada rol en WORKING).
 */
class AgentAvatarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    enum class Role(
        val key: String,
        val displayName: String,
        val shortLabel: String,
        val primaryColor: Int,
        val secondaryColor: Int,
        val description: String
    ) {
        ORQUESTADOR(
            key = "orquestador",
            displayName = "Agente Orquestador",
            shortLabel = "Orquestador",
            primaryColor = Color.parseColor("#38BDF8"),
            secondaryColor = Color.parseColor("#BAE6FD"),
            description = "Planifica, delega, supervisa que nadie se trabe y le reporta al agente principal de ME2."
        ),
        BACKEND(
            key = "backend",
            displayName = "Agente Backend",
            shortLabel = "Backend",
            primaryColor = Color.parseColor("#A78BFA"),
            secondaryColor = Color.parseColor("#DDD6FE"),
            description = "Lee y escribe GitHub, navega internet, escribe código servidor, APIs y paquetes de datos."
        ),
        FRONTEND(
            key = "frontend",
            displayName = "Agente Frontend",
            shortLabel = "Frontend",
            primaryColor = Color.parseColor("#F59E0B"),
            secondaryColor = Color.parseColor("#FDE68A"),
            description = "Diseña pantallas, UI/UX, código cliente, lee/escribe GitHub e investiga referencias."
        ),
        PUBLICIDAD(
            key = "publicidad",
            displayName = "Agente Publicidad",
            shortLabel = "Publicidad",
            primaryColor = Color.parseColor("#EC4899"),
            secondaryColor = Color.parseColor("#FBCFE8"),
            description = "Copy, campañas, estrategia de lanzamiento e investigación de mercado en internet."
        );

        companion object {
            fun fromKey(key: String?): Role = entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: ORQUESTADOR
        }
    }

    enum class State { IDLE, WORKING }

    companion object {
        const val ASSETS_DIR = "agent_avatars"
        @Volatile private var cachedAssetFiles: Set<String>? = null

        private fun listAvatarAssets(context: Context): Set<String> {
            cachedAssetFiles?.let { return it }
            val files = runCatching { context.assets.list(ASSETS_DIR)?.toSet() ?: emptySet() }.getOrDefault(emptySet())
            cachedAssetFiles = files
            return files
        }
    }

    private val imageView: ImageView
    private val fallbackView: FallbackAvatarCanvasView
    private var currentRole: Role = Role.ORQUESTADOR
    private var currentState: State = State.IDLE
    private var loadedAssetName: String? = null
    private var animatedDrawable: Drawable? = null

    init {
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val size = min(view.width, view.height)
                val left = (view.width - size) / 2
                val top = (view.height - size) / 2
                outline.setOval(left, top, left + size, top + size)
            }
        }

        fallbackView = FallbackAvatarCanvasView(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        imageView = ImageView(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
        }

        addView(fallbackView)
        addView(imageView)
        applyVisual()
    }

    fun configure(role: Role, state: State = currentState) {
        val changed = role != currentRole || state != currentState
        currentRole = role
        currentState = state
        if (changed) applyVisual()
    }

    fun setRole(role: Role) = configure(role, currentState)

    fun setAgentState(state: State) = configure(currentRole, state)

    fun setWorking(working: Boolean) = setAgentState(if (working) State.WORKING else State.IDLE)

    private fun candidateAssetNames(role: Role, state: State): List<String> {
        val k = role.key
        return if (state == State.WORKING) {
            listOf(
                "${k}_working.webp",
                "${k}_working.gif",
                "${k}_idle.webp",
                "${k}_idle.gif",
                "$k.webp",
                "$k.gif",
                "$k.png"
            )
        } else {
            listOf(
                "${k}_idle.webp",
                "${k}_idle.gif",
                "$k.webp",
                "$k.gif",
                "$k.png"
            )
        }
    }

    private fun applyVisual() {
        val available = listAvatarAssets(context)
        val match = candidateAssetNames(currentRole, currentState).firstOrNull { it in available }

        if (match != null) {
            fallbackView.setActive(false)
            fallbackView.visibility = View.GONE
            imageView.visibility = View.VISIBLE
            if (loadedAssetName != match) {
                stopAnimatedDrawable()
                loadedAssetName = match
                loadAssetIntoImageView("$ASSETS_DIR/$match")
            } else {
                startAnimatedDrawable()
            }
        } else {
            stopAnimatedDrawable()
            loadedAssetName = null
            imageView.setImageDrawable(null)
            imageView.visibility = View.GONE
            fallbackView.visibility = View.VISIBLE
            fallbackView.setRoleAndState(currentRole, currentState)
            fallbackView.setActive(isAttachedToWindow)
        }
    }

    private fun loadAssetIntoImageView(assetPath: String) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val source = ImageDecoder.createSource(context.assets, assetPath)
                val drawable = ImageDecoder.decodeDrawable(source)
                animatedDrawable = drawable
                imageView.setImageDrawable(drawable)
                if (drawable is AnimatedImageDrawable) {
                    drawable.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                    if (isAttachedToWindow) drawable.start()
                }
            } else {
                context.assets.open(assetPath).use { stream ->
                    val bmp = BitmapFactory.decodeStream(stream)
                    if (bmp != null) imageView.setImageBitmap(bmp)
                }
            }
        }.onFailure {
            loadedAssetName = null
            imageView.visibility = View.GONE
            fallbackView.visibility = View.VISIBLE
            fallbackView.setRoleAndState(currentRole, currentState)
            fallbackView.setActive(isAttachedToWindow)
        }
    }

    private fun startAnimatedDrawable() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            (animatedDrawable as? AnimatedImageDrawable)?.start()
        }
    }

    private fun stopAnimatedDrawable() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            (animatedDrawable as? AnimatedImageDrawable)?.stop()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (loadedAssetName != null) startAnimatedDrawable() else fallbackView.setActive(true)
    }

    override fun onDetachedFromWindow() {
        stopAnimatedDrawable()
        fallbackView.setActive(false)
        super.onDetachedFromWindow()
    }

    private class FallbackAvatarCanvasView(context: Context) : View(context) {
        private var role: Role = Role.ORQUESTADOR
        private var state: State = State.IDLE
        private var clockSec: Float = 0f
        private var startUptimeMs: Long = 0L
        private var animator: ValueAnimator? = null

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.parseColor("#0B1618") }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val arcRect = RectF()
        private val tmpPath = Path()
        private val eyePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

        // Desfase y periodos distintos por rol para que nunca parpadeen, miren ni floten sincronizados.
        private fun idleBobPeriodSec(r: Role): Float = when (r) {
            Role.ORQUESTADOR -> 3.40f
            Role.BACKEND -> 4.15f
            Role.FRONTEND -> 2.95f
            Role.PUBLICIDAD -> 3.75f
        }

        private fun idleBlinkPeriodSec(r: Role): Float = when (r) {
            Role.ORQUESTADOR -> 4.30f
            Role.BACKEND -> 5.70f
            Role.FRONTEND -> 3.65f
            Role.PUBLICIDAD -> 4.95f
        }

        private fun idleGlancePeriodSec(r: Role): Float = when (r) {
            Role.ORQUESTADOR -> 6.80f
            Role.BACKEND -> 8.30f
            Role.FRONTEND -> 5.40f
            Role.PUBLICIDAD -> 7.10f
        }

        private fun idlePhaseOffsetSec(r: Role): Float = when (r) {
            Role.ORQUESTADOR -> 0.25f
            Role.BACKEND -> 1.90f
            Role.FRONTEND -> 3.45f
            Role.PUBLICIDAD -> 5.15f
        }

        fun setRoleAndState(newRole: Role, newState: State) {
            val stateChanged = newState != state
            role = newRole
            state = newState
            if (stateChanged && animator?.isRunning == true) {
                startAnim()
            }
            invalidate()
        }

        fun setActive(active: Boolean) {
            if (active) startAnim() else stopAnim()
        }

        private fun startAnim() {
            stopAnim()
            startUptimeMs = android.os.SystemClock.uptimeMillis()
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1000L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    clockSec = (android.os.SystemClock.uptimeMillis() - startUptimeMs) / 1000f
                    invalidate()
                }
                start()
            }
        }

        private fun stopAnim() {
            animator?.cancel()
            animator = null
        }

        override fun onDetachedFromWindow() {
            stopAnim()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val size = min(w, h)
            if (size <= 0f) return
            val cx = w / 2f
            val cy = h / 2f
            val working = state == State.WORKING
            val color = role.primaryColor

            val tSec = clockSec + idlePhaseOffsetSec(role)
            val bobPeriod = if (working) 1.35f else idleBobPeriodSec(role)
            val t = (tSec % bobPeriod) / bobPeriod
            val wave = sin(t * 2.0 * PI).toFloat()

            if (working && (role == Role.PUBLICIDAD || role == Role.ORQUESTADOR)) {
                val a = 0.5f + 0.5f * sin(tSec * 4.5 * PI).toFloat()
                fillPaint.color = color
                fillPaint.alpha = (30 + a * 50).toInt()
                canvas.drawCircle(cx, cy, size * (0.47f + a * 0.025f), fillPaint)
            }

            val breathe = if (working) 1f else 1f + wave * 0.013f
            fillPaint.color = color
            fillPaint.alpha = 255
            canvas.drawCircle(cx, cy, size * 0.455f * breathe, fillPaint)
            fillPaint.color = Color.WHITE
            fillPaint.alpha = 38
            canvas.drawCircle(cx - size * 0.15f, cy - size * 0.18f, size * 0.16f, fillPaint)

            var faceDx = 0f
            var faceDy = wave * size * 0.013f
            var tilt = 0f
            when (role) {
                Role.ORQUESTADOR -> {
                    if (working) faceDy = sin(tSec * 4.2).toFloat() * size * 0.018f
                    else tilt = sin(tSec * 0.9).toFloat() * 2.2f
                }
                Role.BACKEND -> {
                    if (working) faceDy = -abs(sin(tSec * 5.2)).toFloat() * size * 0.032f
                }
                Role.FRONTEND -> {
                    tilt = if (working) sin(tSec * 4.4).toFloat() * 8.5f else sin(tSec * 1.45).toFloat() * 4.2f
                }
                Role.PUBLICIDAD -> {
                    if (working) faceDy = -abs(sin(tSec * 4.8)).toFloat() * size * 0.03f
                    else faceDx = sin(tSec * 1.15).toFloat() * size * 0.014f
                }
            }

            val blinkPeriod = idleBlinkPeriodSec(role)
            val blinkPhase = (tSec % blinkPeriod) / blinkPeriod
            val blink = if (!working && blinkPhase in 0.78f..0.85f) {
                1f - abs((blinkPhase - 0.815f) / 0.035f)
            } else 0f

            val glancePeriod = idleGlancePeriodSec(role)
            val glancePhase = (tSec % glancePeriod) / glancePeriod
            val glance = when {
                !working -> when {
                    glancePhase in 0.18f..0.34f -> smooth((glancePhase - 0.18f) / 0.05f) * (1f - smooth((glancePhase - 0.29f) / 0.05f)) * 0.9f
                    glancePhase in 0.56f..0.72f -> -smooth((glancePhase - 0.56f) / 0.05f) * (1f - smooth((glancePhase - 0.67f) / 0.05f)) * 0.9f
                    else -> 0f
                }
                role == Role.ORQUESTADOR -> sin(tSec * 3.1).toFloat() * 1.05f
                role == Role.BACKEND -> sin(tSec * 5.8).toFloat() * 0.55f
                role == Role.FRONTEND -> cos(tSec * 3.6).toFloat() * 0.7f
                else -> sin(tSec * 4.2).toFloat() * 0.85f
            }

            val dark = Color.parseColor("#0B1117")
            val eyeSep = size * 0.145f
            val eyeY = cy - size * 0.045f + faceDy
            val eyeXShift = glance * size * 0.042f + faceDx

            canvas.save()
            canvas.rotate(tilt, cx, cy)

            when (role) {
                Role.ORQUESTADOR -> {
                    glyphPaint.color = dark
                    glyphPaint.alpha = 210
                    glyphPaint.strokeWidth = size * 0.032f
                    arcRect.set(cx - size * 0.14f, cy - size * 0.34f + faceDy * 0.6f, cx + size * 0.14f, cy - size * 0.22f + faceDy * 0.6f)
                    canvas.drawArc(arcRect, 200f, 140f, false, glyphPaint)

                    glyphPaint.strokeWidth = size * 0.030f
                    val browY = eyeY - size * 0.115f
                    canvas.drawLine(cx - eyeSep - size * 0.05f + eyeXShift * 0.5f, browY + size * 0.01f, cx - eyeSep + size * 0.045f + eyeXShift * 0.5f, browY - size * 0.006f, glyphPaint)
                    canvas.drawLine(cx + eyeSep - size * 0.045f + eyeXShift * 0.5f, browY - size * 0.006f, cx + eyeSep + size * 0.05f + eyeXShift * 0.5f, browY + size * 0.01f, glyphPaint)

                    val eyeW = size * 0.054f
                    val eyeH = max(size * 0.012f, size * 0.072f * (1f - blink * 0.92f))
                    eyePaint.color = dark
                    eyePaint.alpha = 255
                    arcRect.set(cx - eyeSep - eyeW + eyeXShift, eyeY - eyeH, cx - eyeSep + eyeW + eyeXShift, eyeY + eyeH)
                    canvas.drawOval(arcRect, eyePaint)
                    arcRect.set(cx + eyeSep - eyeW + eyeXShift, eyeY - eyeH, cx + eyeSep + eyeW + eyeXShift, eyeY + eyeH)
                    canvas.drawOval(arcRect, eyePaint)
                    if (blink < 0.4f) {
                        fillPaint.color = Color.WHITE
                        fillPaint.alpha = 220
                        canvas.drawCircle(cx - eyeSep - eyeW * 0.25f + eyeXShift, eyeY - eyeH * 0.28f, size * 0.016f, fillPaint)
                        canvas.drawCircle(cx + eyeSep - eyeW * 0.25f + eyeXShift, eyeY - eyeH * 0.28f, size * 0.016f, fillPaint)
                    }

                    glyphPaint.color = dark
                    glyphPaint.alpha = 255
                    glyphPaint.strokeWidth = size * 0.042f
                    val mouthY = cy + size * 0.135f + faceDy
                    if (working) {
                        val open = 0.4f + 0.6f * abs(sin(tSec * 6.0)).toFloat()
                        arcRect.set(cx - size * 0.085f + faceDx, mouthY - size * 0.02f, cx + size * 0.085f + faceDx, mouthY + size * (0.045f + open * 0.04f))
                        canvas.drawArc(arcRect, 12f, 156f, false, glyphPaint)
                    } else {
                        arcRect.set(cx - size * 0.095f + faceDx, mouthY - size * 0.055f, cx + size * 0.095f + faceDx, mouthY + size * 0.05f)
                        canvas.drawArc(arcRect, 20f, 140f, false, glyphPaint)
                    }
                }

                Role.BACKEND -> {
                    val eyeW = size * 0.046f
                    val eyeH = max(size * 0.012f, size * (if (working) 0.046f else 0.058f) * (1f - blink * 0.92f))
                    eyePaint.color = dark
                    eyePaint.alpha = 255
                    arcRect.set(cx - eyeSep - eyeW + eyeXShift, eyeY - eyeH, cx - eyeSep + eyeW + eyeXShift, eyeY + eyeH)
                    canvas.drawOval(arcRect, eyePaint)
                    arcRect.set(cx + eyeSep - eyeW + eyeXShift, eyeY - eyeH, cx + eyeSep + eyeW + eyeXShift, eyeY + eyeH)
                    canvas.drawOval(arcRect, eyePaint)

                    glyphPaint.color = dark
                    glyphPaint.alpha = 240
                    glyphPaint.strokeWidth = size * 0.032f
                    val gW = size * 0.105f
                    val gH = size * 0.082f
                    val gxShift = eyeXShift * 0.35f
                    arcRect.set(cx - eyeSep - gW + gxShift, eyeY - gH, cx - eyeSep + gW + gxShift, eyeY + gH)
                    canvas.drawRoundRect(arcRect, size * 0.03f, size * 0.03f, glyphPaint)
                    arcRect.set(cx + eyeSep - gW + gxShift, eyeY - gH, cx + eyeSep + gW + gxShift, eyeY + gH)
                    canvas.drawRoundRect(arcRect, size * 0.03f, size * 0.03f, glyphPaint)
                    canvas.drawLine(cx - eyeSep + gW + gxShift, eyeY - size * 0.01f, cx + eyeSep - gW + gxShift, eyeY - size * 0.01f, glyphPaint)

                    glyphPaint.strokeWidth = size * 0.040f
                    val mouthY = cy + size * 0.155f + faceDy
                    if (working) {
                        canvas.drawLine(cx - size * 0.075f + faceDx, mouthY, cx + size * 0.075f + faceDx, mouthY - size * 0.01f, glyphPaint)
                    } else {
                        tmpPath.reset()
                        tmpPath.moveTo(cx - size * 0.075f + faceDx, mouthY)
                        tmpPath.quadTo(cx + size * 0.01f + faceDx, mouthY + size * 0.025f, cx + size * 0.08f + faceDx, mouthY - size * 0.022f)
                        canvas.drawPath(tmpPath, glyphPaint)
                    }
                }

                Role.FRONTEND -> {
                    fillPaint.color = Color.WHITE
                    fillPaint.alpha = 55
                    canvas.drawCircle(cx - size * 0.21f + faceDx, eyeY + size * 0.11f, size * 0.055f, fillPaint)
                    canvas.drawCircle(cx + size * 0.21f + faceDx, eyeY + size * 0.11f, size * 0.055f, fillPaint)

                    if (working) {
                        glyphPaint.color = dark
                        glyphPaint.alpha = 255
                        glyphPaint.strokeWidth = size * 0.045f
                        arcRect.set(cx - eyeSep - size * 0.055f + eyeXShift, eyeY - size * 0.045f, cx - eyeSep + size * 0.055f + eyeXShift, eyeY + size * 0.055f)
                        canvas.drawArc(arcRect, 195f, 150f, false, glyphPaint)
                        arcRect.set(cx + eyeSep - size * 0.055f + eyeXShift, eyeY - size * 0.045f, cx + eyeSep + size * 0.055f + eyeXShift, eyeY + size * 0.055f)
                        canvas.drawArc(arcRect, 195f, 150f, false, glyphPaint)
                    } else {
                        val eyeR = size * 0.058f
                        val eyeH = max(size * 0.012f, eyeR * (1f - blink * 0.92f))
                        eyePaint.color = dark
                        eyePaint.alpha = 255
                        arcRect.set(cx - eyeSep - eyeR + eyeXShift, eyeY - eyeH, cx - eyeSep + eyeR + eyeXShift, eyeY + eyeH)
                        canvas.drawOval(arcRect, eyePaint)
                        arcRect.set(cx + eyeSep - eyeR + eyeXShift, eyeY - eyeH, cx + eyeSep + eyeR + eyeXShift, eyeY + eyeH)
                        canvas.drawOval(arcRect, eyePaint)
                        if (blink < 0.4f) {
                            fillPaint.color = Color.WHITE
                            fillPaint.alpha = 235
                            canvas.drawCircle(cx - eyeSep - eyeR * 0.28f + eyeXShift, eyeY - eyeH * 0.30f, size * 0.020f, fillPaint)
                            canvas.drawCircle(cx + eyeSep - eyeR * 0.28f + eyeXShift, eyeY - eyeH * 0.30f, size * 0.020f, fillPaint)
                        }
                    }

                    glyphPaint.color = dark
                    glyphPaint.alpha = 255
                    glyphPaint.strokeWidth = size * 0.042f
                    val mouthY = cy + size * 0.125f + faceDy
                    arcRect.set(cx - size * 0.115f + faceDx, mouthY - size * 0.055f, cx + size * 0.115f + faceDx, mouthY + size * 0.08f)
                    canvas.drawArc(arcRect, 15f, 150f, false, glyphPaint)
                }

                Role.PUBLICIDAD -> {
                    val winkWindow = !working && ((tSec % 9.7f) in 4.2f..4.65f)
                    val eyeR = size * 0.066f
                    val leftH = max(size * 0.012f, eyeR * (1f - blink * 0.92f))
                    eyePaint.color = dark
                    eyePaint.alpha = 255
                    arcRect.set(cx - eyeSep - eyeR + eyeXShift, eyeY - leftH, cx - eyeSep + eyeR + eyeXShift, eyeY + leftH)
                    canvas.drawOval(arcRect, eyePaint)
                    if (blink < 0.4f) {
                        fillPaint.color = Color.WHITE
                        fillPaint.alpha = 245
                        canvas.drawCircle(cx - eyeSep - eyeR * 0.28f + eyeXShift, eyeY - leftH * 0.28f, size * 0.023f, fillPaint)
                        canvas.drawCircle(cx - eyeSep + eyeR * 0.22f + eyeXShift, eyeY + leftH * 0.25f, size * 0.011f, fillPaint)
                    }
                    if (winkWindow) {
                        glyphPaint.color = dark
                        glyphPaint.alpha = 255
                        glyphPaint.strokeWidth = size * 0.044f
                        arcRect.set(cx + eyeSep - eyeR + eyeXShift, eyeY - eyeR * 0.5f, cx + eyeSep + eyeR + eyeXShift, eyeY + eyeR * 0.6f)
                        canvas.drawArc(arcRect, 200f, 140f, false, glyphPaint)
                    } else {
                        val rightH = max(size * 0.012f, eyeR * (1f - blink * 0.92f))
                        arcRect.set(cx + eyeSep - eyeR + eyeXShift, eyeY - rightH, cx + eyeSep + eyeR + eyeXShift, eyeY + rightH)
                        canvas.drawOval(arcRect, eyePaint)
                        if (blink < 0.4f) {
                            fillPaint.color = Color.WHITE
                            fillPaint.alpha = 245
                            canvas.drawCircle(cx + eyeSep - eyeR * 0.28f + eyeXShift, eyeY - rightH * 0.28f, size * 0.023f, fillPaint)
                            canvas.drawCircle(cx + eyeSep + eyeR * 0.22f + eyeXShift, eyeY + rightH * 0.25f, size * 0.011f, fillPaint)
                        }
                    }

                    val mouthY = cy + size * 0.125f + faceDy
                    if (working) {
                        val open = 0.5f + 0.5f * abs(sin(tSec * 5.2)).toFloat()
                        fillPaint.color = dark
                        fillPaint.alpha = 255
                        arcRect.set(cx - size * 0.105f + faceDx, mouthY - size * 0.02f, cx + size * 0.105f + faceDx, mouthY + size * (0.065f + open * 0.055f))
                        canvas.drawArc(arcRect, 0f, 180f, true, fillPaint)
                    } else {
                        glyphPaint.color = dark
                        glyphPaint.alpha = 255
                        glyphPaint.strokeWidth = size * 0.044f
                        arcRect.set(cx - size * 0.11f + faceDx, mouthY - size * 0.055f, cx + size * 0.11f + faceDx, mouthY + size * 0.075f)
                        canvas.drawArc(arcRect, 12f, 156f, false, glyphPaint)
                    }
                }
            }

            canvas.restore()

            if (working) {
                when (role) {
                    Role.ORQUESTADOR -> {
                        fillPaint.color = Color.WHITE
                        for (k in 0 until 3) {
                            val a = 0.35f + 0.65f * abs(sin((tSec * 2.2f - k * 0.25f) * PI)).toFloat()
                            fillPaint.alpha = (a * 220).toInt()
                            canvas.drawCircle(cx + size * (0.20f + k * 0.08f), cy - size * (0.30f + k * 0.05f), size * (0.022f + k * 0.008f), fillPaint)
                        }
                    }
                    Role.PUBLICIDAD -> {
                        glyphPaint.color = Color.WHITE
                        glyphPaint.strokeWidth = size * 0.025f
                        for (k in 0 until 3) {
                            val a = -PI * 0.85 + k * PI * 0.35
                            val tw = 0.5f + 0.5f * sin((tSec * 2.4f + k * 0.33f) * 2.0 * PI).toFloat()
                            val sx = cx + (size * 0.36f) * cos(a).toFloat()
                            val sy = cy + (size * 0.36f) * sin(a).toFloat()
                            val l = size * (0.025f + 0.035f * tw)
                            glyphPaint.alpha = (120 + 135 * tw).toInt()
                            canvas.drawLine(sx - l, sy, sx + l, sy, glyphPaint)
                            canvas.drawLine(sx, sy - l, sx, sy + l, glyphPaint)
                        }
                    }
                    Role.FRONTEND -> {
                        val tw = 0.5f + 0.5f * sin(tSec * 5.0 * PI).toFloat()
                        glyphPaint.color = Color.WHITE
                        glyphPaint.strokeWidth = size * 0.025f
                        glyphPaint.alpha = (100 + 155 * tw).toInt()
                        val sx = cx + size * 0.27f
                        val sy = cy - size * 0.24f
                        val l = size * (0.02f + 0.04f * tw)
                        canvas.drawLine(sx - l, sy, sx + l, sy, glyphPaint)
                        canvas.drawLine(sx, sy - l, sx, sy + l, glyphPaint)
                    }
                    Role.BACKEND -> Unit
                }
            }
        }

        private fun smooth(x: Float): Float {
            val c = x.coerceIn(0f, 1f)
            return c * c * (3f - 2f * c)
        }
    }
}
