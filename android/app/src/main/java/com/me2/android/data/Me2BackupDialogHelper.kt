package com.me2.android.data

import android.app.Activity
import android.net.Uri
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import kotlin.concurrent.thread

object Me2BackupDialogHelper {

    fun showMainMenu(
        activity: Activity,
        onRequestExport: (passphrase: String) -> Unit,
        onRequestImport: () -> Unit
    ) {
        val msg = "Exportá o importá tus proyectos, chats, historial y galería en un archivo .me2backup cifrado con clave.\n\n" +
            "Por seguridad, los tokens de GitHub y Conectores no se exportan."
        AlertDialog.Builder(activity)
            .setTitle("BACKUP CIFRADO")
            .setMessage(msg)
            .setPositiveButton("EXPORTAR BACKUP") { _, _ ->
                showExportPassphraseDialog(activity, onRequestExport)
            }
            .setNeutralButton("IMPORTAR BACKUP") { _, _ ->
                onRequestImport()
            }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    private fun showExportPassphraseDialog(
        activity: Activity,
        onPassphraseConfirmed: (String) -> Unit
    ) {
        val pad = (18 * activity.resources.displayMetrics.density).toInt()
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val note = TextView(activity).apply {
            text = "Elegí una clave (mínimo 6 caracteres) para cifrar tu archivo .me2backup. Guardala bien: sin esta clave no se puede restaurar."
            textSize = 12f
        }
        val p1 = EditText(activity).apply {
            hint = "Clave de cifrado"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val p2 = EditText(activity).apply {
            hint = "Confirmar clave"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        box.addView(note); box.addView(p1); box.addView(p2)

        AlertDialog.Builder(activity)
            .setTitle("Exportar backup cifrado")
            .setView(box)
            .setPositiveButton("Elegir archivo") { _, _ ->
                val a = p1.text?.toString()?.trim().orEmpty()
                val b = p2.text?.toString()?.trim().orEmpty()
                if (a.length < 6) {
                    Toast.makeText(activity, "La clave debe tener al menos 6 caracteres.", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                if (a != b) {
                    Toast.makeText(activity, "Las claves no coinciden.", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                onPassphraseConfirmed(a)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    fun writeExportToUri(
        activity: Activity,
        userId: String,
        uri: Uri,
        passphrase: String
    ) {
        Toast.makeText(activity, "Cifrando y guardando backup…", Toast.LENGTH_SHORT).show()
        thread(name = "me2-backup-export") {
            val res = runCatching {
                val bytes = Me2BackupManager(activity.applicationContext).exportEncrypted(userId, passphrase)
                activity.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(bytes)
                    out.flush()
                } ?: error("No se pudo abrir el archivo de destino.")
                bytes.size
            }
            activity.runOnUiThread {
                if (activity.isFinishing) return@runOnUiThread
                res.onSuccess { size ->
                    Toast.makeText(
                        activity,
                        "Backup cifrado guardado (${(size / 1024).coerceAtLeast(1)} KB).",
                        Toast.LENGTH_LONG
                    ).show()
                }.onFailure { err ->
                    Toast.makeText(
                        activity,
                        "No se pudo exportar: ${err.message ?: "error inesperado"}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    fun promptImportPassphraseAndRestore(
        activity: Activity,
        userId: String,
        uri: Uri,
        onRestored: () -> Unit = {}
    ) {
        val pad = (18 * activity.resources.displayMetrics.density).toInt()
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val input = EditText(activity).apply {
            hint = "Clave del backup"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        box.addView(input)

        AlertDialog.Builder(activity)
            .setTitle("Importar backup cifrado")
            .setMessage("Ingresá la clave con la que cifraste este archivo .me2backup:")
            .setView(box)
            .setPositiveButton("Restaurar") { _, _ ->
                val pass = input.text?.toString()?.trim().orEmpty()
                if (pass.isEmpty()) {
                    Toast.makeText(activity, "Ingresá la clave del backup.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                Toast.makeText(activity, "Descifrando y restaurando…", Toast.LENGTH_SHORT).show()
                thread(name = "me2-backup-import") {
                    val res = runCatching {
                        val bytes = activity.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                            ?: error("No se pudo leer el archivo.")
                        Me2BackupManager(activity.applicationContext).importEncrypted(userId, bytes, pass)
                    }
                    activity.runOnUiThread {
                        if (activity.isFinishing) return@runOnUiThread
                        res.onSuccess { s ->
                            Toast.makeText(
                                activity,
                                "Backup restaurado: ${s.projectsRestored} proyecto(s), ${s.mainMessagesRestored} mensajes del chat principal, ${s.historyEntriesRestored} registros de historial.",
                                Toast.LENGTH_LONG
                            ).show()
                            onRestored()
                        }.onFailure {
                            Toast.makeText(
                                activity,
                                "Clave incorrecta o archivo .me2backup dañado.",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }
}