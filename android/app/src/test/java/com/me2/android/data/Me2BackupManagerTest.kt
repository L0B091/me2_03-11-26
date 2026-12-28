package com.me2.android.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Me2BackupManagerTest {

    @Test
    fun roundTripEncryptAndDecryptPreservesJsonPayload() {
        val original = """{"schemaVersion":1,"tokensIncluded":false,"projects":[{"id":"p1","nombre":"App Demo","historial":[{"role":"user","text":"Hola Orquestador"}]}],"mainChat":{"conversation":[{"role":"assistant","text":"Todo listo"}]}}"""
        val encrypted = Me2BackupManager.encryptPayload(original, "MiClaveSegura2026!")

        assertTrue(encrypted.contains("\"format\":\"me2-backup\""))
        assertFalse("El texto plano no debe aparecer en el archivo cifrado", encrypted.contains("Hola Orquestador"))

        val decrypted = Me2BackupManager.decryptPayload(encrypted, "MiClaveSegura2026!")
        assertEquals(original, decrypted)
    }

    @Test
    fun wrongPassphraseThrowsDecryptionError() {
        val original = """{"schemaVersion":1,"projects":[]}"""
        val encrypted = Me2BackupManager.encryptPayload(original, "ClaveCorrecta123")

        try {
            Me2BackupManager.decryptPayload(encrypted, "ClaveIncorrecta999")
            fail("Se esperaba excepción al descifrar con clave incorrecta")
        } catch (_: Exception) {
            // AEADBadTagException / GeneralSecurityException esperada
        }
    }

    @Test
    fun rejectsTooShortPassphrase() {
        try {
            Me2BackupManager.encryptPayload("{}", "123")
            fail("Se esperaba rechazo por clave demasiado corta")
        } catch (_: IllegalArgumentException) {
            // Esperado
        }
    }
}