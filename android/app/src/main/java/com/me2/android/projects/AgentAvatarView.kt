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
 * (pulso/órbita suave en IDLE; anillo giratorio + núcleo pulsante en WORKING).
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
            primaryColor = Color.parseColor("#2AE6D4"),
            secondaryColor = Color.parseColor("#8B5CF6"),
            description = "Planifica, delega, supervisa que nadie se trabe y le reporta al agente principal de ME2."
        ),
        BACKEND(
            key = "backend",
            displayName = "Agente Backend",
            shortLabel = "Backend",
            primaryColor = Color.parseColor("#10B981"),
            secondaryColor = Color.parseColor("#34D399"),
            description = "Lee y escribe GitHub, navega internet, escribe código servidor, APIs y paquetes de datos."
        ),
        FRONTEND(
            key = "frontend",
            displayName = "Agente Frontend",
            shortLabel = "Frontend",
            primaryColor = Color.parseColor("#F59E0B"),
            secondaryColor = Color.parseColor("#FB7185"),
            description = "Diseña pantallas, UI/UX, código cliente, lee/escribe GitHub e investiga referencias."
        ),
        PUBLICIDAD(
            key = "publicidad",
            displayName = "Agente Publicidad",
            shortLabel = "Publicidad",
            primaryColor = Color.parseColor("#EC4899"),
            secondaryColor = Color.parseColor("#F472B6"),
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
        private var phase: Float = 0f
        private var animator: ValueAnimator? = null

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.parseColor("#0B1618") }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val arcRect = RectF()
        private val tmpPath = Path()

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
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = if (state == State.WORKING) 1400L else 3600L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    phase = it.animatedValue as Float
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
            val r = size * 0.48f
            val pulse = 0.5f + 0.5f * sin(phase * 2.0 * PI).toFloat()

            canvas.drawCircle(cx, cy, r, bgPaint)
            fillPaint.color = role.primaryColor
            fillPaint.alpha = if (state == State.WORKING) (38 + (pulse * 42).toInt()) else (18 + (pulse * 18).toInt())
            canvas.drawCircle(cx, cy, r * (0.72f + pulse * 0.14f), fillPaint)

            val stroke = (size * 0.065f).coerceAtLeast(2f)
            ringPaint.strokeWidth = stroke
            ringPaint.color = role.primaryColor
            ringPaint.alpha = if (state == State.WORKING) 75 else 110
            canvas.drawCircle(cx, cy, r - stroke, ringPaint)

            if (state == State.WORKING) {
                arcRect.set(cx - (r - stroke), cy - (r - stroke), cx + (r - stroke), cy + (r - stroke))
                ringPaint.color = role.secondaryColor
                ringPaint.alpha = 245
                canvas.drawArc(arcRect, phase * 360f, 115f, false, ringPaint)
                ringPaint.color = role.primaryColor
                canvas.drawArc(arcRect, phase * 360f + 180f, 75f, false, ringPaint)
            }

            glyphPaint.strokeWidth = (size * 0.055f).coerceAtLeast(2f)
            glyphPaint.color = role.primaryColor
            glyphPaint.alpha = 245
            fillPaint.color = role.secondaryColor
            fillPaint.alpha = 235

            when (role) {
                Role.ORQUESTADOR -> {
                    val coreR = size * (0.12f + if (state == State.WORKING) pulse * 0.04f else pulse * 0.015f)
                    fillPaint.color = role.primaryColor
                    canvas.drawCircle(cx, cy, coreR, fillPaint)
                    val orbitR = size * 0.27f
                    glyphPaint.alpha = 160
                    canvas.drawCircle(cx, cy, orbitR, glyphPaint)
                    val angle = phase * 2.0 * PI
                    val sx = cx + orbitR * cos(angle).toFloat()
                    val sy = cy + orbitR * sin(angle).toFloat()
                    fillPaint.color = role.secondaryColor
                    canvas.drawCircle(sx, sy, size * 0.06f, fillPaint)
                }
                Role.BACKEND -> {
                    val bw = size * 0.34f
                    val bh = size * 0.08f
                    val gap = size * 0.12f
                    for (i in -1..1) {
                        val y = cy + i * gap
                        arcRect.set(cx - bw / 2f, y - bh / 2f, cx + bw / 2f, y + bh / 2f)
                        canvas.drawRoundRect(arcRect, bh / 2f, bh / 2f, glyphPaint)
                        fillPaint.alpha = if (state == State.WORKING && ((phase * 3).toInt() % 3 == i + 1)) 255 else 150
                        canvas.drawCircle(cx + bw * 0.32f, y, bh * 0.35f, fillPaint)
                    }
                }
                Role.FRONTEND -> {
                    val half = size * 0.21f
                    arcRect.set(cx - half, cy - half, cx + half, cy + half)
                    canvas.drawRoundRect(arcRect, size * 0.06f, size * 0.06f, glyphPaint)
                    canvas.drawLine(cx - half, cy - half * 0.25f, cx + half, cy - half * 0.25f, glyphPaint)
                    canvas.drawLine(cx - half * 0.15f, cy - half * 0.25f, cx - half * 0.15f, cy + half, glyphPaint)
                    fillPaint.alpha = 200
                    canvas.drawCircle(cx - half * 0.55f, cy - half * 0.62f, size * 0.035f, fillPaint)
                }
                Role.PUBLICIDAD -> {
                    val s = size * 0.22f
                    tmpPath.reset()
                    tmpPath.moveTo(cx, cy - s)
                    tmpPath.lineTo(cx + s * 0.32f, cy - s * 0.32f)
                    tmpPath.lineTo(cx + s, cy)
                    tmpPath.lineTo(cx + s * 0.32f, cy + s * 0.32f)
                    tmpPath.lineTo(cx, cy + s)
                    tmpPath.lineTo(cx - s * 0.32f, cy + s * 0.32f)
                    tmpPath.lineTo(cx - s, cy)
                    tmpPath.lineTo(cx - s * 0.32f, cy - s * 0.32f)
                    tmpPath.close()
                    canvas.drawPath(tmpPath, glyphPaint)
                    canvas.drawCircle(cx, cy, size * (0.055f + pulse * 0.02f), fillPaint)
                }
            }
        }
    }
}
