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
        for (i in 0..11) assertTrue("frame $i", layout.contains("@+id/widgetFrame$i"))
        assertTrue(layout.contains("android:flipInterval=\"170\""))
        assertFalse("sin fundido de entrada: cambio de cuadro instantaneo", layout.contains("android:inAnimation"))
        assertFalse("sin fundido de salida: cambio de cuadro instantaneo", layout.contains("android:outAnimation"))
        // Fondo transparente: ningun fondo opaco ni cuadrado en el layout.
        val backgrounds = layout.lines().filter { it.contains("android:background=") }
        assertTrue("fondos declarados transparentes", backgrounds.isNotEmpty() && backgrounds.all { it.contains("@android:color/transparent") })
        assertTrue(layout.contains("@+id/widgetOverlay"))
        assertTrue(layout.contains("@+id/widgetInfoHost"))
        assertTrue("hora + temperatura con gravedad inferior", layout.contains("bottom|center_horizontal"))
        assertFalse("sin margen fijo que suba el texto", layout.contains("layout_marginBottom"))
        assertEquals("fitCenter en los 12 cuadros + capa fija", 13, Regex("android:scaleType=\"fitCenter\"").findAll(layout).count())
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

    @Test fun cargaGifPorDefectoDeWidgetGifs() {
        val ctx = RuntimeEnvironment.getApplication()
        val anims = WidgetGifAssets.listAnimations(ctx)
        assertEquals(anims.toString(), listOf("musica_01", "musica_02", "musica_03", "musica_04"), anims.map { it.id })
        anims.forEach { assertEquals(it.id, 12, it.paths.size) }
        for (i in 1..4) assertTrue(file("assets/widget_gifs/musica_0$i.gif").length() > 100_000)
        val frames = WidgetGifAssets.framesForWidget(ctx, 160, advance = false)
        assertTrue(frames.isNotEmpty())
        assertEquals(12, frames.size)
        frames.forEach {
            assertEquals(it.width, it.height)
            assertEquals("esquina transparente = aura que no toca el borde", 0, it.getPixel(0, 0) ushr 24)
            assertEquals(0, it.getPixel(it.width - 1, it.height - 1) ushr 24)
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
        assertEquals(12, WidgetGifAssets.sampleIndices(12).size)
        assertEquals(12, WidgetGifAssets.sampleIndices(36).size)
        assertEquals(0, WidgetGifAssets.sampleIndices(12).first())
        assertEquals(emptyList<Int>(), WidgetGifAssets.sampleIndices(0))
        assertNull(Me2HomeWidgetProvider.temperatureLabel("—°C"))
        assertNull(Me2HomeWidgetProvider.temperatureLabel(null))
        assertEquals("22°C", Me2HomeWidgetProvider.temperatureLabel(" 22°C "))
        assertEquals("31°C", Me2HomeWidgetProvider.temperatureLabel("31°C · Despejado"))
        assertTrue(Me2HomeWidgetProvider.isXiaomiFamily("Xiaomi", "POCO"))
        assertFalse(Me2HomeWidgetProvider.isXiaomiFamily("samsung", "samsung"))
    }

    @Test fun rotaEntreLosCuatroGifsEnOrden() {
        val ctx = RuntimeEnvironment.getApplication()
        val anims = WidgetGifAssets.listAnimations(ctx)
        val first = WidgetGifAssets.current(ctx, anims)!!.id
        val seen = mutableListOf(first)
        repeat(4) { seen += WidgetGifAssets.advance(ctx, anims)!!.id }
        assertEquals(first, seen.last())
        assertEquals(4, seen.take(4).toSet().size)
        val keep = WidgetGifAssets.current(ctx, anims)!!.id
        WidgetGifAssets.framesForWidget(ctx, 120, advance = false)
        assertEquals(keep, WidgetGifAssets.current(ctx, anims)!!.id)
        val provider = file("java/com/me2/android/widget/Me2HomeWidgetProvider.kt").readText()
        assertTrue(provider.contains("setInexactRepeating"))
        assertTrue(provider.contains("override fun onDisabled"))
        assertTrue(file("AndroidManifest.xml").readText().contains("android.intent.action.BOOT_COMPLETED"))
    }

    @Test fun presupuestoDeBitmapsBajoElLimiteDelBinder() {
        val side = Me2HomeWidgetProvider.bitmapSide(12, 400)
        assertTrue("side $side", side * side * 4 * 12 < 900_000)
        assertTrue(side >= 96)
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
    fun retratoCircularSinCuadradoNegroYCapaFijaTransparente() {
        val ctx = RuntimeEnvironment.getApplication()
        val frames = WidgetGifAssets.framesForWidget(ctx, 200, advance = false)
        assertEquals(12, frames.size)
        for (f in frames) {
            val s = f.width
            assertTrue(f.hasAlpha())
            for ((x, y) in listOf(0 to 0, s - 1 to 0, 0 to s - 1, s - 1 to s - 1)) assertEquals(0, f.getPixel(x, y) ushr 24)
            // Esquinas del cuadrado del retrato (antes quedaban negras y opacas): ahora transparentes.
            for ((fx, fy) in listOf(0.11f to 0.11f, 0.89f to 0.11f, 0.11f to 0.89f, 0.89f to 0.89f)) {
                assertEquals("esquina del retrato", 0, f.getPixel((s * fx).toInt(), (s * fy).toInt()) ushr 24)
            }
            assertEquals("centro opaco", 255, f.getPixel(s / 2, s / 2) ushr 24)
        }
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

}
