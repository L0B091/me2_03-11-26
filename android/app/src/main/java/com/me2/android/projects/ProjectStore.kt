package com.me2.android.projects

import android.content.Context
import com.me2.android.data.SecurePreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class ProjectMessage(val role: String, val text: String, val timestamp: Long)

data class Me2Project(
    val id: String,
    val nombre: String,
    val descripcion: String = "",
    val repo: String = "",
    val rama: String = "",
    val notas: String = "",
    val updatedAt: Long = 0L,
    val historial: List<ProjectMessage> = emptyList(),
    val enabledConnectors: List<String> = emptyList()
)

/**
 * Proyectos de la bitácora (sección «Proyectos»): lista + historial propio de cada proyecto, guardados SOLO en el
 * teléfono, cifrados (EncryptedSharedPreferences / Android Keystore) y separados por usuario. El historial de cada
 * proyecto es independiente del chat principal (LocalMemoryStore).
 */
class ProjectStore(context: Context) {
    private val prefs = SecurePreferences.open(context, PREFS)

    fun list(userId: String): List<Me2Project> = read(userId).sortedByDescending { it.updatedAt }

    fun get(userId: String, id: String): Me2Project? = read(userId).firstOrNull { it.id == id }

    fun create(userId: String, nombre: String, descripcion: String, repo: String, notas: String = "", enabledConnectors: List<String> = emptyList(), rama: String = ""): Me2Project {
        val p = Me2Project(UUID.randomUUID().toString().replace("-", "").take(16), nombre.trim().take(80),
            descripcion.trim().take(1000), repo.trim().take(140), sanitizeBranchName(rama), notas.trim().take(2000), System.currentTimeMillis(), enabledConnectors = enabledConnectors)
        write(userId, read(userId) + p)
        return p
    }

    fun update(userId: String, project: Me2Project) {
        write(userId, read(userId).map { if (it.id == project.id) project.copy(updatedAt = System.currentTimeMillis()) else it })
    }

    fun delete(userId: String, id: String) = write(userId, read(userId).filterNot { it.id == id })

    fun mergeFromBackup(userId: String, incoming: List<Me2Project>): Int {
        if (incoming.isEmpty()) return 0
        val currentById = read(userId).associateBy { it.id }.toMutableMap()
        var count = 0
        for (p in incoming) {
            val existing = currentById[p.id]
            if (existing == null) {
                currentById[p.id] = p
            } else {
                val mergedHistory = (existing.historial + p.historial)
                    .distinctBy { Triple(it.timestamp, it.role, it.text) }
                    .sortedBy { it.timestamp }
                    .takeLast(MAX_HISTORIAL)
                currentById[p.id] = (if (p.updatedAt > existing.updatedAt) p else existing).copy(
                    historial = mergedHistory,
                    enabledConnectors = (existing.enabledConnectors + p.enabledConnectors).distinct()
                )
            }
            count++
        }
        write(userId, currentById.values.toList())
        return count
    }

    fun appendMessage(userId: String, id: String, role: String, text: String) {
        val all = read(userId)
        write(userId, all.map {
            if (it.id != id) it else it.copy(
                historial = (it.historial + ProjectMessage(role, text, System.currentTimeMillis())).takeLast(MAX_HISTORIAL),
                updatedAt = System.currentTimeMillis()
            )
        })
    }

    private fun read(userId: String): List<Me2Project> {
        val raw = prefs.getString(key(userId), null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(::fromJson) }
        }.getOrDefault(emptyList())
    }

    private fun write(userId: String, list: List<Me2Project>) {
        val arr = JSONArray()
        list.forEach { arr.put(toJson(it)) }
        prefs.edit().putString(key(userId), arr.toString()).apply()
    }

    private fun key(userId: String) = "proyectos_" + userId

    companion object {
        private const val PREFS = "me2_projects_secure"
        private const val MAX_HISTORIAL = 200

        private val RE_BRANCH = Regex("^[A-Za-z0-9._/\\-]+$")

        fun sanitizeBranchName(raw: String?): String {
            val s = raw.orEmpty().trim()
            if (s.isBlank() || s.length > 120) return ""
            if (!RE_BRANCH.matches(s) || s.contains("..") || s.contains("//") || s.startsWith("/") || s.endsWith("/")) return ""
            return s
        }

        fun suggestBranchName(projectName: String): String {
            val slug = java.text.Normalizer.normalize(projectName.lowercase(java.util.Locale.ROOT), java.text.Normalizer.Form.NFD)
                .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
                .replace(Regex("[^a-z0-9]+"), "-")
                .trim('-')
                .take(40)
                .ifBlank { "proyecto" }
            return "me2/$slug"
        }

        fun toJson(p: Me2Project): JSONObject = JSONObject().apply {
            put("id", p.id); put("nombre", p.nombre); put("descripcion", p.descripcion)
            put("repo", p.repo); put("rama", p.rama); put("notas", p.notas); put("updatedAt", p.updatedAt)
            put("historial", JSONArray().apply {
                p.historial.forEach { put(JSONObject().put("role", it.role).put("text", it.text).put("timestamp", it.timestamp)) }
            })
            put("enabledConnectors", JSONArray(p.enabledConnectors))
        }

        fun fromJson(o: JSONObject): Me2Project? {
            val id = o.optString("id").ifBlank { return null }
            val nombre = o.optString("nombre").ifBlank { return null }
            val h = o.optJSONArray("historial") ?: JSONArray()
            return Me2Project(
                id, nombre, o.optString("descripcion"), o.optString("repo"), sanitizeBranchName(o.optString("rama")), o.optString("notas"), o.optLong("updatedAt"),
                (0 until h.length()).mapNotNull { i ->
                    h.optJSONObject(i)?.let { ProjectMessage(it.optString("role", "user"), it.optString("text"), it.optLong("timestamp")) }
                }.filter { it.text.isNotBlank() },
                o.optJSONArray("enabledConnectors")?.let { a -> (0 until a.length()).mapNotNull { a.optString(it).takeIf { s -> s.isNotBlank() } } } ?: emptyList()
            )
        }

        /** Objeto contexto.proyecto para /chat (sin tokens: solo datos del proyecto + datos de GitHub ya leídos). */
        fun backendJson(p: Me2Project, github: JSONObject?): JSONObject = JSONObject().apply {
            put("id", p.id); put("nombre", p.nombre); put("descripcion", p.descripcion)
            put("repo", p.repo); if (p.rama.isNotBlank()) put("rama", p.rama); put("notas", p.notas)
            put("historial", JSONArray().apply {
                p.historial.takeLast(30).forEach { put(JSONObject().put("role", it.role).put("text", it.text.take(1200))) }
            })
            github?.let { put("github", it) }
        }
    }
}
