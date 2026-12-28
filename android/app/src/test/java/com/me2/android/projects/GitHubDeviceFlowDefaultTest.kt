package com.me2.android.projects

import com.me2.android.BuildConfig
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** GitHub en Proyectos: Device Flow habilitado de fábrica y sin botón manual. */
class GitHubDeviceFlowDefaultTest {
    private fun file(path: String) = listOf("src/main/$path", "app/src/main/$path").map(::File).first { it.exists() }

    @Test fun clientIdPorDefectoHabilitaDeviceFlow() {
        val gradle = listOf("build.gradle.kts", "app/build.gradle.kts").map(::File).first { it.exists() }.readText()
        assertTrue(gradle.contains("\"Ov23lihEsucAvMVFWnfr\""))
        assertTrue("sigue siendo reemplazable", gradle.contains("ME2_GITHUB_CLIENT_ID"))
        // En este build no se pasó ME2_GITHUB_CLIENT_ID, así que vale el valor por defecto.
        if (System.getenv("ME2_GITHUB_CLIENT_ID").isNullOrBlank()) {
            assertEquals("Ov23lihEsucAvMVFWnfr", BuildConfig.GITHUB_CLIENT_ID)
            assertTrue(GitHubAccount.configurado)
        }
    }

    @Test fun soloBotonDeviceFlowYTextoNuevo() {
        val layout = file("res/layout/activity_projects.xml").readText()
        val manual = layout.substring(layout.indexOf("@+id/githubManualButton")).substringBefore("/>")
        assertTrue(manual.contains("android:visibility=\"gone\""))
        assertTrue(layout.contains("Conectá tu cuenta de GitHub en un toque (podés entrar con Google desde el navegador) para guardar y compilar tus proyectos."))
        val src = file("java/com/me2/android/projects/ProjectsActivity.kt").readText()
        assertFalse(src.contains("githubManualButton.visibility = View.VISIBLE"))
        assertFalse(src.contains("Conectar GitHub manualmente»"))
    }
}
