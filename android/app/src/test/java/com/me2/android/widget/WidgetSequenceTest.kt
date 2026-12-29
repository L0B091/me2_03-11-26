package com.me2.android.widget

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class WidgetSequenceTest {
    private fun clip(name: String, n: Int, base: Int) = WidgetClip(name, IntArray(n) { base + it })
    private val musica = WidgetAction("musica", listOf(
        clip("entrada", 60, 1000), clip("var1", 60, 2000), clip("var2", 60, 3000), clip("var3", 60, 4000), clip("salida", 59, 5000)
    ))

    /** Recorre la secuencia y devuelve los clips en el orden en que empiezan. */
    private fun clipStarts(a: WidgetAction, steps: Int): List<String> {
        var c = WidgetSequence.start()
        val out = mutableListOf(a.clips[c.clip].name)
        repeat(steps) {
            val n = WidgetSequence.next(a, c)
            if (n.clip != c.clip) out += a.clips[n.clip].name
            c = n
        }
        return out
    }

    @Test fun ordenFijoEntradaVariantesSalidaYVuelta() {
        // 5 clips x 2 paginas = 10 pasos por vuelta
        assertEquals(
            listOf("entrada", "var1", "var2", "var3", "salida", "entrada", "var1", "var2", "var3", "salida", "entrada"),
            clipStarts(musica, 20)
        )
    }

    @Test fun cadaClipDuraSusPaginas() {
        var c = WidgetSequence.start()
        val pagesPerClip = mutableListOf<Int>()
        var count = 1
        repeat(10) {
            val n = WidgetSequence.next(musica, c)
            if (n.page == 0) { pagesPerClip += count; count = 0 }
            count++
            c = n
        }
        assertEquals(listOf(2, 2, 2, 2, 2), pagesPerClip)
        assertEquals(59 * 167L, WidgetSequence.pageDurationMs(musica, WidgetCursor(4, 0)) + WidgetSequence.pageDurationMs(musica, WidgetCursor(4, 1)))
    }

    @Test fun variantesEnOrdenNumericoAunqueHayaMas() {
        val many = WidgetAction("x", listOf(clip("entrada", 30, 0)) + (1..12).map { clip("var" + it, 30, it * 100) } + clip("salida", 30, 9000))
        val starts = clipStarts(many, 14)
        assertEquals(listOf("entrada") + (1..12).map { "var" + it } + listOf("salida", "entrada"), starts)
    }

    @Test fun paginaIncompletaSeCompletaConElClipSiguiente() {
        val last = WidgetCursor(4, 1) // salida: 59 cuadros -> pagina 1 con 29
        val own = WidgetSequence.pageFrames(musica, last)
        assertEquals(29, own.size)
        val f = WidgetSequence.flipperFrames(musica, last)
        assertEquals(30, f.size)
        assertArrayEquals(own, f.copyOfRange(0, 29))
        assertEquals("el cuadro 30 es el primero de la entrada siguiente", 1000, f[29])
        assertArrayEquals(musica.clips[1].frames.copyOfRange(30, 60), WidgetSequence.flipperFrames(musica, WidgetCursor(1, 1)))
    }

    @Test fun encendidoDePantallaEligeAccionDistintaDeLaUltima() {
        val ids = listOf("musica", "celular", "cafe")
        val rnd = Random(7)
        var last: String? = null
        repeat(200) {
            val pick = WidgetSequence.pickActionForScreenOn(ids, last, rnd)
            assertTrue(pick in ids)
            if (last != null) assertNotEquals(last, pick)
            last = pick
        }
    }

    @Test fun conUnaSolaAccionSeReiniciaEsaMisma() {
        assertEquals("musica", WidgetSequence.pickActionForScreenOn(listOf("musica"), "musica"))
        assertEquals("musica", WidgetSequence.pickActionForScreenOn(listOf("musica"), null))
        assertEquals(WidgetCursor(0, 0), WidgetSequence.start())
    }

    @Test fun pasoTardioIndicaPantallaApagada() {
        assertFalse(WidgetSequence.looksLikeScreenWasOff(10_000, 10_300))
        assertFalse(WidgetSequence.looksLikeScreenWasOff(0, 99_000))
        assertTrue(WidgetSequence.looksLikeScreenWasOff(10_000, 40_000))
    }

    @Test fun registroRealMusicaEnOrden() {
        val a = WidgetActionRegistry.ACTIONS.single { it.id == "musica" }
        assertEquals(listOf("entrada", "var1", "var2", "var3", "salida"), a.clips.map { it.name })
        assertEquals(listOf(60, 60, 60, 60, 59), a.clips.map { it.frames.size })
        assertEquals(299, a.clips.sumOf { it.frames.size })
        assertEquals(299, a.clips.flatMap { it.frames.toList() }.toSet().size)
    }
}
