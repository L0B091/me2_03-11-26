package com.me2.android.projects

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Construye miniaturas (mini-cards) compactas tipo Grok para pasos de pensamiento, búsqueda web,
 * lectura/escritura en GitHub y avisos del Watchdog.
 */
object TraceViewHelper {

    fun populateMiniCards(context: Context, container: LinearLayout, steps: List<AgentTraceStep>, compact: Boolean = false) {
        container.removeAllViews()
        val density = context.resources.displayMetrics.density
        val padH = (10 * density).toInt()
        val padV = (7 * density).toInt()
        val gap = (6 * density).toInt()

        for (step in steps) {
            val accent = accentColorFor(step)
            val badge = badgeTextFor(step)
            val cardBg = GradientDrawable().apply {
                setColor(Color.parseColor("#0B1719"))
                cornerRadius = 10f * density
                setStroke((1 * density).toInt().coerceAtLeast(1), Color.argb(95, Color.red(accent), Color.green(accent), Color.blue(accent)))
            }

            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = cardBg
                setPadding(padH, padV, padH, padV)
                layoutParams = LinearLayout.LayoutParams(
                    if (compact) (196 * density).toInt() else ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (compact) marginEnd = gap else bottomMargin = gap
                }
            }

            val topRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val badgeView = TextView(context).apply {
                text = badge
                textSize = 9.5f
                setTextColor(accent)
                letterSpacing = 0.08f
                maxLines = 1
            }

            val stateDot = TextView(context).apply {
                text = when (step.estado) {
                    "en_curso" -> " · en curso…"
                    "error" -> " · aviso"
                    else -> " · listo"
                }
                textSize = 9.5f
                setTextColor(
                    when (step.estado) {
                        "en_curso" -> Color.parseColor("#2AE6D4")
                        "error" -> Color.parseColor("#FF6C74")
                        else -> Color.parseColor("#7A9290")
                    }
                )
                maxLines = 1
            }

            topRow.addView(badgeView)
            topRow.addView(stateDot)
            card.addView(topRow)

            val titleView = TextView(context).apply {
                text = step.titulo.ifBlank { step.archivo.ifBlank { step.dominio.ifBlank { "Paso" } } }
                textSize = 11.5f
                setTextColor(Color.parseColor("#F4FFFE"))
                maxLines = if (compact) 1 else 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, (2 * density).toInt(), 0, 0)
            }
            card.addView(titleView)

            val sub = buildSubtext(step)
            if (sub.isNotBlank()) {
                val subView = TextView(context).apply {
                    text = sub
                    textSize = 10.5f
                    setTextColor(Color.parseColor("#9AAEAC"))
                    maxLines = if (compact) 2 else 4
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, (2 * density).toInt(), 0, 0)
                }
                card.addView(subView)
            }

            if (step.url.startsWith("http://") || step.url.startsWith("https://")) {
                card.isClickable = true
                card.setOnClickListener {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(step.url)))
                    }
                }
            }

            container.addView(card)
        }
    }

    private fun accentColorFor(step: AgentTraceStep): Int = when (step.tipo) {
        "web" -> Color.parseColor("#38BDF8")
        "github" -> Color.parseColor("#10B981")
        "hostinger" -> Color.parseColor("#8B5CF6")
        "redes" -> Color.parseColor("#EC4899")
        "api" -> Color.parseColor("#06B6D4")
        "watchdog" -> Color.parseColor("#F59E0B")
        "delegacion" -> when (step.agente) {
            "backend" -> Color.parseColor("#10B981")
            "frontend" -> Color.parseColor("#F59E0B")
            "publicidad" -> Color.parseColor("#EC4899")
            else -> Color.parseColor("#2AE6D4")
        }
        else -> Color.parseColor("#A78BFA")
    }

    private fun badgeTextFor(step: AgentTraceStep): String = when (step.tipo) {
        "web" -> if (step.accion == "abrir") "WEB · ABRIR" else "WEB"
        "github" -> when (step.accion) {
            "leer" -> "GITHUB · LEER"
            "commit" -> "GITHUB · COMMIT"
            else -> "GITHUB · CAMBIO"
        }
        "hostinger" -> if (step.accion == "proponer") "HOSTINGER · PROPUESTA" else "HOSTINGER"
        "redes" -> if (step.accion == "proponer") "REDES · BORRADOR" else "REDES"
        "api" -> if (step.accion == "proponer") "API · PROPUESTA" else "API"
        "watchdog" -> "WATCHDOG"
        "delegacion" -> step.agente.uppercase()
        else -> "PENSÓ"
    }

    private fun buildSubtext(step: AgentTraceStep): String {
        return when {
            step.tipo == "github" && step.repo.isNotBlank() && step.archivo.isNotBlank() ->
                "${step.repo} · ${step.archivo}" + if (step.detalle.isNotBlank()) "\n${step.detalle}" else ""
            step.tipo == "web" && step.dominio.isNotBlank() ->
                "${step.dominio}" + if (step.detalle.isNotBlank()) " — ${step.detalle}" else ""
            else -> step.detalle
        }
    }
}
