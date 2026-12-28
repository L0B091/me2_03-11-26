package com.me2.android.projects

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import com.me2.android.data.ChatMessage
import com.me2.android.data.SessionStorage
import com.me2.android.data.UserSession
import com.me2.android.databinding.ActivityProductoraVideoBinding
import com.me2.android.net.Me2BackendClient
import com.me2.android.ui.ChatAdapter
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Proyectos → PRODUCTORA DE VIDEO (equipo de producción de ME2).
 * Chat privado con ME2, con su propio hilo guardado en el teléfono: no toca el chat principal ni los de proyectos.
 * ME2 explica el servicio y ayuda a ordenar el pedido; desde acá se contacta por mail a la productora, donde un humano evalúa y pasa el presupuesto.
 */
class ProductoraVideoActivity : AppCompatActivity() {
    private lateinit var binding: ActivityProductoraVideoBinding
    private lateinit var session: UserSession
    private lateinit var store: ProductoraChatStore
    private val backend = Me2BackendClient()
    private val adapter = ChatAdapter()
    private val messages = mutableListOf<ChatMessage>()
    @Volatile private var busy = false
    private var emailProductora = ProductoraChatStore.EMAIL_PRODUCTORA

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityProductoraVideoBinding.inflate(layoutInflater)
        setContentView(binding.root)
        val s = SessionStorage(this).loadUser()
        if (s == null) { finish(); return }
        session = s
        store = ProductoraChatStore(this)
        binding.productoraChatRecyclerView.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        binding.productoraChatRecyclerView.adapter = adapter
        binding.productoraBack.setOnClickListener { finish() }
        binding.productoraMailButton.setOnClickListener { contactarPorMail() }
        binding.productoraNueva.setOnClickListener { confirmarNueva() }
        binding.productoraSendButton.setOnClickListener { enviar() }
        binding.productoraMessageInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) { enviar(); true } else false
        }
        if (store.list(session.id).isEmpty()) store.append(session.id, "assistant", ProductoraChatStore.SALUDO_INICIAL)
        render()
    }

    private fun render() {
        messages.clear()
        store.list(session.id).forEach { m ->
            messages += ChatMessage(if (m.fromMe2) m.text else m.text.uppercase(Locale.getDefault()), m.fromMe2)
        }
        adapter.submitList(messages.toList())
        if (messages.isNotEmpty()) binding.productoraChatRecyclerView.scrollToPosition(messages.size - 1)
    }

    private fun ocultarTeclado() {
        val input = binding.productoraMessageInput
        input.clearFocus()
        (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(input.windowToken, 0)
    }

    private fun enviar() {
        if (busy) return
        val texto = binding.productoraMessageInput.text?.toString()?.trim().orEmpty()
        if (texto.isEmpty()) return
        ocultarTeclado()
        binding.productoraMessageInput.text?.clear()
        val previos = store.list(session.id)
        store.append(session.id, "user", texto)
        render()
        val sinRed = !backend.isConfigured() || !backend.isOnline(this) ||
            com.me2.android.net.BackendReachability.reachable == false
        if (sinRed) {
            responderLocal(ProductoraChatStore.mensajeOffline(emailProductora))
            return
        }
        busy = true
        binding.productoraSendButton.isEnabled = false
        binding.productoraPensando.visibility = View.VISIBLE
        val historial = JSONArray()
        previos.takeLast(20).forEach { historial.put(JSONObject().put("role", it.role).put("text", it.text)) }
        val uid = session.id
        thread(name = "me2-productora") {
            val r = runCatching { backend.sendProductoraChat(session, texto, historial) }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                busy = false
                binding.productoraSendButton.isEnabled = true
                binding.productoraPensando.visibility = View.GONE
                val res = r.getOrNull()
                if (res != null && res.respuesta.isNotBlank()) {
                    res.email?.takeIf { it.contains("@") }?.let { emailProductora = it }
                    val limpia = ProductoraChatStore.limpiarMontos(ProductoraChatStore.limpiarMenciones(res.respuesta))
                    if (limpia.isBlank()) {
                        responderLocal(ProductoraChatStore.mensajeOffline(emailProductora))
                    } else {
                        store.append(uid, "assistant", limpia)
                        render()
                    }
                } else {
                    responderLocal(ProductoraChatStore.mensajeOffline(emailProductora))
                }
            }
        }
    }

    private fun responderLocal(texto: String) {
        store.append(session.id, "assistant", texto)
        render()
    }

    private fun contactarPorMail() {
        val intent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("mailto:" + Uri.encode(emailProductora))
            putExtra(Intent.EXTRA_EMAIL, arrayOf(emailProductora))
            putExtra(Intent.EXTRA_SUBJECT, ProductoraChatStore.ASUNTO_MAIL)
            putExtra(Intent.EXTRA_TEXT, ProductoraChatStore.cuerpoMail(store.list(session.id)))
        }
        runCatching { startActivity(intent) }.onFailure {
            Toast.makeText(this, "No encontré una app de correo. Escribí a " + emailProductora, Toast.LENGTH_LONG).show()
        }
    }

    private fun confirmarNueva() {
        AlertDialog.Builder(this)
            .setTitle("Nueva consulta")
            .setMessage("¿Empezar una consulta nueva? Se borra el chat privado de la Productora de Video de este teléfono.")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Empezar") { _, _ ->
                store.clear(session.id)
                store.append(session.id, "assistant", ProductoraChatStore.SALUDO_INICIAL)
                render()
            }
            .show()
    }
}
