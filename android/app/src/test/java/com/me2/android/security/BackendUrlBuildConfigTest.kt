package com.me2.android.security

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regresión 8143ba5: el APK debug apuntaba a http://10.0.2.2:3000 y el login fallaba en el celular. */
class BackendUrlBuildConfigTest {
    private val gradle = File("build.gradle.kts").readText()

    @Test fun debugUsaRenderPorDefectoYNoElEmulador() {
        assertTrue(gradle.contains("val defaultBackendUrl = \"https://me2-backend.onrender.com\""))
        assertTrue(gradle.contains("explicitBackendUrl.ifBlank { defaultBackendUrl }"))
        assertFalse(gradle.contains("ifBlank { \"http://10.0.2.2:3000\" }"))
    }

    @Test fun elBuildFallaSiLaUrlEsLocalOHttp() {
        assertTrue(gradle.contains("dependsOn(verificarGoogleClientId, verificarBackendUrl)"))
        assertTrue(gradle.contains("releaseBackendUrlProblem(debugBackendUrl)"))
    }

    @Test fun buildConfigGeneradoApuntaARenderOAlBackendTailscale() {
        val bc = File("build/generated/source/buildConfig/debug/com/me2/android/BuildConfig.java")
        if (bc.exists()) {
            val texto = bc.readText()
            val aceptadas = listOf("https://me2-backend.onrender.com", "https://ema-ms-7b86.tail457014.ts.net")
            assertTrue("BACKEND_BASE_URL debe ser Render o el backend Tailscale", aceptadas.any { texto.contains("\"$it\"") })
        }
    }
}
