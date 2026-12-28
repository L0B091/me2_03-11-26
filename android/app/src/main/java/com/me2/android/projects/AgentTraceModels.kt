package com.me2.android.projects

import org.json.JSONArray
import org.json.JSONObject

data class AgentTraceStep(
    val id: String,
    val agente: String,
    val tipo: String, // "pensamiento" | "delegacion" | "web" | "github" | "watchdog"
    val estado: String, // "en_curso" | "listo" | "error"
    val titulo: String,
    val detalle: String,
    val url: String = "",
    val dominio: String = "",
    val archivo: String = "",
    val repo: String = "",
    val accion: String = ""
) {
    companion object {
        fun parseList(arr: JSONArray?): List<AgentTraceStep> {
            if (arr == null) return emptyList()
            val out = mutableListOf<AgentTraceStep>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val meta = o.optJSONObject("meta")
                out += AgentTraceStep(
                    id = o.optString("id", "t$i"),
                    agente = o.optString("agente", "orquestador"),
                    tipo = o.optString("tipo", "pensamiento"),
                    estado = o.optString("estado", "listo"),
                    titulo = o.optString("titulo", ""),
                    detalle = o.optString("detalle", ""),
                    url = meta?.optString("url").orEmpty(),
                    dominio = meta?.optString("dominio").orEmpty(),
                    archivo = meta?.optString("archivo").orEmpty(),
                    repo = meta?.optString("repo").orEmpty(),
                    accion = meta?.optString("accion").orEmpty()
                )
            }
            return out
        }
    }
}

data class AgentStatusInfo(
    val estado: String = "inactivo", // "inactivo" | "trabajando" | "listo" | "reintentado"
    val tarea: String = ""
) {
    fun isWorking(): Boolean = estado == "trabajando" || estado == "reintentado"

    fun etiquetaCorta(): String = when (estado) {
        "trabajando" -> "Trabajando…"
        "reintentado" -> "Reactivando…"
        "listo" -> "Listo"
        else -> "En espera"
    }

    companion object {
        fun parseMap(obj: JSONObject?): Map<String, AgentStatusInfo> {
            if (obj == null) return emptyMap()
            val roles = listOf("orquestador", "backend", "frontend", "publicidad")
            val out = LinkedHashMap<String, AgentStatusInfo>()
            for (r in roles) {
                val item = obj.optJSONObject(r)
                out[r] = if (item != null) {
                    AgentStatusInfo(
                        estado = item.optString("estado", "inactivo"),
                        tarea = item.optString("tarea", "")
                    )
                } else AgentStatusInfo()
            }
            return out
        }
    }
}

data class AgentDelegation(
    val agente: String,
    val tarea: String,
    val resultado: String,
    val watchdogReintentos: Int = 0,
    val herramientasUsadas: List<String> = emptyList()
) {
    companion object {
        fun parseList(arr: JSONArray?): List<AgentDelegation> {
            if (arr == null) return emptyList()
            val out = mutableListOf<AgentDelegation>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val toolsArr = o.optJSONArray("herramientasUsadas")
                val tools = mutableListOf<String>()
                if (toolsArr != null) {
                    for (j in 0 until toolsArr.length()) {
                        toolsArr.optString(j).takeIf { it.isNotBlank() }?.let { tools += it }
                    }
                }
                out += AgentDelegation(
                    agente = o.optString("agente", ""),
                    tarea = o.optString("tarea", ""),
                    resultado = o.optString("resultado", ""),
                    watchdogReintentos = o.optInt("watchdogReintentos", 0),
                    herramientasUsadas = tools
                )
            }
            return out
        }
    }
}

data class RepoChangeProposal(
    val agente: String,
    val ruta: String,
    val mensaje: String,
    val contenido: String,
    val autoCommitAplicado: Boolean = false
) {
    companion object {
        fun parseList(arr: JSONArray?): List<RepoChangeProposal> {
            if (arr == null) return emptyList()
            val out = mutableListOf<RepoChangeProposal>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val ruta = o.optString("ruta", "").trim().trim('/')
                if (ruta.isBlank() || ruta.contains("..")) continue
                out += RepoChangeProposal(
                    agente = o.optString("agente", "backend"),
                    ruta = ruta,
                    mensaje = o.optString("mensaje", ""),
                    contenido = o.optString("contenido", ""),
                    autoCommitAplicado = o.optBoolean("autoCommitAplicado", false)
                )
            }
            return out
        }
    }
}

data class ExternalActionProposal(
    val id: String,
    val agente: String,
    val servicio: String,
    val tipoAccion: String,
    val resumen: String,
    val metodo: String = "POST",
    val ruta: String = "",
    val apiNombre: String = "",
    val payload: JSONObject = JSONObject()
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("agente", agente)
        .put("servicio", servicio)
        .put("tipoAccion", tipoAccion)
        .put("resumen", resumen)
        .put("metodo", metodo)
        .put("ruta", ruta)
        .put("apiNombre", apiNombre)
        .put("payload", payload)

    companion object {
        fun parseList(arr: JSONArray?): List<ExternalActionProposal> {
            if (arr == null) return emptyList()
            val out = mutableListOf<ExternalActionProposal>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val tipo = o.optString("tipoAccion", "").trim()
                if (tipo.isBlank()) continue
                out += ExternalActionProposal(
                    id = o.optString("id", "ext-$i"),
                    agente = o.optString("agente", "publicidad"),
                    servicio = o.optString("servicio", tipo),
                    tipoAccion = tipo,
                    resumen = o.optString("resumen", "Acción externa propuesta"),
                    metodo = o.optString("metodo", "POST"),
                    ruta = o.optString("ruta", ""),
                    apiNombre = o.optString("apiNombre", ""),
                    payload = o.optJSONObject("payload") ?: JSONObject()
                )
            }
            return out
        }
    }
}

data class ExternalExecResult(
    val ok: Boolean,
    val status: Int,
    val detalle: String,
    val externalId: String = ""
)

data class ProjectTeamJobStatus(
    val jobId: String,
    val estado: String, // "en_curso" | "listo" | "error"
    val equipoEstado: Map<String, AgentStatusInfo>,
    val traza: List<AgentTraceStep>,
    val reply: String? = null,
    val delegaciones: List<AgentDelegation> = emptyList(),
    val cambiosRepo: List<RepoChangeProposal> = emptyList(),
    val accionesExternas: List<ExternalActionProposal> = emptyList(),
    val reporteAgentePrincipal: String? = null,
    val error: String? = null
)
