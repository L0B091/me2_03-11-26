package com.me2.android.media

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class WelcomeBackPolicyTest {
    @Test fun debounce() {
        val hora = 60L * 60L * 1000L
        assertEquals(hora, WelcomeBackPolicy.minAusenciaMs)
        // Menos de 60 min: no saluda (cerrar y abrir en segundos, o volver a los 30 min)
        assertFalse(WelcomeBackPolicy.debeSaludar(1_000, 31_000, false, false))
        assertFalse(WelcomeBackPolicy.debeSaludar(1_000, 1_000 + 30 * 60_000L, false, false))
        assertFalse(WelcomeBackPolicy.debeSaludar(1_000, 1_000 + hora - 1, false, false))
        // 60 min o más: saluda
        assertTrue(WelcomeBackPolicy.debeSaludar(1_000, 1_000 + hora, false, false))
        assertTrue(WelcomeBackPolicy.debeSaludar(1_000, 1_000 + 3 * hora, false, false))
        assertFalse(WelcomeBackPolicy.debeSaludar(1_000, 1_000 + 2 * hora, true, false))
        assertFalse(WelcomeBackPolicy.debeSaludar(1_000, 1_000 + 2 * hora, false, true))
        assertFalse(WelcomeBackPolicy.debeSaludar(0, 1_000 + 2 * hora, false, false))
        // sin límite diario: dispara cada vez que pasaron 60 min
        repeat(5) { assertTrue(WelcomeBackPolicy.debeSaludar(1_000L + it * 10 * hora, 1_000L + it * 10 * hora + hora, false, false)) }
    }

    @Test fun noRepiteLaAnterior() {
        val r = Random(7)
        var prev = -1
        repeat(200) { val i = WelcomeBackPolicy.elegirIndice(prev, r); assertNotEquals(prev, i); prev = i }
        assertTrue(WelcomeBackPolicy.frase(0, "Ema").contains("Ema"))
    }
}
