package com.me2.android.projects

import android.content.Context
import com.me2.android.BuildConfig
import com.me2.android.data.SecurePreferences
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * GitHub de CADA usuario mediante OAuth Device Flow (solo necesita el client_id público, sin secreto).
 * El token queda cifrado en el teléfono (EncryptedSharedPreferences) y solo se usa contra github.com / api.github.com.
 * Nunca se manda al backend de ME2 ni se escribe en logs.
 */
object GitHubAccount {
    private const val PREFS = "me2_github_secure"
    private const val KEY_TOKEN = "token"
    private const val KEY_LOGIN = "login"

    val clientId: String get() = BuildConfig.GITHUB_CLIENT_ID.trim()
    val configurado: Boolean get() = clientId.isNotEmpty()

    data class DeviceCode(val deviceCode: String, val userCode: String, val verificationUri: String, val intervalSec: Int, val expiresInSec: Int)
    sealed class Poll {
        object Pendiente : Poll()
        object Listo : Poll()
        data class Error(val motivo: String) : Poll()
    }
    data class Repo(val fullName: String, val privado: Boolean)

    private fun prefs(c: Context) = SecurePreferences.open(c, PREFS)
    fun token(c: Context): String? = prefs(c).getString(KEY_TOKEN, null)?.takeIf { it.isNotBlank() }
    fun login(c: Context): String? = prefs(c).getString(KEY_LOGIN, null)
    fun conectado(c: Context): Boolean = token(c) != null
    fun desconectar(c: Context) { prefs(c).edit().remove(KEY_TOKEN).remove(KEY_LOGIN).apply() }

    fun pedirCodigo(): DeviceCode {
        val (code, body) = http("POST", "https://github.com/login/device/code",
            form = "client_id=" + enc(clientId) + "&scope=" + enc("repo read:user"))
        val j = runCatching { JSONObject(body) }.getOrDefault(JSONObject())
        if (code !in 200..299 || j.optString("device_code").isBlank()) {
            throw IllegalStateException(j.optString("error_description").ifBlank { "GitHub respondió " + code })
        }
        return DeviceCode(j.getString("device_code"), j.optString("user_code"),
            j.optString("verification_uri").ifBlank { "https://github.com/login/device" },
            j.optInt("interval", 5).coerceAtLeast(5), j.optInt("expires_in", 900))
    }

    /** Un sondeo. Si devuelve Listo, guarda el token cifrado. */
    fun sondear(c: Context, deviceCode: String): Poll {
        val (_, body) = http("POST", "https://github.com/login/oauth/access_token",
            form = "client_id=" + enc(clientId) + "&device_code=" + enc(deviceCode) +
                "&grant_type=" + enc("urn:ietf:params:oauth:grant-type:device_code"))
        val j = runCatching { JSONObject(body) }.getOrDefault(JSONObject())
        val t = j.optString("access_token")
        if (t.isNotBlank()) { prefs(c).edit().putString(KEY_TOKEN, t).apply(); return Poll.Listo }
        return when (val e = j.optString("error")) {
            "authorization_pending", "slow_down", "" -> Poll.Pendiente
            "access_denied" -> Poll.Error("Cancelaste la autorización en GitHub.")
            "expired_token" -> Poll.Error("El código venció. Probá de nuevo.")
            else -> Poll.Error(j.optString("error_description").ifBlank { e })
        }
    }

    fun obtenerLogin(c: Context): String? {
        val t = token(c) ?: return null
        val (code, body) = api(t, "/user")
        if (code == 401) { desconectar(c); return null }
        return runCatching { JSONObject(body).optString("login") }.getOrNull()?.takeIf { it.isNotBlank() }
            ?.also { l -> prefs(c).edit().putString(KEY_LOGIN, l).apply() }
    }

    fun listarRepos(c: Context): List<Repo> {
        val t = token(c) ?: return emptyList()
        val out = mutableListOf<Repo>()
        for (page in 1..3) {
            val (code, body) = api(t, "/user/repos?per_page=100&sort=updated&affiliation=owner,collaborator,organization_member&page=" + page)
            if (code !in 200..299) break
            val arr = JSONArray(body)
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { out += Repo(it.optString("full_name"), it.optBoolean("private")) }
            if (arr.length() < 100) break
        }
        return out
    }

    /** Datos del repo vinculado para el contexto del proyecto: raíz, README, commits recientes e issues abiertos. */
    fun datosRepo(c: Context, repo: String): JSONObject? {
        val t = token(c) ?: return null
        if (!Regex("^[\\w.-]+/[\\w.-]+$").matches(repo)) return null
        val out = JSONObject()
        runCatching {
            val (code, body) = api(t, "/repos/" + repo + "/contents/")
            if (code in 200..299) out.put("archivos", JSONArray().apply {
                val arr = JSONArray(body); for (i in 0 until arr.length()) arr.optJSONObject(i)?.optString("path")?.let { put(it) }
            })
        }
        runCatching {
            val (code, body) = api(t, "/repos/" + repo + "/readme", accept = "application/vnd.github.raw")
            if (code in 200..299) out.put("readme", body.take(4000))
        }
        runCatching {
            val (code, body) = api(t, "/repos/" + repo + "/commits?per_page=8")
            if (code in 200..299) out.put("commits", JSONArray().apply {
                val arr = JSONArray(body)
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { cm ->
                    val commit = cm.optJSONObject("commit")
                    val msg = commit?.optString("message").orEmpty().lineSequence().firstOrNull().orEmpty()
                    val fecha = commit?.optJSONObject("author")?.optString("date").orEmpty().take(10)
                    put((fecha + " " + cm.optString("sha").take(7) + " " + msg).trim())
                }
            })
        }
        runCatching {
            val (code, body) = api(t, "/repos/" + repo + "/issues?state=open&per_page=10")
            if (code in 200..299) out.put("issues", JSONArray().apply {
                val arr = JSONArray(body)
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { iss ->
                    if (!iss.has("pull_request")) put("#" + iss.optInt("number") + " " + iss.optString("title"))
                }
            })
        }
        return if (out.length() > 0) out else null
    }

    /** Lee un archivo del repo. */
    fun leerArchivo(c: Context, repo: String, ruta: String): String? {
        val t = token(c) ?: return null
        val (code, body) = api(t, "/repos/" + repo + "/contents/" + ruta.split("/").joinToString("/") { enc(it) }, accept = "application/vnd.github.raw")
        return if (code in 200..299) body else null
    }

    private fun api(token: String, path: String, accept: String = "application/vnd.github+json") =
        http("GET", "https://api.github.com" + path, token = token, accept = accept)

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    private fun http(method: String, url: String, form: String? = null, token: String? = null, accept: String = "application/json"): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("Accept", accept)
            setRequestProperty("User-Agent", "ME2-Android")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            token?.let { setRequestProperty("Authorization", "Bearer " + it) }
            if (form != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            }
        }
        try {
            if (form != null) conn.outputStream.use { it.write(form.toByteArray()) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            return code to body
        } finally {
            conn.disconnect()
        }
    }
}
