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
    fun leerArchivo(c: Context, repo: String, ruta: String, rama: String = ""): String? {
        val t = token(c) ?: return null
        val refQ = ProjectStore.sanitizeBranchName(rama).takeIf { it.isNotBlank() }?.let { "?ref=" + enc(it) }.orEmpty()
        val (code, body) = api(t, "/repos/" + repo + "/contents/" + ruta.split("/").joinToString("/") { enc(it) } + refQ, accept = "application/vnd.github.raw")
        return if (code in 200..299) body else null
    }

    // ---------------- conexión manual con Personal Access Token ----------------

    sealed class Manual {
        data class Ok(val login: String) : Manual()
        data class Error(val motivo: String) : Manual()
    }

    /** Valida el token pegado con GET /user y, si es válido, lo guarda cifrado igual que el del Device Flow. */
    fun conectarManual(c: Context, tokenPegado: String): Manual {
        val t = tokenPegado.trim()
        if (t.isEmpty()) return Manual.Error("Pegá tu token de GitHub.")
        if (t.any { it.isWhitespace() }) return Manual.Error("El token no puede tener espacios. Copialo completo desde GitHub.")
        val (code, body) = try { api(t, "/user") } catch (e: Exception) {
            return Manual.Error("No pude comunicarme con GitHub. Revisá tu conexión a internet.")
        }
        if (code == 401) return Manual.Error("GitHub rechazó el token (401): es inválido, venció o fue revocado.")
        if (code == 403) return Manual.Error("GitHub no permitió el acceso (403). Revisá los permisos del token.")
        if (code !in 200..299) return Manual.Error("GitHub respondió " + code + ". Probá de nuevo en un momento.")
        val login = runCatching { JSONObject(body).optString("login") }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: return Manual.Error("GitHub no devolvió el usuario del token.")
        prefs(c).edit().putString(KEY_TOKEN, t).putString(KEY_LOGIN, login).commit()
        return Manual.Ok(login)
    }

    // ---------------- archivos del repositorio (Contents API) ----------------

    class GhError(val code: Int, mensaje: String) : Exception(mensaje)

    data class Entrada(val nombre: String, val ruta: String, val esCarpeta: Boolean, val tamano: Long)
    data class Archivo(val ruta: String, val texto: String?, val sha: String, val tamano: Long)

    fun mensajeError(e: Throwable): String = when ((e as? GhError)?.code) {
        401 -> "GitHub rechazó el token (401): venció o fue revocado. Volvé a conectar GitHub."
        403 -> "Sin permiso en GitHub (403): el token necesita permiso 'repo' (clásico) o Contents: Read and write, o se alcanzó el límite de uso."
        404 -> "No encontrado en GitHub (404): el repositorio, la rama o el archivo no existe, o el token no tiene acceso."
        409 -> "Conflicto en GitHub (409): el archivo cambió en el repositorio o está vacío. Actualizá y probá de nuevo."
        422 -> "GitHub no aceptó el cambio (422). Revisá la ruta y el contenido."
        null -> "No pude comunicarme con GitHub. Revisá tu conexión a internet."
        else -> "GitHub respondió " + (e as GhError).code + ". Probá de nuevo en un momento."
    }

    private fun repoOk(repo: String) { if (!Regex("^[\\w.-]+/[\\w.-]+$").matches(repo)) throw GhError(404, "repo") }
    private fun encRuta(ruta: String) = ruta.trim('/').split('/').filter { it.isNotEmpty() }.joinToString("/") { enc(it) }

    private fun pedir(c: Context, method: String, path: String, json: JSONObject? = null): Pair<Int, String> {
        val t = token(c) ?: throw GhError(401, "sin token")
        val conn = (URL("https://api.github.com" + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "ME2-Android")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("Authorization", "Bearer " + t)
            if (json != null) { doOutput = true; setRequestProperty("Content-Type", "application/json") }
        }
        try {
            if (json != null) conn.outputStream.use { it.write(json.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            return code to stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        } finally {
            conn.disconnect()
        }
    }

    private fun exigir(r: Pair<Int, String>): String {
        if (r.first !in 200..299) throw GhError(r.first, "github")
        return r.second
    }

    fun ramaPorDefecto(c: Context, repo: String): String {
        repoOk(repo)
        return JSONObject(exigir(pedir(c, "GET", "/repos/" + repo))).optString("default_branch").ifBlank { "main" }
    }

    /** Lista las ramas del repositorio (hasta 50). */
    fun listarRamas(c: Context, repo: String): List<String> {
        repoOk(repo)
        val body = exigir(pedir(c, "GET", "/repos/" + repo + "/branches?per_page=50"))
        val arr = runCatching { JSONArray(body) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.optString("name")?.takeIf { it.isNotBlank() }
        }
    }

    /** Crea una rama nueva desde `desdeRama` (o default_branch). Si ya existe (HTTP 422), devuelve éxito con su nombre. */
    fun crearRama(c: Context, repo: String, nombreRama: String, desdeRama: String? = null): Result<String> = runCatching {
        repoOk(repo)
        val clean = ProjectStore.sanitizeBranchName(nombreRama)
        if (clean.isBlank()) throw GhError(422, "rama")
        val base = ProjectStore.sanitizeBranchName(desdeRama).ifBlank { ramaPorDefecto(c, repo) }
        val refObj = JSONObject(exigir(pedir(c, "GET", "/repos/" + repo + "/git/ref/heads/" + encRuta(base))))
        val sha = refObj.optJSONObject("object")?.optString("sha").orEmpty()
        if (sha.isBlank()) throw GhError(422, "sha")
        val payload = JSONObject().put("ref", "refs/heads/" + clean).put("sha", sha)
        val resp = pedir(c, "POST", "/repos/" + repo + "/git/refs", payload)
        if (resp.first in 200..299 || resp.first == 422) clean else throw GhError(resp.first, "github")
    }

    /** Crea un Pull Request en GitHub y devuelve su html_url. */
    fun crearPullRequest(c: Context, repo: String, head: String, base: String, titulo: String, cuerpo: String = ""): Result<String> = runCatching {
        repoOk(repo)
        val headOk = ProjectStore.sanitizeBranchName(head)
        val baseOk = ProjectStore.sanitizeBranchName(base).ifBlank { ramaPorDefecto(c, repo) }
        if (headOk.isBlank() || headOk == baseOk) throw GhError(422, "rama")
        val payload = JSONObject()
            .put("title", titulo.ifBlank { "Cambios desde ME2 ($headOk)" })
            .put("head", headOk)
            .put("base", baseOk)
            .put("body", cuerpo)
        val resp = JSONObject(exigir(pedir(c, "POST", "/repos/" + repo + "/pulls", payload)))
        resp.optString("html_url").ifBlank { "https://github.com/$repo/pulls" }
    }

    /** Lista una carpeta ("" = raíz) en la rama indicada (o la por defecto). Carpetas primero, luego por nombre. */
    fun listarCarpeta(c: Context, repo: String, ruta: String, rama: String = ""): List<Entrada> {
        repoOk(repo)
        val refQ = ProjectStore.sanitizeBranchName(rama).takeIf { it.isNotBlank() }?.let { "?ref=" + enc(it) }.orEmpty()
        val body = exigir(pedir(c, "GET", "/repos/" + repo + "/contents/" + encRuta(ruta) + refQ))
        val arr = runCatching { JSONArray(body) }.getOrElse { throw GhError(422, "no es carpeta") }
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let {
                Entrada(it.optString("name"), it.optString("path"), it.optString("type") == "dir", it.optLong("size"))
            }
        }.sortedWith(compareByDescending<Entrada> { it.esCarpeta }.thenBy { it.nombre.lowercase() })
    }

    /** Lee un archivo en la rama indicada (o la por defecto). texto == null si es binario o demasiado grande para mostrarlo. */
    fun leerArchivoRepo(c: Context, repo: String, ruta: String, rama: String = ""): Archivo {
        repoOk(repo)
        val refQ = ProjectStore.sanitizeBranchName(rama).takeIf { it.isNotBlank() }?.let { "?ref=" + enc(it) }.orEmpty()
        val o = JSONObject(exigir(pedir(c, "GET", "/repos/" + repo + "/contents/" + encRuta(ruta) + refQ)))
        if (o.optString("type") != "file") throw GhError(422, "no es archivo")
        val tam = o.optLong("size")
        var b64 = o.optString("content")
        if (b64.isBlank() && tam > 0 && o.optString("download_url").isNotBlank() && tam <= 1_000_000) {
            // Archivos de más de 1 MB no traen contenido inline; entre 1 MB no aplica, GitHub omite >1MB.
        }
        val bytes = runCatching { android.util.Base64.decode(b64.replace("\n", ""), android.util.Base64.DEFAULT) }.getOrNull()
        val texto = if (bytes == null || tam > 900_000 || bytes.any { it == 0.toByte() }) null else String(bytes, Charsets.UTF_8)
        return Archivo(o.optString("path").ifBlank { ruta }, texto, o.optString("sha"), tam)
    }

    /** sha actual del archivo, o null si no existe (para crear). */
    fun shaArchivo(c: Context, repo: String, ruta: String, rama: String = ""): String? = try {
        leerArchivoRepo(c, repo, ruta, rama).sha
    } catch (e: GhError) {
        if (e.code == 404) null else throw e
    }

    /** Crea o actualiza un archivo con un commit en la rama indicada (o la por defecto). Devuelve la URL del commit. */
    fun guardarArchivo(c: Context, repo: String, ruta: String, texto: String, mensaje: String, sha: String?, rama: String = ""): String {
        repoOk(repo)
        val limpia = ruta.trim().trim('/')
        if (limpia.isBlank() || limpia.split('/').any { it == ".." }) throw GhError(422, "ruta")
        val ramaDestino = ProjectStore.sanitizeBranchName(rama).ifBlank { ramaPorDefecto(c, repo) }
        val body = JSONObject()
            .put("message", mensaje.ifBlank { (if (sha == null) "Crear " else "Actualizar ") + limpia + " desde ME2" })
            .put("content", android.util.Base64.encodeToString(texto.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP))
            .put("branch", ramaDestino)
        if (sha != null) body.put("sha", sha)
        val resp = JSONObject(exigir(pedir(c, "PUT", "/repos/" + repo + "/contents/" + encRuta(limpia), body)))
        return resp.optJSONObject("commit")?.optString("html_url").orEmpty()
    }

    /** Elimina un archivo del repositorio en la rama indicada (para Deshacer archivos recién creados). */
    fun eliminarArchivo(c: Context, repo: String, ruta: String, mensaje: String, sha: String, rama: String = "") {
        repoOk(repo)
        val limpia = ruta.trim().trim('/')
        if (limpia.isBlank() || limpia.split('/').any { it == ".." }) throw GhError(422, "ruta")
        val ramaDestino = ProjectStore.sanitizeBranchName(rama).ifBlank { ramaPorDefecto(c, repo) }
        val body = JSONObject()
            .put("message", mensaje.ifBlank { "Revert: eliminar " + limpia })
            .put("sha", sha)
            .put("branch", ramaDestino)
        exigir(pedir(c, "DELETE", "/repos/" + repo + "/contents/" + encRuta(limpia), body))
    }

    /** Crea un repositorio nuevo en el GitHub del usuario (privado por defecto). Devuelve owner/name. */
    fun crearRepo(c: Context, nombre: String, descripcion: String = "", privado: Boolean = true): String {
        val slug = nombre.trim().lowercase()
            .replace(Regex("[^a-z0-9._-]+"), "-")
            .trim('-')
            .take(60)
        if (slug.isBlank()) throw GhError(422, "nombre")
        val body = JSONObject()
            .put("name", slug)
            .put("description", descripcion.trim().take(240))
            .put("private", privado)
            .put("auto_init", true)
        val resp = JSONObject(exigir(pedir(c, "POST", "/user/repos", body)))
        return resp.optString("full_name").ifBlank { throw GhError(500, "sin full_name") }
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
