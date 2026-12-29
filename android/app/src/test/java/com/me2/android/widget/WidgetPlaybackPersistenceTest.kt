package com.me2.android.widget

import android.content.Context
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetPlaybackPersistenceTest {
    private fun prefs(c: Context) = c.getSharedPreferences("me2_widget_playback", Context.MODE_PRIVATE)

    @Test fun encendidoGuardaLaAccionYArrancaEnLaEntrada() {
        val ctx = RuntimeEnvironment.getApplication()
        WidgetPlayback.onScreenOn(ctx)
        val p = prefs(ctx)
        assertEquals("musica", p.getString("last_action", null))
        assertEquals("musica", p.getString("action", null))
        assertEquals(0, p.getInt("clip", -1))
        assertEquals(0, p.getInt("page", -1))
        assertTrue(p.getBoolean("screen_on", false))
    }

    @Test fun pasosAvanzanEnOrdenFijoYVuelvenALaEntrada() {
        val ctx = RuntimeEnvironment.getApplication()
        WidgetPlayback.onScreenOn(ctx)
        val p = prefs(ctx)
        val seen = mutableListOf<Pair<Int, Int>>()
        repeat(11) {
            // simula que la alarma llega a tiempo
            p.edit().putLong("expected", android.os.SystemClock.elapsedRealtime()).apply()
            WidgetPlayback.onStep(ctx)
            seen += p.getInt("clip", -1) to p.getInt("page", -1)
        }
        assertEquals(
            listOf(0 to 1, 1 to 0, 1 to 1, 2 to 0, 2 to 1, 3 to 0, 3 to 1, 4 to 0, 4 to 1, 0 to 0, 0 to 1),
            seen
        )
    }

    @Test fun pantallaApagadaDejaCuadroFijoYAlVolverReiniciaDesdeLaEntrada() {
        val ctx = RuntimeEnvironment.getApplication()
        WidgetPlayback.onScreenOn(ctx)
        val p = prefs(ctx)
        p.edit().putLong("expected", android.os.SystemClock.elapsedRealtime()).apply()
        WidgetPlayback.onStep(ctx)
        WidgetPlayback.onScreenOff(ctx)
        assertFalse(p.getBoolean("screen_on", true))
        val (frames, animate) = WidgetPlayback.currentFrames(ctx)
        assertFalse(animate)
        assertEquals(1, frames.size)
        // "reinicio del proceso": el estado sigue en disco
        val persisted = ctx.getSharedPreferences("me2_widget_playback", Context.MODE_PRIVATE)
        assertEquals("musica", persisted.getString("last_action", null))
        WidgetPlayback.onScreenOn(ctx)
        assertEquals(0, p.getInt("clip", -1))
        assertEquals(0, p.getInt("page", -1))
        assertEquals("musica", p.getString("action", null))
        assertTrue(WidgetPlayback.currentFrames(ctx).second)
    }

    @Test fun pasoQueLlegaTardeSeTomaComoNuevoEncendido() {
        val ctx = RuntimeEnvironment.getApplication()
        WidgetPlayback.onScreenOn(ctx)
        val p = prefs(ctx)
        p.edit().putInt("clip", 2).putInt("page", 1).putLong("expected", android.os.SystemClock.elapsedRealtime() - 60_000).apply()
        WidgetPlayback.onStep(ctx)
        assertEquals(0, p.getInt("clip", -1))
        assertEquals(0, p.getInt("page", -1))
    }
}
