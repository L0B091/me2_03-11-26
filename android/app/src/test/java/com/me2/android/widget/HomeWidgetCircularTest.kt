package com.me2.android.widget

import android.content.ComponentName
import android.content.pm.PackageManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HomeWidgetCircularTest {
    private val ns = "http://schemas.android.com/apk/res/android"
    private fun file(path: String) = listOf("src/main/$path", "app/src/main/$path").map(::File).first { it.exists() }
    private fun xml(path: String) = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(file(path)).documentElement
    private fun Element.children(tag: String): List<Element> =
        (0 until getElementsByTagName(tag).length).map { getElementsByTagName(tag).item(it) as Element }
    private fun Element.a(name: String) = getAttributeNS(ns, name)

    @Test fun receiverDelWidgetVisibleEnElSelector() {
        val app = xml("AndroidManifest.xml").children("application").single()
        val receiver = app.children("receiver").single { it.a("name") == ".widget.Me2HomeWidgetProvider" }
        assertEquals("true", receiver.a("exported"))
        assertNotEquals("false", receiver.a("enabled"))
        val actions = receiver.children("intent-filter").flatMap { it.children("action") }.map { it.a("name") }
        assertTrue(actions.contains("android.appwidget.action.APPWIDGET_UPDATE"))
        val meta = receiver.children("meta-data").single { it.a("name") == "android.appwidget.provider" }
        assertEquals("@xml/me2_home_widget_info", meta.a("resource"))
    }

    @Test fun providerCircularConPreviewReal() {
        val p = xml("res/xml/me2_home_widget_info.xml")
        assertEquals("home_screen", p.a("widgetCategory"))
        assertEquals("110dp", p.a("minWidth"))
        assertEquals("110dp", p.a("minHeight"))
        assertEquals("2", p.a("targetCellWidth"))
        assertEquals("2", p.a("targetCellHeight"))
        assertEquals("@layout/widget_me2_home", p.a("initialLayout"))
        assertEquals("@drawable/widget_me2_preview", p.a("previewImage"))
        assertEquals("@layout/widget_me2_home", p.a("previewLayout"))
        assertTrue(file("res/drawable-nodpi/widget_me2_preview.png").length() > 1000)
        val desc = Regex("<string name=\"widget_description\">(.*?)</string>").find(file("res/values/strings.xml").readText())!!.groupValues[1]
        assertFalse(desc, desc.contains("(BA)"))
    }

    @Test fun layoutCircularConFlipperRelojYTemperatura() {
        val layout = file("res/layout/widget_me2_home.xml").readText()
        assertTrue(layout.contains("<ViewFlipper"))
        assertTrue(layout.contains("android:autoStart=\"true\""))
        for (i in 0..5) assertTrue("frame $i", layout.contains("@+id/widgetFrame$i"))
        assertTrue(layout.contains("<TextClock"))
        assertTrue(layout.contains("@+id/widgetTemp"))
        assertTrue(layout.contains("@drawable/bg_widget_ring"))
        val ring = file("res/drawable/bg_widget_ring.xml").readText()
        assertTrue(ring.contains("oval"))
        assertTrue("acento coral sutil", ring.contains("FF6C74"))
    }

    @Test fun receiverHabilitadoYExportadoEnPackageManager() {
        val ctx = RuntimeEnvironment.getApplication()
        val info = ctx.packageManager.getReceiverInfo(ComponentName(ctx, Me2HomeWidgetProvider::class.java), PackageManager.GET_META_DATA)
        assertTrue(info.enabled)
        assertTrue(info.exported)
    }

    @Test fun cargaGifPorDefectoDeWidgetGifs() {
        val ctx = RuntimeEnvironment.getApplication()
        val anims = WidgetGifAssets.listAnimations(ctx)
        assertTrue(anims.toString(), anims.any { it.id == "musica_01.gif" && it.gif })
        val frames = WidgetGifAssets.nextFrames(ctx, 160)
        assertTrue(frames.isNotEmpty())
        frames.forEach {
            assertEquals(160, it.width); assertEquals(160, it.height)
            assertEquals("esquina transparente = recorte circular", 0, it.getPixel(0, 0) ushr 24)
        }
    }

    @Test fun eligeGifAlAzarSinRepetirElAnterior() {
        val ctx = RuntimeEnvironment.getApplication()
        val anims = listOf("a.gif", "b.gif", "c.gif").map { WidgetGifAssets.Animation(it, listOf("widget_gifs/$it"), true) }
        val r = Random(7)
        var prev: String? = null
        val seen = mutableSetOf<String>()
        repeat(60) {
            val next = WidgetGifAssets.pickNext(ctx, anims, r)!!.id
            assertNotEquals(prev, next)
            seen += next
            prev = next
        }
        assertEquals(3, seen.size)
        assertEquals(prev, ctx.getSharedPreferences("me2_widget_frames", 0).getString("last_widget_gif", null))
        val solo = listOf(WidgetGifAssets.Animation("solo.gif", listOf("widget_gifs/solo.gif"), true))
        assertEquals("solo.gif", WidgetGifAssets.pickNext(ctx, solo, r)!!.id)
        assertNull(WidgetGifAssets.pickNext(ctx, emptyList(), r))
    }

    @Test fun muestreoDeCuadrosYTemperatura() {
        assertEquals(listOf(0, 1, 2), WidgetGifAssets.sampleIndices(3))
        assertEquals(6, WidgetGifAssets.sampleIndices(12).size)
        assertEquals(0, WidgetGifAssets.sampleIndices(12).first())
        assertEquals(emptyList<Int>(), WidgetGifAssets.sampleIndices(0))
        assertNull(Me2HomeWidgetProvider.temperatureLabel("—°C"))
        assertNull(Me2HomeWidgetProvider.temperatureLabel(null))
        assertEquals("22°C", Me2HomeWidgetProvider.temperatureLabel(" 22°C "))
        assertTrue(Me2HomeWidgetProvider.isXiaomiFamily("Xiaomi", "POCO"))
        assertFalse(Me2HomeWidgetProvider.isXiaomiFamily("samsung", "samsung"))
    }

    @Test fun widgetVisiblePorDefecto() {
        val ctx = RuntimeEnvironment.getApplication()
        assertTrue(com.me2.android.data.SessionStorage(ctx).isHomeWidgetEnabled())
    }
}
