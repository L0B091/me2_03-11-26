package com.me2.android.ui

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Bitácora: orden AVATAR EN VIDEO arriba de WIDGET HOME, avatar apagado colapsa el contenedor y acentos sutiles. */
class BitacoraAvatarCollapseTest {
    private fun file(path: String) = listOf("src/main/$path", "app/src/main/$path").map(::File).first { it.exists() }

    @Test fun avatarEnVideoVaArribaDeWidgetHome() {
        val layout = file("res/layout/activity_main.xml").readText()
        val avatar = layout.indexOf("@+id/avatarVideoSwitch")
        val widget = layout.indexOf("@+id/homeWidgetSwitch")
        assertTrue(avatar > 0 && widget > 0)
        assertTrue("AVATAR EN VIDEO debe estar arriba de WIDGET HOME", avatar < widget)
    }

    @Test fun textoDeAyudaDelAvatarApagado() {
        val strings = file("res/values/strings.xml").readText()
        assertTrue(strings.contains("<string name=\"avatar_video_hint\">Apagado, no se ve el avatar.</string>"))
        assertFalse(strings.contains("el recuadro del avatar sigue en su lugar"))
    }

    @Test fun avatarApagadoOcultaElContenedorConGone() {
        val src = file("java/com/me2/android/MainActivity.kt").readText()
        val fn = src.substring(src.indexOf("private fun aplicarAvatarVideoEnabled"))
            .substringBefore("private fun showHomeWidgetHelp")
        assertTrue(fn.contains("binding.videoContainer.visibility = if (enabled) View.VISIBLE else View.GONE"))
        assertFalse(fn.contains("binding.videoContainer.visibility = View.VISIBLE\n        if (!enabled)"))
        val setup = src.substring(src.indexOf("private fun setupVideo()")).take(600)
        assertTrue(setup.contains("binding.videoContainer.visibility = View.GONE"))
    }

    @Test fun acentosSutilesEnLaBitacora() {
        val layout = file("res/layout/activity_main.xml").readText()
        assertTrue(layout.contains("@drawable/bg_bitacora_card_coral"))
        assertTrue(layout.contains("@drawable/bg_bitacora_card_violet"))
        assertTrue(file("res/drawable/bg_bitacora_card_coral.xml").readText().contains("#66FF6C74"))
        assertTrue(file("res/drawable/bg_bitacora_card_violet.xml").readText().contains("#667C6CFF"))
        assertTrue(file("res/drawable/bg_pencil_badge.xml").readText().contains("FF6C74"))
    }
}
