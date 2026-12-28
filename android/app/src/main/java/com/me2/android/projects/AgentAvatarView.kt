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
 * (respiración/órbita suave propia de cada rol en IDLE; movimiento vivo propio de cada rol en WORKING:
 * radar del orquestador, paquetes del backend, marcos/cursor del frontend, ondas de la publicidad).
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
            val working = state == State.WORKING
            val pulse = 0.5f + 0.5f * sin(phase * 2.0 * PI).toFloat()
            val primary = role.primaryColor
            val secondary = role.secondaryColor
            val stroke = (size * 0.06f).coerceAtLeast(2f)

            canvas.drawCircle(cx, cy, r, bgPaint)
            // Halo interior: respira suave en reposo, late más fuerte trabajando.
            fillPaint.color = primary
            fillPaint.alpha = if (working) (40 + (pulse * 50).toInt()) else (16 + (pulse * 22).toInt())
            canvas.drawCircle(cx, cy, r * (if (working) 0.70f + pulse * 0.16f else 0.66f + pulse * 0.08f), fillPaint)

            ringPaint.strokeWidth = stroke
            ringPaint.color = primary
            ringPaint.alpha = if (working) 90 else 120
            canvas.drawCircle(cx, cy, r - stroke, ringPaint)

            glyphPaint.strokeWidth = (size * 0.05f).coerceAtLeast(2f)
            glyphPaint.color = primary
            glyphPaint.alpha = 245
            fillPaint.color = secondary

            when (role) {
                Role.ORQUESTADOR -> drawOrquestador(canvas, cx, cy, size, r, stroke, working, pulse)
                Role.BACKEND -> drawBackend(canvas, cx, cy, size, working, pulse)
                Role.FRONTEND -> drawFrontend(canvas, cx, cy, size, working, pulse)
                Role.PUBLICIDAD -> drawPublicidad(canvas, cx, cy, size, r, working, pulse)
            }
        }

        /** Orquestador: reposo = núcleo que respira con un satélite en órbita lenta.
         *  Trabajando = radar: barrido giratorio + anillos que se expanden. */
        private fun drawOrquestador(canvas: Canvas, cx: Float, cy: Float, size: Float, r: Float, stroke: Float, working: Boolean, pulse: Float) {
            val orbitR = size * 0.27f
            if (working) {
                // Barrido de radar.
                arcRect.set(cx - (r - stroke), cy - (r - stroke), cx + (r - stroke), cy + (r - stroke))
                ringPaint.color = role.secondaryColor
                for (k in 0..5) {
                    ringPaint.alpha = 220 - k * 34
                    canvas.drawArc(arcRect, phase * 360f - k * 12f, 12f, false, ringPaint)
                }
                // Anillos de radar expandiéndose desde el centro.
                ringPaint.color = role.primaryColor
                for (k in 0..1) {
                    val t = (phase * 2f + k * 0.5f) % 1f
                    ringPaint.alpha = ((1f - t) * 200).toInt()
                    canvas.drawCircle(cx, cy, size * (0.08f + t * 0.34f), ringPaint)
                }
            } else {
                glyphPaint.alpha = 150
                canvas.drawCircle(cx, cy, orbitR, glyphPaint)
            }
            val coreR = size * (if (working) 0.10f + pulse * 0.035f else 0.11f + pulse * 0.02f)
            fillPaint.color = role.primaryColor
            fillPaint.alpha = 245
            canvas.drawCircle(cx, cy, coreR, fillPaint)
            if (!working) {
                val angle = phase * 2.0 * PI
                val sx = cx + orbitR * cos(angle).toFloat()
                val sy = cy + orbitR * sin(angle).toFloat()
                fillPaint.color = role.secondaryColor
                fillPaint.alpha = 235
                canvas.drawCircle(sx, sy, size * 0.055f, fillPaint)
            }
        }

        /** Backend: reposo = luces del servidor que laten despacio en secuencia.
         *  Trabajando = paquetes de datos que viajan por cada barra. */
        private fun drawBackend(canvas: Canvas, cx: Float, cy: Float, size: Float, working: Boolean, pulse: Float) {
            val bw = size * 0.40f
            val bh = size * 0.09f
            val gap = size * 0.13f
            for (i in -1..1) {
                val row = i + 1
                val y = cy + i * gap
                arcRect.set(cx - bw / 2f, y - bh / 2f, cx + bw / 2f, y + bh / 2f)
                glyphPaint.alpha = 220
                canvas.drawRoundRect(arcRect, bh / 2f, bh / 2f, glyphPaint)
                if (working) {
                    // Paquete que recorre la barra; cada fila va desfasada.
                    val t = (phase * 2f + row * 0.33f) % 1f
                    val px = cx - bw / 2f + bh * 0.6f + t * (bw - bh * 1.2f)
                    fillPaint.color = role.secondaryColor
                    fillPaint.alpha = (120 + 135 * sin(t * PI).toFloat()).toInt()
                    canvas.drawRoundRect(px - bh * 0.55f, y - bh * 0.28f, px + bh * 0.55f, y + bh * 0.28f, bh / 3f, bh / 3f, fillPaint)
                } else {
                    val local = 0.5f + 0.5f * sin((phase + row * 0.33f) * 2.0 * PI).toFloat()
                    fillPaint.color = role.secondaryColor
                    fillPaint.alpha = (90 + local * 150).toInt()
                    canvas.drawCircle(cx + bw * 0.32f, y, bh * 0.30f, fillPaint)
                }
            }
        }

        /** Frontend: reposo = ventana con cursor que parpadea suave.
         *  Trabajando = marcos de layout que se reacomodan + cursor que escribe. */
        private fun drawFrontend(canvas: Canvas, cx: Float, cy: Float, size: Float, working: Boolean, pulse: Float) {
            val half = size * 0.24f
            arcRect.set(cx - half, cy - half * 0.85f, cx + half, cy + half * 0.85f)
            glyphPaint.alpha = 230
            canvas.drawRoundRect(arcRect, size * 0.05f, size * 0.05f, glyphPaint)
            val topY = cy - half * 0.35f
            canvas.drawLine(cx - half, topY, cx + half, topY, glyphPaint)
            fillPaint.color = role.secondaryColor
            fillPaint.alpha = 210
            canvas.drawCircle(cx - half * 0.7f, cy - half * 0.6f, size * 0.028f, fillPaint)

            val splitX = cx - half * 0.25f
            if (working) {
                // El divisor lateral se desplaza como si se reacomodara el layout.
                val shift = sin(phase * 2.0 * PI).toFloat() * half * 0.28f
                canvas.drawLine(splitX + shift, topY, splitX + shift, cy + half * 0.85f, glyphPaint)
                // Bloques de contenido que aparecen y desaparecen.
                fillPaint.color = role.primaryColor
                for (k in 0..1) {
                    val t = (phase * 2f + k * 0.5f) % 1f
                    fillPaint.alpha = (80 + 160 * sin(t * PI).toFloat()).toInt()
                    val bx = splitX + shift + half * 0.18f
                    val by = topY + half * (0.25f + k * 0.45f)
                    canvas.drawRoundRect(bx, by, bx + half * (0.45f + 0.45f * t), by + half * 0.2f, size * 0.02f, size * 0.02f, fillPaint)
                }
                // Cursor de escritura parpadeando rápido.
                if ((phase * 8f).toInt() % 2 == 0) {
                    fillPaint.color = role.secondaryColor
                    fillPaint.alpha = 255
                    canvas.drawRect(cx - half * 0.75f, topY + half * 0.2f, cx - half * 0.68f, topY + half * 0.75f, fillPaint)
                }
            } else {
                canvas.drawLine(splitX, topY, splitX, cy + half * 0.85f, glyphPaint)
                // Cursor que parpadea lento al respirar.
                fillPaint.color = role.secondaryColor
                fillPaint.alpha = (60 + pulse * 195).toInt()
                canvas.drawRect(cx - half * 0.75f, topY + half * 0.25f, cx - half * 0.68f, topY + half * 0.7f, fillPaint)
            }
        }

        /** Publicidad: reposo = estrella que late suave.
         *  Trabajando = estrella girando con ondas de difusión que se expanden. */
        private fun drawPublicidad(canvas: Canvas, cx: Float, cy: Float, size: Float, r: Float, working: Boolean, pulse: Float) {
            if (working) {
                ringPaint.strokeWidth = (size * 0.035f).coerceAtLeast(1.5f)
                ringPaint.color = role.secondaryColor
                for (k in 0..2) {
                    val t = (phase * 1.5f + k / 3f) % 1f
                    ringPaint.alpha = ((1f - t) * 220).toInt()
                    canvas.drawCircle(cx, cy, size * (0.12f + t * 0.33f), ringPaint)
                }
                // Destellos radiales que giran.
                glyphPaint.color = role.secondaryColor
                for (k in 0 until 8) {
                    val a = (phase * 2.0 * PI / 2.0) + k * PI / 4.0
                    val r1 = size * 0.30f
                    val r2 = size * (0.36f + pulse * 0.04f)
                    glyphPaint.alpha = if (k % 2 == 0) 230 else 140
                    canvas.drawLine(
                        cx + r1 * cos(a).toFloat(), cy + r1 * sin(a).toFloat(),
                        cx + r2 * cos(a).toFloat(), cy + r2 * sin(a).toFloat(), glyphPaint
                    )
                }
                glyphPaint.color = role.primaryColor
            }
            val s = size * (if (working) 0.20f + pulse * 0.03f else 0.21f + pulse * 0.015f)
            val rot = if (working) phase * (PI / 2.0) else 0.0
            tmpPath.reset()
            val pts = floatArrayOf(0f, -1f, 0.32f, -0.32f, 1f, 0f, 0.32f, 0.32f, 0f, 1f, -0.32f, 0.32f, -1f, 0f, -0.32f, -0.32f)
            for (k in 0 until 8) {
                val x = pts[k * 2] * s
                val y = pts[k * 2 + 1] * s
                val rx = cx + (x * cos(rot) - y * sin(rot)).toFloat()
                val ry = cy + (x * sin(rot) + y * cos(rot)).toFloat()
                if (k == 0) tmpPath.moveTo(rx, ry) else tmpPath.lineTo(rx, ry)
            }
            tmpPath.close()
            glyphPaint.alpha = 245
            canvas.drawPath(tmpPath, glyphPaint)
            fillPaint.color = role.secondaryColor
            fillPaint.alpha = 235
            canvas.drawCircle(cx, cy, size * (0.05f + pulse * 0.02f), fillPaint)
        }
    }
}
