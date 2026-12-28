package com.me2.android.ui

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Barra de estado en vivo del chat principal: fila sobre el campo de texto, cerebrito rosa con haz eléctrico cian. */
class LiveChatStatusTest {
    private fun file(path: String) = listOf("src/main/$path", "app/src/main/$path").map(::File).first { it.exists() }

    @Test fun etiquetasIniciales() {
        assertEquals("Pensando…", LiveChatStatus.initialLabel(false, "hola"))
        assertEquals("Analizando imagen…", LiveChatStatus.initialLabel(true, "qué ves?"))
        assertEquals("Generando imagen…", LiveChatStatus.initialLabel(false, "Generame una imagen de un gato"))
        assertEquals("Generando video…", LiveChatStatus.initialLabel(false, "Creá un video de olas"))
        assertEquals(650L, LiveChatStatus.POLL_INTERVAL_MS)
    }

    @Test fun etiquetasDelBackend() {
        assertEquals("Buscando en internet…", LiveChatStatus.normalizeRemoteLabel("  Buscando en internet… "))
        assertNull(LiveChatStatus.normalizeRemoteLabel(""))
        assertNull(LiveChatStatus.normalizeRemoteLabel(null))
        assertNull(LiveChatStatus.normalizeRemoteLabel("   "))
        val larga = LiveChatStatus.normalizeRemoteLabel("x".repeat(100))!!
        assertTrue(larga.length <= 60 && larga.endsWith("…"))
    }

    @Test fun layoutTieneLaFilaSobreElCampoDeTexto() {
        val layout = file("res/layout/activity_main.xml").readText()
        val row = layout.indexOf("@+id/liveStatusRow")
        val text = layout.indexOf("@+id/liveStatusText")
        val icon = layout.indexOf("@+id/liveStatusIcon")
        val input = layout.indexOf("@+id/messageInput")
        assertTrue(row > 0 && text > row && icon > row)
        assertTrue("la fila va justo arriba del campo de texto", row < input && input - row < 3000)
        val block = layout.substring(row, input)
        assertTrue(block.contains("android:visibility=\"gone\""))
        assertTrue(block.contains("com.me2.android.ui.NeuralBrainView"))
        assertTrue(block.contains("android:textColor=\"#A8B3BE\""))
        assertTrue(block.contains("android:textSize=\"12sp\""))
        assertTrue(block.contains("android:maxLines=\"1\""))
        assertTrue(block.contains("android:ellipsize=\"end\""))
    }

    @Test fun cerebritoRosaConHazElectricoCian() {
        val view = file("java/com/me2/android/ui/NeuralBrainView.kt").readText()
        assertTrue(view.contains("#E89AAE"))
        assertTrue(view.contains("#C46F87"))
        assertTrue(view.contains("#00E5FF"))
        assertTrue(view.contains("#B8FBFF"))
        assertTrue(view.contains("PathMeasure"))
        assertTrue(view.contains("fun stopBeam()"))
        assertTrue("movimiento vivo sutil", view.contains("0.05f * wave") && view.contains("rotate(4f"))
        assertFalse("sin ojos", view.lowercase().contains("drawcircle(eye") || view.contains("EYE"))
        assertFalse("ni teal ni marrón en el cuerpo", view.contains("#0D5C66") || view.contains("#34231E"))
        assertFalse(File("src/main/res/drawable/ic_me2_status_brain.xml").exists() || File("app/src/main/res/drawable/ic_me2_status_brain.xml").exists())
    }

    @Test fun actividadMuestraConsultaYOcultaElEstado() {
        val src = file("java/com/me2/android/MainActivity.kt").readText()
        assertTrue(src.contains("startLiveStatus("))
        assertTrue(src.contains("stopLiveStatus(finished = false)"))
        assertTrue(src.contains("binding.liveStatusRow.visibility = View.GONE"))
        val client = file("java/com/me2/android/net/Me2BackendClient.kt").readText()
        assertTrue(client.contains("/chat/status?requestId="))
        assertTrue(client.contains("X-Request-Id"))
    }
}
