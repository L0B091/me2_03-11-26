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

    @Test fun layoutCircularConFlipper30CuadrosRelojYTemperatura() {
        val layout = file("res/layout/widget_me2_home.xml").readText()
        assertTrue(layout.contains("<ViewFlipper"))
        assertTrue(layout.contains("android:autoStart=\"true\""))
        for (i in 0..29) assertTrue("frame $i", layout.contains("@+id/widgetFrame$i"))
        assertTrue(layout.contains("android:flipInterval=\"167\""))
        assertFalse("sin fundido de entrada: cambio de cuadro instantaneo", layout.contains("android:inAnimation"))
        assertFalse("sin fundido de salida: cambio de cuadro instantaneo", layout.contains("android:outAnimation"))
        val backgrounds = layout.lines().filter { it.contains("android:background=") }
        assertTrue("fondos declarados transparentes", backgrounds.isNotEmpty() && backgrounds.all { it.contains("@android:color/transparent") })
        assertTrue(layout.contains("@+id/widgetOverlay"))
        assertTrue(layout.contains("@+id/widgetInfoHost"))
        assertTrue("hora + temperatura con gravedad inferior", layout.contains("bottom|center_horizontal"))
        assertFalse("sin margen fijo que suba el texto", layout.contains("layout_marginBottom"))
        assertEquals("fitCenter en los 30 cuadros + capa fija", 31, Regex("android:scaleType=\"fitCenter\"").findAll(layout).count())
        assertFalse("sin fondo oval que se deforme", layout.contains("bg_widget_ring"))
        assertFalse(layout.contains("centerCrop"))
        assertTrue(layout.contains("android:textSize=\"14sp\""))
        assertTrue(layout.contains("android:textSize=\"10sp\""))
        assertTrue(layout.contains("<TextClock"))
        assertTrue(layout.contains("@+id/widgetTemp"))
        val art = file("java/com/me2/android/widget/WidgetFrameArt.kt").readText()
        assertTrue(art.contains("0xFF00E5C8"))
        assertTrue(art.contains("RadialGradient"))
    }

    @Test fun receiverHabilitadoYExportadoEnPackageManager() {
        val ctx = RuntimeEnvironment.getApplication()
        val info = ctx.packageManager.getReceiverInfo(ComponentName(ctx, Me2HomeWidgetProvider::class.java), PackageManager.GET_META_DATA)
        assertTrue(info.enabled)
        assertTrue(info.exported)
    }

    @Test fun treintaYSeisClipsHdDeTreintaCuadrosTresMinutos() {
        assertEquals(36, WidgetHdClips.CLIP_COUNT)
        assertEquals(30, WidgetHdClips.FRAMES_PER_CLIP)
        assertEquals(36, WidgetHdClips.CLIPS.size)
        assertEquals(30, Me2HomeWidgetProvider.FRAME_IDS.size)
        val allIds = mutableSetOf<Int>()
        for (c in 1..36) {
            val arr = WidgetHdClips.CLIPS[c - 1]
            assertEquals("clip $c", 30, arr.size)
            for (f in 0..29) {
                assertTrue("id valido c$c f$f", arr[f] != 0)
                allIds += arr[f]
                val fname = "res/drawable-nodpi/widget_c%02d_f%02d.webp".format(c, f)
                assertTrue("existe $fname", file(fname).length() > 1000)
            }
        }
        assertEquals("1080 cuadros unicos (180 s a 6 fps)", 1080, allIds.size)
    }

    @Test fun rotaSecuencialmentePorLos36Clips() {
        val ctx = RuntimeEnvironment.getApplication()
        val first = WidgetHdClips.currentIndex(ctx)
        val seen = mutableListOf(first)
        repeat(36) { seen += WidgetHdClips.advanceIndex(ctx) }
        assertEquals(first, seen.last())
        assertEquals(36, seen.take(36).toSet().size)
        val keep = WidgetHdClips.currentIndex(ctx)
        WidgetHdClips.framesForWidget(ctx, advance = false)
        assertEquals(keep, WidgetHdClips.currentIndex(ctx))
        val provider = file("java/com/me2/android/widget/Me2HomeWidgetProvider.kt").readText()
        assertTrue(provider.contains("views.setImageViewResource("))
        assertTrue(provider.contains("setInexactRepeating"))
        assertTrue(provider.contains("override fun onDisabled"))
        assertTrue(file("AndroidManifest.xml").readText().contains("android.intent.action.BOOT_COMPLETED"))
    }

    @Test fun temperaturaYFamiliaXiaomi() {
        assertNull(Me2HomeWidgetProvider.temperatureLabel("—°C"))
        assertNull(Me2HomeWidgetProvider.temperatureLabel(null))
        assertEquals("22°C", Me2HomeWidgetProvider.temperatureLabel(" 22°C "))
        assertEquals("31°C", Me2HomeWidgetProvider.temperatureLabel("31°C · Despejado"))
        assertTrue(Me2HomeWidgetProvider.isXiaomiFamily("Xiaomi", "POCO"))
        assertFalse(Me2HomeWidgetProvider.isXiaomiFamily("samsung", "samsung"))
    }

    @Test fun climaBreveDesdeOpenMeteoYCache() {
        val ctx = RuntimeEnvironment.getApplication()
        assertEquals("31°C", WidgetWeather.parseOpenMeteo("""{"current":{"temperature_2m":30.6}}"""))
        assertEquals("-2°C", WidgetWeather.parseOpenMeteo("""{"current":{"temperature_2m":-1.7}}"""))
        assertNull(WidgetWeather.parseOpenMeteo("""{"current":{}}"""))
        assertNull(WidgetWeather.parseOpenMeteo("no json"))
        val ip = WidgetWeather.parseIpLocation("""{"latitude":-34.85,"longitude":-58.52}""")!!
        assertEquals(-34.85, ip[0], 0.001)
        assertNull(WidgetWeather.parseIpLocation("""{"success":false}"""))
        assertTrue(WidgetWeather.openMeteoUrl(-34.6, -58.38).startsWith("https://api.open-meteo.com/"))
        assertTrue(WidgetWeather.isStale(0L, 1000L))
        assertFalse(WidgetWeather.isStale(1000L, 1000L + 10 * 60 * 1000L))
        assertTrue(WidgetWeather.isStale(1000L, 1000L + 31 * 60 * 1000L))
        WidgetWeather.save(ctx, "31°C", 5_000L)
        assertEquals("31°C", WidgetWeather.displayLabel(ctx))
        assertFalse(WidgetWeather.needsRefresh(ctx, 6_000L))
        assertTrue(WidgetWeather.needsRefresh(ctx, 5_000L + 31 * 60 * 1000L))
        val layout = file("res/layout/widget_me2_home.xml").readText()
        assertTrue("la hora se mantiene", layout.contains("<TextClock"))
        assertTrue(layout.indexOf("@+id/widgetTemp") > layout.indexOf("@+id/widgetTime"))
    }

    @Test fun widgetVisiblePorDefecto() {
        val ctx = RuntimeEnvironment.getApplication()
        assertTrue(com.me2.android.data.SessionStorage(ctx).isHomeWidgetEnabled())
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun overlayFijoTransparenteConAnilloYVinietaInferior() {
        val ov = WidgetFrameArt.renderOverlay(200)
        assertTrue(ov.hasAlpha())
        for ((x, y) in listOf(0 to 0, 199 to 0, 0 to 199, 199 to 199)) assertEquals(0, ov.getPixel(x, y) ushr 24)
        assertEquals("interior del anillo transparente", 0, ov.getPixel(100, 80) ushr 24)
        assertTrue((ov.getPixel(100, 9) ushr 24) > 200)
        assertTrue((ov.getPixel(100, 190) ushr 24) > 200)
        assertEquals("sin vinieta arriba", 0, ov.getPixel(100, 40) ushr 24)
        assertTrue("vinieta abajo", (ov.getPixel(100, 170) ushr 24) > 40)
    }

    @Test fun horaYTemperaturaEnElArcoInferior() {
        assertEquals(150f * 0.085f, Me2HomeWidgetProvider.infoBottomMarginDp(150, 150), 0.01f)
        assertEquals(10f + 150f * 0.085f, Me2HomeWidgetProvider.infoBottomMarginDp(150, 170), 0.01f)
        val provider = file("java/com/me2/android/widget/Me2HomeWidgetProvider.kt").readText()
        assertTrue(provider.contains("views.setViewPadding(R.id.widgetInfoHost, 0, 0, 0, px)"))
        assertFalse(provider.contains("views.setViewPadding(R.id.widgetInfo,"))
        assertTrue(provider.contains("WidgetFrameArt.renderOverlay"))
    }

    @Test fun bitacoraEspaciadoEquilibradoDebajoDeEnlacePsicologico() {
        val mainXml = file("res/layout/activity_main.xml").readText()
        val linkIdx = mainXml.indexOf("linkProgressBar")
        val avatarIdx = mainXml.indexOf("avatarVideoSwitch")
        val prodIdx = mainXml.indexOf("bitacoraProductoraButton")
        val signOutIdx = mainXml.indexOf("signOutButton")
        assertTrue(linkIdx in 1 until avatarIdx)
        assertTrue(avatarIdx < prodIdx && prodIdx < signOutIdx)
        val betweenLinkAndAvatar = mainXml.substring(linkIdx, avatarIdx)
        val betweenProdAndSignOut = mainXml.substring(prodIdx, signOutIdx)
        assertTrue("espacio mayor debajo de ENLACE PSICOLOGICO", betweenLinkAndAvatar.contains("android:layout_weight=\"3\""))
        assertTrue("separacion limpia arriba de TERMINAR SESION", betweenProdAndSignOut.contains("android:layout_weight=\"1\""))
    }
}
