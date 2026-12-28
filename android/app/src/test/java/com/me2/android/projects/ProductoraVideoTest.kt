package com.me2.android.projects

import android.content.Intent
import android.widget.TextView
import org.robolectric.RuntimeEnvironment
import com.me2.android.R
import com.me2.android.data.UserSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ProductoraVideoTest {
    private val ctx get() = RuntimeEnvironment.getApplication()

    @Test
    fun store_keepsPrivateThreadPerUserAndSeparateFromOtherChats() {
        val store = ProductoraChatStore(ctx)
        store.clear("u1"); store.clear("u2")
        store.append("u1", "assistant", "hola")
        store.append("u1", "user", "quiero un personaje")
        assertEquals(listOf("hola", "quiero un personaje"), ProductoraChatStore(ctx).list("u1").map { it.text })
        assertTrue(store.list("u2").isEmpty())
        assertTrue(store.list("u1").first().fromMe2)
        assertFalse(store.list("u1").last().fromMe2)
        store.clear("u1")
        assertTrue(store.list("u1").isEmpty())
    }

    @Test
    fun mailBody_summarizesThreadAndGreetingMentionsService() {
        val body = ProductoraChatStore.cuerpoMail(listOf(
            ProductoraMensaje("assistant", "¡Hola!"),
            ProductoraMensaje("user", "Quiero un spot de 30 s"),
            ProductoraMensaje("assistant", "Presupuesto orientativo: $480.000")
        ))
        assertTrue(body.contains("Yo: Quiero un spot de 30 s"))
        assertTrue(body.contains("ME2: Presupuesto orientativo"))
        assertEquals("Pedido Productora de Video - ME2", ProductoraChatStore.ASUNTO_MAIL)
        assertEquals("slobodianiuk.e.d@gmail.com", ProductoraChatStore.EMAIL_PRODUCTORA)
        for (t in listOf("Productora de Video", "equipo humano", "assets", "spots publicitarios", "presupuesto")) {
            assertTrue(t, ProductoraChatStore.SALUDO_INICIAL.contains(t))
        }
        assertTrue(ProductoraChatStore.mensajeOffline().contains("slobodianiuk.e.d@gmail.com"))
        val prohibido = Regex("kyo" + "shi|" + "com" + "fy", RegexOption.IGNORE_CASE)
        assertFalse(prohibido.containsMatchIn(ProductoraChatStore.SALUDO_INICIAL))
        assertFalse(prohibido.containsMatchIn(ProductoraChatStore.mensajeOffline()))
        assertFalse(prohibido.containsMatchIn(body))
        assertFalse(ProductoraChatStore.SALUDO_INICIAL.contains("Contame la idea y te Yo"))
        assertEquals(1, Regex("presupuesto orientativo").findAll(ProductoraChatStore.SALUDO_INICIAL).count())
        val layout = java.io.File("src/main/res/layout/activity_productora_video.xml").takeIf { it.exists() }
            ?: java.io.File("app/src/main/res/layout/activity_productora_video.xml")
        val xml = layout.readText()
        assertFalse(prohibido.containsMatchIn(xml))
        assertFalse(xml.contains("✉"))
        assertTrue(xml.contains("@drawable/ic_mail"))
        assertTrue(xml.contains("@drawable/bg_coral_pill"))
        val projects = java.io.File("src/main/res/layout/activity_projects.xml").takeIf { it.exists() }
            ?: java.io.File("app/src/main/res/layout/activity_projects.xml")
        assertFalse(prohibido.containsMatchIn(projects.readText()))
    }

    @Test
    fun storedOldGreeting_isReplacedByCleanGreeting() {
        val store = ProductoraChatStore(ctx)
        store.clear("viejo")
        val viejo = "¡Hola! Soy ME2. Te cuento que existe la Productora de Video de " + "KYO" + "SHI" +
            " Producciones. Contame la idea y te Yo te explico el servicio."
        store.append("viejo", "assistant", viejo)
        store.append("viejo", "assistant", "Podemos animar personajes con " + "Com" + "fyUI.")
        val hilo = ProductoraChatStore(ctx).list("viejo")
        assertEquals(ProductoraChatStore.SALUDO_INICIAL, hilo[0].text)
        assertEquals("Podemos animar personajes.", hilo[1].text)
        store.clear("viejo")
    }

    @Test
    fun projectsButton_opensDedicatedProductoraScreenNotMainChat() {
        val activity = Robolectric.buildActivity(ProjectsActivity::class.java).setup().get()
        val button = activity.findViewById<android.view.View>(R.id.productoraVideoButton)
        assertNotNull(button)
        button.performClick()
        val next: Intent? = shadowOf(activity).nextStartedActivity
        assertNotNull(next)
        assertEquals(ProductoraVideoActivity::class.java.name, next!!.component?.className)
    }

    @Test
    fun bitacoraButton_sitsBelowProyectosAndOpensProductoraScreen() {
        val xml = java.io.File("src/main/res/layout/activity_main.xml").takeIf { it.exists() }
            ?: java.io.File("app/src/main/res/layout/activity_main.xml")
        val text = xml.readText()
        val proyectos = text.indexOf("@+id/projectsButton")
        val productora = text.indexOf("@+id/bitacoraProductoraButton")
        val galeria = text.indexOf("@+id/generatedGalleryButton")
        assertTrue(proyectos in 0 until productora)
        assertTrue(productora < galeria)
        assertTrue(text.contains("PRODUCTORA DE VIDEO  ›"))
        val kt = java.io.File("src/main/java/com/me2/android/MainActivity.kt").takeIf { it.exists() }
            ?: java.io.File("app/src/main/java/com/me2/android/MainActivity.kt")
        assertTrue(kt.readText().contains("bitacoraProductoraButton.setOnClickListener"))
        assertTrue(kt.readText().contains("com.me2.android.projects.ProductoraVideoActivity::class.java"))
    }

    @Test
    fun productoraScreen_greetsOnFirstOpenAndMailButtonPrefillsProducerEmail() {
        val storage = com.me2.android.data.SessionStorage(ctx)
        storage.saveUserCommit(UserSession.demoPreview())
        val uid = storage.loadUser()!!.id
        ProductoraChatStore(ctx).clear(uid)
        val activity = Robolectric.buildActivity(ProductoraVideoActivity::class.java).setup().get()
        val thread = ProductoraChatStore(ctx).list(uid)
        assertEquals(1, thread.size)
        assertEquals(ProductoraChatStore.SALUDO_INICIAL, thread.first().text)
        activity.findViewById<android.view.View>(R.id.productoraMailButton).performClick()
        val mail = shadowOf(activity).nextStartedActivity
        assertNotNull(mail)
        assertEquals(Intent.ACTION_SENDTO, mail!!.action)
        assertEquals("mailto", mail.data?.scheme)
        assertTrue(mail.data.toString().contains("slobodianiuk.e.d%40gmail.com") || mail.data.toString().contains("slobodianiuk.e.d@gmail.com"))
        assertEquals("Pedido Productora de Video - ME2", mail.getStringExtra(Intent.EXTRA_SUBJECT))
    }
}
