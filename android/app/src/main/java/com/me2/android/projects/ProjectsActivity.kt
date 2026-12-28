package com.me2.android.projects

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.me2.android.R
import com.me2.android.data.SessionStorage
import com.me2.android.data.UserSession
import com.me2.android.databinding.ActivityProjectsBinding
import kotlin.concurrent.thread

/** Bitácora → «Proyectos»: + Nuevo proyecto, proyectos existentes y conexión con el GitHub del propio usuario. */
class ProjectsActivity : AppCompatActivity() {
    private lateinit var binding: ActivityProjectsBinding
    private lateinit var store: ProjectStore
    private var session: UserSession? = null
    private var repos: List<GitHubAccount.Repo> = emptyList()
    @Volatile private var polling = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityProjectsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        store = ProjectStore(this)
        binding.projectsBack.setOnClickListener { finish() }
        binding.newProjectButton.setOnClickListener { dialogProyecto(null) }
        binding.githubButton.setOnClickListener { onGithubButton() }
        binding.githubManualButton.setOnClickListener { dialogGithubManual() }
        binding.githubDisconnectButton.setOnClickListener { GitHubAccount.desconectar(this); repos = emptyList(); renderGithub() }
        binding.projectsList.layoutManager = LinearLayoutManager(this)
        binding.previewAvatarOrquestador.configure(AgentAvatarView.Role.ORQUESTADOR, AgentAvatarView.State.IDLE)
        binding.previewAvatarBackend.configure(AgentAvatarView.Role.BACKEND, AgentAvatarView.State.IDLE)
        binding.previewAvatarFrontend.configure(AgentAvatarView.Role.FRONTEND, AgentAvatarView.State.IDLE)
        binding.previewAvatarPublicidad.configure(AgentAvatarView.Role.PUBLICIDAD, AgentAvatarView.State.IDLE)
    }

    override fun onResume() {
        super.onResume()
        session = SessionStorage(this).loadUser()
        val s = session ?: run { finish(); return }
        val premium = s.accesoPremium
        binding.projectsUpsell.visibility = if (premium) View.GONE else View.VISIBLE
        binding.projectsContent.visibility = if (premium) View.VISIBLE else View.GONE
        if (premium) { renderList(); renderGithub() }
        refrescarEstado()
    }

    override fun onDestroy() {
        polling = false
        super.onDestroy()
    }

    private fun renderList() {
        val uid = session?.id ?: return
        val items = store.list(uid)
        binding.projectsEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        binding.projectsList.adapter = ProjectsAdapter(items,
            onOpen = { p -> startActivity(Intent(this, ProjectChatActivity::class.java).putExtra(ProjectChatActivity.EXTRA_ID, p.id)) },
            onLong = { p -> dialogProyecto(p) })
    }

    private fun renderGithub() {
        val conectado = GitHubAccount.conectado(this)
        binding.githubConnected.visibility = if (conectado) View.VISIBLE else View.GONE
        binding.githubBanner.visibility = if (conectado) View.GONE else View.VISIBLE
        if (conectado) {
            binding.githubConnectedText.text = "GitHub conectado" + (GitHubAccount.login(this)?.let { ": @" + it } ?: "")
            if (GitHubAccount.login(this) == null) thread {
                val l = runCatching { GitHubAccount.obtenerLogin(this) }.getOrNull()
                if (l != null) runOnUiThread { if (!isFinishing) renderGithub() }
            }
            if (repos.isEmpty()) thread { repos = runCatching { GitHubAccount.listarRepos(this) }.getOrDefault(emptyList()) }
            return
        }
        binding.githubManualButton.visibility = View.VISIBLE
        if (!GitHubAccount.configurado) {
            binding.githubBannerTitle.text = "Conectá tu cuenta de GitHub"
            binding.githubStatus.text = "Agregá tu cuenta de GitHub con un token personal desde «Conectar GitHub manualmente»."
            binding.githubButton.visibility = View.GONE
        } else {
            binding.githubBannerTitle.text = "Conectá tu cuenta de GitHub"
            binding.githubStatus.text = "Vinculá tu GitHub para elegir tus repositorios y que ME2 lea README, commits e issues de cada proyecto."
            binding.githubButton.text = "CONECTAR GITHUB"
            binding.githubButton.visibility = View.VISIBLE
        }
    }

    private fun onGithubButton() {
        if (!GitHubAccount.configurado) return
        binding.githubButton.isEnabled = false
        binding.githubStatus.text = "Pidiendo código a GitHub…"
        thread {
            val dc = runCatching { GitHubAccount.pedirCodigo() }
            runOnUiThread {
                binding.githubButton.isEnabled = true
                dc.onSuccess { mostrarCodigo(it) }.onFailure {
                    renderGithub()
                    Toast.makeText(this, "No se pudo iniciar GitHub: " + (it.message ?: it.javaClass.simpleName), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun mostrarCodigo(dc: GitHubAccount.DeviceCode) {
        (getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.setPrimaryClip(ClipData.newPlainText("codigo", dc.userCode))
        val dialog = AlertDialog.Builder(this)
            .setTitle("Conectar GitHub")
            .setMessage("Tu código: " + dc.userCode + "\n\nYa lo copié. Pegalo en GitHub y autorizá a ME2. Esperando la autorización…")
            .setNegativeButton("Cancelar") { _, _ -> polling = false }
            .setOnCancelListener { polling = false }
            .create()
        dialog.show()
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(dc.verificationUri))) }
        polling = true
        thread(name = "me2-github-device") {
            val fin = System.currentTimeMillis() + dc.expiresInSec * 1000L
            var espera = dc.intervalSec
            while (polling && System.currentTimeMillis() < fin) {
                Thread.sleep(espera * 1000L)
                if (!polling) break
                val r = runCatching { GitHubAccount.sondear(this, dc.deviceCode) }.getOrDefault(GitHubAccount.Poll.Pendiente)
                when (r) {
                    is GitHubAccount.Poll.Listo -> {
                        polling = false
                        runCatching { GitHubAccount.obtenerLogin(this) }
                        repos = runCatching { GitHubAccount.listarRepos(this) }.getOrDefault(emptyList())
                        runOnUiThread { if (!isFinishing) { dialog.dismiss(); renderGithub(); Toast.makeText(this, "GitHub conectado", Toast.LENGTH_SHORT).show() } }
                    }
                    is GitHubAccount.Poll.Error -> {
                        polling = false
                        runOnUiThread { if (!isFinishing) { dialog.dismiss(); renderGithub(); Toast.makeText(this, r.motivo, Toast.LENGTH_LONG).show() } }
                    }
                    else -> if (espera < dc.intervalSec) espera = dc.intervalSec
                }
            }
            if (polling) runOnUiThread { if (!isFinishing) { dialog.dismiss(); renderGithub() } }
            polling = false
        }
    }


    /** Conexión manual: el usuario pega un Personal Access Token; se valida con GET /user y se guarda cifrado. */
    private fun dialogGithubManual() {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
        box.addView(TextView(this).apply {
            text = "Creá un token en GitHub > Settings > Developer settings > Personal access tokens. " +
                "Necesita el permiso «repo» (token clásico) o «Contents: Read and write» (token fine-grained). " +
                "Queda guardado cifrado solo en este teléfono."
            textSize = 12f
        })
        val campo = EditText(this).apply {
            hint = "Token de GitHub"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
            box.addView(this)
        }
        val estado = TextView(this).apply { textSize = 12f; box.addView(this) }
        val dialog = AlertDialog.Builder(this).setTitle("Conectar GitHub manualmente").setView(box)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Conectar", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val token = campo.text?.toString().orEmpty()
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
                estado.text = "Verificando token…"
                thread(name = "me2-github-manual") {
                    val r = GitHubAccount.conectarManual(this, token)
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true
                        when (r) {
                            is GitHubAccount.Manual.Ok -> {
                                campo.text?.clear()
                                dialog.dismiss()
                                repos = emptyList()
                                renderGithub()
                                Toast.makeText(this, "GitHub conectado: @" + r.login, Toast.LENGTH_SHORT).show()
                            }
                            is GitHubAccount.Manual.Error -> estado.text = r.motivo
                        }
                    }
                }
            }
        }
        dialog.show()
    }

    /** «✓/✗ Conexión» (backend de la PC, /health) y «✓/✗ Internet» (el teléfono llega a internet). */
    private fun refrescarEstado() {
        binding.projectsStatus.text = "… Conexión   … Internet"
        thread(name = "me2-projects-status") {
            val conexion = alcanzaBackend()
            val internet = alcanzaInternet()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                binding.projectsStatus.text = (if (conexion) "✓" else "✗") + " Conexión   " + (if (internet) "✓" else "✗") + " Internet"
            }
        }
    }

    private fun alcanza(url: String): Boolean = runCatching {
        val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            requestMethod = "GET"; connectTimeout = 5_000; readTimeout = 5_000; useCaches = false
        }
        try { conn.responseCode in 200..499 } finally { conn.disconnect() }
    }.getOrDefault(false)

    private fun alcanzaBackend(): Boolean {
        val base = com.me2.android.config.ApiConfig.backendBaseUrl.trimEnd('/')
        return base.isNotBlank() && alcanza(base + "/health")
    }

    private fun alcanzaInternet(): Boolean = alcanza("https://api.github.com/")

    /** Crear (existente == null) o editar/borrar un proyecto. */
    private fun dialogProyecto(existente: Me2Project?) {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
        fun campo(hint: String, valor: String, lineas: Int = 1) = EditText(this).apply {
            this.hint = hint; setText(valor); maxLines = lineas; box.addView(this)
        }
        val nombre = campo("Nombre del proyecto", existente?.nombre ?: "")
        val desc = campo("Descripción (opcional)", existente?.descripcion ?: "", 3)
        val notas = campo("Notas (opcional)", existente?.notas ?: "", 3)
        val opciones = mutableListOf("Sin repositorio")
        opciones += repos.map { it.fullName }
        existente?.repo?.takeIf { it.isNotBlank() && it !in opciones }?.let { opciones += it }
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@ProjectsActivity, android.R.layout.simple_spinner_dropdown_item, opciones)
            existente?.repo?.let { r -> opciones.indexOf(r).takeIf { it >= 0 }?.let { setSelection(it) } }
            box.addView(this)
        }
        if (!GitHubAccount.conectado(this)) box.addView(TextView(this).apply {
            text = if (GitHubAccount.configurado) "Conectá GitHub arriba para elegir uno de tus repositorios." else "GitHub todavía no está configurado."
            textSize = 11f
        })
        val b = AlertDialog.Builder(this)
            .setTitle(if (existente == null) "Nuevo proyecto" else "Editar proyecto")
            .setView(box)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton(if (existente == null) "Crear" else "Guardar", null)
        if (existente != null) b.setNeutralButton("Borrar") { _, _ ->
            AlertDialog.Builder(this).setMessage("¿Borrar «" + existente.nombre + "» y su chat?")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Borrar") { _, _ -> session?.id?.let { store.delete(it, existente.id) }; renderList() }.show()
        }
        val d = b.create()
        d.setOnShowListener {
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val n = nombre.text.toString().trim()
                if (n.isEmpty()) { nombre.error = "Poné un nombre"; return@setOnClickListener }
                val repo = if (spinner.selectedItemPosition <= 0) "" else opciones[spinner.selectedItemPosition]
                val uid = session?.id ?: return@setOnClickListener
                if (existente == null) store.create(uid, n, desc.text.toString(), repo, notas.text.toString())
                else store.update(uid, existente.copy(nombre = n.take(80), descripcion = desc.text.toString().trim().take(1000),
                    notas = notas.text.toString().trim().take(2000), repo = repo))
                d.dismiss(); renderList()
            }
        }
        d.show()
    }

    private inner class ProjectsAdapter(
        val items: List<Me2Project>, val onOpen: (Me2Project) -> Unit, val onLong: (Me2Project) -> Unit
    ) : RecyclerView.Adapter<ProjectsAdapter.VH>() {
        inner class VH(val box: LinearLayout, val title: TextView, val sub: TextView) : RecyclerView.ViewHolder(box)
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val d = resources.displayMetrics.density
            val title = TextView(parent.context).apply { setTextColor(ContextCompat.getColor(context, R.color.me2_text_primary)); textSize = 14f }
            val sub = TextView(parent.context).apply { setTextColor(ContextCompat.getColor(context, R.color.me2_text_secondary)); textSize = 11f }
            val box = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_widget_card)
                setPadding((14 * d).toInt(), (12 * d).toInt(), (14 * d).toInt(), (12 * d).toInt())
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { bottomMargin = (8 * d).toInt() }
                gravity = Gravity.CENTER_VERTICAL
                addView(title); addView(sub)
            }
            return VH(box, title, sub)
        }
        override fun getItemCount() = items.size
        override fun onBindViewHolder(holder: VH, position: Int) {
            val p = items[position]
            holder.title.text = p.nombre
            holder.sub.text = listOfNotNull(p.repo.takeIf { it.isNotBlank() }?.let { "GitHub: " + it },
                p.descripcion.takeIf { it.isNotBlank() }, (p.historial.size.toString() + " mensajes")).joinToString(" · ")
            holder.box.setOnClickListener { onOpen(p) }
            holder.box.setOnLongClickListener { onLong(p); true }
        }
    }
    @Suppress("unused") private val unusedColor = Color.TRANSPARENT

    private val reachabilityListener: (Boolean) -> Unit = { ok ->
        if (!isDestroyed) refrescarEstado()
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
