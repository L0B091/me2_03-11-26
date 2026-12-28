package com.me2.android.projects

import android.net.Uri
import com.me2.android.notifications.Me2Notifier

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Chat propio de un proyecto con el equipo de 4 agentes de ME2:
 *  - El usuario chatea ÚNICAMENTE con el Agente Orquestador.
 *  - Backend, Frontend y Publicidad solo interactúan con el Orquestador y se animan en vivo mientras trabajan.
 *  - Mientras responde, muestra tarjeta viva tipo Grok («Pensando…») + miniaturas de Web, GitHub, Hostinger, Redes y APIs.
 *  - Vista previa real antes de confirmar (mockup social para Meta/X y WebView HTML sandboxed para cambios web).
 *  - Historial cifrado con Deshacer por proyecto (GitHub revert/delete y Meta/X delete).
 */
class ProjectChatActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_ID = "project_id"
    }

    private lateinit var binding: ActivityProjectChatBinding
    private lateinit var store: ProjectStore
    private lateinit var reportsStore: ProjectReportsStore
    private lateinit var connectorsStore: ConnectorsStore
    private lateinit var historyStore: ProjectHistoryStore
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
    @Volatile private var isForeground = false
    @Volatile private var buildMonitorActive = false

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
        connectorsStore = ConnectorsStore(this)
        historyStore = ProjectHistoryStore(this)
        binding.projectChatRecyclerView.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        binding.projectChatRecyclerView.adapter = adapter
        binding.projectBack.setOnClickListener { finish() }
        binding.projectEdit.setOnClickListener { editarNotas() }
        binding.projectConnectors.setOnClickListener { startActivity(Intent(this, ConnectorsActivity::class.java)) }
        binding.projectHistory.setOnClickListener { mostrarHistorial() }
        binding.projectDownloads.setOnClickListener {
            val repo = store.get(session.id, projectId)?.repo.orEmpty()
            startActivity(Intent(this, DownloadsActivity::class.java).putExtra(DownloadsActivity.EXTRA_REPO, repo))
        }
        binding.projectBuild.setOnClickListener { mostrarCompilar() }
        binding.projectBranch.setOnClickListener { mostrarDialogoRamas() }
        binding.projectFiles.setOnClickListener {
            val pNow = store.get(session.id, projectId)
            val repo = pNow?.repo.orEmpty()
            if (repo.isBlank()) return@setOnClickListener
            if (!GitHubAccount.conectado(this)) {
                Toast.makeText(this, "Conectá tu GitHub en Proyectos para ver los archivos.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            startActivity(
                Intent(this, ProjectFilesActivity::class.java)
                    .putExtra(ProjectFilesActivity.EXTRA_REPO, repo)
                    .putExtra(ProjectFilesActivity.EXTRA_RAMA, pNow?.rama.orEmpty())
                    .putExtra(ProjectFilesActivity.EXTRA_PROJECT_ID, projectId)
            )
        }
        binding.projectSendButton.setOnClickListener { enviar() }
        binding.projectMessageInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) { enviar(); true } else false
        }
        setupAgentsPanel()
    }

    override fun onResume() {
        super.onResume()
        isForeground = true
        if (!::store.isInitialized) return
        val p = store.get(session.id, projectId) ?: run { finish(); return }
        binding.projectTitle.text = p.nombre
        binding.projectSubtitle.text = listOfNotNull(p.repo.takeIf { it.isNotBlank() }, p.descripcion.takeIf { it.isNotBlank() })
            .joinToString(" · ").ifBlank { "Chat del proyecto" }
        binding.projectFiles.visibility = if (p.repo.isNotBlank()) View.VISIBLE else View.GONE
        binding.projectBuild.visibility = if (p.repo.isNotBlank()) View.VISIBLE else View.GONE
        binding.projectBranch.visibility = if (p.repo.isNotBlank()) View.VISIBLE else View.GONE
        binding.projectBranch.text = "RAMA: " + p.rama.ifBlank { "principal" } + " · cambiar / PR ›"
        if (!busy) {
            messages.clear()
            p.historial.forEach { messages += ChatMessage(if (it.role == "user") it.text.uppercase(Locale.getDefault()) else it.text, it.role != "user") }
            adapter.submitList(messages.toList())
        }
    }

    override fun onPause() {
        isForeground = false
        super.onPause()
    }

    override fun onDestroy() {
        pollingActive = false
        buildMonitorActive = false
        super.onDestroy()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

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

    private fun applySpecialistPill(view: TextView, info: AgentStatusInfo, activeColor: Int) {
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
        binding.projectThinkingTitle.text = when (ultimo?.tipo) {
            "web" -> "NAVEGANDO EN INTERNET…"
            "github" -> "TRABAJANDO EN GITHUB…"
            "hostinger" -> "CONSULTANDO HOSTINGER…"
            "redes" -> "TRABAJANDO EN REDES…"
            "api" -> "CONSULTANDO API EXTERNA…"
            "watchdog" -> "WATCHDOG REACTIVANDO AGENTE…"
            "delegacion" -> "EQUIPO EN EJECUCIÓN…"
            else -> "PENSANDO…"
        }
        binding.projectThinkingDetail.text = ultimo?.let {
            listOf(it.titulo, it.detalle).filter { s -> s.isNotBlank() }.joinToString(" · ")
        }?.ifBlank { activeFallback } ?: activeFallback

        val miniSteps = traza.filter {
            it.tipo in setOf("web", "github", "hostinger", "redes", "api", "watchdog", "delegacion")
        }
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
        enviarTexto(texto)
    }

    private fun enviarTexto(texto: String) {
        if (busy || texto.isBlank()) return
        Me2Notifier.requestPermissionIfNeeded(this)
        val jobStartedAt = System.currentTimeMillis()
        store.appendMessage(session.id, projectId, "user", texto)
        messages += ChatMessage(texto.uppercase(Locale.getDefault()), false)
        adapter.submitList(messages.toList())
        binding.projectChatRecyclerView.scrollToPosition(messages.size - 1)
        if (!backend.isConfigured() || !backend.isOnline(this)) {
            responder("Sin conexión con ME2 ahora. Tu mensaje quedó guardado en este proyecto.", emptyList(), emptyList(), emptyList(), null)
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
        val conectoresJson = connectorsStore.toBackendJson(previo.enabledConnectors)

        thread(name = "me2-project-team") {
            val gh = if (previo.repo.isNotBlank() && GitHubAccount.conectado(this)) {
                val base = githubCache?.takeIf { it.first == previo.repo }?.second
                    ?: runCatching { GitHubAccount.datosRepo(this, previo.repo) }.getOrNull().also { githubCache = previo.repo to it }
                val contenidos = runCatching { contenidosMencionados(previo, base, texto) }.getOrDefault(org.json.JSONArray())
                if (contenidos.length() > 0) JSONObject((base ?: JSONObject()).toString()).put("contenidos", contenidos) else base
            } else null
            val projectJson = ProjectStore.backendJson(previo, gh).apply {
                if (conectoresJson != null) put("conectores", conectoresJson)
            }

            // 1. Flujo asíncrono con polling en vivo
            val jobInit = runCatching {
                backend.startProjectTeamJob(
                    session = session,
                    message = texto,
                    proyecto = projectJson,
                    githubToken = ghToken,
                    autoCommit = false,
                    conectores = conectoresJson
                )
            }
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
                val okReply = finalSnap != null && finalSnap.estado == "listo" && !finalSnap.reply.isNullOrBlank()
                val elapsedMs = System.currentTimeMillis() - jobStartedAt
                if (!isForeground || elapsedMs >= 10_000L && !isForeground) {
                    Me2Notifier.notifyTeamFinished(applicationContext, projectId, previo.nombre, okReply)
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
                        responder(snap.reply, snap.traza, snap.cambiosRepo, snap.accionesExternas, snap.reporteAgentePrincipal)
                    } else {
                        renderTeamState(emptyMap())
                        responder("No pude completar la respuesta del equipo ahora. Probá de nuevo en un momento.", snap?.traza.orEmpty(), emptyList(), emptyList(), null)
                    }
                }
                return@thread
            }

            // 2. Fallback compatible a /chat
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
                    responder(res.reply, res.traza, res.cambiosRepo, res.accionesExternas, res.reporteAgentePrincipal)
                }.onFailure {
                    renderTeamState(emptyMap())
                    responder("No pude responder ahora. Probá de nuevo en un momento.", emptyList(), emptyList(), emptyList(), null)
                }
            }
        }
    }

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
            val a = runCatching { GitHubAccount.leerArchivoRepo(this, p.repo, ruta, p.rama) }.getOrNull() ?: continue
            val t = a.texto ?: continue
            out.put(JSONObject().put("ruta", a.ruta).put("contenido", t.take(8000)))
        }
        return out
    }

    // ---------------- Vista previa real: GitHub + HTML WebView sandboxed ----------------

    data class Propuesta(val ruta: String, val mensaje: String, val contenido: String, val agente: String = "backend")

    private fun extraerPropuesta(reply: String): Pair<String, Propuesta?> {
        val m = Regex("""<<<ME2_ARCHIVO\s+ruta="([^"]+)"(?:\s+mensaje="([^"]*)")?\s*>>>\r?\n?([\s\S]*?)\r?\n?<<<FIN_ME2_ARCHIVO>>>""").find(reply)
            ?: return reply to null
        val visible = (reply.removeRange(m.range)).trim()
        return visible to Propuesta(m.groupValues[1].trim().trim('/'), m.groupValues[2].trim(), m.groupValues[3])
    }

    private fun esHtmlPreviewable(ruta: String, contenido: String): Boolean {
        val low = ruta.lowercase(Locale.getDefault())
        if (low.endsWith(".html") || low.endsWith(".htm")) return true
        val head = contenido.take(400).lowercase(Locale.getDefault())
        return head.contains("<!doctype html") || head.contains("<html")
    }

    private fun abrirVistaPreviaHtml(titulo: String, htmlContent: String) {
        val webView = WebView(this).apply {
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.javaScriptEnabled = true
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(420))
            loadDataWithBaseURL("https://preview.local/", htmlContent, "text/html", "UTF-8", null)
        }
        AlertDialog.Builder(this)
            .setTitle("Vista previa: " + titulo)
            .setView(webView)
            .setPositiveButton("Cerrar") { _, _ -> webView.destroy() }
            .setOnDismissListener { runCatching { webView.destroy() } }
            .show()
    }

    private fun mostrarPropuesta(pr: Propuesta) {
        val repo = store.get(session.id, projectId)?.repo.orEmpty()
        if (repo.isBlank() || pr.ruta.isBlank() || pr.ruta.contains("..")) return
        val vista = TextView(this).apply {
            text = pr.contenido
            typeface = android.graphics.Typeface.MONOSPACE
            textSize = 11f
            setTextIsSelectable(true)
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        val b = AlertDialog.Builder(this)
            .setTitle("Cambio propuesto: " + pr.ruta)
            .setMessage("Repositorio " + repo + ". Se guarda en GitHub solo si confirmás.")
            .setView(ScrollView(this).apply { addView(vista) })
            .setNegativeButton("Descartar", null)
            .setPositiveButton("Confirmar y guardar") { _, _ -> confirmarPropuesta(repo, pr) }

        if (esHtmlPreviewable(pr.ruta, pr.contenido)) {
            b.setNeutralButton("Vista previa", null)
            val dlg = b.create()
            dlg.setOnShowListener {
                dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                    abrirVistaPreviaHtml(pr.ruta, pr.contenido)
                }
            }
            dlg.show()
        } else {
            b.show()
        }
    }

    private fun confirmarPropuesta(repo: String, pr: Propuesta) {
        if (!GitHubAccount.conectado(this)) {
            responderLocal("No se guardó: conectá tu GitHub en Proyectos.")
            return
        }
        val ramaActiva = store.get(session.id, projectId)?.rama.orEmpty()
        thread(name = "me2-repo-propuesta") {
            val r = runCatching {
                val previo = runCatching { GitHubAccount.leerArchivoRepo(this, repo, pr.ruta, ramaActiva) }.getOrNull()
                val sha = previo?.sha
                val msg = pr.mensaje.ifBlank { "Actualizar " + pr.ruta + " desde ME2" }
                GitHubAccount.guardarArchivo(this, repo, pr.ruta, pr.contenido, msg, sha, ramaActiva)
                Triple(sha == null, previo?.texto, msg)
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                r.onSuccess { (creado, prevContent, msg) ->
                    historyStore.add(
                        session.id,
                        ProjectHistoryEntry(
                            projectId = projectId,
                            agente = pr.agente,
                            servicio = "github",
                            titulo = (if (creado) "Creó " else "Editó ") + pr.ruta,
                            detalle = msg,
                            repo = repo,
                            rama = ramaActiva,
                            path = pr.ruta,
                            previousContent = prevContent,
                            existedBefore = !creado,
                            undoable = true
                        )
                    )
                    val ramaTxt = if (ramaActiva.isNotBlank()) " · rama $ramaActiva" else ""
                    responderLocal((if (creado) "Creé " else "Guardé ") + "«" + pr.ruta + "» en GitHub (" + repo + ramaTxt + ").")
                }.onFailure {
                    responderLocal("No pude guardar «" + pr.ruta + "» en GitHub. " + GitHubAccount.mensajeError(it))
                }
            }
        }
    }

    // ---------------- Vista previa real: Acciones Externas (Mockup Social + Conectores) ----------------

    private fun resaltarHashtags(texto: String, color: Int): SpannableString {
        val sp = SpannableString(texto)
        Regex("""#\w+""").findAll(texto).forEach { m ->
            sp.setSpan(ForegroundColorSpan(color), m.range.first, m.range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sp
    }

    private fun mostrarAccionExterna(accion: ExternalActionProposal) {
        val isMeta = accion.tipoAccion == "meta_publicar"
        val isX = accion.tipoAccion == "x_publicar"
        val bodyText = accion.payload.optString("message").ifBlank {
            accion.payload.optString("text").ifBlank { accion.payload.optString("texto") }
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(6))
        }

        if (isMeta || isX) {
            // Mockup de publicación en redes sociales
            val accent = if (isMeta) Color.parseColor("#1877F2") else Color.parseColor("#1D9BF0")
            val cardBg = GradientDrawable().apply {
                setColor(if (isX) Color.parseColor("#0D1117") else Color.parseColor("#111A24"))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), accent)
            }
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = cardBg
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }
            val header = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val badge = TextView(this).apply {
                text = if (isMeta) "f / IG" else "𝕏"
                textSize = 12f
                setTextColor(Color.WHITE)
                setPadding(dp(8), dp(3), dp(8), dp(3))
                background = GradientDrawable().apply { setColor(accent); cornerRadius = dp(6).toFloat() }
            }
            val accountCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), 0, 0, 0)
            }
            val cfg = connectorsStore.load()
            val targetName = if (isMeta) {
                if (cfg.metaPageId.isNotBlank()) "Página Meta · ID ${cfg.metaPageId}" else "Meta (Facebook / Instagram)"
            } else {
                "Cuenta conectada en X"
            }
            accountCol.addView(TextView(this).apply {
                text = targetName
                textSize = 12.5f
                setTextColor(Color.WHITE)
            })
            accountCol.addView(TextView(this).apply {
                text = "Ahora · Borrador (sin publicar)"
                textSize = 10f
                setTextColor(Color.parseColor("#9AAEAC"))
            })
            header.addView(badge); header.addView(accountCol)
            card.addView(header)

            card.addView(TextView(this).apply {
                text = resaltarHashtags(bodyText.ifBlank { accion.resumen }, accent)
                textSize = 13.5f
                setTextColor(Color.parseColor("#F4FFFE"))
                setPadding(0, dp(10), 0, dp(4))
            })
            root.addView(card)

            AlertDialog.Builder(this)
                .setTitle("Vista previa de publicación")
                .setView(ScrollView(this).apply { addView(root) })
                .setNegativeButton("Descartar", null)
                .setPositiveButton("Confirmar y publicar") { _, _ -> ejecutarAccionConfirmada(accion) }
                .show()
        } else {
            // Vista previa limpia para Hostinger / Cloudflare / API personalizada
            val detail = buildString {
                append("Servicio: ").append(accion.servicio)
                append("\nAcción: ").append(accion.resumen)
                append("\nMétodo: ").append(accion.metodo)
                if (accion.ruta.isNotBlank()) append(" ").append(accion.ruta)
                if (accion.payload.length() > 0) append("\n\nDatos:\n").append(accion.payload.toString(2))
            }
            root.addView(TextView(this).apply {
                text = detail
                textSize = 12f
                typeface = android.graphics.Typeface.MONOSPACE
            })
            AlertDialog.Builder(this)
                .setTitle("Confirmar acción externa")
                .setView(ScrollView(this).apply { addView(root) })
                .setNegativeButton("Descartar", null)
                .setPositiveButton("Confirmar y ejecutar") { _, _ -> ejecutarAccionConfirmada(accion) }
                .show()
        }
    }

    private fun ejecutarAccionConfirmada(accion: ExternalActionProposal) {
        val proyecto = store.get(session.id, projectId)
        val conectoresJson = connectorsStore.toBackendJson(proyecto?.enabledConnectors ?: emptyList())
        Toast.makeText(this, "Ejecutando en ${accion.servicio}…", Toast.LENGTH_SHORT).show()
        thread(name = "me2-ext-exec") {
            val res = runCatching { backend.executeExternalAction(session, accion, conectoresJson) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                res.onSuccess { exec ->
                    if (exec.ok) {
                        val srv = when (accion.tipoAccion) {
                            "meta_publicar" -> "meta"
                            "x_publicar" -> "x"
                            "hostinger_escribir" -> "hostinger"
                            "cloudflare_escribir" -> "cloudflare"
                            else -> "api"
                        }
                        val undoable = (srv == "meta" || srv == "x") && exec.externalId.isNotBlank()
                        historyStore.add(
                            session.id,
                            ProjectHistoryEntry(
                                projectId = projectId,
                                agente = accion.agente,
                                servicio = srv,
                                titulo = "${accion.servicio}: ${accion.resumen}",
                                detalle = exec.detalle,
                                externalId = exec.externalId,
                                undoable = undoable
                            )
                        )
                        responderLocal("Listo (${accion.servicio}): ${exec.detalle}")
                    } else {
                        responderLocal("No se pudo ejecutar en ${accion.servicio}: ${exec.detalle}")
                    }
                }.onFailure { err ->
                    responderLocal("Error ejecutando en ${accion.servicio}: ${err.message ?: "sin conexión"}")
                }
            }
        }
    }

    // ---------------- Historial con Deshacer ----------------

    private fun mostrarHistorial() {
        val entries = historyStore.list(session.id, projectId)
        if (entries.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Historial del proyecto")
                .setMessage("Todavía no hay acciones confirmadas en este proyecto. Acá vas a ver commits de GitHub y acciones de Conectores, con opción de Deshacer cuando sea reversible.")
                .setPositiveButton("OK", null)
                .show()
            return
        }

        val fmt = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault())
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }
        lateinit var dialogRef: AlertDialog

        for (e in entries.take(25)) {
            val itemBg = GradientDrawable().apply {
                setColor(Color.parseColor("#0B1719"))
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), Color.parseColor("#1D2C2E"))
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = itemBg
                setPadding(dp(10), dp(8), dp(10), dp(8))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(8)
                }
            }
            val meta = "${fmt.format(Date(e.ts))} · ${e.servicio.uppercase(Locale.getDefault())} · ${e.agente}" +
                if (e.undone) " · DESHECHO" else ""
            row.addView(TextView(this).apply {
                text = meta
                textSize = 10f
                setTextColor(if (e.undone) Color.parseColor("#5A6768") else Color.parseColor("#2AE6D4"))
            })
            row.addView(TextView(this).apply {
                text = e.titulo
                textSize = 12.5f
                setTextColor(Color.parseColor("#F4FFFE"))
                setPadding(0, dp(2), 0, 0)
            })
            if (e.detalle.isNotBlank()) {
                row.addView(TextView(this).apply {
                    text = e.detalle
                    textSize = 11f
                    setTextColor(Color.parseColor("#9AAEAC"))
                    setPadding(0, dp(2), 0, 0)
                })
            }
            if (e.undoable && !e.undone) {
                row.addView(TextView(this).apply {
                    text = "DESHACER"
                    textSize = 10.5f
                    setTextColor(Color.parseColor("#FF6C74"))
                    setPadding(0, dp(6), dp(8), dp(2))
                    setOnClickListener {
                        AlertDialog.Builder(this@ProjectChatActivity)
                            .setTitle("¿Deshacer esta acción?")
                            .setMessage(e.titulo)
                            .setNegativeButton("Cancelar", null)
                            .setPositiveButton("Sí, deshacer") { _, _ ->
                                dialogRef.dismiss()
                                ejecutarDeshacer(e)
                            }
                            .show()
                    }
                })
            }
            box.addView(row)
        }

        dialogRef = AlertDialog.Builder(this)
            .setTitle("Historial del proyecto (${entries.size})")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Cerrar", null)
            .create()
        dialogRef.show()
    }

    private fun ejecutarDeshacer(entry: ProjectHistoryEntry) {
        if (entry.servicio == "github") {
            if (!GitHubAccount.conectado(this)) {
                Toast.makeText(this, "Conectá tu GitHub para deshacer este cambio.", Toast.LENGTH_LONG).show()
                return
            }
            Toast.makeText(this, "Revirtiendo ${entry.path} en GitHub…", Toast.LENGTH_SHORT).show()
            val ramaRevert = entry.rama.ifBlank { store.get(session.id, projectId)?.rama.orEmpty() }
            thread(name = "me2-undo-gh") {
                val r = runCatching {
                    val freshSha = GitHubAccount.shaArchivo(this, entry.repo, entry.path, ramaRevert)
                        ?: throw IllegalStateException("El archivo ya no existe en GitHub.")
                    if (entry.existedBefore && entry.previousContent != null) {
                        GitHubAccount.guardarArchivo(this, entry.repo, entry.path, entry.previousContent, "Revert: " + entry.path, freshSha, ramaRevert)
                        "Revertí «${entry.path}» a su versión anterior en GitHub" + (if (ramaRevert.isNotBlank()) " (rama $ramaRevert)." else ".")
                    } else {
                        GitHubAccount.eliminarArchivo(this, entry.repo, entry.path, "Revert: eliminar " + entry.path, freshSha, ramaRevert)
                        "Eliminé el archivo creado «${entry.path}» en GitHub" + (if (ramaRevert.isNotBlank()) " (rama $ramaRevert)." else ".")
                    }
                }
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    r.onSuccess { msg ->
                        historyStore.markUndone(session.id, projectId, entry.id)
                        responderLocal(msg)
                    }.onFailure { err ->
                        responderLocal("No pude deshacer en GitHub: " + GitHubAccount.mensajeError(err))
                    }
                }
            }
        } else if ((entry.servicio == "meta" || entry.servicio == "x") && entry.externalId.isNotBlank()) {
            val proyecto = store.get(session.id, projectId)
            val conectoresJson = connectorsStore.toBackendJson(proyecto?.enabledConnectors ?: emptyList())
            Toast.makeText(this, "Eliminando publicación en ${entry.servicio.uppercase()}…", Toast.LENGTH_SHORT).show()
            thread(name = "me2-undo-social") {
                val res = runCatching { backend.undoExternalAction(session, entry.servicio, entry.externalId, conectoresJson) }
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    res.onSuccess { u ->
                        if (u.ok) {
                            historyStore.markUndone(session.id, projectId, entry.id)
                            responderLocal("Deshecho (${entry.servicio.uppercase()}): ${u.detalle}")
                        } else {
                            responderLocal("No se pudo deshacer: ${u.detalle}")
                        }
                    }.onFailure { err ->
                        responderLocal("Error al deshacer: ${err.message ?: "sin conexión"}")
                    }
                }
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
        accionesExternas: List<ExternalActionProposal>,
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

        val proyectoActual = store.get(session.id, projectId)
        if (!reportePrincipal.isNullOrBlank() && proyectoActual != null) {
            reportsStore.addReport(session.id, proyectoActual.id, proyectoActual.nombre, reportePrincipal)
        }

        // 1. Cambios propuestos en GitHub (con Vista Previa HTML si corresponde)
        val pendientes = cambiosRepo.filter { !it.autoCommitAplicado }
        if (pendientes.isNotEmpty()) {
            val primero = pendientes.first()
            mostrarPropuesta(Propuesta(primero.ruta, primero.mensaje, primero.contenido, primero.agente))
        } else {
            propuestaTexto?.let { mostrarPropuesta(it) }
        }

        // 2. Acciones externas propuestas (mockup social / confirmación obligatoria)
        accionesExternas.firstOrNull()?.let { mostrarAccionExterna(it) }
    }

    // ---------------- GitHub Actions: Compilar + Auto-corrección ----------------


    private fun mostrarDialogoRamas() {
        val p = store.get(session.id, projectId) ?: return
        if (p.repo.isBlank()) return
        if (!GitHubAccount.conectado(this)) {
            Toast.makeText(this, "Conectá tu GitHub en Proyectos para gestionar ramas.", Toast.LENGTH_LONG).show()
            return
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(6))
        }
        val info = TextView(this).apply {
            text = "Repo: ${p.repo}\nRama activa: ${p.rama.ifBlank { "principal (default)" }}\nCargando ramas…"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 12f
        }
        box.addView(info)

        val listBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        box.addView(listBox)

        val nuevaIn = EditText(this).apply {
            hint = ProjectStore.suggestBranchName(p.nombre)
            setSingleLine(true)
        }
        box.addView(nuevaIn)

        var dlg: AlertDialog? = null
        val crearBtn = TextView(this).apply {
            text = "+ CREAR Y USAR RAMA NUEVA"
            textSize = 11f
            setTextColor(Color.parseColor("#0B1120"))
            setBackgroundColor(Color.parseColor("#38BDF8"))
            setPadding(dp(10), dp(8), dp(10), dp(8))
            gravity = android.view.Gravity.CENTER
            setOnClickListener {
                val nombre = ProjectStore.sanitizeBranchName(nuevaIn.text.toString().ifBlank { ProjectStore.suggestBranchName(p.nombre) })
                if (nombre.isBlank()) {
                    Toast.makeText(this@ProjectChatActivity, "Nombre de rama inválido.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                info.text = "Creando rama $nombre…"
                thread(name = "me2-new-branch") {
                    val res = GitHubAccount.crearRama(this@ProjectChatActivity, p.repo, nombre)
                    runOnUiThread {
                        if (isDestroyed) return@runOnUiThread
                        res.onSuccess { creada ->
                            val updated = p.copy(rama = creada)
                            store.update(session.id, updated)
                            binding.projectBranch.text = "RAMA: $creada · cambiar / PR ›"
                            Toast.makeText(this@ProjectChatActivity, "Rama activa: $creada", Toast.LENGTH_SHORT).show()
                            dlg?.dismiss()
                        }.onFailure {
                            info.text = "Error creando rama: " + GitHubAccount.mensajeError(it)
                        }
                    }
                }
            }
        }
        box.addView(crearBtn)

        var defaultBranch = "main"
        val prBtn = TextView(this).apply {
            text = "CREAR PULL REQUEST A MAIN"
            textSize = 11f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#1E293B"))
            setPadding(dp(10), dp(8), dp(10), dp(8))
            gravity = android.view.Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
            visibility = if (p.rama.isNotBlank()) View.VISIBLE else View.GONE
            setOnClickListener {
                val head = p.rama
                if (head.isBlank() || head == defaultBranch) {
                    Toast.makeText(this@ProjectChatActivity, "Ya estás en la rama principal ($defaultBranch).", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                AlertDialog.Builder(this@ProjectChatActivity)
                    .setTitle("Crear Pull Request")
                    .setMessage("¿Crear un Pull Request en ${p.repo} desde «$head» hacia «$defaultBranch»?")
                    .setNegativeButton("Cancelar", null)
                    .setPositiveButton("Crear PR") { _, _ ->
                        info.text = "Creando Pull Request…"
                        thread(name = "me2-create-pr") {
                            val prRes = GitHubAccount.crearPullRequest(
                                this@ProjectChatActivity,
                                p.repo,
                                head = head,
                                base = defaultBranch,
                                titulo = "ME2: ${p.nombre} ($head)",
                                cuerpo = "Cambios trabajados con el equipo de agentes de ME2 en la rama `$head`."
                            )
                            runOnUiThread {
                                if (isDestroyed) return@runOnUiThread
                                prRes.onSuccess { url ->
                                    dlg?.dismiss()
                                    responderLocal("Creé el Pull Request de «$head» a «$defaultBranch»: $url")
                                    AlertDialog.Builder(this@ProjectChatActivity)
                                        .setTitle("Pull Request creado")
                                        .setMessage(url)
                                        .setNegativeButton("Cerrar", null)
                                        .setPositiveButton("Abrir en GitHub") { _, _ ->
                                            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                                        }
                                        .show()
                                }.onFailure {
                                    info.text = "No pude crear el PR: " + GitHubAccount.mensajeError(it)
                                }
                            }
                        }
                    }
                    .show()
            }
        }
        box.addView(prBtn)

        dlg = AlertDialog.Builder(this)
            .setTitle("Ramas · ${p.repo}")
            .setView(ScrollView(this).apply { addView(box) })
            .setNegativeButton("Cerrar", null)
            .create()
        dlg.show()

        thread(name = "me2-list-branches") {
            val def = runCatching { GitHubAccount.ramaPorDefecto(this, p.repo) }.getOrDefault("main")
            val ramas = runCatching { GitHubAccount.listarRamas(this, p.repo) }.getOrDefault(emptyList())
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                defaultBranch = def
                prBtn.text = "CREAR PULL REQUEST A $defaultBranch"
                prBtn.visibility = if (p.rama.isNotBlank() && p.rama != defaultBranch) View.VISIBLE else View.GONE
                info.text = "Repo: ${p.repo}\nRama activa: ${p.rama.ifBlank { "$defaultBranch (principal)" }}"
                listBox.removeAllViews()
                if (ramas.isEmpty()) {
                    listBox.addView(TextView(this).apply {
                        text = "No se encontraron ramas remotas."
                        setTextColor(Color.parseColor("#94A3B8"))
                        textSize = 11.5f
                    })
                } else {
                    for (rName in ramas) {
                        val activa = (p.rama.isBlank() && rName == defaultBranch) || p.rama == rName
                        val row = TextView(this).apply {
                            text = (if (activa) "● " else "○ ") + rName + (if (rName == defaultBranch) " (principal)" else "")
                            setTextColor(if (activa) Color.parseColor("#38BDF8") else Color.WHITE)
                            textSize = 12.5f
                            setPadding(dp(8), dp(8), dp(8), dp(8))
                            setBackgroundColor(if (activa) Color.parseColor("#0F172A") else Color.TRANSPARENT)
                            setOnClickListener {
                                val nextRama = if (rName == defaultBranch) "" else rName
                                store.update(session.id, p.copy(rama = nextRama))
                                binding.projectBranch.text = "RAMA: " + nextRama.ifBlank { defaultBranch } + " · cambiar / PR ›"
                                Toast.makeText(this@ProjectChatActivity, "Rama activa: $rName", Toast.LENGTH_SHORT).show()
                                dlg?.dismiss()
                            }
                        }
                        listBox.addView(row)
                    }
                }
            }
        }
    }

    private fun mostrarCompilar() {
        val p = store.get(session.id, projectId) ?: return
        if (p.repo.isBlank()) {
            Toast.makeText(this, "Este proyecto no tiene repositorio de GitHub vinculado.", Toast.LENGTH_LONG).show()
            return
        }
        val token = GitHubAccount.token(this)
        if (token.isNullOrBlank()) {
            Toast.makeText(this, "Conectá tu GitHub en Proyectos para compilar con GitHub Actions.", Toast.LENGTH_LONG).show()
            return
        }
        Me2Notifier.requestPermissionIfNeeded(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        val statusLine = TextView(this).apply {
            text = "Consultando GitHub Actions en ${p.repo}…"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 11.5f
        }
        root.addView(statusLine)

        // Selector rápido de plantillas (.github/workflows/me2-build.yml)
        val tplTitle = TextView(this).apply {
            text = "CREAR WORKFLOW RÁPIDO (.github/workflows/me2-build.yml)"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 10f
            setPadding(0, dp(10), 0, dp(6))
        }
        root.addView(tplTitle)

        val tplRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        var dialogRef: AlertDialog? = null
        fun addTplButton(label: String, tipo: String) {
            val btn = TextView(this).apply {
                text = label
                textSize = 11f
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#1E293B"))
                setPadding(dp(10), dp(7), dp(10), dp(7))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(6)
                }
                gravity = android.view.Gravity.CENTER
                setOnClickListener {
                    statusLine.text = "Cargando plantilla $label…"
                    thread(name = "me2-actions-tpl") {
                        val tpl = backend.getActionsTemplate(session, tipo)
                        runOnUiThread {
                            if (isDestroyed) return@runOnUiThread
                            if (tpl.ok && tpl.yaml.isNotBlank()) {
                                dialogRef?.dismiss()
                                mostrarPropuesta(Propuesta(tpl.ruta, tpl.mensaje, tpl.yaml, "backend"))
                            } else {
                                statusLine.text = tpl.error ?: "No se pudo cargar la plantilla."
                            }
                        }
                    }
                }
            }
            tplRow.addView(btn)
        }
        addTplButton("Android APK", "android")
        addTplButton("Web / Node", "node")
        addTplButton("Python", "python")
        root.addView(tplRow)

        // Botones de acción: COMPILAR AHORA + ACTUALIZAR
        val actionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, dp(6))
        }
        val triggerBtn = TextView(this).apply {
            text = "COMPILAR AHORA"
            textSize = 11.5f
            setTextColor(Color.parseColor("#0B1120"))
            setBackgroundColor(Color.parseColor("#38BDF8"))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            gravity = android.view.Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f).apply { marginEnd = dp(8) }
            isEnabled = false
            alpha = 0.5f
        }
        val refreshBtn = TextView(this).apply {
            text = "ACTUALIZAR"
            textSize = 11f
            setTextColor(Color.parseColor("#38BDF8"))
            setBackgroundColor(Color.parseColor("#1E293B"))
            setPadding(dp(10), dp(8), dp(10), dp(8))
            gravity = android.view.Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        actionsRow.addView(triggerBtn)
        actionsRow.addView(refreshBtn)
        root.addView(actionsRow)

        val runsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, dp(4))
        }
        root.addView(runsContainer)

        val scroll = ScrollView(this).apply { addView(root) }
        val dlg = AlertDialog.Builder(this)
            .setTitle("COMPILAR · ${p.repo}")
            .setView(scroll)
            .setNegativeButton("Cerrar", null)
            .create()
        dialogRef = dlg

        var lastWorkflowId = ""
        var lastDefaultBranch = "main"
        var lastLatestRunId = 0L

        fun cargarRuns() {
            val ramaBuild = p.rama.ifBlank { lastDefaultBranch }
            statusLine.text = "Actualizando builds de ${p.repo} ($ramaBuild)…"
            thread(name = "me2-actions-runs") {
                val res = backend.listActionsRuns(session, token, p.repo, p.rama)
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    runsContainer.removeAllViews()
                    if (!res.ok) {
                        statusLine.text = res.error ?: "No se pudo consultar GitHub Actions."
                        return@runOnUiThread
                    }
                    lastDefaultBranch = res.defaultBranch
                    val preferred = res.workflows.firstOrNull { it.path.endsWith("me2-build.yml") } ?: res.workflows.firstOrNull()
                    lastWorkflowId = preferred?.id?.toString().orEmpty()
                    lastLatestRunId = res.runs.firstOrNull()?.id ?: 0L
                    triggerBtn.isEnabled = lastWorkflowId.isNotBlank()
                    triggerBtn.alpha = if (lastWorkflowId.isNotBlank()) 1f else 0.5f
                    statusLine.text = if (res.workflows.isEmpty()) {
                        "Todavía no hay workflows en este repo. Elegí una plantilla arriba para crear .github/workflows/me2-build.yml."
                    } else {
                        "${res.workflows.size} workflow(s) activo(s) · Rama: ${p.rama.ifBlank { res.defaultBranch }}"
                    }
                    if (res.runs.isEmpty()) {
                        runsContainer.addView(TextView(this).apply {
                            text = "Sin compilaciones recientes. Tocá COMPILAR AHORA para lanzar la primera."
                            setTextColor(Color.parseColor("#94A3B8"))
                            textSize = 11.5f
                            setPadding(0, dp(6), 0, dp(6))
                        })
                        return@runOnUiThread
                    }
                    for (run in res.runs) {
                        val card = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            setBackgroundColor(Color.parseColor("#0F172A"))
                            setPadding(dp(10), dp(8), dp(10), dp(8))
                            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                bottomMargin = dp(8)
                            }
                        }
                        val isRunning = run.status != "completed"
                        val isSuccess = !isRunning && run.conclusion == "success"
                        val isFailure = !isRunning && !isSuccess
                        val pillText = when {
                            isRunning -> "En curso"
                            isSuccess -> "Éxito"
                            else -> "Error"
                        }
                        val pillColor = when {
                            isRunning -> Color.parseColor("#F59E0B")
                            isSuccess -> Color.parseColor("#10B981")
                            else -> Color.parseColor("#EF4444")
                        }
                        val topRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                        val nameTv = TextView(this).apply {
                            text = "${run.name} #${run.runNumber}"
                            setTextColor(Color.WHITE)
                            textSize = 12f
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        }
                        val pillTv = TextView(this).apply {
                            text = pillText
                            setTextColor(Color.parseColor("#0B1120"))
                            setBackgroundColor(pillColor)
                            textSize = 10f
                            setPadding(dp(7), dp(2), dp(7), dp(2))
                        }
                        topRow.addView(nameTv); topRow.addView(pillTv)
                        card.addView(topRow)

                        val metaTv = TextView(this).apply {
                            text = "Rama: ${run.headBranch.ifBlank { res.defaultBranch }} · ${run.createdAt.take(16).replace("T", " ")}"
                            setTextColor(Color.parseColor("#94A3B8"))
                            textSize = 10.5f
                            setPadding(0, dp(3), 0, dp(4))
                        }
                        card.addView(metaTv)

                        if (isSuccess) {
                            card.setOnClickListener { mostrarArtefactosRun(p.repo, token, run) }
                            card.addView(TextView(this).apply {
                                text = "Tocá para ver artefactos / descargar APK ›"
                                setTextColor(Color.parseColor("#38BDF8"))
                                textSize = 10.5f
                            })
                        } else if (isFailure) {
                            val fixBtn = TextView(this).apply {
                                text = "AUTO-CORREGIR CON EL EQUIPO"
                                textSize = 11f
                                setTextColor(Color.WHITE)
                                setBackgroundColor(Color.parseColor("#DC2626"))
                                setPadding(dp(10), dp(7), dp(10), dp(7))
                                gravity = android.view.Gravity.CENTER
                                setOnClickListener {
                                    statusLine.text = "Leyendo logs del fallo #${run.runNumber}…"
                                    thread(name = "me2-actions-autofix") {
                                        val fallo = backend.getActionsFailureDetail(session, token, p.repo, run.id)
                                        runOnUiThread {
                                            if (isDestroyed) return@runOnUiThread
                                            if (!fallo.ok) {
                                                statusLine.text = fallo.error ?: "No se pudo leer el error del build."
                                                return@runOnUiThread
                                            }
                                            dlg.dismiss()
                                            val prompt = buildString {
                                                append("El build de GitHub Actions falló en ${p.repo} (run #${run.runNumber} - ${run.name}).\n")
                                                append("Diagnosticá el error con Backend/Frontend y proponé el commit de corrección.\n\n")
                                                append(fallo.resumen.take(3200))
                                            }
                                            enviarTexto(prompt)
                                        }
                                    }
                                }
                            }
                            card.addView(fixBtn)
                        } else {
                            card.setOnClickListener {
                                if (run.htmlUrl.isNotBlank()) runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(run.htmlUrl))) }
                            }
                        }
                        runsContainer.addView(card)
                    }
                }
            }
        }

        triggerBtn.setOnClickListener {
            if (lastWorkflowId.isBlank()) return@setOnClickListener
            val refDisparo = p.rama.ifBlank { lastDefaultBranch }
            statusLine.text = "Disparando compilación en $refDisparo…"
            triggerBtn.isEnabled = false
            thread(name = "me2-actions-trigger") {
                val res = backend.triggerActionsBuild(session, token, p.repo, lastWorkflowId, refDisparo)
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    triggerBtn.isEnabled = true
                    if (res.ok) {
                        Me2Notifier.notifyBuildStarted(applicationContext, projectId, p.nombre)
                        Toast.makeText(this, "Compilación iniciada en GitHub Actions. Te avisamos al terminar.", Toast.LENGTH_LONG).show()
                        monitorearBuildEnSegundoPlano(p.repo, p.nombre, token, lastLatestRunId)
                        cargarRuns()
                    } else {
                        statusLine.text = res.error ?: "No se pudo disparar el build."
                    }
                }
            }
        }
        refreshBtn.setOnClickListener { cargarRuns() }

        dlg.show()
        cargarRuns()
    }

    private fun mostrarArtefactosRun(repo: String, token: String, run: Me2BackendClient.ActionsRunInfo) {
        Toast.makeText(this, "Consultando artefactos…", Toast.LENGTH_SHORT).show()
        thread(name = "me2-actions-artifacts") {
            val res = backend.listActionsArtifacts(session, token, repo, run.id)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                val lines = if (res.ok && res.artifacts.isNotEmpty()) {
                    res.artifacts.joinToString("\n") { a ->
                        val mb = String.format(Locale.US, "%.2f MB", a.sizeBytes / (1024.0 * 1024.0))
                        "• ${a.name} ($mb)${if (a.expired) " [expirado]" else ""}"
                    }
                } else {
                    "No se encontraron artefactos adjuntos (o todavía no se publicaron). Podés abrir el run completo en GitHub."
                }
                val targetUrl = res.runHtmlUrl.ifBlank { run.htmlUrl }
                AlertDialog.Builder(this)
                    .setTitle("${run.name} #${run.runNumber}")
                    .setMessage(lines)
                    .setPositiveButton("Abrir en GitHub") { _, _ ->
                        if (targetUrl.isNotBlank()) runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl))) }
                    }
                    .setNegativeButton("Cerrar", null)
                    .show()
            }
        }
    }

    private fun monitorearBuildEnSegundoPlano(repo: String, projectName: String, token: String, previousLatestRunId: Long) {
        buildMonitorActive = true
        thread(name = "me2-actions-monitor") {
            val deadline = System.currentTimeMillis() + 360_000L
            var trackedRunId: Long? = null
            while (buildMonitorActive && System.currentTimeMillis() < deadline) {
                try { Thread.sleep(10_000L) } catch (_: InterruptedException) { break }
                val res = runCatching { backend.listActionsRuns(session, token, repo) }.getOrNull() ?: continue
                if (!res.ok || res.runs.isEmpty()) continue
                val candidate = if (trackedRunId != null) {
                    res.runs.firstOrNull { it.id == trackedRunId }
                } else {
                    res.runs.firstOrNull { it.id != previousLatestRunId } ?: res.runs.firstOrNull()
                }
                if (candidate != null) {
                    trackedRunId = candidate.id
                    if (candidate.status == "completed") {
                        buildMonitorActive = false
                        val ok = candidate.conclusion == "success"
                        Me2Notifier.notifyBuildResult(applicationContext, projectId, projectName, repo, ok, candidate.name)
                        break
                    }
                }
            }
            buildMonitorActive = false
        }
    }
    private fun editarNotas() {
        val p = store.get(session.id, projectId) ?: return
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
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
