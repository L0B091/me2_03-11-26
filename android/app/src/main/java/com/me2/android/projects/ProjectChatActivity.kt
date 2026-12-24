package com.me2.android.projects

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.recyclerview.widget.LinearLayoutManager
import com.me2.android.data.ChatMessage
import com.me2.android.data.LocalMemoryStore
import com.me2.android.data.SessionStorage
import com.me2.android.data.UserSession
import com.me2.android.databinding.ActivityProjectChatBinding
import com.me2.android.media.AvatarCueMapper
import com.me2.android.media.MediaCategoria
import com.me2.android.media.MediaLibrary
import com.me2.android.media.MediaPermisos
import com.me2.android.media.MediaRequest
import com.me2.android.media.MediaResource
import com.me2.android.media.MediaSelector
import com.me2.android.media.OfflineAvatarPool
import com.me2.android.net.Me2BackendClient
import com.me2.android.ui.ChatAdapter
import org.json.JSONObject
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Chat propio de un proyecto: mismo avatar (contenedor + clips elegidos por el orquestador vía /chat) y mismo flujo
 * de respuesta que el chat principal, con historial y contexto propios del proyecto (guardados en el teléfono).
 */
class ProjectChatActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_ID = "project_id"
        /** Igual que MainActivity: reproductor apagado mientras Emanuel rehace la galería con ComfyUI. */
        private const val ENABLE_VIDEO_PLAYER = false
    }

    private lateinit var binding: ActivityProjectChatBinding
    private lateinit var store: ProjectStore
    private lateinit var session: UserSession
    private lateinit var projectId: String
    private val backend = Me2BackendClient()
    private val adapter = ChatAdapter()
    private val messages = mutableListOf<ChatMessage>()
    private var player: ExoPlayer? = null
    private var lastClipId: String? = null
    private val library by lazy { MediaLibrary(this) }
    @Volatile private var githubCache: Pair<String, JSONObject?>? = null
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityProjectChatBinding.inflate(layoutInflater)
        setContentView(binding.root)
        val s = SessionStorage(this).loadUser()
        projectId = intent.getStringExtra(EXTRA_ID).orEmpty()
        if (s == null || !s.accesoPremium || projectId.isBlank()) { finish(); return }
        session = s
        store = ProjectStore(this)
        binding.projectChatRecyclerView.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        binding.projectChatRecyclerView.adapter = adapter
        binding.projectBack.setOnClickListener { finish() }
        binding.projectEdit.setOnClickListener { editarNotas() }
        binding.projectFiles.setOnClickListener {
            val repo = store.get(session.id, projectId)?.repo.orEmpty()
            if (repo.isBlank()) return@setOnClickListener
            if (!GitHubAccount.conectado(this)) {
                android.widget.Toast.makeText(this, "Conectá tu GitHub en Proyectos para ver los archivos.", android.widget.Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            startActivity(android.content.Intent(this, ProjectFilesActivity::class.java).putExtra(ProjectFilesActivity.EXTRA_REPO, repo))
        }
        binding.projectSendButton.setOnClickListener { enviar() }
        binding.projectMessageInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) { enviar(); true } else false
        }
        setupAvatar()
    }

    override fun onResume() {
        super.onResume()
        if (!::store.isInitialized) return
        val p = store.get(session.id, projectId) ?: run { finish(); return }
        binding.projectTitle.text = p.nombre
        binding.projectSubtitle.text = listOfNotNull(p.repo.takeIf { it.isNotBlank() }, p.descripcion.takeIf { it.isNotBlank() })
            .joinToString(" · ").ifBlank { "Chat del proyecto" }
        binding.projectFiles.visibility = if (p.repo.isNotBlank()) View.VISIBLE else View.GONE
        if (!busy) {
            messages.clear()
            p.historial.forEach { messages += ChatMessage(if (it.role == "user") it.text.uppercase(Locale.getDefault()) else it.text, it.role != "user") }
            adapter.submitList(messages.toList())
        }
    }

    override fun onDestroy() {
        runCatching { binding.projectPlayerView.player = null }
        player?.release(); player = null
        super.onDestroy()
    }

    // ---------------- avatar (mismo contenedor que el chat principal) ----------------

    @androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
    private fun setupAvatar() {
        if (!ENABLE_VIDEO_PLAYER) {
            binding.projectPlayerView.visibility = View.GONE
            return
        }
        player = ExoPlayer.Builder(this).build().also { p ->
            binding.projectPlayerView.player = p
            binding.projectPlayerView.setShutterBackgroundColor(Color.TRANSPARENT)
            p.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) reposo() }
            })
        }
        reposo()
    }

    private fun permisos() = MediaPermisos(premium = session.accesoPremium, adulto = false)

    private fun play(r: MediaResource?, loop: Boolean) {
        val p = player ?: return
        r ?: return
        lastClipId = r.id
        p.setMediaItem(MediaItem.fromUri(library.uri(r)))
        p.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        p.prepare(); p.playWhenReady = true
    }

    private fun reposo() {
        if (player == null) return
        val pool = OfflineAvatarPool.reposo(library.recursos(), permisos(), backend.isOnline(this))
        play(MediaSelector.elegir(pool, lastClipId), loop = false)
    }

    private fun pedir(req: MediaRequest) {
        if (player == null) return
        play(MediaSelector.select(library.recursos(), req, permisos(), lastClipId)?.recurso, loop = false)
    }

    // ---------------- chat ----------------

    private fun ocultarTeclado() {
        val input = binding.projectMessageInput
        input.clearFocus()
        (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(input.windowToken, 0)
    }

    private fun enviar() {
        if (busy) return
        val texto = binding.projectMessageInput.text?.toString()?.trim().orEmpty()
        if (texto.isEmpty()) return
        ocultarTeclado()
        binding.projectMessageInput.text?.clear()
        store.appendMessage(session.id, projectId, "user", texto)
        messages += ChatMessage(texto.uppercase(Locale.getDefault()), false)
        adapter.submitList(messages.toList())
        binding.projectChatRecyclerView.scrollToPosition(messages.size - 1)
        if (!backend.isConfigured() || !backend.isOnline(this)) {
            responder("Sin conexión con ME2 ahora. Tu mensaje quedó guardado en este proyecto.", null)
            return
        }
        busy = true
        binding.projectSendButton.isEnabled = false
        pedir(MediaRequest(MediaCategoria.CONVERSACION, "PENSANDO"))
        val proyecto = store.get(session.id, projectId) ?: return
        // El historial que se manda es el previo a este mensaje (el mensaje actual va aparte).
        val previo = proyecto.copy(historial = proyecto.historial.dropLast(1))
        thread(name = "me2-project-chat") {
            val gh = if (previo.repo.isNotBlank() && GitHubAccount.conectado(this)) {
                val base = githubCache?.takeIf { it.first == previo.repo }?.second
                    ?: runCatching { GitHubAccount.datosRepo(this, previo.repo) }.getOrNull().also { githubCache = previo.repo to it }
                // Si el usuario menciona archivos del repo, se leen del teléfono y van en el contexto (sin token).
                val contenidos = runCatching { contenidosMencionados(previo, base, texto) }.getOrDefault(org.json.JSONArray())
                if (contenidos.length() > 0) JSONObject((base ?: JSONObject()).toString()).put("contenidos", contenidos) else base
            } else null
            val memoria = LocalMemoryStore(this).load(session.id)
            val r = runCatching { backend.sendChat(session, memoria, texto, proyecto = ProjectStore.backendJson(previo, gh)) }
            runOnUiThread {
                busy = false
                binding.projectSendButton.isEnabled = true
                r.onSuccess { res -> responder(res.reply, res) }.onFailure {
                    responder("No pude responder ahora. Probá de nuevo en un momento.", null)
                }
            }
        }
    }

    /** Rutas de archivos mencionadas en el mensaje (o en los últimos turnos) que se leen del repositorio. */
    private fun contenidosMencionados(p: Me2Project, base: JSONObject?, texto: String): org.json.JSONArray {
        val out = org.json.JSONArray()
        val contexto = (p.historial.takeLast(4).joinToString(" ") { it.text } + " " + texto)
        val raiz = base?.optJSONArray("archivos")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList()
        val candidatos = LinkedHashSet<String>()
        Regex("""[\w.\-]+(?:/[\w.\-]+)+|(?<![\w/])[\w\-]+\.[A-Za-z][\w]{0,7}""").findAll(texto).forEach { candidatos += it.value.trim('.', '/') }
        // Nombres de la raíz mencionados sin extensión (p. ej. «README», «gradlew»).
        raiz.forEach { n -> if (n.isNotBlank() && Regex("(?<![\\w/])" + Regex.escape(n) + "(?![\\w/])").containsMatchIn(texto)) candidatos += n }
        if (candidatos.isEmpty() && Regex("(?i)\\b(ese|este|el) archivo\\b").containsMatchIn(texto)) {
            Regex("""[\w.\-]+(?:/[\w.\-]+)+|(?<![\w/])[\w\-]+\.[A-Za-z][\w]{0,7}""").findAll(contexto).forEach { candidatos += it.value.trim('.', '/') }
        }
        for (c in candidatos) {
            if (out.length() >= 3) break
            if (c.startsWith("http") || c.contains("..")) continue
            val ruta = if (c.contains('/')) c else (raiz.firstOrNull { it.equals(c, true) } ?: c)
            val a = runCatching { GitHubAccount.leerArchivoRepo(this, p.repo, ruta) }.getOrNull() ?: continue
            val t = a.texto ?: continue
            out.put(JSONObject().put("ruta", a.ruta).put("contenido", t.take(8000)))
        }
        return out
    }

    data class Propuesta(val ruta: String, val mensaje: String, val contenido: String)

    private fun extraerPropuesta(reply: String): Pair<String, Propuesta?> {
        val m = Regex("""<<<ME2_ARCHIVO\s+ruta="([^"]+)"(?:\s+mensaje="([^"]*)")?\s*>>>\r?\n?([\s\S]*?)\r?\n?<<<FIN_ME2_ARCHIVO>>>""").find(reply)
            ?: return reply to null
        val visible = (reply.removeRange(m.range)).trim()
        return visible to Propuesta(m.groupValues[1].trim().trim('/'), m.groupValues[2].trim(), m.groupValues[3])
    }

    /** Cambio propuesto por el modelo: se muestra y solo se guarda en GitHub si el usuario confirma. */
    private fun mostrarPropuesta(pr: Propuesta) {
        val repo = store.get(session.id, projectId)?.repo.orEmpty()
        if (repo.isBlank() || pr.ruta.isBlank() || pr.ruta.contains("..")) return
        val vista = android.widget.TextView(this).apply {
            text = pr.contenido
            typeface = android.graphics.Typeface.MONOSPACE
            textSize = 11f
            setTextIsSelectable(true)
            val pad = (12 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        AlertDialog.Builder(this)
            .setTitle("Cambio propuesto: " + pr.ruta)
            .setMessage("Repositorio " + repo + ". Se guarda en GitHub solo si confirmás.")
            .setView(android.widget.ScrollView(this).apply { addView(vista) })
            .setNegativeButton("Descartar", null)
            .setPositiveButton("Confirmar y guardar") { _, _ -> confirmarPropuesta(repo, pr) }
            .show()
    }

    private fun confirmarPropuesta(repo: String, pr: Propuesta) {
        if (!GitHubAccount.conectado(this)) {
            responderLocal("No se guardó: conectá tu GitHub en Proyectos.")
            return
        }
        thread(name = "me2-repo-propuesta") {
            val r = runCatching {
                val sha = GitHubAccount.shaArchivo(this, repo, pr.ruta)
                GitHubAccount.guardarArchivo(this, repo, pr.ruta, pr.contenido, pr.mensaje.ifBlank { "Actualizar " + pr.ruta + " desde ME2" }, sha)
                sha == null
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                r.onSuccess { creado -> responderLocal((if (creado) "Creé " else "Guardé ") + "«" + pr.ruta + "» en GitHub (" + repo + ").") }
                    .onFailure { responderLocal("No pude guardar «" + pr.ruta + "» en GitHub. " + GitHubAccount.mensajeError(it)) }
            }
        }
    }

    private fun responderLocal(texto: String) {
        store.appendMessage(session.id, projectId, "assistant", texto)
        messages += ChatMessage(texto, true)
        adapter.submitList(messages.toList())
        binding.projectChatRecyclerView.scrollToPosition(messages.size - 1)
    }

    private fun responder(textoOriginal: String, res: com.me2.android.net.BackendChatResult?) {
        val (texto, propuesta) = extraerPropuesta(textoOriginal)
        val textoVisible = texto.ifBlank { if (propuesta != null) "Te propongo este cambio en «" + propuesta.ruta + "». Revisalo y confirmá si lo guardo en GitHub." else texto }
        store.appendMessage(session.id, projectId, "assistant", textoVisible)
        messages += ChatMessage(textoVisible, true)
        adapter.submitList(messages.toList())
        binding.projectChatRecyclerView.scrollToPosition(messages.size - 1)
        val cue = res?.audiovisual?.let { AvatarCueMapper.fromCue(it) }
        if (cue != null) pedir(cue) else reposo()
        propuesta?.let { mostrarPropuesta(it) }
    }

    private fun editarNotas() {
        val p = store.get(session.id, projectId) ?: return
        val pad = (16 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
        val desc = EditText(this).apply { hint = "Descripción"; setText(p.descripcion); box.addView(this) }
        val notas = EditText(this).apply { hint = "Notas del proyecto"; setText(p.notas); minLines = 3; box.addView(this) }
        AlertDialog.Builder(this).setTitle(p.nombre).setView(box).setNegativeButton("Cancelar", null)
            .setPositiveButton("Guardar") { _, _ ->
                store.update(session.id, p.copy(descripcion = desc.text.toString().trim().take(1000), notas = notas.text.toString().trim().take(2000)))
                onResume()
            }.show()
    }

    private val reachabilityListener: (Boolean) -> Unit = { ok ->
        if (!isDestroyed) binding.offlineBanner.visibility = if (ok) android.view.View.GONE else android.view.View.VISIBLE
    }

    override fun onStart() {
        super.onStart()
        com.me2.android.net.BackendReachability.addListener(reachabilityListener)
        com.me2.android.net.BackendReachability.start(this)
    }

    override fun onStop() {
        com.me2.android.net.BackendReachability.removeListener(reachabilityListener)
        super.onStop()
    }
}
