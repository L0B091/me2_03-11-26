package com.me2.android.data

import android.content.Context
import com.me2.android.ui.MessageReactions
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Reacciones del usuario sobre mensajes de ME2: poner, cambiar, quitar y persistir. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class MessageReactionPersistenceTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Test fun alternarQuitaLaMismaYCambiaPorOtra() {
        assertEquals(listOf("❤️", "👍", "😂", "😮", "🔥", "😢"), MessageReactions.RAPIDAS)
        assertEquals("❤️", MessageReactions.alternar(null, "❤️"))
        assertNull(MessageReactions.alternar("❤️", "❤️"))
        assertNull(MessageReactions.alternar("❤", "❤️"))
        assertEquals("🔥", MessageReactions.alternar("❤️", "🔥"))
        assertEquals("👍", MessageReactions.alternar("👍", "🙏"))
        assertEquals("😂", MessageReactions.validar("😂"))
        assertNull(MessageReactions.validar("🙏"))
    }

    @Test fun reaccionSobreMensajeDeMe2SePersisteAlRecargar() {
        val user = "u-reaccion-me2"
        val store = LocalMemoryStore(context)
        store.appendUserMessage(user, "hola")
        store.appendAssistantMessage(user, "¡Hola! ¿Cómo estás?")
        val ts = store.load(user).conversation.last { it.role != "user" }.timestamp
        assertTrue(ts > 0L)

        store.setReactionOnMessage(user, ts, "❤️")
        assertEquals("❤️", LocalMemoryStore(context).load(user).conversation.last { it.role != "user" }.reaction)
        // El mensaje del usuario no se toca.
        assertNull(LocalMemoryStore(context).load(user).conversation.first { it.role == "user" }.reaction)

        store.setReactionOnMessage(user, ts, "🔥")
        assertEquals("🔥", LocalMemoryStore(context).load(user).conversation.last { it.role != "user" }.reaction)

        store.setReactionOnMessage(user, ts, null)
        assertNull(LocalMemoryStore(context).load(user).conversation.last { it.role != "user" }.reaction)
    }

    @Test fun noAplicaSobreMensajesDelUsuarioNiTimestampsInvalidos() {
        val user = "u-reaccion-user"
        val store = LocalMemoryStore(context)
        store.appendUserMessage(user, "gracias!")
        val tsUser = store.load(user).conversation.last().timestamp
        store.setReactionOnMessage(user, tsUser, "👍")
        assertNull(store.load(user).conversation.last().reaction)
        store.setReactionOnMessage(user, 0L, "👍")
        assertNull(store.load(user).conversation.last().reaction)
    }
}
