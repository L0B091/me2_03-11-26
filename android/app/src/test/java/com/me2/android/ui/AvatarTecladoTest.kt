package com.me2.android.ui

import android.graphics.Rect
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import org.robolectric.RuntimeEnvironment
import com.me2.android.R
import com.me2.android.databinding.ActivityMainBinding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Regresión: con el teclado abierto el campo de texto quedaba tapado (captura del 29/12). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w360dp-h800dp-xhdpi", application = android.app.Application::class)
class AvatarTecladoTest {
    private val ctx = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_ME2)
    private val b = ActivityMainBinding.inflate(LayoutInflater.from(ctx))
    private val d = ctx.resources.displayMetrics.density
    private val avatar = AvatarTeclado(b.videoContainer, ctx.resources.getDimensionPixelSize(R.dimen.video_container_height_teclado))

    private fun medir(altoDp: Int) = repeat(2) {
        b.root.measure(
            View.MeasureSpec.makeMeasureSpec((360 * d).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((altoDp * d).toInt(), View.MeasureSpec.EXACTLY)
        )
        b.root.layout(0, 0, b.root.measuredWidth, b.root.measuredHeight)
    }

    private fun fondoDelCampo(): Int {
        val r = Rect(0, 0, b.messageInput.width, b.messageInput.height)
        (b.root as ViewGroup).offsetDescendantRectToMyCoords(b.messageInput, r)
        return r.bottom
    }

    @Test fun conTecladoYCincoLineasElCampoEntraEntero() {
        medir(770)
        b.liveStatusRow.visibility = View.VISIBLE
        avatar.aplicar(true)
        b.messageInput.setText("1\n2\n3\n4\n5\n6\n7")
        medir(460)
        assertTrue("alto ${b.messageInput.height}", b.messageInput.height >= b.messageInput.lineHeight * 5)
        assertTrue("fondo ${fondoDelCampo()} de ${b.root.height}", fondoDelCampo() <= b.root.height)
        assertTrue("queda lugar para el chat", b.chatRecyclerView.height > 0)
    }

    @Test fun sinAchicarElAvatarElCampoNoEntraba() {
        b.liveStatusRow.visibility = View.VISIBLE
        b.messageInput.setText("1\n2\n3\n4\n5\n6\n7")
        medir(460)
        assertTrue(fondoDelCampo() > b.root.height || b.messageInput.height < b.messageInput.lineHeight * 5)
    }

    @Test fun alCerrarElTecladoVuelveAlTamanoOriginal() {
        medir(770)
        val ancho = b.videoContainer.width; val alto = b.videoContainer.height
        avatar.aplicar(true); medir(460)
        assertTrue(b.videoContainer.height < alto)
        avatar.aplicar(false); medir(770)
        assertEquals(ancho, b.videoContainer.width); assertEquals(alto, b.videoContainer.height)
    }

    @Test fun detectaTecladoYNoLaBarraDeNavegacion() {
        assertTrue(AvatarTeclado.tecladoAbierto(1600, 994))
        assertFalse(AvatarTeclado.tecladoAbierto(1600, 1504))
    }
}
