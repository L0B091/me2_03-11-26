package com.me2.android.projects

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.me2.android.data.SessionStorage
import com.me2.android.data.UserSession
import com.me2.android.databinding.ActivityDownloadsBinding
import com.me2.android.net.Me2BackendClient
import com.me2.android.notifications.Me2Notifier
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * DESCARGAS: APKs guardados en el teléfono (instalar / borrar) y APKs disponibles en GitHub
 * (Releases y artefactos de Actions) de los repos del usuario, descargados a través del backend de ME2.
 */
class DownloadsActivity : AppCompatActivity() {
    private lateinit var binding: ActivityDownloadsBinding
    private lateinit var session: UserSession
    private val backend = Me2BackendClient()
    private var repos: List<String> = emptyList()
    private var repoActual: String? = null
    @Volatile private var descargando = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDownloadsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        val s = SessionStorage(this).loadUser()
        if (s == null) { finish(); return }
        session = s
        binding.downloadsBack.setOnClickListener { finish() }
        binding.downloadsRepoPicker.setOnClickListener { elegirRepo() }
        Me2Notifier.requestPermissionIfNeeded(this)
        val pre = intent.getStringExtra(EXTRA_REPO)?.takeIf { it.isNotBlank() }
        val proyectos = runCatching { ProjectStore(this).list(session.id).map { it.repo } }.getOrDefault(emptyList())
        repos = ApkDownloadsStore.reposDisponibles(proyectos, emptyList(), pre)
        repoActual = pre ?: repos.firstOrNull()
        renderLocal()
        if (!GitHubAccount.conectado(this)) {
            binding.downloadsRemoteStatus.text = "Conectá tu GitHub en Proyectos para ver los APKs de tus repositorios."
            return
        }
        thread(name = "me2-descargas-repos") {
            val cuenta = runCatching { GitHubAccount.listarRepos(this).map { it.fullName } }.getOrDefault(emptyList())
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                repos = ApkDownloadsStore.reposDisponibles(proyectos, cuenta, pre)
                if (repoActual == null) repoActual = repos.firstOrNull()
                cargarRemotos()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::binding.isInitialized && ::session.isInitialized) renderLocal()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundResource(com.me2.android.R.drawable.bg_widget_card)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(8) }
    }

    private fun label(text: String, color: String, size: Float, bold: Boolean = false) = TextView(this).apply {
        this.text = text
        setTextColor(Color.parseColor(color))
        textSize = size
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun action(text: String, color: String, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        setTextColor(Color.parseColor(color))
        textSize = 11f
        letterSpacing = 0.08f
        setPadding(dp(12), dp(8), dp(12), dp(8))
        setOnClickListener { onClick() }
    }

    private fun fecha(ms: Long) = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date(ms))

    private fun renderLocal() {
        val items = ApkDownloadsStore.list(this)
        binding.downloadsLocalList.removeAllViews()
        binding.downloadsLocalEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        for (apk in items) {
            val c = card()
            c.addView(label(apk.name, "#E6F1FF", 13f, true))
            c.addView(label(ApkDownloadsStore.formatSize(apk.sizeBytes) + " · " + fecha(apk.modifiedAt), "#94A3B8", 10.5f))
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
            row.addView(action("INSTALAR", "#2AE6D4") { instalar(apk.file) })
            row.addView(action("BORRAR", "#FF6C74") { confirmarBorrar(apk.file) })
            c.addView(row)
            binding.downloadsLocalList.addView(c)
        }
    }

    private fun instalar(file: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(this)
                .setTitle("Permitir instalar apps")
                .setMessage("Android pide que autorices a ME2 a instalar apps. Activalo y volvé a tocar INSTALAR.")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Abrir ajustes") { _, _ ->
                    runCatching {
                        startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                    }
                }
                .show()
            return
        }
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { startActivity(intent) }.onFailure {
            Toast.makeText(this, "No se pudo abrir el instalador.", Toast.LENGTH_LONG).show()
        }
    }

    private fun confirmarBorrar(file: File) {
        AlertDialog.Builder(this)
            .setTitle("Borrar APK")
            .setMessage("¿Borrar " + file.name + " de este teléfono?")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Borrar") { _, _ ->
                ApkDownloadsStore.delete(file)
                renderLocal()
            }
            .show()
    }

    private fun elegirRepo() {
        if (repos.isEmpty()) {
            Toast.makeText(this, "No hay repositorios disponibles.", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Repositorio")
            .setItems(repos.toTypedArray()) { _, which ->
                repoActual = repos[which]
                cargarRemotos()
            }
            .show()
    }

    private fun cargarRemotos() {
        val repo = repoActual
        binding.downloadsRepoPicker.text = (repo ?: "Elegí un repositorio") + "  ›"
        binding.downloadsRemoteList.removeAllViews()
        if (repo == null) {
            binding.downloadsRemoteStatus.text = "No encontré repositorios en tus proyectos ni en tu GitHub."
            return
        }
        val token = GitHubAccount.token(this)
        if (token == null) {
            binding.downloadsRemoteStatus.text = "Conectá tu GitHub en Proyectos para ver los APKs de tus repositorios."
            return
        }
        if (!backend.isConfigured() || !backend.isOnline(this)) {
            binding.downloadsRemoteStatus.text = "Sin conexión con ME2. Los APKs ya descargados siguen disponibles arriba."
            return
        }
        binding.downloadsRemoteStatus.text = "Buscando APKs en " + repo + "…"
        thread(name = "me2-descargas-listar") {
            val res = backend.listDownloadableApks(session, token, repo)
            runOnUiThread {
                if (isDestroyed || repoActual != repo) return@runOnUiThread
                if (!res.ok) {
                    binding.downloadsRemoteStatus.text = res.error ?: "No se pudieron leer los APKs."
                    return@runOnUiThread
                }
                binding.downloadsRemoteStatus.text = if (res.apks.isEmpty()) "No hay APKs en Releases ni en artefactos de este repositorio." else ""
                res.apks.forEach { renderRemoto(it, token) }
            }
        }
    }

    private fun renderRemoto(apk: Me2BackendClient.DownloadableApk, token: String) {
        val c = card()
        c.addView(label(apk.name, "#E6F1FF", 13f, true))
        val origen = if (apk.kind == "release") "Release " + apk.version else "Artefacto de Actions" + apk.version.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
        val meta = listOf(origen, apk.branch.takeIf { it.isNotBlank() }?.let { "rama $it" }, ApkDownloadsStore.formatSize(apk.sizeBytes),
            apk.createdAt.take(16).replace("T", " ").takeIf { it.isNotBlank() }).filterNotNull().joinToString(" · ")
        c.addView(label(meta, "#94A3B8", 10.5f))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        row.addView(action("DESCARGAR", "#2AE6D4") { descargar(apk, token) })
        c.addView(row)
        binding.downloadsRemoteList.addView(c)
    }

    private fun descargar(apk: Me2BackendClient.DownloadableApk, token: String) {
        if (descargando) {
            Toast.makeText(this, "Ya hay una descarga en curso.", Toast.LENGTH_SHORT).show()
            return
        }
        descargando = true
        binding.downloadsProgress.visibility = View.VISIBLE
        binding.downloadsProgress.text = "Descargando " + apk.name + "…"
        val base = if (apk.kind == "artifact" && !apk.name.endsWith(".apk", true)) apk.name + ".apk" else apk.name
        val target = ApkDownloadsStore.uniqueTarget(this, base)
        val app = applicationContext
        Me2Notifier.notifyDownloadStarted(app, apk.name)
        thread(name = "me2-descargas-bajar") {
            var lastPct = -1
            val r = runCatching {
                backend.downloadApk(session, token, apk, target) { done, total ->
                    if (total > 0) {
                        val pct = ((done * 100) / total).toInt()
                        if (pct != lastPct && pct % 5 == 0) {
                            lastPct = pct
                            runOnUiThread { if (!isDestroyed) binding.downloadsProgress.text = "Descargando " + apk.name + " · " + pct + "%" }
                        }
                    }
                }
            }
            val ok = r.isSuccess
            if (ok) Me2Notifier.notifyDownloadFinished(app, target.name, true) else { target.delete(); Me2Notifier.notifyDownloadFinished(app, apk.name, false, r.exceptionOrNull()?.message) }
            runOnUiThread {
                descargando = false
                if (isDestroyed) return@runOnUiThread
                binding.downloadsProgress.visibility = View.GONE
                if (ok) {
                    Toast.makeText(this, "APK listo para instalar: " + target.name, Toast.LENGTH_LONG).show()
                    renderLocal()
                } else {
                    Toast.makeText(this, "No se pudo descargar: " + (r.exceptionOrNull()?.message ?: "error"), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    companion object {
        const val EXTRA_REPO = "downloads_repo"
    }
}
