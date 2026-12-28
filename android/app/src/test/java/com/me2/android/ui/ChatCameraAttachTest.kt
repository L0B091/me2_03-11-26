package com.me2.android.ui

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Botón + del chat principal: "Tomar foto" (cámara) o "Elegir de galería". */
class ChatCameraAttachTest {
    private fun file(path: String) = listOf("src/main/$path", "app/src/main/$path").map(::File).first { it.exists() }

    @Test fun manifestDeclaraCamaraYRutaDeFotos() {
        val manifest = file("AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android.permission.CAMERA"))
        assertTrue(manifest.contains("android.hardware.camera"))
        assertTrue(manifest.contains("android.media.action.IMAGE_CAPTURE"))
        assertTrue(manifest.contains("androidx.core.content.FileProvider"))
        assertTrue(file("res/xml/file_paths.xml").readText().contains("<cache-path name=\"camera\" path=\"camera/\" />"))
    }

    @Test fun botonMasOfreceCamaraYGaleriaYUsaElMismoFlujo() {
        val src = file("java/com/me2/android/MainActivity.kt").readText()
        assertTrue(src.contains("binding.attachImageButton.setOnClickListener { showAttachChooser() }"))
        assertTrue(src.contains("\"Tomar foto\", \"Elegir de galería\""))
        assertTrue(src.contains("ActivityResultContracts.TakePicture()"))
        assertTrue(src.contains("ActivityResultContracts.RequestPermission()"))
        assertTrue(src.contains("FileProvider.getUriForFile"))
        val attach = src.substring(src.indexOf("private fun attachChatImage"))
            .substringBefore("private var pendingBackupPassphrase")
        assertTrue(attach.contains("ChatImageHelper.prepareOutgoingImage(this, uri)"))
        assertTrue(src.contains("if (ok && uri != null) attachChatImage(uri)"))
    }
}
