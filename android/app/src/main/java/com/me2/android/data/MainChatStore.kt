package com.me2.android.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Copia de respaldo del chat principal, cifrada en el teléfono (EncryptedSharedPreferences / Android Keystore), con el
 * mismo mecanismo que los chats de Proyectos ([com.me2.android.projects.ProjectStore]). Es independiente de la base
 * Room de la memoria local: si esa base se pierde o no se puede descifrar, el chat se recupera desde acá al abrir la app.
 * Guarda los últimos [MAX] mensajes y hasta dónde se limpió la pantalla.
 */
class MainChatStore(context: Context) {
    private val prefs = SecurePreferences.open(context, PREFS)

    data class Snapshot(val conversation: List<LocalConversationEntry>, val hiddenThrough: Long)

    fun load(userId: String): Snapshot? {
        val raw = runCatching { prefs.getString(key(userId), null) }.getOrNull() ?: return null
        return runCatching {
            val o = JSONObject(raw)
            val arr = o.optJSONArray("conversation") ?: JSONArray()
            val list = (0 until arr.length()).mapNotNull { i ->
                val item = arr.optJSONObject(i) ?: return@mapNotNull null
                val text = item.optString("text")
                val imagePath = item.optString("imagePath").takeIf { it.isNotBlank() }
                val gifUrl = item.optString("gifUrl").takeIf { it.isNotBlank() }
                val quotedText = item.optString("quotedText").takeIf { it.isNotBlank() }
                val quotedAuthor = item.optString("quotedAuthor").takeIf { it.isNotBlank() }
                if (text.isBlank() && imagePath == null && gifUrl == null) null else LocalConversationEntry(
                    role = item.optString("role", "user"),
                    text = text,
                    timestamp = item.optLong("timestamp", 0L),
                    initiativeId = item.optString("initiativeId").takeIf { it.isNotBlank() },
                    reaction = item.optString("reaction").takeIf { it.isNotBlank() },
                    pending = item.optBoolean("pendiente", false),
                    imagePath = imagePath,
                    gifUrl = gifUrl,
                    quotedAuthor = quotedAuthor,
                    quotedText = quotedText
                )
            }
            Snapshot(list, o.optLong("hiddenThrough", 0L))
        }.getOrNull()
    }

    fun save(userId: String, conversation: List<LocalConversationEntry>, hiddenThrough: Long) {
        runCatching {
            val o = JSONObject().put("hiddenThrough", hiddenThrough).put("conversation", JSONArray().apply {
                conversation.takeLast(MAX).forEach { e ->
                    put(JSONObject().apply {
                        put("role", e.role); put("text", e.text); put("timestamp", e.timestamp)
                        e.initiativeId?.let { put("initiativeId", it) }
                        e.reaction?.let { put("reaction", it) }
                        if (e.pending) put("pendiente", true)
                        e.imagePath?.let { put("imagePath", it) }
                        e.gifUrl?.let { put("gifUrl", it) }
                        e.quotedText?.let { put("quotedText", it); e.quotedAuthor?.let { a -> put("quotedAuthor", a) } }
                    })
                }
            })
            prefs.edit().putString(key(userId), o.toString()).commit()
        }
    }

    fun migrateUser(fromUserId: String, toUserId: String) {
        if (fromUserId == toUserId || prefs.contains(key(toUserId))) return
        val raw = prefs.getString(key(fromUserId), null) ?: return
        prefs.edit().putString(key(toUserId), raw).remove(key(fromUserId)).commit()
    }

    private fun key(userId: String) = "chat_" + userId

    companion object {
        private const val PREFS = "me2_main_chat_secure"
        const val MAX = 200
    }
}
