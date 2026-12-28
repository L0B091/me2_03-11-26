package com.me2.android.projects

import android.content.Context
import com.me2.android.data.SecurePreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class ProjectHistoryEntry(
    val id: String = UUID.randomUUID().toString(),
    val projectId: String,
    val ts: Long = System.currentTimeMillis(),
    val agente: String,
    val servicio: String, // "github" | "meta" | "x" | "hostinger" | "cloudflare" | "api"
    val titulo: String,
    val detalle: String = "",
    val repo: String = "",
    val rama: String = "",
    val path: String = "",
    val commitSha: String = "",
    val previousContent: String? = null,
    val existedBefore: Boolean = false,
    val externalId: String = "",
    val undoable: Boolean = false,
    val undone: Boolean = false
)

/**
 * Historial cifrado por proyecto de acciones confirmadas (GitHub y conectores externos) con soporte de Deshacer.
 */
class ProjectHistoryStore(context: Context) {
    private val prefs = SecurePreferences.open(context, "me2_project_history")
    private fun key(userId: String, projectId: String) = "hist_${userId.ifBlank { "default" }}_$projectId"

    fun list(userId: String, projectId: String): List<ProjectHistoryEntry> {
        val raw = prefs.getString(key(userId, projectId), null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<ProjectHistoryEntry>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out += ProjectHistoryEntry(
                id = o.optString("id", UUID.randomUUID().toString()),
                projectId = o.optString("projectId", projectId),
                ts = o.optLong("ts", 0L),
                agente = o.optString("agente", "orquestador"),
                servicio = o.optString("servicio", "github"),
                titulo = o.optString("titulo", ""),
                detalle = o.optString("detalle", ""),
                repo = o.optString("repo", ""),
                rama = o.optString("rama", ""),
                path = o.optString("path", ""),
                commitSha = o.optString("commitSha", ""),
                previousContent = if (o.has("previousContent") && !o.isNull("previousContent")) o.optString("previousContent") else null,
                existedBefore = o.optBoolean("existedBefore", false),
                externalId = o.optString("externalId", ""),
                undoable = o.optBoolean("undoable", false),
                undone = o.optBoolean("undone", false)
            )
        }
        return out.sortedByDescending { it.ts }
    }

    fun add(userId: String, entry: ProjectHistoryEntry) {
        val current = list(userId, entry.projectId).toMutableList()
        current.add(0, entry)
        save(userId, entry.projectId, current.take(40))
    }

    fun mergeFromBackup(userId: String, projectId: String, incoming: List<ProjectHistoryEntry>): Int {
        if (incoming.isEmpty()) return 0
        val merged = (list(userId, projectId) + incoming)
            .distinctBy { it.id }
            .sortedByDescending { it.ts }
            .take(40)
        save(userId, projectId, merged)
        return incoming.size
    }

    fun markUndone(userId: String, projectId: String, entryId: String) {
        val updated = list(userId, projectId).map {
            if (it.id == entryId) it.copy(undone = true) else it
        }
        save(userId, projectId, updated)
    }

    private fun save(userId: String, projectId: String, entries: List<ProjectHistoryEntry>) {
        val arr = JSONArray()
        entries.forEach { e ->
            arr.put(
                JSONObject()
                    .put("id", e.id)
                    .put("projectId", e.projectId)
                    .put("ts", e.ts)
                    .put("agente", e.agente)
                    .put("servicio", e.servicio)
                    .put("titulo", e.titulo)
                    .put("detalle", e.detalle)
                    .put("repo", e.repo)
                    .put("rama", e.rama)
                    .put("path", e.path)
                    .put("commitSha", e.commitSha)
                    .put("previousContent", e.previousContent?.take(12000) ?: JSONObject.NULL)
                    .put("existedBefore", e.existedBefore)
                    .put("externalId", e.externalId)
                    .put("undoable", e.undoable)
                    .put("undone", e.undone)
            )
        }
        prefs.edit().putString(key(userId, projectId), arr.toString()).apply()
    }
}
