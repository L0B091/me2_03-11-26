package com.me2.android.data

import com.me2.android.projects.AgentTraceStep

data class ChatMessage(
    val text: String,
    val fromMe2: Boolean,
    val animateTypewriter: Boolean = false,
    /** Reacción emoji: del avatar sobre una burbuja del usuario, o del usuario sobre una burbuja de ME2. */
    val reaction: String? = null,
    /** GIF inline: solo burbujas del avatar (generales y modo adulto con gating). */
    val gifUrl: String? = null,
    /** Transitorio (no se persiste): animar el pop-in de la reacción una sola vez. */
    val popReaction: Boolean = false,
    /** Traza opcional tipo Grok (pensamiento, búsquedas web, GitHub, delegaciones) para mostrar en pill colapsable. */
    val trace: List<AgentTraceStep> = emptyList(),
    /** Ruta local de imagen adjunta o generada (guardada en filesDir/chat_images/). */
    val imagePath: String? = null,
    /** URL remota opcional de imagen (respaldo si todavía no está descargada localmente). */
    val imageUrl: String? = null,
    /** Timestamp del mensaje persistido (0 = no persistido, p. ej. Modo Dev). Sirve para borrar un mensaje puntual. */
    val timestamp: Long = 0L,
    /** Si esta burbuja responde/comenta otro mensaje: quién lo escribió ("Vos" / "ME2") y una vista previa. */
    val quotedAuthor: String? = null,
    val quotedText: String? = null
)
