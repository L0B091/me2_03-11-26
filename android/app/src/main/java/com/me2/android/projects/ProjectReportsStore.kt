package com.me2.android.projects

import android.content.Context
import com.me2.android.data.SecurePreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class ProjectMainReport(
    val id: String,
    val projectId: String,
    val projectName: String,
    val summary: String,
    val createdAt: Long,
    val delivered: Boolean = false
)

/**
 * Buzón cifrado local de reportes que el Agente Orquestador de Proyectos envía al agente principal de ME2.
 */
class ProjectReportsStore(context: Context) {
    private val prefs = SecurePreferences.open(context, "me2_project_reports")
    private fun key(userId: String) = "reports_" + userId.ifBlank { "default" }

    fun list(userId: String): List<ProjectMainReport> {
        val raw = prefs.getString(key(userId), null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<ProjectMainReport>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val summary = o.optString("summary", "").trim()
            if (summary.isBlank()) continue
            out += ProjectMainReport(
                id = o.optString("id", UUID.randomUUID().toString()),
                projectId = o.optString("projectId", ""),
                projectName = o.optString("projectName", ""),
                summary = summary,
                createdAt = o.optLong("createdAt", 0L),
                delivered = o.optBoolean("delivered", false)
            )
        }
        return out
    }

    fun addReport(userId: String, projectId: String, projectName: String, summary: String) {
        val clean = summary.trim().take(360)
        if (clean.isBlank()) return
        val current = list(userId).toMutableList()
        current += ProjectMainReport(
            id = UUID.randomUUID().toString(),
            projectId = projectId,
            projectName = projectName.trim().take(80),
            summary = clean,
            createdAt = System.currentTimeMillis(),
            delivered = false
        )
        save(userId, current.takeLast(15))
    }

    fun unreadReports(userId: String): List<ProjectMainReport> = list(userId).filter { !it.delivered }

    fun recentForBackend(userId: String): JSONArray {
        val arr = JSONArray()
        list(userId).takeLast(5).forEach { r ->
            val prefix = if (r.projectName.isNotBlank()) "[${r.projectName}] " else ""
            arr.put(prefix + r.summary)
        }
        return arr
    }

    fun mergeFromBackup(userId: String, incoming: List<ProjectMainReport>): Int {
        if (incoming.isEmpty()) return 0
        val merged = (list(userId) + incoming)
            .distinctBy { it.id }
            .sortedBy { it.createdAt }
            .takeLast(15)
        save(userId, merged)
        return incoming.size
    }

    fun markDelivered(userId: String, ids: Collection<String>) {
        if (ids.isEmpty()) return
        val set = ids.toSet()
        val next = list(userId).map { if (it.id in set) it.copy(delivered = true) else it }
        save(userId, next)
    }

    private fun save(userId: String, items: List<ProjectMainReport>) {
        val arr = JSONArray()
        items.forEach { r ->
            arr.put(
                JSONObject()
                    .put("id", r.id)
                    .put("projectId", r.projectId)
                    .put("projectName", r.projectName)
                    .put("summary", r.summary)
                    .put("createdAt", r.createdAt)
                    .put("delivered", r.delivered)
            )
        }
        prefs.edit().putString(key(userId), arr.toString()).apply()
    }
}
