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
import androidx.recyclerview.widget.LinearLayoutManager
import com.me2.android.data.ChatMessage
import com.me2.android.data.LocalMemoryStore
import com.me2.android.data.SessionStorage
import com.me2.android.data.UserSession
import com.me2.android.databinding.ActivityProjectChatBinding
import com.me2.android.net.Me2BackendClient
import com.me2.android.ui.ChatAdapter
import org.json.JSONObject
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Chat propio de un proyecto con el equipo de 4 agentes de ME2:
 *  - El usuario chatea ÚNICAMENTE con el Agente Orquestador.
 *  - Backend, Frontend y Publicidad solo interactúan con el Orquestador y se animan en vivo mientras trabajan.
 *  - Mientras responde, muestra tarjeta viva tipo Grok («Pensando…») + miniaturas de búsquedas web y GitHub.
 *  - Al terminar, guarda reporteAgentePrincipal para que el agente principal de ME2 informe al usuario.
 */
class ProjectChatActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_ID = "project_id"
    }

    private lateinit var binding: ActivityProjectChatBinding
    private lateinit var store: ProjectStore
    private lateinit var reportsStore: ProjectReportsStore
    private lateinit var session: UserSession
    private lateinit var projectId: String
    private val backend = Me2BackendClient()
    private val adapter = ChatAdapter()
    private val messages = mutableListOf<ChatMessage>()
    @Volatile private var githubCache: Pair<String, JSONObject?>? = null
    @Volatile private var busy = false
    @Volatile private var pollingActive = false
    private var lastTeamState: Map<String, AgentStatusInfo> = emptyMap()
    private var lastDelegations: List<AgentDelegation> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityProjectChatBinding.inflate(layoutInflater)
        setContentView(binding.root)
        val s = SessionStorage(this).loadUser()
        projectId = intent.getStringExtra(EXTRA_ID).orEmpty()
        if (s == null || !s.accesoPremium || projectId.isBlank()) { finish(); return }
        session = s
        store = ProjectStore(this)
        reportsStore = ProjectReportsStore(this)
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
        setupAgentsPanel()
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
        pollingActive = false
        super.onDestroy()
    }

    // ---------------- equipo de 4 agentes ----------------

    private fun setupAgentsPanel() {
        binding.orquestadorAvatar.configure(AgentAvatarView.Role.ORQUESTADOR, AgentAvatarView.State.IDLE)
        binding.backendAvatar.configure(AgentAvatarView.Role.BACKEND, AgentAvatarView.State.IDLE)
        binding.frontendAvatar.configure(AgentAvatarView.Role.FRONTEND, AgentAvatarView.State.IDLE)
        binding.publicidadAvatar.configure(AgentAvatarView.Role.PUBLICIDAD, AgentAvatarView.State.IDLE)

        binding.cardBackend.setOnClickListener { mostrarInfoEspecialista(AgentAvatarView.Role.BACKEND) }
        binding.cardFrontend.setOnClickListener { mostrarInfoEspecialista(AgentAvatarView.Role.FRONTEND) }
        binding.cardPublicidad.setOnClickListener { mostrarInfoEspecialista(AgentAvatarView.Role.PUBLICIDAD) }
    }

    /** Ficha de solo lectura para los 3 especialistas: nunca habilita chat directo con el usuario. */
    private fun mostrarInfoEspecialista(role: AgentAvatarView.Role) {
        val status = lastTeamState[role.key]
        val ultima = lastDelegations.lastOrNull { it.agente.equals(role.key, ignoreCase = true) }
        val detalle = buildString {
            append(role.description)
            append("\n\nEstado actual: ")
            append(status?.etiquetaCorta() ?: "En espera")
            if (!status?.tarea.isNullOrBlank()) {
                append("\nActividad: ").append(status?.tarea)
            }
            if (ultima != null) {
                append("\n\nÚltima entrega al Orquestador:\n")
                append(ultima.resultado.take(320))
                if (ultima.watchdogReintentos > 0) {
                    append("\n(Reactivado por el Watchdog del Orquestador: ${ultima.watchdogReintentos} vez)")
                }
            }
            append("\n\nSolo interactúa con el Agente Orquestador (no tiene chat directo con el usuario).")
        }
        AlertDialog.Builder(this)
            .setTitle(role.displayName)
            .setMessage(detalle)
            .setPositiveButton("Entendido", null)
            .show()
    }

    private fun renderTeamState(stateMap: Map<String, AgentStatusInfo>) {
        lastTeamState = stateMap
        val orq = stateMap["orquestador"] ?: AgentStatusInfo()
        val back = stateMap["backend"] ?: AgentStatusInfo()
        val front = stateMap["frontend"] ?: AgentStatusInfo()
        val pub = stateMap["publicidad"] ?: AgentStatusInfo()

        binding.orquestadorAvatar.setWorking(orq.isWorking())
        binding.backendAvatar.setWorking(back.isWorking())
        binding.frontendAvatar.setWorking(front.isWorking())
        binding.publicidadAvatar.setWorking(pub.isWorking())

        binding.orquestadorStatus.text = orq.tarea.ifBlank {
            if (orq.isWorking()) "Coordinando equipo…" else "Listo · Coordina a Backend, Frontend y Publicidad"
        }
        applySpecialistPill(binding.backendStatus, back, AgentAvatarView.Role.BACKEND.primaryColor)
        applySpecialistPill(binding.frontendStatus, front, AgentAvatarView.Role.FRONTEND.primaryColor)
        applySpecialistPill(binding.publicidadStatus, pub, AgentAvatarView.Role.PUBLICIDAD.primaryColor)
    }

    private fun applySpecialistPill(view: android.widget.TextView, info: AgentStatusInfo, activeColor: Int) {
        view.text = info.etiquetaCorta()
        view.setTextColor(
            when (info.estado) {
                "trabajando", "reintentado" -> activeColor
                "listo" -> Color.parseColor("#9AAEAC")
                else -> Color.parseColor("#5A6768")
            }
        )
    }

    private fun renderLiveThinking(traza: List<AgentTraceStep>, activeFallback: String = "Orquestador analizando el proyecto…") {
        binding.projectThinkingCard.visibility = View.VISIBLE
        val ultimo = traza.lastOrNull()
        binding.projectThinkingTitle.text = when {
            ultimo == null -> "PENSANDO…"
            ultimo.tipo == "web" -> "NAVEGANDO EN INTERNET…"
            ultimo.tipo == "github" -> "TRABAJANDO EN GITHUB…"
            ultimo.tipo == "watchdog" -> "WATCHDOG REACTIVANDO AGENTE…"
            ultimo.tipo == "delegacion" -> "EQUIPO EN EJECUCIÓN…"
            else -> "PENSANDO…"
        }
        binding.projectThinkingDetail.text = ultimo?.let {
            listOf(it.titulo, it.detalle).filter { s -> s.isNotBlank() }.joinToString(" · ")
        }?.ifBlank { activeFallback } ?: activeFallback

        val miniSteps = traza.filter { it.tipo == "web" || it.tipo == "github" || it.tipo == "watchdog" || it.tipo == "delegacion" }
        if (miniSteps.isNotEmpty()) {
            binding.projectThinkingMiniScroll.visibility = View.VISIBLE
            TraceViewHelper.populateMiniCards(this, binding.projectThinkingMiniStrip, miniSteps, compact = true)
        } else {
            binding.projectThinkingMiniScroll.visibility = View.GONE
            binding.projectThinkingMiniStrip.removeAllViews()
        }
    }

    private fun hideLiveThinking() {
        binding.projectThinkingCard.visibility = View.GONE
        binding.projectThinkingMiniScroll.visibility = View.GONE
        binding.projectThinkingMiniStrip.removeAllViews()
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
            responder("Sin conexión con ME2 ahora. Tu mensaje quedó guardado en este proyecto.", emptyList(), emptyList(), null)
            return
        }
        busy = true
        pollingActive = true
        binding.projectSendButton.isEnabled = false
        renderTeamState(mapOf("orquestador" to AgentStatusInfo("trabajando", "Analizando pedido…")))
        renderLiveThinking(emptyList(), "Enviando pedido al Agente Orquestador…")

        val proyecto = store.get(session.id, projectId) ?: return
        val previo = proyecto.copy(historial = proyecto.historial.dropLast(1))
        val ghToken = if (previo.repo.isNotBlank() && GitHubAccount.conectado(this)) GitHubAccount.token(this) else null

        thread(name = "me2-project-team") {
            val gh = if (previo.repo.isNotBlank() && GitHubAccount.conectado(this)) {
                val base = githubCache?.takeIf { it.first == previo.repo }?.second
                    ?: runCatching { GitHubAccount.datosRepo(this, previo.repo) }.getOrNull().also { githubCache = previo.repo to it }
                val contenidos = runCatching { contenidosMencionados(previo, base, texto) }.getOrDefault(org.json.JSONArray())
                if (contenidos.length() > 0) JSONObject((base ?: JSONObject()).toString()).put("contenidos", contenidos) else base
            } else null
            val projectJson = ProjectStore.backendJson(previo, gh)

            // 1. Intenta el flujo asíncrono con polling en vivo (/proyectos/equipo/iniciar + /estado/:jobId)
            val jobInit = runCatching { backend.startProjectTeamJob(session, texto, projectJson, githubToken = ghToken, autoCommit = false) }
            if (jobInit.isSuccess && jobInit.getOrNull()?.jobId?.isNotBlank() == true) {
                val startSnap = jobInit.getOrThrow()
                runOnUiThread {
                    if (!isDestroyed) {
                        renderTeamState(startSnap.equipoEstado)
                        renderLiveThinking(startSnap.traza)
                    }
                }
                var finalSnap: ProjectTeamJobStatus? = null
                val deadline = System.currentTimeMillis() + 180_000L
                while (pollingActive && System.currentTimeMillis() < deadline) {
                    try { Thread.sleep(700L) } catch (_: InterruptedException) { break }
                    val poll = runCatching { backend.pollProjectTeamJob(session, startSnap.jobId) }.getOrNull() ?: continue
                    runOnUiThread {
                        if (!isDestroyed) {
                            renderTeamState(poll.equipoEstado)
                            renderLiveThinking(poll.traza)
                        }
                    }
                    if (poll.estado == "listo" || poll.estado == "error") {
                        finalSnap = poll
                        break
                    }
                }
                runOnUiThread {
                    busy = false
                    pollingActive = false
                    binding.projectSendButton.isEnabled = true
                    hideLiveThinking()
                    if (isDestroyed) return@runOnUiThread
                    val snap = finalSnap
                    if (snap != null && snap.estado == "listo" && !snap.reply.isNullOrBlank()) {
                        lastDelegations = snap.delegaciones
                        renderTeamState(snap.equipoEstado)
                        responder(snap.reply, snap.traza, snap.cambiosRepo, snap.reporteAgentePrincipal)
                    } else {
                        renderTeamState(emptyMap())
                        responder("No pude completar la respuesta del equipo ahora. Probá de nuevo en un momento.", snap?.traza.orEmpty(), emptyList(), null)
                    }
                }
                return@thread
            }

            // 2. Fallback compatible a /chat si el servidor aún no expone el endpoint de polling
            val memoria = LocalMemoryStore(this).load(session.id)
            val r = runCatching { backend.sendChat(session, memoria, texto, proyecto = projectJson) }
            runOnUiThread {
                busy = false
                pollingActive = false
                binding.projectSendButton.isEnabled = true
                hideLiveThinking()
                if (isDestroyed) return@runOnUiThread
                r.onSuccess { res ->
                    lastDelegations = res.delegaciones
                    renderTeamState(res.equipoEstado)
                    responder(res.reply, res.traza, res.cambiosRepo, res.reporteAgentePrincipal)
                }.onFailure {
                    renderTeamState(emptyMap())
                    responder("No pude responder ahora. Probá de nuevo en un momento.", emptyList(), emptyList(), null)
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

    private fun responder(
        textoOriginal: String,
        traza: List<AgentTraceStep>,
        cambiosRepo: List<RepoChangeProposal>,
        reportePrincipal: String?
    ) {
        val (texto, propuestaTexto) = extraerPropuesta(textoOriginal)
        val textoVisible = texto.ifBlank {
            if (propuestaTexto != null) "Te propongo este cambio en «" + propuestaTexto.ruta + "». Revisalo y confirmá si lo guardo en GitHub."
            else texto
        }
        store.appendMessage(session.id, projectId, "assistant", textoVisible)
        messages += ChatMessage(textoVisible, true, trace = traza)
        adapter.submitList(messages.toList())
        binding.projectChatRecyclerView.scrollToPosition(messages.size - 1)

        // Guardar reporte del Orquestador para el agente principal de ME2
        val proyectoActual = store.get(session.id, projectId)
        if (!reportePrincipal.isNullOrBlank() && proyectoActual != null) {
            reportsStore.addReport(session.id, proyectoActual.id, proyectoActual.nombre, reportePrincipal)
        }

        // Mostrar confirmación de cambios propuestos en GitHub (priorizando cambiosRepo estructurados)
        val pendientes = cambiosRepo.filter { !it.autoCommitAplicado }
        if (pendientes.isNotEmpty()) {
            val primero = pendientes.first()
            mostrarPropuesta(Propuesta(primero.ruta, primero.mensaje, primero.contenido))
        } else {
            propuestaTexto?.let { mostrarPropuesta(it) }
        }
    }

    private fun editarNotas() {
        val p = store.get(session.id, projectId) ?: return
        val pad = (16 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
        val desc = EditText(this).apply { hint = "Descripción"; setText(p.descripcion) }
        val notas = EditText(this).apply { hint = "Notas e instrucciones del proyecto"; setText(p.notas); minLines = 3 }
        box.addView(desc); box.addView(notas)
        AlertDialog.Builder(this).setTitle(p.nombre).setView(box).setNegativeButton("Cancelar", null)
            .setPositiveButton("Guardar") { _, _ ->
                store.update(session.id, p.copy(descripcion = desc.text.toString().trim(), notas = notas.text.toString().trim()))
                onResume()
            }.show()
    }
}
