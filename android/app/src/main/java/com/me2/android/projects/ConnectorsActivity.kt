package com.me2.android.projects

import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.me2.android.R
import com.me2.android.data.SessionStorage
import com.me2.android.data.UserSession
import com.me2.android.databinding.ActivityConnectorsBinding
import com.me2.android.net.Me2BackendClient
import org.json.JSONObject
import kotlin.concurrent.thread

/**
 * Pantalla «Conectores» de ME2 Proyectos:
 * GitHub (estado), Hostinger, Meta (Facebook/Instagram), X (Twitter), Cloudflare y APIs personalizadas.
 * Todo cifrado en el teléfono con botones PROBAR, GUARDAR y DESCONECTAR.
 */
class ConnectorsActivity : AppCompatActivity() {
    private lateinit var binding: ActivityConnectorsBinding
    private lateinit var store: ConnectorsStore
    private var session: UserSession? = null
    private val backend = Me2BackendClient()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityConnectorsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        store = ConnectorsStore(this)
        session = SessionStorage(this).loadUser()
        binding.connectorsBack.setOnClickListener { finish() }
        renderAll()
    }

    override fun onResume() {
        super.onResume()
        if (::store.isInitialized) renderAll()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun renderAll() {
        val cfg = store.load()
        val root = binding.connectorsContainer
        root.removeAllViews()

        // 1. GitHub (estado unificado)
        addGithubCard(root)

        // 2. Hostinger
        addSimpleTokenCard(
            root = root,
            title = "Hostinger",
            hint = "hPanel → Perfil → API (Token para dominios y hosting)",
            connected = cfg.hostingerToken.isNotBlank(),
            currentToken = cfg.hostingerToken,
            onTest = { token -> probarEnBackend("hostinger", JSONObject().put("token", token)) },
            onSave = { token -> store.saveHostinger(token); renderAll(); toast("Hostinger guardado.") },
            onDisconnect = { store.saveHostinger(""); renderAll(); toast("Hostinger desconectado.") }
        )

        // 3. Meta (Facebook / Instagram)
        addMetaCard(root, cfg)

        // 4. X (Twitter)
        addSimpleTokenCard(
            root = root,
            title = "X (Twitter)",
            hint = "Developer Portal → Access / Bearer Token para Agente Publicidad",
            connected = cfg.xToken.isNotBlank(),
            currentToken = cfg.xToken,
            onTest = { token -> probarEnBackend("x", JSONObject().put("token", token)) },
            onSave = { token -> store.saveX(token); renderAll(); toast("X guardado.") },
            onDisconnect = { store.saveX(""); renderAll(); toast("X desconectado.") }
        )

        // 5. Cloudflare
        addSimpleTokenCard(
            root = root,
            title = "Cloudflare",
            hint = "Dashboard → Perfil → API Tokens (Zonas y DNS)",
            connected = cfg.cloudflareToken.isNotBlank(),
            currentToken = cfg.cloudflareToken,
            onTest = { token -> probarEnBackend("cloudflare", JSONObject().put("token", token)) },
            onSave = { token -> store.saveCloudflare(token); renderAll(); toast("Cloudflare guardado.") },
            onDisconnect = { store.saveCloudflare(""); renderAll(); toast("Cloudflare desconectado.") }
        )

        // 6. APIs personalizadas
        addCustomApisSection(root, cfg.customApis)
    }

    private fun cardLayout(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = ContextCompat.getDrawable(this@ConnectorsActivity, R.drawable.bg_widget_card)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) }
    }

    private fun headerRow(title: String, connected: Boolean): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(TextView(this@ConnectorsActivity).apply {
            text = title
            textSize = 14f
            setTextColor(ContextCompat.getColor(this@ConnectorsActivity, R.color.me2_text_primary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        addView(TextView(this@ConnectorsActivity).apply {
            text = if (connected) "Conectado" else "Sin conectar"
            textSize = 10.5f
            setTextColor(if (connected) Color.parseColor("#30E8C0") else Color.parseColor("#9AAEAC"))
            setPadding(dp(8), dp(2), dp(8), dp(2))
            background = ContextCompat.getDrawable(this@ConnectorsActivity, R.drawable.bg_panel)
        })
    }

    private fun actionButton(label: String, colorRes: Int = R.color.me2_accent, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = 10.5f
            letterSpacing = 0.08f
            setTextColor(ContextCompat.getColor(this@ConnectorsActivity, colorRes))
            setPadding(dp(10), dp(6), dp(10), dp(6))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }

    private fun maskedInput(hint: String, value: String): EditText = EditText(this).apply {
        this.hint = hint
        setText(value)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        textSize = 12f
        setTextColor(ContextCompat.getColor(this@ConnectorsActivity, R.color.me2_text_primary))
        setHintTextColor(ContextCompat.getColor(this@ConnectorsActivity, R.color.me2_text_muted))
    }

    private fun plainInput(hint: String, value: String): EditText = EditText(this).apply {
        this.hint = hint
        setText(value)
        inputType = InputType.TYPE_CLASS_TEXT
        textSize = 12f
        setTextColor(ContextCompat.getColor(this@ConnectorsActivity, R.color.me2_text_primary))
        setHintTextColor(ContextCompat.getColor(this@ConnectorsActivity, R.color.me2_text_muted))
    }

    private fun addGithubCard(root: LinearLayout) {
        val conectado = GitHubAccount.conectado(this)
        val login = GitHubAccount.login(this)
        val card = cardLayout()
        card.addView(headerRow("GitHub", conectado))
        card.addView(TextView(this).apply {
            text = if (conectado) "Cuenta vinculada${login?.let { ": @$it" }.orEmpty()} · Lectura y propuestas de commits en tus repos."
            else "Conectá tu token de GitHub para que Backend y Frontend lean y propongan cambios en tus repos."
            textSize = 11f
            setTextColor(ContextCompat.getColor(this@ConnectorsActivity, R.color.me2_text_secondary))
            setPadding(0, dp(4), 0, dp(6))
        })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        if (conectado) {
            row.addView(actionButton("DESCONECTAR", R.color.me2_danger) {
                GitHubAccount.desconectar(this)
                renderAll()
                toast("GitHub desconectado.")
            })
        } else {
            row.addView(actionButton("CONECTAR CON TOKEN") { dialogGithubToken() })
        }
        card.addView(row)
        root.addView(card)
    }

    private fun dialogGithubToken() {
        val input = maskedInput("ghp_… o github_pat_…", "")
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle("Conectar GitHub")
            .setMessage("Pegá tu Personal Access Token de GitHub (permiso repo / Contents). Se guarda cifrado en tu teléfono.")
            .setView(box)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Conectar") { _, _ ->
                val tok = input.text?.toString()?.trim().orEmpty()
                if (tok.isBlank()) return@setPositiveButton
                thread {
                    val res = GitHubAccount.conectarManual(this, tok)
                    runOnUiThread {
                        if (isFinishing) return@runOnUiThread
                        when (res) {
                            is GitHubAccount.Manual.Ok -> { toast("GitHub conectado: @${res.login}"); renderAll() }
                            is GitHubAccount.Manual.Error -> toast(res.motivo)
                        }
                    }
                }
            }
            .show()
    }

    private fun addSimpleTokenCard(
        root: LinearLayout,
        title: String,
        hint: String,
        connected: Boolean,
        currentToken: String,
        onTest: (String) -> Unit,
        onSave: (String) -> Unit,
        onDisconnect: () -> Unit
    ) {
        val card = cardLayout()
        card.addView(headerRow(title, connected))
        card.addView(TextView(this).apply {
            text = hint
            textSize = 11f
            setTextColor(ContextCompat.getColor(this@ConnectorsActivity, R.color.me2_text_secondary))
            setPadding(0, dp(4), 0, dp(4))
        })
        val input = maskedInput("Pegá tu API Token…", currentToken)
        card.addView(input)
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(actionButton("PROBAR") { onTest(input.text?.toString()?.trim().orEmpty()) })
        actions.addView(actionButton("GUARDAR") { onSave(input.text?.toString()?.trim().orEmpty()) })
        if (connected) {
            actions.addView(actionButton("DESCONECTAR", R.color.me2_danger) { onDisconnect() })
        }
        card.addView(actions)
        root.addView(card)
    }

    private fun addMetaCard(root: LinearLayout, cfg: ConnectorsConfig) {
        val connected = cfg.metaToken.isNotBlank()
        val card = cardLayout()
        card.addView(headerRow("Meta (Facebook / Instagram)", connected))
        card.addView(TextView(this).apply {
            text = "Meta for Developers → Page Access Token + Page ID opcional (para Agente Publicidad)."
            textSize = 11f
            setTextColor(ContextCompat.getColor(this@ConnectorsActivity, R.color.me2_text_secondary))
            setPadding(0, dp(4), 0, dp(4))
        })
        val tokenIn = maskedInput("Page Access Token (EAA…)", cfg.metaToken)
        val pageIn = plainInput("Page ID (opcional)", cfg.metaPageId)
        val igIn = plainInput("IG Business ID (opcional)", cfg.metaIgBusinessId)
        card.addView(tokenIn)
        card.addView(pageIn)
        card.addView(igIn)

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(actionButton("PROBAR") {
            probarEnBackend("meta", JSONObject()
                .put("token", tokenIn.text?.toString()?.trim().orEmpty())
                .put("pageId", pageIn.text?.toString()?.trim().orEmpty()))
        })
        actions.addView(actionButton("GUARDAR") {
            store.saveMeta(
                tokenIn.text?.toString()?.trim().orEmpty(),
                pageIn.text?.toString()?.trim().orEmpty(),
                igIn.text?.toString()?.trim().orEmpty()
            )
            renderAll()
            toast("Meta guardado.")
        })
        if (connected) {
            actions.addView(actionButton("DESCONECTAR", R.color.me2_danger) {
                store.saveMeta("", "", "")
                renderAll()
                toast("Meta desconectado.")
            })
        }
        card.addView(actions)
        root.addView(card)
    }

    private fun addCustomApisSection(root: LinearLayout, apis: List<CustomApiConnector>) {
        val card = cardLayout()
        card.addView(headerRow("APIs personalizadas", apis.isNotEmpty()))
        card.addView(TextView(this).apply {
            text = "Conectá cualquier API profesional (Firebase, Vercel, Mercado Pago, Stripe, etc.)."
            textSize = 11f
            setTextColor(ContextCompat.getColor(this@ConnectorsActivity, R.color.me2_text_secondary))
            setPadding(0, dp(4), 0, dp(8))
        })

        for (api in apis) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = ContextCompat.getDrawable(this@ConnectorsActivity, R.drawable.bg_panel)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
            }
            row.addView(TextView(this).apply {
                text = "${api.nombre} · ${api.baseUrl}"
                textSize = 12f
                setTextColor(ContextCompat.getColor(this@ConnectorsActivity, R.color.me2_text_primary))
            })
            val btns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            btns.addView(actionButton("PROBAR") {
                probarEnBackend("custom", JSONObject()
                    .put("nombre", api.nombre)
                    .put("baseUrl", api.baseUrl)
                    .put("headerName", api.headerName)
                    .put("headerPrefix", api.headerPrefix)
                    .put("token", api.token))
            })
            btns.addView(actionButton("EDITAR") { dialogCustomApi(api) })
            btns.addView(actionButton("BORRAR", R.color.me2_danger) {
                store.deleteCustomApi(api.id)
                renderAll()
                toast("API eliminada.")
            })
            row.addView(btns)
            card.addView(row)
        }

        card.addView(actionButton("+ AGREGAR API PERSONALIZADA") { dialogCustomApi(null) })
        root.addView(card)
    }

    private fun dialogCustomApi(existing: CustomApiConnector?) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), 0)
        }
        val nombreIn = plainInput("Nombre (ej: Vercel, Stripe)", existing?.nombre.orEmpty())
        val urlIn = plainInput("URL base (ej: https://api.ejemplo.com)", existing?.baseUrl.orEmpty())
        val headerNameIn = plainInput("Header (default: Authorization)", existing?.headerName ?: "Authorization")
        val headerPrefixIn = plainInput("Prefijo (default: Bearer )", existing?.headerPrefix ?: "Bearer ")
        val tokenIn = maskedInput("Token / API Key", existing?.token.orEmpty())
        box.addView(nombreIn); box.addView(urlIn); box.addView(headerNameIn); box.addView(headerPrefixIn); box.addView(tokenIn)

        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Nueva API personalizada" else "Editar ${existing.nombre}")
            .setView(box)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Guardar") { _, _ ->
                val nombre = nombreIn.text?.toString()?.trim().orEmpty()
                val baseUrl = urlIn.text?.toString()?.trim().orEmpty()
                if (nombre.isBlank() || !baseUrl.startsWith("http")) {
                    toast("Ingresá un nombre y una URL base válida (https://…).")
                    return@setPositiveButton
                }
                val item = (existing ?: CustomApiConnector(nombre = nombre, baseUrl = baseUrl)).copy(
                    nombre = nombre,
                    baseUrl = baseUrl.trimEnd('/'),
                    headerName = headerNameIn.text?.toString()?.trim().orEmpty().ifBlank { "Authorization" },
                    headerPrefix = headerPrefixIn.text?.toString() ?: "Bearer ",
                    token = tokenIn.text?.toString()?.trim().orEmpty()
                )
                store.upsertCustomApi(item)
                renderAll()
                toast("API ${item.nombre} guardada.")
            }
            .show()
    }

    private fun probarEnBackend(tipo: String, config: JSONObject) {
        val s = session
        if (s == null || !backend.isConfigured() || !backend.isOnline(this)) {
            toast("Sin conexión con el backend para probar ahora.")
            return
        }
        toast("Probando conexión…")
        thread(name = "me2-connector-test") {
            val res = runCatching { backend.testConnector(s, tipo, config) }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                res.onSuccess { (ok, detalle) ->
                    AlertDialog.Builder(this)
                        .setTitle(if (ok) "Conexión exitosa" else "No se pudo conectar")
                        .setMessage(detalle)
                        .setPositiveButton("OK", null)
                        .show()
                }.onFailure { err ->
                    toast("Error probando conexión: ${err.message ?: "sin respuesta"}")
                }
            }
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
