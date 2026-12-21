package com.me2.android.dev

import android.content.Context
import android.content.SharedPreferences
import com.me2.android.BuildConfig
import com.me2.android.data.SecurePreferences
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * MODO DEV: puente con la PC de casa (Tailscale) donde corre me2-bridge (server.py) + OpenCode + Ollama.
 * Independiente de Me2BackendClient: nunca manda el token de sesión de ME2 a la PC, solo el token propio del puente.
 */
object Me2BridgeClient {
    const val DEFAULT_BASE_URL = "http://100.127.209.28:8787"
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 320_000

    data class Health(val ok: Boolean, val host: String, val reposDir: String, val model: String)
    data class Repo(val name: String, val branch: String?)
    data class ChatResult(val ok: Boolean, val reply: String, val sessionId: String?, val exitCode: Int, val error: String?)

    class BridgeException(message: String) : IOException(message)

    fun checkHealth(baseUrl: String, token: String): Health {
        val (code, body) = request("GET", baseUrl, "/health", token, null)
        val json = parse(body)
        if (code !in 200..299) throw BridgeException(errorText(code, json))
        return Health(
            ok = json.optBoolean("ok", false),
            host = json.optString("host"),
            reposDir = json.optString("repos_dir"),
            model = json.optString("model")
        )
    }

    /** Repos clonados en ~/proyectos de la PC. */
    fun listRepos(baseUrl: String, token: String): List<Repo> {
        val (code, body) = request("GET", baseUrl, "/repos", token, null)
        val json = parse(body)
        if (code !in 200..299) throw BridgeException(errorText(code, json))
        val arr = json.optJSONArray("repos") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            o.optString("name").takeIf { it.isNotBlank() }?.let { Repo(it, o.optString("branch").ifBlank { null }) }
        }
    }

    fun sendChat(baseUrl: String, token: String, message: String, repo: String?, sessionId: String?): ChatResult {
        val payload = JSONObject().put("message", message)
        if (!repo.isNullOrBlank()) payload.put("repo", repo)
        if (!sessionId.isNullOrBlank()) payload.put("session_id", sessionId)
        val (code, body) = request("POST", baseUrl, "/chat", token, payload.toString())
        val json = parse(body)
        val reply = json.optString("reply")
        val sid = json.optString("session_id").ifBlank { null }
        val exit = json.optInt("exit_code", if (code in 200..299) 0 else -1)
        val ok = code in 200..299 && json.optBoolean("ok", false)
        val error = if (ok) null else {
            json.optString("error").ifBlank { json.optString("stderr").ifBlank { errorText(code, json) } }
        }
        return ChatResult(ok, reply, sid, exit, error)
    }

    private fun errorText(code: Int, json: JSONObject): String = when (code) {
        401 -> "token incorrecto (401)"
        404 -> "ruta no encontrada (404): ¿es la URL del puente?"
        else -> json.optString("error").ifBlank { "HTTP $code" }
    }

    private fun parse(body: String): JSONObject = runCatching { JSONObject(body) }.getOrElse { JSONObject() }

    private fun request(method: String, baseUrl: String, path: String, token: String, body: String?): Pair<Int, String> {
        val base = baseUrl.trim().trimEnd('/')
        val url = URL(base + path)
        val scheme = url.protocol.lowercase()
        // Release nunca permite HTTP en claro: Modo Dev solo funciona en builds debug.
        if (scheme != "https" && !(scheme == "http" && BuildConfig.DEBUG)) {
            throw BridgeException("HTTP en claro solo en la versión debug de ME2")
        }
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Authorization", "Bearer " + token.trim())
            setRequestProperty("Accept", "application/json")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        try {
            if (body != null) conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            return code to text
        } finally {
            conn.disconnect()
        }
    }
}

/** Ajustes de Modo Dev, guardados cifrados en SecurePreferences (archivo propio "me2_dev_bridge"). */
class DevBridgeSettings(context: Context) {
    private val prefs: SharedPreferences = SecurePreferences.open(context, PREFS_NAME)

    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(value) { prefs.edit().putBoolean(KEY_ENABLED, value).apply() }

    /** Si la sección MODO DEV quedó desbloqueada (long-press en la fecha de la Bitácora). */
    var unlocked: Boolean
        get() = prefs.getBoolean(KEY_UNLOCKED, false)
        set(value) { prefs.edit().putBoolean(KEY_UNLOCKED, value).apply() }

    var baseUrl: String
        get() = prefs.getString(KEY_BASE_URL, null)?.takeIf { it.isNotBlank() } ?: Me2BridgeClient.DEFAULT_BASE_URL
        set(value) { prefs.edit().putString(KEY_BASE_URL, value.trim().trimEnd('/')).apply() }

    var token: String
        get() = prefs.getString(KEY_TOKEN, "").orEmpty()
        set(value) { prefs.edit().putString(KEY_TOKEN, value.trim()).apply() }

    /** Repo elegido; "" = sin repo (trabaja en ~/proyectos). */
    var selectedRepo: String
        get() = prefs.getString(KEY_REPO, "").orEmpty()
        set(value) { prefs.edit().putString(KEY_REPO, value).apply() }

    /** Última lista de repos conocida (para llenar el selector sin volver a consultar). */
    var knownRepos: List<String>
        get() = prefs.getString(KEY_KNOWN_REPOS, "").orEmpty().split('\n').filter { it.isNotBlank() }
        set(value) { prefs.edit().putString(KEY_KNOWN_REPOS, value.joinToString("\n")).apply() }

    fun sessionId(repo: String): String? = sessions().optString(repo).ifBlank { null }

    fun saveSessionId(repo: String, sessionId: String?) {
        val o = sessions()
        if (sessionId.isNullOrBlank()) o.remove(repo) else o.put(repo, sessionId)
        prefs.edit().putString(KEY_SESSIONS, o.toString()).apply()
    }

    fun clearSessionId(repo: String) = saveSessionId(repo, null)

    private fun sessions(): JSONObject =
        runCatching { JSONObject(prefs.getString(KEY_SESSIONS, "{}") ?: "{}") }.getOrElse { JSONObject() }

    companion object {
        const val PREFS_NAME = "me2_dev_bridge"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_UNLOCKED = "unlocked"
        private const val KEY_BASE_URL = "baseUrl"
        private const val KEY_TOKEN = "token"
        private const val KEY_REPO = "selectedRepo"
        private const val KEY_KNOWN_REPOS = "knownRepos"
        private const val KEY_SESSIONS = "sessions"
    }
}
