package com.me2.android.data

import com.me2.android.projects.AgentTraceStep

data class ChatMessage(
    val text: String,
    val fromMe2: Boolean,
    val animateTypewriter: Boolean = false,
    /** Reacción emoji del avatar (solo burbujas del usuario). */
    val reaction: String? = null,
    /** GIF inline: solo burbujas del avatar y solo en modo adulto (el usuario no envía GIFs). */
    val gifUrl: String? = null,
    /** Transitorio (no se persiste): animar el pop-in de la reacción una sola vez. */
    val popReaction: Boolean = false,
    /** Traza opcional tipo Grok (pensamiento, búsquedas web, GitHub, delegaciones) para mostrar en pill colapsable. */
    val trace: List<AgentTraceStep> = emptyList()
)
