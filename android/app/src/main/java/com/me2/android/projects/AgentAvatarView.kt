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
        private var phase: Float = 0f
        private var animator: ValueAnimator? = null

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.parseColor("#0B1618") }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val arcRect = RectF()
        private val tmpPath = Path()
        private val eyePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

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
            val working = state == State.WORKING
            val t = phase // 0..1 loop
            val wave = sin(t * 2.0 * PI).toFloat()
            val color = role.primaryColor

            // Aura exterior (solo trabajando, publicidad/orquestador la usan más).
            if (working && (role == Role.PUBLICIDAD || role == Role.ORQUESTADOR)) {
                val a = 0.5f + 0.5f * sin(t * 4.0 * PI).toFloat()
                fillPaint.color = color
                fillPaint.alpha = (30 + a * 50).toInt()
                canvas.drawCircle(cx, cy, size * (0.47f + a * 0.025f), fillPaint)
            }

            // Cabeza: círculo relleno del color del agente, con leve respiración.
            val breathe = if (working) 1f else 1f + wave * 0.012f
            fillPaint.color = color
            fillPaint.alpha = 255
            canvas.drawCircle(cx, cy, size * 0.455f * breathe, fillPaint)
            // Brillo suave arriba a la izquierda para dar volumen.
            fillPaint.color = Color.WHITE
            fillPaint.alpha = 38
            canvas.drawCircle(cx - size * 0.15f, cy - size * 0.18f, size * 0.16f, fillPaint)

            // Movimiento de la cara dentro del círculo: flota en reposo, rebota/inclina trabajando.
            var faceDx = 0f
            var faceDy = sin(t * 2.0 * PI).toFloat() * size * 0.012f
            var tilt = 0f
            when (role) {
                Role.BACKEND -> if (working) faceDy = -abs(sin(t * 4.0 * PI)).toFloat() * size * 0.035f
                Role.FRONTEND -> if (working) tilt = sin(t * 2.0 * PI).toFloat() * 9f
                Role.PUBLICIDAD -> if (working) faceDy = -abs(sin(t * 3.0 * PI)).toFloat() * size * 0.03f
                else -> Unit
            }

            // Mirada: en reposo recorre izquierda → centro → derecha → centro. Trabajando, según el rol.
            val glance = glanceFor(role, working, t)
            faceDx = glance * size * 0.035f

            val blink = blinkAmount(t, working)
            canvas.save()
            canvas.rotate(tilt, cx, cy)
            canvas.translate(faceDx, faceDy)
            drawFace(canvas, cx, cy, size, working, t, blink, glance)
            canvas.restore()

            if (working) drawRoleAccents(canvas, cx, cy, size, t)
        }

        private fun glanceFor(role: Role, working: Boolean, t: Float): Float {
            if (!working) {
                // 4 tramos: centro, izquierda, centro, derecha con transiciones suaves.
                val seg = (t * 4f)
                val idx = seg.toInt().coerceIn(0, 3)
                val f = smooth(seg - idx)
                val from = floatArrayOf(0f, 0f, -1f, 0f)[idx]
                val to = floatArrayOf(0f, -1f, 0f, 1f)[idx]
                // hold mitad del tramo, transición en la segunda mitad
                val k = if (f < 0.55f) 0f else smooth((f - 0.55f) / 0.45f)
                return from + (to - from) * k
            }
            return when (role) {
                Role.ORQUESTADOR -> sin(t * 4.0 * PI).toFloat()          // escanea de lado a lado
                Role.BACKEND -> sin(t * 8.0 * PI).toFloat() * 0.8f       // lectura rápida de código
                Role.FRONTEND -> sin(t * 3.0 * PI).toFloat()             // mira alrededor creativo
                Role.PUBLICIDAD -> sin(t * 2.0 * PI).toFloat() * 0.4f
            }
        }

        /** 0 = ojos abiertos, 1 = cerrados. Parpadeo natural periódico, a veces doble. */
        private fun blinkAmount(t: Float, working: Boolean): Float {
            fun blinkAt(center: Float, width: Float): Float {
                val d = abs(t - center)
                return if (d < width) (1f - d / width).coerceIn(0f, 1f) else 0f
            }
            var b = blinkAt(0.62f, 0.035f)
            if (!working) b = max(b, blinkAt(0.68f, 0.03f)) // doble parpadeo en reposo
            if (working && role == Role.PUBLICIDAD) b = 0f  // ojos bien abiertos, entusiasmada
            return b
        }

        private fun drawFace(canvas: Canvas, cx: Float, cy: Float, size: Float, working: Boolean, t: Float, blink: Float, glance: Float) {
            val dark = Color.parseColor("#10161A")
            val eyeDx = size * 0.135f
            val eyeY = cy - size * 0.03f
            val eyeW = size * 0.075f
            var eyeH = size * 0.13f
            var happy = false
            when (role) {
                Role.BACKEND -> if (working) eyeH *= 0.55f                       // entrecierra concentrado
                Role.FRONTEND -> happy = working                                  // ojos felices
                Role.PUBLICIDAD -> if (working) { eyeH *= 1.2f; eyeW.let { } }    // ojos grandes y brillantes
                Role.ORQUESTADOR -> Unit
            }
            val open = (1f - blink).coerceAtLeast(0.06f)
            eyePaint.color = dark
            eyePaint.alpha = 255
            eyePaint.style = if (happy) Paint.Style.STROKE else Paint.Style.FILL
            eyePaint.strokeWidth = size * 0.045f
            eyePaint.strokeCap = Paint.Cap.ROUND

            for (side in intArrayOf(-1, 1)) {
                val ex = cx + side * eyeDx
                canvas.save()
                // Orquestador trabajando: ojos levemente inclinados, concentrado.
                if (working && role == Role.ORQUESTADOR) canvas.rotate(side * -10f, ex, eyeY)
                if (happy && blink < 0.5f) {
                    arcRect.set(ex - eyeW * 1.2f, eyeY - eyeH * 0.45f, ex + eyeW * 1.2f, eyeY + eyeH * 0.55f)
                    canvas.drawArc(arcRect, 200f, 140f, false, eyePaint)
                } else {
                    val hh = eyeH * open / 2f
                    val ew = if (role == Role.PUBLICIDAD && working) eyeW * 1.2f else eyeW
                    arcRect.set(ex - ew, eyeY - hh, ex + ew, eyeY + hh)
                    canvas.drawRoundRect(arcRect, ew, ew, eyePaint)
                    if (open > 0.5f) {
                        // Brillo en el ojo.
                        fillPaint.color = Color.WHITE
                        fillPaint.alpha = if (role == Role.PUBLICIDAD && working) 240 else 190
                        canvas.drawCircle(ex + ew * 0.3f + glance * ew * 0.1f, eyeY - hh * 0.4f, ew * 0.32f, fillPaint)
                    }
                }
                canvas.restore()
            }

            // Cejas sutiles para el orquestador concentrado.
            if (working && role == Role.ORQUESTADOR) {
                eyePaint.style = Paint.Style.STROKE
                eyePaint.strokeWidth = size * 0.035f
                val by = eyeY - eyeH * 0.95f
                canvas.drawLine(cx - eyeDx - eyeW * 1.2f, by - size * 0.01f, cx - eyeDx + eyeW * 1.1f, by + size * 0.025f, eyePaint)
                canvas.drawLine(cx + eyeDx - eyeW * 1.1f, by + size * 0.025f, cx + eyeDx + eyeW * 1.2f, by - size * 0.01f, eyePaint)
            }

            // Boca: sonrisa suave en reposo; expresiones según rol trabajando.
            eyePaint.style = Paint.Style.STROKE
            eyePaint.strokeWidth = size * 0.035f
            eyePaint.color = dark
            val my = cy + size * 0.15f
            val mw = size * 0.09f
            when {
                working && role == Role.PUBLICIDAD -> {
                    // Boca abierta de entusiasmo.
                    eyePaint.style = Paint.Style.FILL
                    val o = 0.8f + 0.2f * sin(t * 6.0 * PI).toFloat()
                    arcRect.set(cx - mw * 0.8f, my - size * 0.03f, cx + mw * 0.8f, my + size * 0.06f * o)
                    canvas.drawOval(arcRect, eyePaint)
                }
                working && role == Role.BACKEND -> {
                    // Boquita recta concentrada que se mueve apenas.
                    val dx = sin(t * 8.0 * PI).toFloat() * size * 0.015f
                    canvas.drawLine(cx - mw * 0.6f + dx, my, cx + mw * 0.6f + dx, my, eyePaint)
                }
                working && role == Role.FRONTEND -> {
                    arcRect.set(cx - mw * 1.2f, my - mw * 0.8f, cx + mw * 1.2f, my + mw * 0.8f)
                    canvas.drawArc(arcRect, 20f, 140f, false, eyePaint)
                }
                else -> {
                    arcRect.set(cx - mw, my - mw * 0.6f, cx + mw, my + mw * 0.6f)
                    canvas.drawArc(arcRect, 25f, 130f, false, eyePaint)
                }
            }
            eyePaint.style = Paint.Style.FILL
        }

        private fun drawRoleAccents(canvas: Canvas, cx: Float, cy: Float, size: Float, t: Float) {
            when (role) {
                Role.ORQUESTADOR -> {
                    // Puntos de pensamiento arriba a la derecha, pulsando en secuencia.
                    for (k in 0..2) {
                        val local = (t * 2f - k * 0.18f).mod(1f)
                        fillPaint.color = Color.WHITE
                        fillPaint.alpha = (90 + 165 * (0.5f + 0.5f * sin(local * 2.0 * PI).toFloat())).toInt().coerceAtMost(255)
                        canvas.drawCircle(cx + size * (0.20f + k * 0.08f), cy - size * (0.30f + k * 0.05f), size * (0.022f + k * 0.008f), fillPaint)
                    }
                }
                Role.PUBLICIDAD -> {
                    // Destellos alrededor.
                    glyphPaint.color = Color.WHITE
                    glyphPaint.strokeWidth = size * 0.025f
                    for (k in 0 until 3) {
                        val a = -PI * 0.85 + k * PI * 0.35
                        val tw = 0.5f + 0.5f * sin((t * 3f + k * 0.33f) * 2.0 * PI).toFloat()
                        val sx = cx + (size * 0.36f) * cos(a).toFloat()
                        val sy = cy + (size * 0.36f) * sin(a).toFloat()
                        val l = size * (0.025f + 0.035f * tw)
                        glyphPaint.alpha = (120 + 135 * tw).toInt()
                        canvas.drawLine(sx - l, sy, sx + l, sy, glyphPaint)
                        canvas.drawLine(sx, sy - l, sx, sy + l, glyphPaint)
                    }
                }
                Role.FRONTEND -> {
                    // Destello pequeño junto a la cara.
                    val tw = 0.5f + 0.5f * sin(t * 6.0 * PI).toFloat()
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

        private fun smooth(x: Float): Float {
            val c = x.coerceIn(0f, 1f)
            return c * c * (3f - 2f * c)
        }
    }
}
