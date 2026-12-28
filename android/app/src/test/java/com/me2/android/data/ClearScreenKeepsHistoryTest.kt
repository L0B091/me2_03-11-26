package com.me2.android.data

import android.content.Context
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** "Limpiar pantalla" (escoba) solo oculta los mensajes en pantalla: el historial y el contexto para /chat siguen. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class ClearScreenKeepsHistoryTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Test fun limpiarPantallaConservaHistorialYContextoParaLaIA() {
        val user = "u-limpiar"
        val store = LocalMemoryStore(context)
        store.appendUserMessage(user, "me llamo Emanuel")
        store.appendAssistantMessage(user, "Hola Emanuel")
        store.appendUserMessage(user, "recordá que mi perro se llama Toby")
        store.appendAssistantMessage(user, "Anotado")

        store.clearConversationDisplay(user)

        val memory = LocalMemoryStore(context).load(user)
        assertEquals(
            listOf("me llamo Emanuel", "Hola Emanuel", "recordá que mi perro se llama Toby", "Anotado"),
            memory.conversation.map { it.text }
        )
        // Todo queda oculto en pantalla...
        assertTrue(memory.conversation.all { it.timestamp <= memory.hiddenConversationThrough })
        // ...pero el contexto reciente que viaja a /chat sigue completo.
        assertEquals(4, memory.recentForBackend().size)
        assertTrue(memory.toBackendContext().getJSONArray("recentConversation").length() == 4)
        // El respaldo cifrado del chat principal también conserva la conversación.
        assertEquals(4, MainChatStore(context).load(user)?.conversation?.size)

        // Los mensajes nuevos después de limpiar se ven y se suman al historial.
        store.appendUserMessage(user, "¿cómo se llama mi perro?")
        val after = LocalMemoryStore(context).load(user)
        assertEquals(5, after.conversation.size)
        assertEquals(1, after.conversation.count { it.timestamp > after.hiddenConversationThrough })
        assertEquals(5, after.recentForBackend().size)
    }

    @Test fun borrarUnMensajeSoloBorraEse() {
        val user = "u-limpiar-uno"
        val store = LocalMemoryStore(context)
        store.appendUserMessage(user, "uno")
        store.appendUserMessage(user, "dos")
        store.clearConversationDisplay(user)
        val ts = store.load(user).conversation.first().timestamp
        store.deleteConversationMessage(user, ts)
        assertEquals(listOf("dos"), LocalMemoryStore(context).load(user).conversation.map { it.text })
    }
}
