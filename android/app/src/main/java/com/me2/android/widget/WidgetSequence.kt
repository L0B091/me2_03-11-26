package com.me2.android.widget

/** Un clip de una accion: cuadros WebP en orden. */
class WidgetClip(val name: String, val frames: IntArray)

/** Una accion (p. ej. "musica"): entrada, variantes en orden numerico y salida. */
class WidgetAction(val id: String, val clips: List<WidgetClip>)

/** Posicion dentro de una accion: clip y pagina (bloque de hasta [WidgetSequence.PAGE] cuadros). */
data class WidgetCursor(val clip: Int, val page: Int)

/**
 * Logica pura de reproduccion (sin Android, testeable):
 * dentro de una accion se reproduce entrada, luego las variantes en orden fijo 1..N, luego salida, y se vuelve a entrada.
 * En cada encendido de pantalla se elige una accion distinta de la ultima (si hay mas de una) y se arranca en su entrada.
 */
object WidgetSequence {
    const val FPS = 6
    const val FRAME_MS = 167L
    /** Cuadros por pagina = hijos del ViewFlipper. */
    const val PAGE = 30
    /** Si un paso llega mas tarde que esto respecto de lo previsto, se considera que la pantalla estuvo apagada. */
    const val SCREEN_OFF_GAP_MS = 2_500L

    fun pages(clip: WidgetClip): Int = ((clip.frames.size + PAGE - 1) / PAGE).coerceAtLeast(1)

    fun start(): WidgetCursor = WidgetCursor(0, 0)

    /** Siguiente pagina; tras la ultima pagina de salida vuelve a la entrada. */
    fun next(action: WidgetAction, c: WidgetCursor): WidgetCursor {
        val clip = action.clips[c.clip.coerceIn(0, action.clips.size - 1)]
        if (c.page + 1 < pages(clip)) return WidgetCursor(c.clip, c.page + 1)
        val nextClip = c.clip + 1
        return if (nextClip < action.clips.size) WidgetCursor(nextClip, 0) else start()
    }

    /** Cuadros de la pagina (menos de PAGE solo en la ultima pagina de un clip). */
    fun pageFrames(action: WidgetAction, c: WidgetCursor): IntArray {
        val f = action.clips[c.clip].frames
        val from = (c.page * PAGE).coerceAtMost(f.size)
        val to = minOf(from + PAGE, f.size)
        return f.copyOfRange(from, to)
    }

    fun pageDurationMs(action: WidgetAction, c: WidgetCursor): Long = pageFrames(action, c).size * FRAME_MS

    /**
     * Los PAGE hijos del ViewFlipper. Una pagina incompleta se completa con los primeros cuadros de la pagina
     * siguiente: si el cambio de pagina llega unos ms tarde, se ve el cuadro correcto y no un salto hacia atras.
     */
    fun flipperFrames(action: WidgetAction, c: WidgetCursor): IntArray {
        val out = IntArray(PAGE)
        val own = pageFrames(action, c)
        val follow = pageFrames(action, next(action, c))
        for (i in 0 until PAGE) out[i] = if (i < own.size) own[i] else follow[(i - own.size) % follow.size]
        return out
    }

    /** Accion para un nuevo encendido de pantalla: distinta de la ultima si hay mas de una; con una sola, esa misma. */
    fun pickActionForScreenOn(ids: List<String>, last: String?, random: kotlin.random.Random = kotlin.random.Random.Default): String {
        if (ids.isEmpty()) return ""
        if (ids.size == 1) return ids[0]
        val others = ids.filter { it != last }
        return others[random.nextInt(others.size)]
    }

    /** true si el paso llego tan tarde que la pantalla debio estar apagada (las alarmas no despiertan el telefono). */
    fun looksLikeScreenWasOff(expectedAt: Long, now: Long): Boolean = expectedAt != 0L && now - expectedAt > SCREEN_OFF_GAP_MS
}
