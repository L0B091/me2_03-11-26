package com.me2.android.projects

import com.me2.android.notifications.Me2Notifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DownloadsAndNotificationsTest {
    @Test
    fun safeNamesAndUniqueTargets() {
        val ctx = RuntimeEnvironment.getApplication()
        assertEquals("app_debug.apk", ApkDownloadsStore.safeName("../../app debug.apk"))
        assertEquals("build.apk", ApkDownloadsStore.safeName("build"))
        assertEquals("app.apk", ApkDownloadsStore.safeName(""))
        ApkDownloadsStore.dir(ctx).listFiles()?.forEach { it.delete() }
        val a = ApkDownloadsStore.uniqueTarget(ctx, "me2.apk")
        a.writeText("x")
        val b = ApkDownloadsStore.uniqueTarget(ctx, "me2.apk")
        assertEquals("me2 (2).apk", b.name)
        assertEquals(1, ApkDownloadsStore.list(ctx).size)
        assertTrue(ApkDownloadsStore.delete(a))
        assertTrue(ApkDownloadsStore.list(ctx).isEmpty())
        assertEquals("1.5 MB", ApkDownloadsStore.formatSize((1.5 * 1024 * 1024).toLong()))
    }

    @Test
    fun reposAreDedupedAndPreselectedFirst() {
        val r = ApkDownloadsStore.reposDisponibles(listOf("L0B091/a", "", "no valido"), listOf("L0B091/a", "L0B091/b"), "L0B091/b")
        assertEquals(listOf("L0B091/b", "L0B091/a"), r)
    }

    @Test
    fun notificationTextsAreClear() {
        assertEquals("Compilando Tienda…", Me2Notifier.textoCompilacion("Tienda", "en_curso").title)
        val ok = Me2Notifier.textoCompilacion("Tienda", "ok", "Android CI")
        assertEquals("Compilación de Tienda terminada", ok.title)
        assertTrue(ok.body.contains("Android CI"))
        assertTrue(ok.body.contains("descargar el APK"))
        assertTrue(Me2Notifier.textoCompilacion("", "error").title.contains("tu proyecto"))
        assertEquals("APK listo para instalar", Me2Notifier.textoDescarga("me2.apk", "ok").title)
        assertTrue(Me2Notifier.textoDescarga("me2.apk", "en_curso").title.startsWith("Descargando"))
        assertEquals("sin red", Me2Notifier.textoDescarga("me2.apk", "error", "sin red").body)
        assertEquals("Avance en Tienda", Me2Notifier.textoAvance("Tienda", true).title)
    }

    @Test
    fun manifestDeclaresInstallerPermissionAndProvider() {
        val xml = File("src/main/AndroidManifest.xml").takeIf { it.exists() } ?: File("app/src/main/AndroidManifest.xml")
        val text = xml.readText()
        assertTrue(text.contains("android.permission.REQUEST_INSTALL_PACKAGES"))
        assertTrue(text.contains("androidx.core.content.FileProvider"))
        assertTrue(text.contains(".projects.DownloadsActivity"))
        val paths = File("src/main/res/xml/file_paths.xml").takeIf { it.exists() } ?: File("app/src/main/res/xml/file_paths.xml")
        assertTrue(paths.readText().contains("apks/"))
    }
}
