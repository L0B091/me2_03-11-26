package com.me2.android.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class GeneratedImageEntry(
    val id: String,
    val localPath: String,
    val prompt: String,
    val timestamp: Long,
    val remoteUrl: String? = null
)

/**
 * Índice cifrado de todas las imágenes generadas/enviadas por ME2 en el chat principal.
 * Solo guarda rutas locales (filesDir/chat_images/) + prompt + fecha; nunca blobs base64.
 */
class GeneratedGalleryStore(context: Context) {
    private val prefs = SecurePreferences.open(context, PREFS)

    fun list(userId: String): List<GeneratedImageEntry> =
        read(userId).filter { File(it.localPath).exists() }.sortedByDescending { it.timestamp }

    fun add(userId: String, localPath: String, prompt: String, remoteUrl: String? = null): GeneratedImageEntry {
        val entry = GeneratedImageEntry(
            id = UUID.randomUUID().toString().replace("-", "").take(12),
            localPath = localPath,
            prompt = prompt.trim().take(500),
            timestamp = System.currentTimeMillis(),
            remoteUrl = remoteUrl?.takeIf { it.isNotBlank() }
        )
        val updated = (read(userId) + entry).takeLast(MAX_ITEMS)
        write(userId, updated)
        return entry
    }

    fun listAllForBackup(userId: String): List<GeneratedImageEntry> = read(userId)

    fun mergeFromBackup(userId: String, incoming: List<GeneratedImageEntry>): Int {
        if (incoming.isEmpty()) return 0
        val merged = (read(userId) + incoming)
            .distinctBy { it.id }
            .sortedBy { it.timestamp }
            .takeLast(MAX_ITEMS)
        write(userId, merged)
        return incoming.size
    }

    /**
     * Quita la imagen de la galería guardada. Borra también el archivo local salvo que [keepFile] sea true
     * (p. ej. si un mensaje del chat todavía la muestra).
     */
    fun delete(userId: String, id: String, keepFile: Boolean = false): GeneratedImageEntry? {
        val current = read(userId)
        val target = current.firstOrNull { it.id == id }
        if (!keepFile) target?.let { runCatching { File(it.localPath).delete() } }
        write(userId, current.filterNot { it.id == id })
        return target
    }

    private fun read(userId: String): List<GeneratedImageEntry> {
        val raw = runCatching { prefs.getString(key(userId), null) }.getOrNull() ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val path = o.optString("localPath")
                if (path.isBlank()) null else GeneratedImageEntry(
                    id = o.optString("id"),
                    localPath = path,
                    prompt = o.optString("prompt"),
                    timestamp = o.optLong("timestamp", 0L),
                    remoteUrl = o.optString("remoteUrl").takeIf { it.isNotBlank() }
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun write(userId: String, list: List<GeneratedImageEntry>) {
        val arr = JSONArray()
        list.forEach { e ->
            arr.put(JSONObject().apply {
                put("id", e.id)
                put("localPath", e.localPath)
                put("prompt", e.prompt)
                put("timestamp", e.timestamp)
                e.remoteUrl?.let { put("remoteUrl", it) }
            })
        }
        prefs.edit().putString(key(userId), arr.toString()).apply()
    }

    private fun key(userId: String) = "gallery_" + userId

    companion object {
        private const val PREFS = "me2_generated_gallery_secure"
        private const val MAX_ITEMS = 120
    }
}
