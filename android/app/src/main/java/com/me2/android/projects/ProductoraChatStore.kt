package com.me2.android.projects

import android.content.Context
import com.me2.android.data.SecurePreferences
import org.json.JSONArray
import org.json.JSONObject

data class ProductoraMensaje(val role: String, val text: String, val ts: Long = System.currentTimeMillis()) {
    val fromMe2: Boolean get() = role == "assistant"
}

/**
 * Hilo privado de la Productora de Video, guardado cifrado en el teléfono y por usuario.
 * Completamente separado del chat principal (MainActivity) y de los chats de proyectos.
 */
class ProductoraChatStore(context: Context) {
    private val prefs = SecurePreferences.open(context, PREFS)

    private fun key(userId: String) = "productora_" + userId.ifBlank { "default" }

    fun list(userId: String): List<ProductoraMensaje> {
        val raw = prefs.getString(key(userId), null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<ProductoraMensaje>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val text = o.optString("text")
            if (text.isBlank()) continue
            out += ProductoraMensaje(if (o.optString("role") == "assistant") "assistant" else "user", text, o.optLong("ts", 0L))
        }
        return out
    }

    fun append(userId: String, role: String, text: String) {
        if (text.isBlank()) return
        val all = (list(userId) + ProductoraMensaje(role, text)).takeLast(MAX)
        val arr = JSONArray()
        all.forEach { arr.put(JSONObject().put("role", it.role).put("text", it.text).put("ts", it.ts)) }
        prefs.edit().putString(key(userId), arr.toString()).apply()
    }

    fun clear(userId: String) {
        prefs.edit().remove(key(userId)).apply()
    }

    companion object {
        const val PREFS = "me2_productora_chat"
        private const val MAX = 200
        const val EMAIL_PRODUCTORA = "slobodianiuk.e.d@gmail.com"
        const val ASUNTO_MAIL = "Pedido Productora de Video - ME2"

        const val SALUDO_INICIAL =
            "¡Hola! Soy ME2. Te cuento que existe la Productora de Video de KYOSHI Producciones: un servicio aparte, " +
                "hecho a mano por un desarrollador/productor. Podemos crear y animar personajes con ComfyUI, hacer assets " +
                "visuales para apps y juegos, y armar spots publicitarios. Si querés, primero podés crear o diseñar las imágenes de tu " +
                "personaje en el chat de ME2 y después traerlas acá para animarlas, convertirlas en assets o en un spot. ¿Qué te gustaría producir? Contame la idea y te " +
                "Yo te explico el servicio, armo el pedido y te doy un presupuesto orientativo; la producción la atiende " +
                "personalmente un productor humano de KYOSHI Producciones, no una IA. ¿Qué te gustaría producir? Contame la idea y te " +
                "armo un presupuesto orientativo."

        fun mensajeOffline(email: String = EMAIL_PRODUCTORA): String = listOf(
            "Ahora no tengo conexión con el servidor, pero te cuento igual: la Productora de Video de KYOSHI Producciones es un servicio aparte, hecho a mano por un desarrollador/productor. Crea y anima personajes con ComfyUI, hace assets visuales para apps y juegos y arma spots publicitarios.",
            "",
            "Precios de referencia (orientativos, los confirma la productora):",
            "• Personaje animado para tu proyecto: $220.000",
            "• Personaje para redes (15–30 s): $190.000",
            "• Spot animado: $450.000 (45 s) / $550.000 (60 s)",
            "• Spot publicitario (20–30 s): $480.000",
            "• Campaña para anuncios: $850.000",
            "• Cortometraje: desde $750.000",
            "",
            "Tu mensaje quedó guardado acá. Cuando vuelva la conexión, escribime y te armo el presupuesto. También podés escribir directo a la productora con el botón CONTACTAR POR MAIL o a " + email
        ).joinToString("\n")

        /** Cuerpo del mail: resumen del hilo privado para que el usuario no tenga que reescribir nada. */
        fun cuerpoMail(mensajes: List<ProductoraMensaje>): String {
            val sb = StringBuilder()
            sb.append("Hola KYOSHI Producciones,\n\nQuiero confirmar este pedido de la Productora de Video:\n\n")
            val ultimos = mensajes.takeLast(30)
            if (ultimos.none { !it.fromMe2 }) {
                sb.append("(Todavía no describí mi idea; la detallo acá abajo.)\n")
            } else {
                ultimos.forEach { m ->
                    sb.append(if (m.fromMe2) "ME2: " else "Yo: ").append(m.text.trim()).append("\n\n")
                }
            }
            sb.append("\nGracias.")
            return sb.toString().take(6000)
        }
    }
}
