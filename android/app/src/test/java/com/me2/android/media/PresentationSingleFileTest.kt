package com.me2.android.media

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Presentación v4 (94006b6): PRESENTACION_001 → 002 → 003 y después el loop neutral. */
class PresentationSingleFileTest {
    private val dir = listOf(File("src/main/assets/ME2_MEDIA/00_PRESENTACION"), File("app/src/main/assets/ME2_MEDIA/00_PRESENTACION")).first { it.isDirectory }

    @Test fun carpetaTieneSoloPresentacion001() {
        assertEquals(
            listOf("PRESENTACION_001.mp4", "PRESENTACION_002.mp4", "PRESENTACION_003.mp4"),
            dir.list()!!.filter { it.endsWith(".mp4") }.sorted()
        )
    }

    @Test fun secuenciaEsUnSoloClipYLuegoLoopNeutral() {
        val lib = (dir.list()!!.filter { it.endsWith(".mp4") }.map { "00_PRESENTACION/$it" } + "01_LOOP_NEUTRAL/NEUTRAL_001.mp4")
            .map { MediaNameParser.parse(it)!! }
        val seq = MediaSelector.secuenciaPresentacion(lib)
        assertEquals(listOf("PRESENTACION_001", "PRESENTACION_002", "PRESENTACION_003"), seq.map { it.id })
        val mid = AvatarStateMachine.onClipEnded(AvatarState.PRESENTACION, presentationHasNext = true)
        assertTrue(mid.advancePresentation)
        val end = AvatarStateMachine.onClipEnded(AvatarState.PRESENTACION, presentationHasNext = false)
        assertEquals(AvatarState.LOOP_NEUTRAL, end.next); assertTrue(end.presentationCompleted); assertFalse(end.advancePresentation)
    }
}
