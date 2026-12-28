package com.me2.android.projects

import android.content.Context
import com.me2.android.data.SecurePreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class CustomApiConnector(
    val id: String = UUID.randomUUID().toString().replace("-", "").take(12),
    val nombre: String,
    val baseUrl: String,
    val headerName: String = "Authorization",
    val headerPrefix: String = "Bearer ",
    val token: String = ""
)

data class ConnectorsConfig(
    val hostingerToken: String = "",
    val metaToken: String = "",
    val metaPageId: String = "",
    val metaIgBusinessId: String = "",
    val xToken: String = "",
    val cloudflareToken: String = "",
    val customApis: List<CustomApiConnector> = emptyList()
) {
    fun configuredKeys(): List<Pair<String, String>> = buildList {
        if (hostingerToken.isNotBlank()) add("hostinger" to "Hostinger")
        if (metaToken.isNotBlank()) add("meta" to "Meta (Facebook / Instagram)")
        if (xToken.isNotBlank()) add("x" to "X (Twitter)")
        if (cloudflareToken.isNotBlank()) add("cloudflare" to "Cloudflare")
        customApis.forEach { add("api:${it.id}" to "API: ${it.nombre}") }
    }

    fun hasAny(): Boolean = hostingerToken.isNotBlank() || metaToken.isNotBlank() ||
        xToken.isNotBlank() || cloudflareToken.isNotBlank() || customApis.isNotEmpty()
}

/**
 * Almacenamiento cifrado en el teléfono para los conectores de Proyectos
 * (Hostinger, Meta, X, Cloudflare y APIs personalizadas). Nunca se loguean tokens.
 */
class ConnectorsStore(context: Context) {
    private val prefs = SecurePreferences.open(context, "me2_connectors")

    fun load(): ConnectorsConfig {
        val apisRaw = prefs.getString("custom_apis", null)
        val apis = mutableListOf<CustomApiConnector>()
        if (!apisRaw.isNullOrBlank()) {
            runCatching { JSONArray(apisRaw) }.getOrNull()?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val nombre = o.optString("nombre", "").trim()
                    val baseUrl = o.optString("baseUrl", "").trim()
                    if (nombre.isBlank() || baseUrl.isBlank()) continue
                    apis += CustomApiConnector(
                        id = o.optString("id", UUID.randomUUID().toString().take(12)),
                        nombre = nombre,
                        baseUrl = baseUrl,
                        headerName = o.optString("headerName", "Authorization").ifBlank { "Authorization" },
                        headerPrefix = o.optString("headerPrefix", "Bearer "),
                        token = o.optString("token", "")
                    )
                }
            }
        }
        return ConnectorsConfig(
            hostingerToken = prefs.getString("hostinger_token", "").orEmpty(),
            metaToken = prefs.getString("meta_token", "").orEmpty(),
            metaPageId = prefs.getString("meta_page_id", "").orEmpty(),
            metaIgBusinessId = prefs.getString("meta_ig_id", "").orEmpty(),
            xToken = prefs.getString("x_token", "").orEmpty(),
            cloudflareToken = prefs.getString("cloudflare_token", "").orEmpty(),
            customApis = apis
        )
    }

    fun saveHostinger(token: String) {
        prefs.edit().putString("hostinger_token", token.trim()).apply()
    }

    fun saveMeta(token: String, pageId: String, igBusinessId: String) {
        prefs.edit()
            .putString("meta_token", token.trim())
            .putString("meta_page_id", pageId.trim())
            .putString("meta_ig_id", igBusinessId.trim())
            .apply()
    }

    fun saveX(token: String) {
        prefs.edit().putString("x_token", token.trim()).apply()
    }

    fun saveCloudflare(token: String) {
        prefs.edit().putString("cloudflare_token", token.trim()).apply()
    }

    fun saveCustomApis(apis: List<CustomApiConnector>) {
        val arr = JSONArray()
        apis.forEach { a ->
            arr.put(
                JSONObject()
                    .put("id", a.id)
                    .put("nombre", a.nombre.trim())
                    .put("baseUrl", a.baseUrl.trim().trimEnd('/'))
                    .put("headerName", a.headerName.trim().ifBlank { "Authorization" })
                    .put("headerPrefix", a.headerPrefix)
                    .put("token", a.token.trim())
            )
        }
        prefs.edit().putString("custom_apis", arr.toString()).apply()
    }

    fun upsertCustomApi(api: CustomApiConnector) {
        val list = load().customApis.toMutableList()
        val idx = list.indexOfFirst { it.id == api.id }
        if (idx >= 0) list[idx] = api else list += api
        saveCustomApis(list)
    }

    fun deleteCustomApi(id: String) {
        saveCustomApis(load().customApis.filterNot { it.id == id })
    }

    /**
     * Serializa conectores activos para enviar al backend en el turno del equipo.
     * Si [enabledKeys] no está vacía, envía solo los conectores habilitados para ese proyecto.
     */
    fun toBackendJson(enabledKeys: List<String> = emptyList()): JSONObject? {
        val cfg = load()
        if (!cfg.hasAny()) return null
        val filter = enabledKeys.takeIf { it.isNotEmpty() }?.toSet()
        val allow = { key: String -> filter == null || key in filter }
        val out = JSONObject()
        if (cfg.hostingerToken.isNotBlank() && allow("hostinger")) {
            out.put("hostinger", JSONObject().put("token", cfg.hostingerToken))
        }
        if (cfg.metaToken.isNotBlank() && allow("meta")) {
            out.put("meta", JSONObject()
                .put("token", cfg.metaToken)
                .put("pageId", cfg.metaPageId)
                .put("igBusinessId", cfg.metaIgBusinessId))
        }
        if (cfg.xToken.isNotBlank() && allow("x")) {
            out.put("x", JSONObject().put("token", cfg.xToken))
        }
        if (cfg.cloudflareToken.isNotBlank() && allow("cloudflare")) {
            out.put("cloudflare", JSONObject().put("token", cfg.cloudflareToken))
        }
        val apisArr = JSONArray()
        cfg.customApis.forEach { a ->
            if (allow("api:${a.id}")) {
                apisArr.put(JSONObject()
                    .put("id", a.id)
                    .put("nombre", a.nombre)
                    .put("baseUrl", a.baseUrl)
                    .put("headerName", a.headerName)
                    .put("headerPrefix", a.headerPrefix)
                    .put("token", a.token))
            }
        }
        if (apisArr.length() > 0) out.put("customApis", apisArr)
        return if (out.length() > 0) out else null
    }
}
