package com.me2.android.ui

/** Textos y reglas de la barra de estado en vivo del chat principal (fila sobre el campo de texto). */
object LiveChatStatus {
    const val PENSANDO = "Pensando…"
    const val ANALIZANDO_IMAGEN = "Analizando imagen…"
    const val POLL_INTERVAL_MS = 650L
    private const val MAX_LABEL = 60

    /** Etiqueta inicial del lado del teléfono, antes de que el backend informe su etapa. */
    fun initialLabel(hasImage: Boolean, message: String = ""): String {
        if (hasImage) return ANALIZANDO_IMAGEN
        val t = message.lowercase()
        val pideVideo = Regex("\\b(video|animaci[oó]n|clip animado)\\b").containsMatchIn(t) &&
            Regex("\\b(gener|cre|hac|haz|arm)").containsMatchIn(t)
        if (pideVideo) return "Generando video…"
        val pideImagen = Regex("\\b(imagen|foto|dibujo|ilustraci[oó]n)\\b").containsMatchIn(t) &&
            Regex("\\b(gener|cre|hac|haz|dibuj|dise)").containsMatchIn(t)
        if (pideImagen) return "Generando imagen…"
        return PENSANDO
    }

    /** Normaliza una etiqueta recibida del backend; null si no sirve (se mantiene la anterior). */
    fun normalizeRemoteLabel(label: String?): String? {
        val l = label?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        if (l.isEmpty()) return null
        return if (l.length > MAX_LABEL) l.take(MAX_LABEL - 1).trimEnd() + "…" else l
    }
}
