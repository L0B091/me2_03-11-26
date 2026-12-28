package com.me2.android.data

import android.content.Context
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** Borrar mensajes puntuales, persistir la cita de respuesta y borrar imágenes de la galería. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class ChatMessageActionsTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Test fun citaDeRespuestaSobreviveAlRecargar() {
        val user = "u-cita"
        LocalMemoryStore(context).appendUserMessage(user, "hola")
        LocalMemoryStore(context).appendAssistantMessage(user, "¿En qué te ayudo?")
        LocalMemoryStore(context).appendUserMessage(user, "más detalle", quotedAuthor = "ME2", quotedText = "¿En qué te ayudo?")
        val conv = LocalMemoryStore(context).load(user).conversation
        val last = conv.last()
        assertEquals("ME2", last.quotedAuthor)
        assertEquals("¿En qué te ayudo?", last.quotedText)
        assertEquals("[En respuesta a \"ME2: ¿En qué te ayudo?\"]\nmás detalle", last.withQuotePrefix().text)
        // El respaldo cifrado del chat principal conserva la cita también.
        val backup = MainChatStore(context).load(user)
        assertNotNull(backup)
        assertEquals("¿En qué te ayudo?", backup!!.conversation.last().quotedText)
    }

    @Test fun borrarMensajePuntualNoReviveDesdeElRespaldo() {
        val user = "u-borrar"
        val store = LocalMemoryStore(context)
        store.appendUserMessage(user, "uno")
        store.appendAssistantMessage(user, "dos")
        store.appendUserMessage(user, "tres")
        val conv = store.load(user).conversation
        assertEquals(3, conv.size)
        // Borra uno del medio.
        assertEquals("dos", store.deleteConversationMessage(user, conv[1].timestamp)?.text)
        assertEquals(listOf("uno", "tres"), LocalMemoryStore(context).load(user).conversation.map { it.text })
        // Borra el último: el respaldo no debe revivirlo.
        val lastTs = store.load(user).conversation.last().timestamp
        assertEquals("tres", store.deleteConversationMessage(user, lastTs)?.text)
        assertEquals(listOf("uno"), LocalMemoryStore(context).load(user).conversation.map { it.text })
        // Borra todo.
        val firstTs = store.load(user).conversation.first().timestamp
        store.deleteConversationMessage(user, firstTs)
        assertTrue(LocalMemoryStore(context).load(user).conversation.isEmpty())
        assertNull(store.deleteConversationMessage(user, firstTs))
    }

    @Test fun borrarImagenDeLaGaleriaQuitaEntradaYArchivo() {
        val user = "u-galeria"
        val dir = ChatImageHelper.imagesDir(context).apply { mkdirs() }
        val file = File(dir, "galeria_test.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val store = GeneratedGalleryStore(context)
        val entry = store.add(user, file.absolutePath, "un gato")
        assertEquals(1, store.list(user).size)
        store.delete(user, entry.id)
        assertTrue(GeneratedGalleryStore(context).list(user).isEmpty())
        assertFalse(file.exists())
    }

    @Test fun borrarImagenDeLaGaleriaConservaArchivoSiElChatLaUsa() {
        val user = "u-galeria-chat"
        val dir = ChatImageHelper.imagesDir(context).apply { mkdirs() }
        val file = File(dir, "galeria_chat_test.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        LocalMemoryStore(context).appendAssistantMessage(user, "", imagePath = file.absolutePath)
        val store = GeneratedGalleryStore(context)
        val entry = store.add(user, file.absolutePath, "un perro")
        assertTrue(LocalMemoryStore(context).conversationUsesImage(user, file.absolutePath))
        store.delete(user, entry.id, keepFile = true)
        assertTrue(store.list(user).isEmpty())
        assertTrue(file.exists())
    }
}
