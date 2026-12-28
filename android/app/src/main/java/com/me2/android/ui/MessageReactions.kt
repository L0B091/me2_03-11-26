package com.me2.android.ui

/** Reacciones rápidas del usuario sobre los mensajes de ME2 (y allowlist de reaccionUsuario del backend). */
object MessageReactions {
    val RAPIDAS = listOf("❤️", "👍", "😂", "😮", "🔥", "😢")

    fun validar(emoji: String?): String? {
        val t = emoji?.trim().orEmpty()
        if (t.isEmpty()) return null
        val sinVs = t.replace("\uFE0F", "")
        return RAPIDAS.firstOrNull { it == t || it.replace("\uFE0F", "") == sinVs }
    }

    /** Tocar la misma reacción la quita; otra la reemplaza. Devuelve la reacción resultante (null = sin reacción). */
    fun alternar(actual: String?, elegida: String): String? {
        val e = validar(elegida) ?: return actual
        return if (validar(actual) == e) null else e
    }
}
