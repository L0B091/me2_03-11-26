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
    private fun action(id: String?) = WidgetActionRegistry.ACTIONS.single { it.id == id }

    private fun start(ctx: Context, id: String) {
        val previous = WidgetActionRegistry.ACTIONS.first { it.id != id }.id
        prefs(ctx).edit().putString("last_action", previous).commit()
        WidgetPlayback.onScreenOn(ctx)
        assertEquals(id, prefs(ctx).getString("action", null))
    }

    @Test fun encendidoGuardaLaAccionYArrancaEnLaEntrada() {
        val ctx = RuntimeEnvironment.getApplication()
        WidgetPlayback.onScreenOn(ctx)
        val p = prefs(ctx)
        assertTrue(p.getString("last_action", null) in listOf("musica", "celular"))
        assertEquals(p.getString("last_action", null), p.getString("action", null))
        assertEquals(0, p.getInt("clip", -1))
        assertEquals(0, p.getInt("page", -1))
        assertTrue(p.getBoolean("screen_on", false))
    }

    @Test fun pasosAvanzanEnOrdenFijoYVuelvenALaEntrada() {
        val ctx = RuntimeEnvironment.getApplication()
        for (id in listOf("musica", "celular")) {
            start(ctx, id)
            val p = prefs(ctx)
            val a = action(id)
            assertEquals(listOf("entrada", "var1", "var2", "var3", "salida"), a.clips.map { it.name })
            assertArrayEquals(WidgetSequence.flipperFrames(a, WidgetCursor(0, 0)), WidgetPlayback.currentFrames(ctx).first)
            val seen = mutableListOf<Pair<Int, Int>>()
            repeat(11) {
                // simula que la alarma llega a tiempo
                p.edit().putLong("expected", android.os.SystemClock.elapsedRealtime()).apply()
                WidgetPlayback.onStep(ctx)
                val c = WidgetCursor(p.getInt("clip", -1), p.getInt("page", -1))
                seen += c.clip to c.page
                assertEquals(id, p.getString("action", null))
                assertArrayEquals(WidgetSequence.flipperFrames(a, c), WidgetPlayback.currentFrames(ctx).first)
            }
            assertEquals(
                listOf(0 to 1, 1 to 0, 1 to 1, 2 to 0, 2 to 1, 3 to 0, 3 to 1, 4 to 0, 4 to 1, 0 to 0, 0 to 1),
                seen
            )
        }
    }

    @Test fun pantallaApagadaDejaCuadroFijoYAlVolverReiniciaDesdeLaEntrada() {
        val ctx = RuntimeEnvironment.getApplication()
        start(ctx, "musica")
        val p = prefs(ctx)
        p.edit().putLong("expected", android.os.SystemClock.elapsedRealtime()).apply()
        WidgetPlayback.onStep(ctx)
        WidgetPlayback.onScreenOff(ctx)
        assertFalse(p.getBoolean("screen_on", true))
        val (frames, animate) = WidgetPlayback.currentFrames(ctx)
        assertFalse(animate)
        assertEquals(1, frames.size)
        val persisted = ctx.getSharedPreferences("me2_widget_playback", Context.MODE_PRIVATE)
        assertEquals("musica", persisted.getString("last_action", null))
        WidgetPlayback.onScreenOn(ctx)
        assertEquals(0, p.getInt("clip", -1))
        assertEquals(0, p.getInt("page", -1))
        assertEquals("celular", p.getString("action", null))
        assertTrue(WidgetPlayback.currentFrames(ctx).second)
    }

    @Test fun cadaEncendidoAlternaMusicaYCelularSegunLaUltimaAccionGuardada() {
        val ctx = RuntimeEnvironment.getApplication()
        val p = prefs(ctx)
        for (previous in listOf("musica", "celular")) {
            // Estado guardado antes de reiniciar el proceso
            p.edit().clear().putString("last_action", previous).putString("action", previous)
                .putInt("clip", 3).putInt("page", 1).putBoolean("screen_on", false).commit()
            var last = previous
            repeat(6) {
                WidgetPlayback.onScreenOn(ctx)
                val expected = if (last == "musica") "celular" else "musica"
                assertEquals(expected, p.getString("action", null))
                assertEquals(expected, p.getString("last_action", null))
                assertEquals(0, p.getInt("clip", -1))
                assertEquals(0, p.getInt("page", -1))
                assertEquals(action(expected).clips[0].frames[0], WidgetPlayback.currentFrames(ctx).first[0])
                // un refresco con la pantalla encendida no cambia de accion
                WidgetPlayback.refresh(ctx)
                assertEquals(expected, p.getString("action", null))
                last = expected
                WidgetPlayback.onScreenOff(ctx)
            }
        }
    }

    @Test fun pasoQueLlegaTardeSeTomaComoNuevoEncendido() {
        val ctx = RuntimeEnvironment.getApplication()
        for (id in listOf("musica", "celular")) {
            start(ctx, id)
            val p = prefs(ctx)
            p.edit().putInt("clip", 2).putInt("page", 1).putLong("expected", android.os.SystemClock.elapsedRealtime() - 60_000).apply()
            WidgetPlayback.onStep(ctx)
            assertEquals(0, p.getInt("clip", -1))
            assertEquals(0, p.getInt("page", -1))
            assertEquals(if (id == "musica") "celular" else "musica", p.getString("action", null))
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetCelularFramesTest {
    @Test fun celularEstaRegistradoDespuesDeMusicaConTodosSusCuadros() {
        val actions = WidgetActionRegistry.ACTIONS
        assertEquals(listOf("musica", "celular"), actions.map { it.id })
        val a = actions[1]
        assertEquals(listOf("entrada", "var1", "var2", "var3", "salida"), a.clips.map { it.name })
        val dir = listOf("src/main/res/drawable-nodpi", "app/src/main/res/drawable-nodpi").map { java.io.File(it) }.first { it.exists() }
        for (clip in a.clips) {
            assertEquals(clip.name, 60, clip.frames.size)
            for (i in clip.frames.indices) {
                val f = java.io.File(dir, "widget_celular_" + clip.name + "_f%02d.webp".format(i))
                assertTrue("existe " + f.name, f.length() > 1000)
            }
        }
        val all = actions.flatMap { action -> action.clips.flatMap { it.frames.toList() } }
        assertEquals(299 + 300, all.size)
        assertEquals(all.size, all.toSet().size)
    }
}
