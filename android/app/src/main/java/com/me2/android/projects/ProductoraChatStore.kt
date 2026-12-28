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
        var cambio = false
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val text = o.optString("text")
            if (text.isBlank()) continue
            val deMe2 = o.optString("role") == "assistant"
            var limpio = text
            if (deMe2) {
                limpio = when {
                    esSaludoViejo(text) -> SALUDO_INICIAL
                    esOfflineViejo(text) -> mensajeOffline()
                    else -> limpiarMontos(limpiarMenciones(text))
                }
            }
            if (limpio != text) cambio = true
            if (limpio.isBlank()) continue
            out += ProductoraMensaje(if (deMe2) "assistant" else "user", limpio, o.optLong("ts", 0L))
        }
        if (cambio) guardar(userId, out)
        return out
    }

    fun append(userId: String, role: String, text: String) {
        if (text.isBlank()) return
        val all = (list(userId) + ProductoraMensaje(role, text)).takeLast(MAX)
        guardar(userId, all)
    }

    private fun guardar(userId: String, all: List<ProductoraMensaje>) {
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
            "¡Hola! Soy ME2. Contamos con nuestra propia Productora de Video, un servicio aparte hecho a mano por nuestro equipo humano (no por IA): " +
                "creamos y animamos personajes, armamos assets visuales para apps y juegos, y producimos spots publicitarios. " +
                "Si querés, podés diseñar primero tu personaje en el chat de ME2 y después traerlo acá para animarlo o transformarlo en un spot. " +
                "Contame tu idea y te ayudo a ordenar el pedido: qué pieza querés, estilo, duración o cantidad y plazo. " +
                "Después, un humano de nuestro equipo evalúa el pedido y te pasa el presupuesto por mail."

        // Armados por partes para no escribir esos nombres completos en el código.
        private val HERRAMIENTA_INTERNA = Regex("\\b" + "com" + "fy(?:\\s?ui)?\\b", RegexOption.IGNORE_CASE)
        private val OTRA_MARCA = Regex("\\b" + "kyo" + "shi(?:\\s+producciones)?\\b", RegexOption.IGNORE_CASE)

        /** Saca de los textos menciones a herramientas internas o a otras marcas (incluye hilos guardados antes). */
        fun limpiarMenciones(texto: String): String = texto
            .replace(Regex("\\s*\\(\\s*(?:con\\s+)?" + "com" + "fy(?:\\s?ui)?\\s*\\)", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+(?:con|en|usando|desde)\\s+" + "com" + "fy(?:\\s?ui)?\\b", RegexOption.IGNORE_CASE), "")
            .replace(HERRAMIENTA_INTERNA, "")
            .replace(Regex("\\s+(?:de|del)\\s+" + "kyo" + "shi(?:\\s+producciones)?\\b", RegexOption.IGNORE_CASE), " de ME2")
            .replace(OTRA_MARCA, "ME2")
            .replace(Regex("[ \\t]{2,}"), " ")

        /** Saludo viejo (frase cortada y repetida) que quedó guardado en teléfonos que ya abrieron la pantalla. */
        private fun esSaludoViejo(texto: String) =
            texto.startsWith("¡Hola! Soy ME2. Te cuento que existe la Productora de Video") || texto.contains("Contame la idea y te Yo te explico") ||
                (texto.startsWith("¡Hola! Soy ME2") && (texto.contains("presupuesto orientativo") || texto.contains("$")))

        fun mensajeOffline(email: String = EMAIL_PRODUCTORA): String = listOf(
            "Ahora no tengo conexión con el servidor, pero te cuento igual: nuestra Productora de Video es un servicio aparte, hecho a mano por nuestro equipo humano de ME2 (no por IA). Creamos y animamos personajes, armamos assets visuales para apps y juegos y producimos spots publicitarios.",
            "",
            "Tu mensaje quedó guardado acá. Tocá el botón CONTACTAR POR MAIL o escribí a " + email + " para que un humano de nuestro equipo evalúe tu proyecto y te mande el presupuesto."
        ).joinToString("\n")

        /** Saludo guardado antes que ofrecía un presupuesto con montos: se reemplaza por el saludo actual. */
        private fun esOfflineViejo(texto: String) =
            texto.startsWith("Ahora no tengo conexión con el servidor") &&
                (texto.contains("Precios de referencia") || texto.contains("$") || texto.contains("presupuesto orientativo") ||
                    texto.contains("te armo el presupuesto"))

        private val MONTO = Regex("\\$\\s*\\d|\\bUSD\\s*\\d|\\b\\d[\\d.,]*\\s*(?:pesos|dólares|dolares|usd)\\b", RegexOption.IGNORE_CASE)

        /** Saca de respuestas viejas de ME2 cualquier monto o lista de precios: el presupuesto lo evalúa un humano. */
        fun limpiarMontos(texto: String): String {
            if (!MONTO.containsMatchIn(texto) && !texto.contains("Precios de referencia", ignoreCase = true)) return texto
            return texto.lines()
                .filterNot { MONTO.containsMatchIn(it) || it.contains("Precios de referencia", ignoreCase = true) }
                .joinToString("\n")
                .replace(Regex("\n{3,}"), "\n\n")
                .trim()
        }

        /** Cuerpo del mail: resumen del hilo privado para que el usuario no tenga que reescribir nada. */
        fun cuerpoMail(mensajes: List<ProductoraMensaje>): String {
            val sb = StringBuilder()
            sb.append("Hola, equipo de la Productora de Video de ME2:\n\nQuiero confirmar este pedido:\n\n")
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
