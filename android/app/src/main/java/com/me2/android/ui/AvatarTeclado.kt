package com.me2.android.ui

import android.graphics.Rect
import android.view.View

/**
 * Con el teclado abierto, el alto fijo del avatar empujaba el campo de texto fuera de pantalla.
 * Mientras se escribe, el avatar se achica (misma proporción) y al cerrar el teclado vuelve a su tamaño.
 */
class AvatarTeclado(private val avatar: View, private val altoCompactoPx: Int) {
    private var compacto = false
    private var anchoOriginal = 0
    private var altoOriginal = 0

    fun observar(raiz: View) {
        val marco = Rect()
        raiz.viewTreeObserver.addOnGlobalLayoutListener {
            raiz.getWindowVisibleDisplayFrame(marco)
            aplicar(tecladoAbierto(raiz.rootView.height, marco.bottom))
        }
    }

    fun aplicar(teclado: Boolean) {
        if (teclado == compacto) return
        val params = avatar.layoutParams ?: return
        if (teclado) {
            anchoOriginal = params.width
            altoOriginal = params.height
            if (altoOriginal <= altoCompactoPx) return
            if (avatar.width > 0) {
                params.width = (avatar.width.toLong() * altoCompactoPx / altoOriginal).toInt()
            }
            params.height = altoCompactoPx
        } else {
            params.width = anchoOriginal
            params.height = altoOriginal
        }
        compacto = teclado
        avatar.layoutParams = params
    }

    companion object {
        fun tecladoAbierto(altoVentana: Int, fondoVisible: Int): Boolean =
            altoVentana > 0 && fondoVisible > 0 && altoVentana - fondoVisible > altoVentana / 5
    }
}
