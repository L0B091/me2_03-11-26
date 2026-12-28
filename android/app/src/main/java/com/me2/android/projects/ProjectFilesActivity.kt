package com.me2.android.projects

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.me2.android.data.SessionStorage
import kotlin.concurrent.thread

/**
 * Archivos del repositorio vinculado a un proyecto, directo desde el teléfono con el token de GitHub del usuario
 * (Contents API, rama por defecto): listar carpetas, ver, editar y guardar (commit) o crear un archivo nuevo.
 * El token nunca se muestra ni se registra.
 */
class ProjectFilesActivity : Activity() {
    companion object {
        const val EXTRA_REPO = "repo"
        const val EXTRA_RAMA = "rama"
        const val EXTRA_PROJECT_ID = "project_id"
        const val EXTRA_PROYECTO = "proyecto"
    }

    private lateinit var repo: String
    private var rama: String = ""
    private var projectId: String = ""
    private var ruta = ""
    private lateinit var titulo: TextView
    private lateinit var estado: TextView
    private lateinit var lista: LinearLayout
    private lateinit var editorBox: LinearLayout
    private lateinit var editorRuta: TextView
    private lateinit var editor: EditText
    private var archivoActual: GitHubAccount.Archivo? = null
    private var creando = false
    private var textoOriginal = ""

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repo = intent.getStringExtra(EXTRA_REPO).orEmpty()
        rama = ProjectStore.sanitizeBranchName(intent.getStringExtra(EXTRA_RAMA))
        projectId = intent.getStringExtra(EXTRA_PROJECT_ID).orEmpty()
        val s = SessionStorage(this).loadUser()
        if (s == null || repo.isBlank()) { finish(); return }
        if (!GitHubAccount.conectado(this)) {
            Toast.makeText(this, "Conectá tu GitHub en Proyectos para ver los archivos.", Toast.LENGTH_LONG).show()
            finish(); return
        }
        val raiz = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B0B12"))
            setPadding(dp(14), dp(12), dp(14), dp(10))
        }
        val barra = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        barra.addView(TextView(this).apply {
            text = "‹"; textSize = 26f; setTextColor(Color.parseColor("#7DF9FF")); setPadding(dp(8), 0, dp(12), 0)
            setOnClickListener { volver() }
        })
        titulo = TextView(this).apply { textSize = 13f; setTextColor(Color.parseColor("#7DF9FF")); layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        barra.addView(titulo)
        barra.addView(TextView(this).apply {
            text = "+ NUEVO"; textSize = 11f; setTextColor(Color.parseColor("#7DF9FF")); setPadding(dp(8), dp(8), dp(8), dp(8))
            setOnClickListener { nuevoArchivo() }
        })
        raiz.addView(barra)
        estado = TextView(this).apply { textSize = 12f; setTextColor(Color.parseColor("#B8B8C8")); setPadding(0, dp(6), 0, dp(6)) }
        raiz.addView(estado)

        lista = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        raiz.addView(ScrollView(this).apply { addView(lista); layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f) })

        editorBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f) }
        editorRuta = TextView(this).apply { textSize = 12f; setTextColor(Color.WHITE) }
        editorBox.addView(editorRuta)
        editor = EditText(this).apply {
            typeface = Typeface.MONOSPACE; textSize = 12f; setTextColor(Color.WHITE)
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setHorizontallyScrolling(true)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        editorBox.addView(editor)
        val botones = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        botones.addView(Button(this).apply { text = "Cerrar"; setOnClickListener { cerrarEditor() } })
        botones.addView(Button(this).apply { text = "Guardar (commit)"; setOnClickListener { pedirCommit() } })
        editorBox.addView(botones)
        raiz.addView(editorBox)
        setContentView(raiz)
        cargarCarpeta("")
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { volver() }

    private fun volver() {
        if (editorBox.visibility == View.VISIBLE) { cerrarEditor(); return }
        if (ruta.isNotEmpty()) { cargarCarpeta(ruta.substringBeforeLast('/', "")); return }
        finish()
    }

    private fun cargarCarpeta(nueva: String) {
        ruta = nueva
        editorBox.visibility = View.GONE
        (lista.parent as View).visibility = View.VISIBLE
        titulo.text = repo + (if (rama.isNotBlank()) " [$rama]" else "") + "/" + ruta
        estado.text = "Cargando…"
        lista.removeAllViews()
        val pedida = ruta
        thread(name = "me2-repo-list") {
            val r = runCatching { GitHubAccount.listarCarpeta(this, repo, pedida, rama) }
            runOnUiThread {
                if (isFinishing || isDestroyed || pedida != ruta) return@runOnUiThread
                r.onSuccess { items ->
                    estado.text = if (items.isEmpty()) "Carpeta vacía." else items.size.toString() + " elementos · tocá para abrir"
                    if (ruta.isNotEmpty()) lista.addView(fila("📁  ..", false) { volver() })
                    items.forEach { e ->
                        lista.addView(fila((if (e.esCarpeta) "📁  " else "📄  ") + e.nombre, false) {
                            if (e.esCarpeta) cargarCarpeta(e.ruta) else abrirArchivo(e.ruta)
                        })
                    }
                }.onFailure { estado.text = GitHubAccount.mensajeError(it) }
            }
        }
    }

    private fun fila(texto: String, secundario: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = texto; textSize = 13f; setTextColor(if (secundario) Color.GRAY else Color.WHITE)
        setPadding(dp(6), dp(10), dp(6), dp(10))
        setOnClickListener { onClick() }
    }

    private fun abrirArchivo(r: String) {
        estado.text = "Abriendo " + r + "…"
        thread(name = "me2-repo-file") {
            val res = runCatching { GitHubAccount.leerArchivoRepo(this, repo, r, rama) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                res.onSuccess { a ->
                    if (a.texto == null) {
                        estado.text = "«" + r + "» es binario o demasiado grande para editarlo desde el teléfono."
                        return@onSuccess
                    }
                    archivoActual = a; creando = false; textoOriginal = a.texto
                    mostrarEditor(a.ruta, a.texto, editable = true)
                }.onFailure { estado.text = GitHubAccount.mensajeError(it) }
            }
        }
    }

    private fun mostrarEditor(r: String, texto: String, editable: Boolean) {
        (lista.parent as View).visibility = View.GONE
        editorBox.visibility = View.VISIBLE
        editorRuta.text = r
        editor.setText(texto)
        editor.isEnabled = editable
        estado.text = if (editable) "Editá y tocá «Guardar (commit)»." else ""
    }

    private fun cerrarEditor() {
        if (editor.isEnabled && editor.text.toString() != textoOriginal) {
            AlertDialog.Builder(this).setMessage("Hay cambios sin guardar. ¿Descartarlos?")
                .setNegativeButton("Seguir editando", null)
                .setPositiveButton("Descartar") { _, _ -> cargarCarpeta(ruta) }.show()
            return
        }
        cargarCarpeta(ruta)
    }

    private fun nuevoArchivo() {
        val nombre = EditText(this).apply {
            hint = if (ruta.isEmpty()) "archivo.txt o carpeta/archivo.txt" else ruta + "/archivo.txt"
            setSingleLine(true)
        }
        AlertDialog.Builder(this).setTitle("Nuevo archivo").setView(nombre)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Crear") { _, _ ->
                var r = nombre.text.toString().trim().trim('/')
                if (r.isEmpty()) return@setPositiveButton
                if (ruta.isNotEmpty() && !r.startsWith(ruta + "/")) r = ruta + "/" + r
                val destino = r
                estado.text = "Comprobando…"
                thread {
                    val existe = runCatching { GitHubAccount.shaArchivo(this, repo, destino, rama) }
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        existe.onSuccess { sha ->
                            if (sha != null) { estado.text = "Ya existe «" + destino + "». Abrilo para editarlo."; return@onSuccess }
                            archivoActual = GitHubAccount.Archivo(destino, "", "", 0); creando = true; textoOriginal = ""
                            mostrarEditor(destino, "", editable = true)
                        }.onFailure { estado.text = GitHubAccount.mensajeError(it) }
                    }
                }
            }.show()
    }

    private fun pedirCommit() {
        val a = archivoActual ?: return
        val texto = editor.text.toString()
        if (!creando && texto == textoOriginal) { Toast.makeText(this, "No hay cambios.", Toast.LENGTH_SHORT).show(); return }
        val msg = EditText(this).apply {
            setText((if (creando) "Crear " else "Actualizar ") + a.ruta + " desde ME2"); setSingleLine(true)
        }
        AlertDialog.Builder(this).setTitle("Mensaje del commit").setView(msg)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Confirmar") { _, _ ->
                estado.text = "Guardando en GitHub…"
                val mensaje = msg.text.toString()
                thread(name = "me2-repo-commit") {
                    val res = runCatching {
                        val sha = if (creando) null else GitHubAccount.shaArchivo(this, repo, a.ruta, rama) ?: a.sha
                        GitHubAccount.guardarArchivo(this, repo, a.ruta, texto, mensaje, sha, rama)
                    }
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        res.onSuccess {
                            val uid = com.me2.android.data.SessionStorage(this).loadUser()?.id.orEmpty()
                            if (uid.isNotBlank() && projectId.isNotBlank()) {
                                ProjectHistoryStore(this).add(
                                    uid,
                                    ProjectHistoryEntry(
                                        projectId = projectId,
                                        agente = "usuario",
                                        servicio = "github",
                                        titulo = (if (creando) "Creó " else "Editó ") + a.ruta,
                                        detalle = mensaje,
                                        repo = repo,
                                        rama = rama,
                                        path = a.ruta,
                                        previousContent = if (creando) null else textoOriginal,
                                        existedBefore = !creando,
                                        undoable = true
                                    )
                                )
                            }
                            Toast.makeText(this, "Guardado en GitHub: " + a.ruta, Toast.LENGTH_LONG).show()
                            val carpeta = a.ruta.substringBeforeLast('/', "")
                            cargarCarpeta(if (creando || carpeta == ruta) carpeta else ruta)
                        }.onFailure {
                            estado.text = GitHubAccount.mensajeError(it)
                            Toast.makeText(this, GitHubAccount.mensajeError(it), Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }.show()
    }
}
