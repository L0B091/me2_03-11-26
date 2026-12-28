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

    @Test fun bitacoraCompactaConAyudaDeWidgetEnUnaLinea() {
        val strings = file("res/values/strings.xml").readText()
        assertTrue(strings.contains("<string name=\"home_widget_hint\">Se ancla en tu pantalla de inicio.</string>"))
        val layout = file("res/layout/activity_main.xml").readText()
        val panel = layout.substring(layout.indexOf("@+id/bitacoraPanel"))
        assertTrue(panel.contains("android:layout_width=\"98dp\""))
        assertTrue(panel.contains("@+id/generatedGalleryButton"))
        assertTrue(panel.contains("@+id/signOutButton"))
    }

    @Test fun acentosSutilesEnLaBitacora() {
        val layout = file("res/layout/activity_main.xml").readText()
        // Los 4 botones de acción comparten el estilo teal de PROYECTOS (sin variantes coral/violeta).
        val panel = layout.substring(layout.indexOf("@+id/bitacoraPanel"))
        assertFalse(panel.contains("@drawable/bg_bitacora_card_coral"))
        assertFalse(panel.contains("@drawable/bg_bitacora_card_violet"))
        val order = listOf("@+id/projectsButton", "@+id/bitacoraDownloadsButton", "@+id/generatedGalleryButton", "@+id/bitacoraProductoraButton")
        val idx = order.map { panel.indexOf(it) }
        assertTrue(idx.toString(), idx.all { it > 0 } && idx == idx.sorted())
        assertTrue(panel.indexOf("@+id/signOutButton") > idx.last())
        for (id in order) {
            val at = panel.indexOf(id)
            val chunk = panel.substring(at, panel.indexOf("/>", at))
            assertTrue(id, chunk.contains("@drawable/bg_widget_card"))
            assertTrue(id, chunk.contains("@color/me2_accent"))
        }
        assertTrue(file("res/drawable/bg_pencil_badge.xml").readText().contains("FF6C74"))
    }
}
