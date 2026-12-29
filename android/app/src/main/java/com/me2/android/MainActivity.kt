package com.me2.android

import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.lifecycle.lifecycleScope
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import java.io.FileOutputStream
import java.io.File
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.widget.ImageView
import java.nio.ByteBuffer
import com.me2.android.ui.ChatMediaRouting
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.me2.android.config.ApiConfig
import com.me2.android.data.withQuotePrefix
import com.me2.android.data.ChatMessage
import com.me2.android.data.LocalMemoryStore
import com.me2.android.data.UserIdMigration
import com.me2.android.data.PremiumBackupCrypto
import com.me2.android.data.SessionStorage
import com.me2.android.data.UserSession
import com.me2.android.databinding.ActivityMainBinding
import com.me2.android.gallery.ClipCatalog
import com.me2.android.gallery.GalleryClip
import com.me2.android.media.AudiovisualCue
import com.me2.android.media.AvatarCueMapper
import com.me2.android.media.AvatarState
import com.me2.android.media.AvatarStateMachine
import com.me2.android.media.OfflineAvatarPool
import com.me2.android.media.IdleLoopQueue
import com.me2.android.media.PlaybackTransition
import com.me2.android.media.MediaCategoria
import com.me2.android.media.MediaLibrary
import com.me2.android.media.MediaPermisos
import com.me2.android.media.EsperandoPolicy
import com.me2.android.media.MediaRequest
import com.me2.android.media.MediaSelection
import com.me2.android.media.MediaSelector
import com.me2.android.media.MediaTipo
import com.me2.android.notifications.Me2AlarmStore
import com.me2.android.notifications.Me2InitiativeTimer
import com.me2.android.notifications.Me2SyncWorker
import com.me2.android.notifications.StoredAlarmRecord
import com.me2.android.net.Me2BackendClient
import com.me2.android.notifications.Me2AlarmScheduler
import com.me2.android.notifications.Me2NotificationChannels
import com.me2.android.notifications.Me2NotificationCoordinator
import com.me2.android.notifications.Me2InitiativeScheduler
import com.me2.android.notifications.Me2InitiativeStore
import com.me2.android.ui.ChatAdapter
import com.me2.android.ui.BitacoraContent
import com.me2.android.widget.Me2HomeWidgetProvider
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.concurrent.thread
import org.json.JSONObject
import android.widget.AdapterView
import android.widget.ArrayAdapter
import com.me2.android.dev.DevBridgeSettings
import com.me2.android.dev.Me2BridgeClient

class MainActivity : AppCompatActivity() {
    companion object {
        private const val TAG = "Me2Main"
        private const val PREFS_PERMISSIONS = "me2_permissions"
        private const val KEY_LOCATION_ASKED = "location_asked"
        private const val PREFS_CHECKOUT = "me2_checkout"
        private const val PREFS_WELCOME = "me2_welcome_back"
        private const val KEY_CHECKOUT_STARTED = "checkout_started_at"
        private const val KEY_CHECKOUT_BASELINE = "checkout_premium_baseline"
        private const val AVATAR_VOLUME = 1f
        /** Reproductor de video del avatar (ExoPlayer) con la galería v4. El interruptor de la bitácora lo prende o apaga. */
        private const val ENABLE_VIDEO_PLAYER = true
        /** Post-presentation wait before silence check-in (product: ~45–60s). */
        private const val POST_PRESENTATION_SILENCE_MS = 50_000L
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var sessionStorage: SessionStorage
    private lateinit var localMemoryStore: LocalMemoryStore
    private lateinit var alarmScheduler: Me2AlarmScheduler
    private lateinit var notificationCoordinator: Me2NotificationCoordinator
    private lateinit var initiativeStore: Me2InitiativeStore
    private lateinit var initiativeScheduler: Me2InitiativeScheduler
    private lateinit var chatAdapter: ChatAdapter

    private val fullConversation = mutableListOf<ChatMessage>()
    private val visibleConversation = mutableListOf<ChatMessage>()
    /** MODO DEV: mensajes del chat con la PC, solo en pantalla/memoria de esta sesión (nunca en la memoria de ME2). */
    private val devConversation = mutableListOf<ChatMessage>()
    private val devSettings by lazy { DevBridgeSettings(this) }
    private var devRepoOptions: List<String> = listOf("")
    private val backendClient = Me2BackendClient()
    /** Calendario propio de ME2 en el teléfono (lo crea/borra el avatar por chat). */
    private val calendarStore by lazy { com.me2.android.calendar.Me2CalendarStore(this) }
    private var networkMonitor: com.me2.android.net.NetworkStatusMonitor? = null
    private val premiumBackupCrypto = PremiumBackupCrypto()

    private var player: ExoPlayer? = null
    /** Clip pedido mientras el actual termina (último gana). */
    private val transitions = com.me2.android.media.TransitionSequencer<GalleryClip>()
    private var crossfadeToken = 0
    private lateinit var clipCatalog: ClipCatalog
    /** Reacción a reproducir cuando termine el clip de tipeo (ESCRIBIENDO_*) de la respuesta en curso. */
    private var pendingAfterTyping: MediaRequest? = null
    /** Texto de la respuesta retenido hasta que termine el clip de tipeo (TypingGate). */
    private val typingPending = com.me2.android.media.TypingGate.Pending()
    private var offlineTypingActive = false
    private val typingTimeout = Runnable { if (typingPending.flush()) Log.w(TAG, "tipeo: timeout, texto entregado") }
    /** "Volviste": momento (elapsedRealtime) en que la app pasó a segundo plano; 0 = sin ausencia registrada. */
    private var welcomeStoppedAt = 0L
    /** ME2 ya respondió y espera el próximo mensaje del usuario (ESPERANDO tras la reacción + ocasionales). */
    private var awaitingUser = false
    private var lastReplySub: String? = null
    private var esperandoSugerido: String? = null
    private var lastEsperandoId: String? = null
    private var esperandoRepeticion = 0
    private val esperandoHandler = Handler(Looper.getMainLooper())
    private val esperandoTick = Runnable {
        if (awaitingUser && avatarMode == AvatarState.LOOP_NEUTRAL && !presentationSequenceActive && backendClient.isOnline(this)) {
            playEsperando()
        } else if (awaitingUser) {
            scheduleEsperando()
        }
    }
    private var currentAvatarClipId: String? = null
    private var lastAvatarClipId: String? = null
    private lateinit var mediaLibrary: MediaLibrary
    private var avatarMode: AvatarState = AvatarState.LOOP_NEUTRAL
    /** Pedido audiovisual activo (para repetir CONVERSACION/DESPERTADOR mientras corresponda). */
    private var currentRequest: MediaRequest? = null
    /** Modo adulto desbloqueado según la última respuesta del backend (solo en memoria, por sesión). */
    private var adultUnlockedNow: Boolean = false
    /** Historial anti-repetición del avatar persistido (sobrevive cierre/reinicio). */
    private lateinit var mediaHistory: com.me2.android.media.MediaHistory
    private var currentAvatarGallery: List<GalleryClip> = emptyList()
    private var hasPlayedPresentation = false
    private var presentationClipIndex: Int = 0
    private var presentationSequenceActive: Boolean = false
    private var sessionStartedAt: Long = 0L
    private lateinit var currentSession: UserSession
    private var startedFromEmptyLocalMemory: Boolean = false
    private var backupMaterial: String? = null
    private val checkInHandler = Handler(Looper.getMainLooper())
    private val checkInTick = object : Runnable {
        override fun run() {
            maybeAskSilenceCheckIn()
            checkInHandler.postDelayed(this, 30_000L)
        }
    }
    private val postPresentationSilenceRunnable = Runnable {
        askPostPresentationSilenceCheckIn()
    }

    // Biblioteca V1 (assets/ME2_MEDIA + filesDir/ME2_MEDIA, descubrimiento dinámico); res/raw vía ClipCatalog
    // queda solo como último recurso para que el contenedor del avatar nunca quede vacío.
    private val loopNeutralGallery: List<GalleryClip>
        get() = mediaLibrary.recursos()
            .filter { it.categoria == MediaCategoria.LOOP_NEUTRAL && it.tipo == MediaTipo.VIDEO && mediaPermisos().permite(it) }
            .map(mediaLibrary::toClip)
            .ifEmpty { clipCatalog.listByMood(ClipCatalog.MOOD_LOOP_NEUTRAL) }
    /** Estado de red para el loop de reposo (null hasta el primer aviso del NetworkStatusMonitor). */
    private var deviceOnline: Boolean? = null

    /**
     * Loop de reposo del contenedor: con red 01_LOOP_NEUTRAL; sin red 09_SIN_CONEXION y, si esa carpeta está vacía,
     * 01_LOOP_NEUTRAL como siempre (OfflineAvatarPool.reposo). Nunca vacío: último recurso [loopNeutralGallery].
     */
    private val idleGallery: List<GalleryClip>
        get() {
            val online = deviceOnline ?: runCatching { backendClient.isOnline(this) }.getOrDefault(true)
            return OfflineAvatarPool.reposo(mediaLibrary.recursos(), mediaPermisos(), online)
                .map(mediaLibrary::toClip)
                .ifEmpty { loopNeutralGallery }
        }
    private val presentationGallery: List<GalleryClip>
        get() = MediaSelector.secuenciaPresentacion(mediaLibrary.recursos(), mediaPermisos())
            .map(mediaLibrary::toClip)
            .ifEmpty { clipCatalog.listByMood(ClipCatalog.MOOD_PRESENTACION) }

    private fun mediaPermisos(): MediaPermisos {
        val premium = ::currentSession.isInitialized && currentSession.accesoPremium
        return MediaPermisos(premium = premium, adulto = premium && adultUnlockedNow)
    }

    private fun selectMedia(request: MediaRequest): MediaSelection? =
        MediaSelector.select(mediaLibrary.recursos(), request, mediaPermisos(), previousId = currentMediaId() ?: mediaHistory.lastId())

    /** id V1 del clip actual ("me2:02_REACCIONES/ALEGRIA/ALEGRIA_MEDIO_001.mp4" → "ALEGRIA_MEDIO_001"). */
    private fun currentMediaId(): String? =
        currentAvatarClipId?.takeIf { it.startsWith("me2:") }?.substringAfterLast('/')?.substringBeforeLast('.')?.uppercase(Locale.ROOT)

    private val profilePhotoPicker =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
            if (uri == null) return@registerForActivityResult
            runCatching { persistProfilePhoto(uri) }
                .onSuccess { refreshProfilePhoto() }
                .onFailure {
                    Log.e(TAG, "profile photo pick failed", it)
                    Toast.makeText(this, getString(R.string.editar_foto), Toast.LENGTH_SHORT).show()
                }
        }

    private var pendingChatImage: com.me2.android.data.ChatImageHelper.PreparedImage? = null

    // Estado en vivo del chat principal (fila con cerebrito sobre el campo de texto).
    private val liveStatusGeneration = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var liveStatusRequestId: String? = null
    private var liveStatusInitialLabel: String = com.me2.android.ui.LiveChatStatus.PENSANDO
    @Volatile private var liveStatusInFlight = false
    private var liveStatusSession: com.me2.android.data.UserSession? = null

    private val chatImagePicker =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
            if (uri == null) return@registerForActivityResult
            attachChatImage(uri)
        }

    /** Foto tomada con la cámara (content:// vía FileProvider) → mismo flujo que la galería. */
    private var pendingCameraUri: Uri? = null

    private val chatCameraLauncher =
        registerForActivityResult(ActivityResultContracts.TakePicture()) { ok: Boolean ->
            val uri = pendingCameraUri
            pendingCameraUri = null
            if (ok && uri != null) attachChatImage(uri)
        }

    private val cameraPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted: Boolean ->
            if (granted) launchChatCamera()
            else Toast.makeText(this, "Sin permiso de cámara no se puede tomar la foto", Toast.LENGTH_SHORT).show()
        }

    /** Botón +: elegir entre tomar una foto o elegir de la galería (diálogo oscuro). */
    private fun showAttachChooser() {
        val opciones = arrayOf("Tomar foto", "Elegir de galería")
        runCatching {
            com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle("Adjuntar imagen")
                .setItems(opciones) { _, which ->
                    if (which == 0) requestCameraThenShoot() else chatImagePicker.launch("image/*")
                }
                .setNegativeButton("Cancelar", null)
                .show()
        }.onFailure { chatImagePicker.launch("image/*") }
    }

    private fun requestCameraThenShoot() {
        if (androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) launchChatCamera()
        else cameraPermissionLauncher.launch(android.Manifest.permission.CAMERA)
    }

    private fun launchChatCamera() {
        runCatching {
            val dir = File(cacheDir, "camera").apply { mkdirs() }
            val file = File(dir, "foto_" + System.currentTimeMillis() + ".jpg")
            val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            pendingCameraUri = uri
            chatCameraLauncher.launch(uri)
        }.onFailure {
            pendingCameraUri = null
            Log.e(TAG, "camera launch failed", it)
            Toast.makeText(this, "No se pudo abrir la cámara", Toast.LENGTH_SHORT).show()
        }
    }

    /** Imagen elegida (galería o cámara) → adjunto pendiente del chat principal. */
    private fun attachChatImage(uri: Uri) {
            thread {
                val prepared = runCatching { com.me2.android.data.ChatImageHelper.prepareOutgoingImage(this, uri) }.getOrNull()
                runOnUiThread {
                    if (prepared == null) {
                        Toast.makeText(this, "No se pudo procesar la imagen", Toast.LENGTH_SHORT).show()
                        return@runOnUiThread
                    }
                    pendingChatImage = prepared
                    binding.pendingImageThumb.setImageBitmap(com.me2.android.data.ChatImageHelper.loadBitmap(prepared.localPath, 256))
                    binding.pendingImageBar.visibility = View.VISIBLE
                }
            }
        }

    private var pendingBackupPassphrase: String? = null

    private val backupExportLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri: Uri? ->
            val pass = pendingBackupPassphrase
            pendingBackupPassphrase = null
            if (uri == null || pass.isNullOrBlank()) return@registerForActivityResult
            com.me2.android.data.Me2BackupDialogHelper.writeExportToUri(this, currentSession.id, uri, pass)
        }

    private val backupImportLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri == null) return@registerForActivityResult
            com.me2.android.data.Me2BackupDialogHelper.promptImportPassphraseAndRestore(this, currentSession.id, uri) {
                runCatching { hydrateConversation() }
            }
        }

    private val galleryLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            if (res.resultCode == RESULT_OK) {
                val prompt = res.data?.getStringExtra(com.me2.android.ui.GeneratedGalleryActivity.EXTRA_VARIATION_PROMPT).orEmpty()
                if (prompt.isNotBlank()) {
                    binding.messageInput.setText(prompt)
                    binding.messageInput.setSelection(prompt.length)
                    binding.messageInput.requestFocus()
                }
            }
        }

    /** Verificación de edad en curso (un pedido de permiso por vez). */
    private var ageAuthInFlight = false

    /** Pantalla de Google del permiso de fecha de nacimiento. Rechazado/cancelado → Premium y Modo Adulto siguen bloqueados. */
    private val ageAuthLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
            ageAuthInFlight = false
            if (res.resultCode != RESULT_OK) {
                Log.i(TAG, "edad: permiso de fecha de nacimiento no concedido (${res.resultCode})")
                return@registerForActivityResult
            }
            val code = runCatching {
                com.google.android.gms.auth.api.identity.Identity.getAuthorizationClient(this)
                    .getAuthorizationResultFromIntent(res.data).serverAuthCode
            }.onFailure { Log.w(TAG, "edad: resultado inválido (${it.javaClass.simpleName})") }.getOrNull()
            submitAgeCode(code)
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) {
                Toast.makeText(this, getString(R.string.notification_permission_needed), Toast.LENGTH_SHORT).show()
            }
            // Un diálogo por vez: la ubicación se pide recién al cerrar el de notificaciones.
            notificationPermissionPending = false
            maybeRequestLocationPermission()
        }

    private val locationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) refreshDeviceLocation()
        }

    /**
     * Ubicación aproximada: se pide UNA sola vez (nunca durante la presentación). Si la niega, sigue la ciudad que
     * el usuario contó en el chat y no se vuelve a preguntar.
     */
    private var notificationPermissionPending = false

    private fun maybeRequestLocationPermission() {
        if (presentationSequenceActive || notificationPermissionPending || isFinishing) return
        // Primer contacto (Google): esperar a que la presentación termine o se descarte (maybePlayPresentation).
        if (::currentSession.isInitialized && ::sessionStorage.isInitialized &&
            !sessionStorage.isPresentationIntroCompleted()) return
        val prefs = getSharedPreferences(PREFS_PERMISSIONS, MODE_PRIVATE)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) return
        if (prefs.getBoolean(KEY_LOCATION_ASKED, false)) return
        prefs.edit().putBoolean(KEY_LOCATION_ASKED, true).apply()
        runCatching { locationPermissionLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION) }
    }

    /** Refresco de la ubicación del teléfono en Dispatchers.IO (throttle 30 min / 5 km) + clima del widget. */
    private fun refreshDeviceLocation() {
        if (!::currentSession.isInitialized) return
        val session = currentSession
        val app = applicationContext
        lifecycleScope.launch(Dispatchers.IO) {
            val fix = runCatching { com.me2.android.location.DeviceLocationProvider(app).refreshIfNeeded() }.getOrNull() ?: return@launch
            if ((session.authToken.isNullOrBlank() && !session.isDeviceSession) || !backendClient.isConfigured() || !backendClient.isOnline(app)) return@launch
            runCatching { backendClient.fetchWeatherLabel(session, fix.lat, fix.lon) }.getOrNull()?.let { label ->
                runCatching {
                    sessionStorage.saveLastTemperature(label)
                    Me2HomeWidgetProvider.refreshAll(app)
                }
            }
        }
    }

    /** Ubicación para el backend: la del teléfono si está fresca; si no, la ciudad contada en el chat. */
    private fun effectiveLocation(memory: com.me2.android.data.LocalMe2Memory): com.me2.android.data.LocalLocation? {
        val device = runCatching { com.me2.android.location.DeviceLocationStore(this).load() }.getOrNull()
        return com.me2.android.location.DeviceLocationPolicy.effective(device, memory.location, System.currentTimeMillis())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getString("me2_pending_camera_uri")?.let { pendingCameraUri = Uri.parse(it) }
        try {
            binding = ActivityMainBinding.inflate(layoutInflater)
            setContentView(binding.root)
            applyVideoContainerMaxWidth()
        } catch (error: Throwable) {
            Log.e(TAG, "Main inflate failed", error)
            LoginActivity.markMainLaunchFailed(this)
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }

        mediaLibrary = MediaLibrary(this)
        mediaHistory = com.me2.android.media.MediaHistory(this)
        clipCatalog = ClipCatalog(this).also { catalog ->
            runCatching { catalog.ensureDirs() }
            Log.i(TAG, "ClipCatalog ready; ApiConfig ${ApiConfig.readinessSummary()}")
        }
        sessionStorage = runCatching { SessionStorage(this) }.getOrElse {
            Log.e(TAG, "SessionStorage failed", it)
            LoginActivity.markMainLaunchFailed(this)
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }
        var session = runCatching { sessionStorage.loadUser() }.getOrNull()
        // Harden demo path: if prefs raced/missed but Intent carries demo_preview, recreate session.
        if (session == null && intent.getBooleanExtra(LoginActivity.EXTRA_DEMO_PREVIEW, false)) {
            val demo = UserSession.demoPreview()
            sessionStorage.saveUserCommit(demo)
            session = demo
        }
        if (session == null) {
            LoginActivity.markMainLaunchFailed(this)
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }
        currentSession = session

        try {
            localMemoryStore = LocalMemoryStore(this)
            alarmScheduler = Me2AlarmScheduler(this)
            notificationCoordinator = Me2NotificationCoordinator(this)
            initiativeStore = Me2InitiativeStore(this)
            initiativeScheduler = Me2InitiativeScheduler(this)

            runCatching { Me2NotificationChannels.ensure(this) }

            setupToolbar()
            setupChat()
            setupBitacora(currentSession)
            runCatching { setupDevMode() }.onFailure { Log.e(TAG, "setupDevMode failed", it) }
            reconcileBackendUserId()
            binding.videoContainer.clipToOutline = true
            com.me2.android.ui.AvatarTeclado(
                binding.videoContainer, resources.getDimensionPixelSize(R.dimen.video_container_height_teclado)
            ).observar(binding.root)
            runCatching { setupVideo() }.onFailure { Log.e(TAG, "setupVideo failed", it) }

            startedFromEmptyLocalMemory = runCatching {
                localMemoryStore.isEffectivelyEmpty(currentSession.id)
            }.getOrDefault(true)
            val launchedWithEvent = intent?.getStringExtra(Me2NotificationCoordinator.EXTRA_EVENT_TYPE) != null
            runCatching { hydrateConversation() }.onFailure { Log.e(TAG, "hydrateConversation failed", it) }
            if (!launchedWithEvent) runCatching { maybePlayPresentation() }
            // Permisos (notificaciones → ubicación) nunca durante la presentación: si arrancó, se piden al terminar.
            ensureNotificationPermission()
            runCatching {
                localMemoryStore.observe(currentSession.id).observe(this) { record ->
                    if (record != null) runCatching { hydrateConversation() }
                }
            }
            syncPremiumState()
            runCatching { handleIncomingIntent(intent) }
            // Alarmas/recordatorios/iniciativa: todo se re-arma desde disco (funciona offline y tras muerte del proceso).
            // Es trabajo de disco/AlarmManager sin UI: va a Dispatchers.IO para no bloquear el arranque (ANR).
            // El video del avatar y las frases offline no dependen de esto y siguen arrancando igual en el hilo principal.
            val bootSessionId = currentSession.id
            lifecycleScope.launch(Dispatchers.IO) {
                runCatching { alarmScheduler.restoreAll() }
                // Eventos del calendario del teléfono: aseguran sus avisos (24 h antes y a la hora), idempotente; cubre
                // eventos guardados antes de que existiera el aviso previo.
                runCatching { calendarStore.upcoming(bootSessionId).forEach { scheduleReminderFrom(it.toBackendJson()) } }
                runCatching { Me2SyncWorker.enqueueIfPending(this@MainActivity) }
                runCatching {
                    if (initiativeStore.isEnabled(bootSessionId)) {
                        Me2InitiativeTimer(this@MainActivity).restore(bootSessionId)
                        initiativeScheduler.ensureScheduled()
                        if (initiativeStore.snapshot(bootSessionId).optLong("ultimaInteraccion", 0L) <= 0L) {
                            initiativeStore.observeInteraction(bootSessionId)
                        }
                    }
                }.onFailure { Log.e(TAG, "initiative bootstrap failed", it) }
            }
            syncBackendAlarms()
            checkInHandler.postDelayed(checkInTick, 30_000L)
            // Mark launch stable after UI is up so a later crash does not immediately loop forever,
            // but a crash during onCreate leaves pending=true and Login stays put.
            checkInHandler.postDelayed({
                LoginActivity.markMainLaunchStable(this@MainActivity)
            }, 2_500L)
        } catch (error: Throwable) {
            Log.e(TAG, "Main onCreate failed", error)
            LoginActivity.markMainLaunchFailed(this)
            // Una sesión real nunca se borra por un fallo de UI (solo el cierre explícito la borra); la demo sí.
            if (currentSession.isDemo) runCatching { sessionStorage.clear() }
            Toast.makeText(this, "ME2 no pudo abrir la UI. Volvé a intentar desde login.", Toast.LENGTH_LONG).show()
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        if (!::binding.isInitialized) return
        // Barra superior con el estado real de red: ACTIVE ↔ OFFLINE (mismo estilo, solo cambia el texto).
        // El mismo callback dispara el envío de los mensajes escritos sin red: al pasar a ACTIVE (y en el primer
        // publish de start(), o sea al abrir la app con red) se mandan los pendientes al /chat.
        val monitor = networkMonitor ?: com.me2.android.net.NetworkStatusMonitor(this) { online ->
            if (::binding.isInitialized) binding.syncStatusText.setText(com.me2.android.net.NetworkStatusMonitor.labelFor(online))
            runCatching { onIdleLoopConnectivity(online) }
            if (online) runCatching { flushPendingOffline() }.onFailure { Log.e(TAG, "pendientes offline: no se pudo iniciar", it) }
        }.also { networkMonitor = it }
        monitor.start()
        com.me2.android.net.BackendReachability.addListener(reachabilityListener)
        com.me2.android.net.BackendReachability.start(this)
    }

    /** Banner "Sin conexión · reintentando…" según responda o no el backend; al volver, se oculta y se sincroniza. */
    private val reachabilityListener: (Boolean) -> Unit = { ok ->
        if (!::binding.isInitialized || isDestroyed) {
        } else {
            binding.offlineBanner.visibility = if (ok) View.GONE else View.VISIBLE
            if (!ok) binding.syncStatusText.setText(com.me2.android.net.NetworkStatusMonitor.labelFor(false))
            else {
                binding.syncStatusText.setText(com.me2.android.net.NetworkStatusMonitor.labelFor(true))
                if (::currentSession.isInitialized) {
                    runCatching { syncPremiumState() }
                    runCatching { flushPendingOffline() }
                }
            }
        }
    }

    override fun onStop() {
        welcomeStoppedAt = if (isChangingConfigurations) 0L else SystemClock.elapsedRealtime()
        if (::sessionStorage.isInitialized && !isChangingConfigurations) runCatching {
            getSharedPreferences(PREFS_WELCOME, MODE_PRIVATE).edit().putLong("stoppedAtWall", System.currentTimeMillis()).apply()
        }
        networkMonitor?.stop()
        com.me2.android.net.BackendReachability.removeListener(reachabilityListener)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (!::binding.isInitialized) return
        // Si seguía esperando la respuesta al volver, se vuelve a mostrar la barra (sin reiniciar el sondeo si sigue vivo).
        val rid = liveStatusRequestId
        val sess = liveStatusSession
        if (liveStatusInFlight && rid != null && sess != null) startLiveStatus(rid, liveStatusInitialLabel, sess)
        runCatching { Me2HomeWidgetProvider.onOpenedFromWidget(this, intent) }
        sessionStartedAt = SystemClock.elapsedRealtime()
        // Clips nuevos (drop-in en filesDir/ME2_MEDIA) se descubren sin tocar código.
        if (::mediaLibrary.isInitialized) {
            val library = mediaLibrary
            lifecycleScope.launch(Dispatchers.IO) { runCatching { library.refrescar() } }
        }
        if (!presentationSequenceActive && sessionStorage.isAvatarVideoEnabled()) {
            runCatching { restoreAvatarPresence(forceReload = currentAvatarClipId == null) }
        }
        if (sessionStorage.isAvatarVideoEnabled()) {
            player?.playWhenReady = true
            player?.volume = 1f
        } else {
            player?.playWhenReady = false
        }
        if (::currentSession.isInitialized) refreshDeviceLocation()
        // Checkout de Mercado Pago abierto y el usuario volvió (aunque haya cerrado el navegador a mano): refresca Premium.
        runCatching { maybeRefreshAfterCheckout() }.onFailure { Log.e(TAG, "refresco post-checkout", it) }
        if (::currentSession.isInitialized) {
            // Returning to foreground cancels a pending post-silence eval only if user is active;
            // observeInteraction is reserved for real chat/widget interactions.
            maybeAskSilenceCheckIn()
        }
        runCatching { maybeWelcomeBack() }.onFailure { Log.e(TAG, "volviste", it) }
        runCatching { maybeDeliverProjectReports() }.onFailure { Log.e(TAG, "reportes-proyectos", it) }
    }

    /**
     * Muestra la barra de estado en vivo (cerebrito rosa con haz eléctrico cian que late suave + texto gris)
     * y consulta GET /chat/status?requestId=… cada ~650 ms mientras /chat está en curso.
     * Si el backend es anterior (404) o falla, se queda con la etiqueta inicial: nunca rompe el chat.
     */
    private fun startLiveStatus(requestId: String, initialLabel: String, session: com.me2.android.data.UserSession) {
        if (!::binding.isInitialized) return
        val gen = liveStatusGeneration.incrementAndGet()
        liveStatusRequestId = requestId
        liveStatusInitialLabel = initialLabel
        liveStatusInFlight = true
        liveStatusSession = session
        showLiveStatusRow(initialLabel)
        thread(name = "me2-live-status") {
            while (liveStatusGeneration.get() == gen) {
                try { Thread.sleep(com.me2.android.ui.LiveChatStatus.POLL_INTERVAL_MS) } catch (_: InterruptedException) { break }
                if (liveStatusGeneration.get() != gen) break
                val label = try {
                    com.me2.android.ui.LiveChatStatus.normalizeRemoteLabel(backendClient.chatLiveStatus(session, requestId))
                } catch (_: Throwable) { null }
                if (label != null && liveStatusGeneration.get() == gen) {
                    runOnUiThread {
                        if (liveStatusGeneration.get() == gen && !isDestroyed && ::binding.isInitialized &&
                            binding.liveStatusRow.visibility == View.VISIBLE && binding.liveStatusText.text?.toString() != label
                        ) binding.liveStatusText.text = label
                    }
                }
            }
        }
    }

    private fun showLiveStatusRow(label: String) {
        if (!::binding.isInitialized) return
        val row = binding.liveStatusRow
        if (row.visibility != View.VISIBLE || binding.liveStatusText.text?.toString() != label) binding.liveStatusText.text = label
        row.visibility = View.VISIBLE
        // Haz eléctrico cian recorriendo el cerebrito rosa mientras ME2 trabaja.
        (binding.liveStatusIcon as? com.me2.android.ui.NeuralBrainView)?.startBeam()
    }

    /** Corta el sondeo, frena el latido y oculta la barra (respuesta, error, pausa o cierre). */
    private fun stopLiveStatus(finished: Boolean = true) {
        if (finished) { liveStatusInFlight = false; liveStatusRequestId = null }
        liveStatusGeneration.incrementAndGet()
        if (!::binding.isInitialized) return
        (binding.liveStatusIcon as? com.me2.android.ui.NeuralBrainView)?.stopBeam()
        binding.liveStatusRow.visibility = View.GONE
    }

    /** Volvió al frente (o se reabrió con sesión): saludo SALUDO + frase variada, por el gate de tipeo. */
    private fun setMainThinking(active: Boolean) {
        if (!::binding.isInitialized) return
        val pill = binding.mainThinkingPill
        pill.animate().cancel()
        if (active) {
            // Reemplazada por la barra de estado en vivo (liveStatusRow) sobre el campo de texto: no duplicar.
            pill.visibility = View.GONE
        } else {
            pill.alpha = 1f
            pill.visibility = View.GONE
        }
    }

    /** Entrega reportes nuevos que el Agente Orquestador de Proyectos dejó para el agente principal de ME2. */
    private fun maybeDeliverProjectReports() {
        if (!::currentSession.isInitialized || !::localMemoryStore.isInitialized) return
        val reportsStore = com.me2.android.projects.ProjectReportsStore(this)
        val unread = reportsStore.unreadReports(currentSession.id)
        if (unread.isEmpty()) return
        val text = if (unread.size == 1) {
            val r = unread.first()
            "Reporte de Proyectos (${r.projectName.ifBlank { "Proyecto" }}): ${r.summary}"
        } else {
            "Novedades del equipo de Proyectos:\n" + unread.takeLast(3).joinToString("\n") { r ->
                "• ${r.projectName.ifBlank { "Proyecto" }}: ${r.summary}"
            }
        }
        reportsStore.markDelivered(currentSession.id, unread.map { it.id })
        appendAssistantReply(text, "ONLINE", "SYNC", typewriter = false, applyAvatar = false)
    }

    private fun maybeWelcomeBack() {
        val prefs = getSharedPreferences(PREFS_WELCOME, MODE_PRIVATE)
        val now = SystemClock.elapsedRealtime()
        val ausenteMs = if (welcomeStoppedAt > 0L) now - welcomeStoppedAt else {
            // Reapertura en frío: ausencia según el reloj de pared guardado en onStop.
            val wall = prefs.getLong("stoppedAtWall", 0L)
            if (wall > 0L) (System.currentTimeMillis() - wall).coerceAtLeast(0L) else -1L
        }
        welcomeStoppedAt = 0L
        prefs.edit().remove("stoppedAtWall").apply()
        if (ausenteMs < 0L || !::currentSession.isInitialized || !::mediaLibrary.isInitialized) return
        val enCurso = presentationSequenceActive || typingPending.activo ||
            currentRequest?.subcategoria == "PENSANDO" || (::binding.isInitialized && !binding.sendButton.isEnabled)
        if (!com.me2.android.media.WelcomeBackPolicy.debeSaludar(1L, 1L + ausenteMs, false, enCurso)) return
        val idx = com.me2.android.media.WelcomeBackPolicy.elegirIndice(prefs.getInt("lastIdx", -1))
        prefs.edit().putInt("lastIdx", idx).apply()
        val text = com.me2.android.media.WelcomeBackPolicy.frase(idx, currentSession.greetingName)
        stopAwaitingUser()
        awaitingUser = true
        lastReplySub = com.me2.android.media.WelcomeBackPolicy.SUBCATEGORIA
        playTypingThen(com.me2.android.media.TypingGate.elegir(text, null),
            MediaRequest(MediaCategoria.SALUDOS, com.me2.android.media.WelcomeBackPolicy.SUBCATEGORIA)) {
            appendAssistantReply(text, "ONLINE", "SALUDO", applyAvatar = false)
        }
    }

    override fun onPause() {
        super.onPause()
        stopLiveStatus(finished = false)
        if (!::sessionStorage.isInitialized) return
        if (sessionStartedAt > 0L) {
            val elapsedMinutes = ((SystemClock.elapsedRealtime() - sessionStartedAt) / 60000L).coerceAtLeast(0L)
            if (elapsedMinutes > 0L) {
                sessionStorage.addUsageMinutes(elapsedMinutes)
            }
        }
        player?.playWhenReady = false
        if (::currentSession.isInitialized &&
            ::initiativeStore.isInitialized &&
            ::initiativeScheduler.isInitialized &&
            sessionStorage.loadUser()?.id == currentSession.id &&
            runCatching { initiativeStore.isEnabled(currentSession.id) }.getOrDefault(false)
        ) {
            // Leaving the app starts the 1-hour countdown toward server eval (server may ESPERAR).
            runCatching {
                initiativeStore.markPostSilenceEvalArmed(currentSession.id)
                initiativeScheduler.schedulePostSilenceEval()
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingCameraUri?.let { outState.putString("me2_pending_camera_uri", it.toString()) }
    }

    override fun onDestroy() {
        stopLiveStatus()
        esperandoHandler.removeCallbacks(esperandoTick)
        if (::binding.isInitialized) binding.root.removeCallbacks(typingTimeout)
        checkInHandler.removeCallbacks(checkInTick)
        checkInHandler.removeCallbacks(postPresentationSilenceRunnable)
        if (::binding.isInitialized) {
            runCatching { binding.playerView.player = null }
        }
        runCatching { player?.release() }
        player = null
        super.onDestroy()
    }

    private fun setupToolbar() {
        binding.drawerLayout.setScrimColor(ContextCompat.getColor(this, R.color.me2_drawer_scrim))
        // La fecha de la bitácora se recalcula cada vez que se abre el drawer (botón o deslizamiento).
        binding.drawerLayout.addDrawerListener(object : androidx.drawerlayout.widget.DrawerLayout.SimpleDrawerListener() {
            override fun onDrawerOpened(drawerView: View) {
                runCatching { renderBitacoraTexts(sessionStorage.loadUser() ?: currentSession) }
            }
        })
        binding.bitacoraButton.setOnClickListener {
            runCatching { renderBitacoraTexts(sessionStorage.loadUser() ?: currentSession) }
            binding.drawerLayout.openDrawer(GravityCompat.START)
        }
        binding.clearChatButton.setOnClickListener {
            localMemoryStore.clearConversationDisplay(currentSession.id)
            initiativeStore.clearActiveContext(currentSession.id)
            visibleConversation.clear()
            devConversation.clear()
            chatAdapter.submitList(visibleConversation.toList())
            Toast.makeText(this, "PANTALLA LIMPIA", Toast.LENGTH_SHORT).show()
        }
    }

    private fun setupChat() {
        chatAdapter = ChatAdapter(
            gifLoader = { url, target, done -> loadChatGif(url, target, done) },
            imageLoader = { ref, target, done -> loadChatImage(ref, target, done) },
            onImageClick = ::openImagePreviewDialog,
            onMessageLongPress = ::showMessageActions
        )
        binding.chatRecyclerView.layoutManager = LinearLayoutManager(this).apply {
            stackFromEnd = true
        }
        binding.chatRecyclerView.adapter = chatAdapter
        setupChatAutoScroll()
        binding.sendButton.setOnClickListener { sendMessage() }
        binding.attachImageButton.setOnClickListener { showAttachChooser() }
        binding.replyQuoteCancel.setOnClickListener { clearReplyQuote() }
        binding.pendingImageRemoveButton.setOnClickListener { clearPendingImage() }
        binding.chipExplainError.setOnClickListener { sendWithQuickChip("Explicame este error") }
        binding.chipToCode.setOnClickListener { sendWithQuickChip("Convertilo en código") }
        binding.chipDescribe.setOnClickListener { sendWithQuickChip("Describilo") }
        // Tecla "enviar" del teclado: mismo flujo que el botón (envía y oculta el teclado).
        binding.messageInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendMessage()
                true
            } else {
                false
            }
        }
        // El campo crece hasta 5 líneas y después scrollea; mantener siempre visible el cursor.
        binding.messageInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) { ensureMessageInputCursorVisible() }
        })
        binding.messageInput.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            ensureMessageInputCursorVisible()
        }
    }

    /** Deja la línea del cursor dentro del alto visible cuando el campo ya llegó a su tope de líneas. */
    private fun ensureMessageInputCursorVisible() {
        val input = binding.messageInput
        input.post {
            if (!::binding.isInitialized) return@post
            val layout = input.layout ?: return@post
            val cursor = input.selectionEnd.coerceIn(0, input.text?.length ?: 0)
            val line = layout.getLineForOffset(cursor)
            val lineTop = layout.getLineTop(line)
            val lineBottom = layout.getLineBottom(line)
            val visibleHeight = (input.height - input.compoundPaddingTop - input.compoundPaddingBottom).coerceAtLeast(0)
            val visibleTop = input.scrollY
            val visibleBottom = visibleTop + visibleHeight
            when {
                lineBottom > visibleBottom -> input.scrollTo(0, (lineBottom - visibleHeight).coerceAtLeast(0))
                lineTop < visibleTop -> input.scrollTo(0, lineTop.coerceAtLeast(0))
            }
        }
    }

    /**
     * Oculta el teclado al enviar un mensaje. Solo quita el foco del campo (sin deshabilitarlo):
     * al tocarlo de nuevo recupera el foco y el teclado se vuelve a abrir normalmente.
     */
    private fun hideKeyboardAfterSend() {
        val input = binding.messageInput
        input.clearFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(input.windowToken, 0)
    }


    /**
     * Interruptor AVATAR EN VIDEO. Apagado: pausa el reproductor y oculta el contenedor (GONE),
     * así el chat ocupa todo el alto de la pantalla. Encendido: lo vuelve a mostrar y reanuda el video.
     */
    private fun aplicarAvatarVideoEnabled(enabled: Boolean) {
        if (!::binding.isInitialized) return
        binding.videoContainer.visibility = if (enabled) View.VISIBLE else View.GONE
        if (!enabled) {
            runCatching { player?.playWhenReady = false }
            runCatching { player?.pause() }
            runCatching { player?.stop() }
            binding.playerView.visibility = View.INVISIBLE
            binding.crossfadeOverlay.visibility = View.GONE
            if (presentationSequenceActive) {
                presentationSequenceActive = false
                markPresentationSeen()
                setChatInputEnabled(true)
            }
            return
        }
        binding.playerView.visibility = View.VISIBLE
        if (player == null) {
            runCatching { setupVideo() }.onFailure { Log.e(TAG, "setupVideo failed", it) }
        } else {
            player?.playWhenReady = true
            player?.volume = 1f
            runCatching { fallbackToLoopNeutral(forceReload = true, resetStateLabel = currentAvatarClipId == null) }
        }
    }

    /** Explica cómo agregar el widget circular desde el selector de widgets (HyperOS lo lista en "Widgets de Android"). */
    private fun showHomeWidgetHelp(pinRequested: Boolean) {
        val message = when {
            Me2HomeWidgetProvider.isXiaomiFamily() -> getString(R.string.home_widget_pin_xiaomi)
            pinRequested -> getString(R.string.home_widget_pin_requested)
            else -> getString(R.string.home_widget_pin_manual)
        }
        runCatching {
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.home_widget_pin_title))
                .setMessage(message)
                .setPositiveButton(getString(R.string.home_widget_pin_ok), null)
                .show()
        }.onFailure { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
    }

    private fun setupBitacora(session: UserSession) {
        renderBitacoraTexts(session)
        binding.homeWidgetSwitch.setOnCheckedChangeListener(null)
        binding.homeWidgetSwitch.isChecked = sessionStorage.isHomeWidgetEnabled()
        binding.homeWidgetSwitch.setOnCheckedChangeListener { _, checked ->
            sessionStorage.setHomeWidgetEnabled(checked)
            Me2HomeWidgetProvider.ensureReceiverEnabled(this)
            Me2HomeWidgetProvider.refreshAll(this)
            if (checked) {
                // Pide anclarlo; en HyperOS/MIUI puede no pasar nada, así que siempre explicamos dónde encontrarlo.
                val requested = Me2HomeWidgetProvider.requestPin(this)
                val alreadyPlaced = runCatching {
                    android.appwidget.AppWidgetManager.getInstance(this).getAppWidgetIds(
                        android.content.ComponentName(this, Me2HomeWidgetProvider::class.java)
                    ).isNotEmpty()
                }.getOrDefault(false)
                if (!alreadyPlaced) showHomeWidgetHelp(requested)
            } else {
                Toast.makeText(this, getString(R.string.home_widget_off), Toast.LENGTH_SHORT).show()
            }
        }

        binding.avatarVideoSwitch.setOnCheckedChangeListener(null)
        binding.avatarVideoSwitch.isChecked = sessionStorage.isAvatarVideoEnabled()
        binding.avatarVideoSwitch.setOnCheckedChangeListener { _, checked ->
            sessionStorage.setAvatarVideoEnabled(checked)
            aplicarAvatarVideoEnabled(checked)
        }

        binding.projectsButton.setOnClickListener {
            binding.drawerLayout.closeDrawer(GravityCompat.START)
            startActivity(android.content.Intent(this, com.me2.android.projects.ProjectsActivity::class.java))
        }
        binding.bitacoraProductoraButton.setOnClickListener {
            binding.drawerLayout.closeDrawer(GravityCompat.START)
            startActivity(android.content.Intent(this, com.me2.android.projects.ProductoraVideoActivity::class.java))
        }
        binding.bitacoraDownloadsButton.setOnClickListener {
            binding.drawerLayout.closeDrawer(GravityCompat.START)
            startActivity(android.content.Intent(this, com.me2.android.projects.DownloadsActivity::class.java))
        }
        binding.generatedGalleryButton.setOnClickListener {
            binding.drawerLayout.closeDrawer(GravityCompat.START)
            galleryLauncher.launch(android.content.Intent(this, com.me2.android.ui.GeneratedGalleryActivity::class.java))
        }
        binding.profilePhotoFrame.setOnClickListener { profilePhotoPicker.launch("image/*") }
        binding.editProfileButton.setOnClickListener { profilePhotoPicker.launch("image/*") }
        refreshProfilePhoto()

        binding.signOutButton.setOnClickListener {
            val shouldBackup =
                currentSession.isPremium &&
                    !(currentSession.authToken.isNullOrBlank() && !currentSession.isDeviceSession) &&
                    backendClient.isConfigured() &&
                    backendClient.isOnline(this)

            if (shouldBackup) {
                performPremiumBackup { completeSignOut() }
            } else {
                completeSignOut()
            }
        }
    }

    /** Bitácora: nombre, AVATAR // nombre (si se conoce), fecha local dd/MM/yyyy, MAIL y enlace con un decimal. Sin plan/premium. */
    private fun renderBitacoraTexts(session: UserSession) {
        val avatarName = runCatching { localMemoryStore.load(session.id).characterName }.getOrNull()
        val content = BitacoraContent.build(session.displayName, session.email, session.id, avatarName, session.usageMinutes)
        binding.userNameText.text = content.userName
        binding.avatarNameText.text = content.avatarLine.orEmpty()
        binding.avatarNameText.visibility = if (content.avatarLine == null) View.GONE else View.VISIBLE
        binding.nodeIdText.text = content.dateLine
        binding.mailText.text = content.mailLine
        binding.linkText.text = content.linkLabel
        binding.linkProgressBar.progress = content.linkProgressTenths
    }


    @androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
    private fun setupVideo() {
        if (!ENABLE_VIDEO_PLAYER || !sessionStorage.isAvatarVideoEnabled()) {
            // Video apagado: se oculta el contenedor entero (GONE) para que el chat use todo el alto.
            binding.videoContainer.visibility = View.GONE
            binding.playerView.visibility = View.INVISIBLE
            binding.crossfadeOverlay.visibility = View.GONE
            player = null
            return
        }
        binding.videoContainer.visibility = View.VISIBLE
        binding.playerView.visibility = View.VISIBLE
        if (!::binding.isInitialized) return
        runCatching {
            val builder = ExoPlayer.Builder(this)
                // Audio de los clips activo (volumen 1.0) SIN pedir foco de audio: no pausa/atenúa la música de otras apps.
                .setAudioAttributes(
                    androidx.media3.common.AudioAttributes.Builder()
                        .setUsage(androidx.media3.common.C.USAGE_MEDIA)
                        .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE)
                        .build(),
                    /* handleAudioFocus = */ false
                )
            runCatching {
                builder.javaClass.methods
                    .firstOrNull { it.name == "setUsePlatformDiagnostics" && it.parameterCount == 1 }
                    ?.invoke(builder, false)
            }
            player = builder.build().also { exoPlayer ->
                binding.playerView.player = exoPlayer
                binding.playerView.setKeepContentOnPlayerReset(true)
                binding.playerView.setShutterBackgroundColor(Color.TRANSPARENT)
                exoPlayer.repeatMode = Player.REPEAT_MODE_OFF
                exoPlayer.volume = 1f
                exoPlayer.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_ENDED) {
                            if (transitions.overlayVisible) return
                            val cmd = transitions.onClipEnded()
                            if (cmd is com.me2.android.media.TransitionSequencer.Cmd.Start) startAvatarClip(exoPlayer, cmd.clip)
                            else if (!transitions.hasPending) handleAvatarPlaybackEnded()
                        }
                    }

                    override fun onRenderedFirstFrame() {
                        if (transitions.onFirstFrame()) fadeOutCrossfadeOverlay()
                    }

                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                            val cmd = transitions.onClipEnded()
                            if (cmd is com.me2.android.media.TransitionSequencer.Cmd.Start) { startAvatarClip(exoPlayer, cmd.clip); return }
                        }
                        // Loop de reposo: pasó solo (sin corte) al clip encolado → se encola el siguiente.
                        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
                            runCatching { onIdleClipAdvanced(mediaItem) }.onFailure {
                                Log.e(TAG, "loop de reposo: no se pudo encolar", it)
                                runCatching { fallbackToLoopNeutral(forceReload = true) }
                            }
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        Log.e("Me2Avatar", "Fallo reproduccion avatar: ${error.errorCodeName}")
                        if (presentationSequenceActive && avatarMode == AvatarState.PRESENTACION) {
                            // Skip failed clip; continue sequence or finish so input is not stuck.
                            runCatching { handleAvatarPlaybackEnded() }
                        } else {
                            runCatching { fallbackToLoopNeutral(forceReload = true) }
                        }
                    }
                })
                fallbackToLoopNeutral(forceReload = true, resetStateLabel = true)
            }
        }.onFailure {
            Log.e(TAG, "ExoPlayer init failed", it)
            player = null
            runCatching {
            }
        }
    }

    private fun seedConversation() {
        if (fullConversation.isNotEmpty()) return
        val intro = localMemoryStore.load(currentSession.id).characterName
            ?.let { "Hola. Podés llamarme $it." }
            ?: "Hola. Estoy lista para acompañarte."
        localMemoryStore.appendAssistantMessage(currentSession.id, intro)
        fullConversation += ChatMessage(intro, true, timestamp = localMemoryStore.lastConversationTimestamp(currentSession.id))
        visibleConversation += fullConversation
        renderConversation()
    }

    private fun hydrateConversation() {
        val memory = localMemoryStore.load(currentSession.id)
        if (memory.conversation.isEmpty()) {
            // Primer contacto: chat vacío (presentación + silencio). El demo agrega su saludo recién cuando la
            // presentación ya se vio (si no, el saludo haría creer que ya hubo conversación y la salteaba).
            if (currentSession.isDemo && sessionStorage.isPresentationIntroCompleted()) {
                seedConversation()
            } else {
                fullConversation.clear()
                visibleConversation.clear()
                renderConversation()
            }
            return
        }

        fullConversation.clear()
        visibleConversation.clear()
        memory.conversation.forEach { entry ->
            val text = if (entry.role == "user") {
                entry.text.uppercase(Locale.getDefault())
            } else {
                entry.text
            }
            val isMe2 = entry.role != "user"
            val message = ChatMessage(
                text = text,
                fromMe2 = isMe2,
                reaction = entry.reaction,
                gifUrl = if (isMe2) entry.gifUrl else null,
                imagePath = entry.imagePath,
                timestamp = entry.timestamp,
                quotedAuthor = entry.quotedAuthor,
                quotedText = entry.quotedText
            )
            fullConversation += message
            if (entry.timestamp > memory.hiddenConversationThrough) visibleConversation += message
        }
        if (avatarMode == AvatarState.LOOP_NEUTRAL) {
        }
        visibleConversation += devConversation
        renderConversation()
    }

    private fun clearPendingImage() {
        pendingChatImage = null
        binding.pendingImageThumb.setImageDrawable(null)
        binding.pendingImageBar.visibility = View.GONE
    }

    private fun sendWithQuickChip(prompt: String) {
        if (pendingChatImage == null) return
        binding.messageInput.setText(prompt)
        sendMessage()
    }

    // ---------------------------------------------------------------------------------------------
    // Long-press sobre una burbuja: Comentar / Responder · Copiar · Borrar.
    // ---------------------------------------------------------------------------------------------

    private var pendingReply: ChatMessage? = null

    private fun quotePreviewOf(message: ChatMessage): String {
        val text = message.text.replace(Regex("\\s+"), " ").trim()
        if (text.isNotEmpty()) return text.take(140)
        if (!message.imagePath.isNullOrBlank() || !message.imageUrl.isNullOrBlank()) return "[Imagen]"
        if (!message.gifUrl.isNullOrBlank()) return "[GIF]"
        return "[Mensaje]"
    }

    private fun showMessageActions(message: ChatMessage) {
        val options = arrayOf("Comentar / Responder", "Copiar", "Borrar")
        val builder = androidx.appcompat.app.AlertDialog.Builder(this)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> startReplyQuote(message)
                    1 -> copyMessageText(message)
                    2 -> confirmDeleteMessage(message)
                }
            }
        // Mensajes de ME2: fila de reacciones rápidas arriba de las acciones.
        if (!message.fromMe2) {
            builder.show()
            return
        }
        val dialog = builder.create()
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER
            setPadding(dp(8), dp(12), dp(8), dp(4))
        }
        val actual = com.me2.android.ui.MessageReactions.validar(message.reaction)
        for (emoji in com.me2.android.ui.MessageReactions.RAPIDAS) {
            row.addView(TextView(this).apply {
                text = emoji
                textSize = 22f
                gravity = android.view.Gravity.CENTER
                setPadding(dp(6), dp(6), dp(6), dp(6))
                if (emoji == actual) {
                    setBackgroundResource(R.drawable.bg_reaction_pill)
                    alpha = 1f
                } else alpha = 0.9f
                contentDescription = "Reaccionar " + emoji
                setOnClickListener {
                    dialog.dismiss()
                    toggleMe2Reaction(message, emoji)
                }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        dialog.setCustomTitle(row)
        dialog.show()
    }

    /** Reacción del usuario sobre una burbuja de ME2: misma la quita, otra la reemplaza. Se persiste. */
    private fun toggleMe2Reaction(message: ChatMessage, emoji: String) {
        val nueva = com.me2.android.ui.MessageReactions.alternar(message.reaction, emoji)
        fun apply(list: MutableList<ChatMessage>) {
            val idx = list.indexOfFirst { it === message }.takeIf { it >= 0 }
                ?: list.indexOfLast { it.fromMe2 && message.timestamp > 0L && it.timestamp == message.timestamp }
            if (idx >= 0) list[idx] = list[idx].copy(reaction = nueva, popReaction = nueva != null)
        }
        apply(fullConversation)
        apply(visibleConversation)
        if (message.timestamp > 0L && ::localMemoryStore.isInitialized && ::currentSession.isInitialized) {
            runCatching { localMemoryStore.setReactionOnMessage(currentSession.id, message.timestamp, nueva) }
        }
        renderConversation()
    }

    private fun startReplyQuote(message: ChatMessage) {
        pendingReply = message
        binding.replyQuoteAuthor.text = "Respondiendo a " + if (message.fromMe2) "ME2" else "vos"
        binding.replyQuotePreview.text = quotePreviewOf(message)
        binding.replyQuoteBar.visibility = View.VISIBLE
        binding.messageInput.requestFocus()
    }

    private fun clearReplyQuote() {
        pendingReply = null
        if (::binding.isInitialized) binding.replyQuoteBar.visibility = View.GONE
    }

    private fun copyMessageText(message: ChatMessage) {
        val text = message.text.ifBlank { quotePreviewOf(message) }
        val clipboard = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("ME2", text))
        Toast.makeText(this, "Mensaje copiado", Toast.LENGTH_SHORT).show()
    }

    private fun confirmDeleteMessage(message: ChatMessage) {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Borrar mensaje")
            .setMessage("¿Querés borrar este mensaje? No se puede deshacer.")
            .setPositiveButton("Borrar") { _, _ -> deleteMessage(message) }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun deleteMessage(message: ChatMessage) {
        if (pendingReply === message) clearReplyQuote()
        val isDev = devConversation.any { it === message }
        visibleConversation.removeAll { it === message }
        devConversation.removeAll { it === message }
        fullConversation.removeAll { it === message }
        var imagePath = message.imagePath
        if (!isDev && message.timestamp > 0L) {
            val removed = runCatching { localMemoryStore.deleteConversationMessage(currentSession.id, message.timestamp) }.getOrNull()
            if (imagePath.isNullOrBlank()) imagePath = removed?.imagePath
        }
        // Borra el archivo local de la imagen solo si ningún otro mensaje ni la galería lo siguen usando.
        if (!imagePath.isNullOrBlank()) {
            val path = imagePath
            val usedInChat = fullConversation.any { it.imagePath == path } ||
                runCatching { localMemoryStore.conversationUsesImage(currentSession.id, path) }.getOrDefault(false)
            val usedInGallery = runCatching {
                com.me2.android.data.GeneratedGalleryStore(this).listAllForBackup(currentSession.id).any { it.localPath == path }
            }.getOrDefault(false)
            if (!usedInChat && !usedInGallery) runCatching { java.io.File(path).delete() }
        }
        renderConversation()
        Toast.makeText(this, "Mensaje borrado", Toast.LENGTH_SHORT).show()
    }

    private fun sendMessage() {
        if (!binding.messageInput.isEnabled) return
        val attached = pendingChatImage
        val rawContent = binding.messageInput.text?.toString()?.trim().orEmpty()
        val content = if (rawContent.isEmpty() && attached != null) "Describí esta imagen." else rawContent
        if (content.isEmpty()) return
        hideKeyboardAfterSend()
        if (devModeActive()) {
            clearReplyQuote()
            clearPendingImage()
            sendDevMessage(content)
            return
        }
        cancelPostPresentationSilence()
        val initiative = initiativeStore.activeContext(currentSession.id)

        val visibleUserText = content.uppercase(Locale.getDefault())
        val reply = pendingReply
        val quotedAuthor = reply?.let { if (it.fromMe2) "ME2" else "Vos" }
        val quotedText = reply?.let { quotePreviewOf(it) }
        localMemoryStore.appendUserMessage(
            currentSession.id, content, imagePath = attached?.localPath,
            quotedAuthor = quotedAuthor, quotedText = quotedText
        )
        val userMessage = ChatMessage(
            visibleUserText, false, imagePath = attached?.localPath,
            timestamp = localMemoryStore.lastConversationTimestamp(currentSession.id),
            quotedAuthor = quotedAuthor.takeIf { quotedText != null },
            quotedText = quotedText
        )
        fullConversation += userMessage
        visibleConversation += userMessage
        clearReplyQuote()
        val backendContent = if (quotedText != null) {
            com.me2.android.data.LocalConversationEntry(
                role = "user", text = content, timestamp = 0L, quotedAuthor = quotedAuthor, quotedText = quotedText
            ).withQuotePrefix().text
        } else content
        clearPendingImage()
        initiativeStore.observeInteraction(currentSession.id)
        initiativeScheduler.cancelPostSilenceEval()
        initiative?.let { initiativeStore.responded(currentSession.id, it.getString("id"), responseText = content) }
        binding.messageInput.text?.clear()
        // Protocolo despertador: la alarma solo se considera respondida cuando el usuario envía un INPUT en el Chat.
        val alarmaRespondida = answerPendingAlarms()
        runCatching { Me2InitiativeTimer(this).arm(currentSession.id) }
        // Mientras ME2 procesa: estado de conversación (PENSANDO → fallback neutral si no hay clip).
        // Sin red no hay "pensando": el contenedor queda en el pool neutral/escribiendo (replyOffline).
        stopAwaitingUser()
        if (backendClient.isOnline(this)) playAvatarRequest(MediaRequest(MediaCategoria.CONVERSACION, "PENSANDO"))
        renderConversation(forceBottom = true)
        dispatchChat(backendContent, initiative, alarmaRespondida, attached)
    }

    // ---------------------------------------------------------------------------------------------
    // MODO DEV: chat con OpenCode + Ollama en la PC de casa (puente me2-bridge por Tailscale).
    // Se desbloquea con long-press en la fecha de la Bitácora (nodeIdText). Con Modo Dev apagado, ME2 funciona igual.
    // ---------------------------------------------------------------------------------------------

    private fun devModeActive(): Boolean = BuildConfig.DEBUG && runCatching { devSettings.enabled }.getOrDefault(false)

    private fun setupDevMode() {
        if (!BuildConfig.DEBUG) {
            binding.devModeSection.visibility = View.GONE
            return
        }
        val settings = devSettings
        binding.nodeIdText.setOnLongClickListener {
            val show = binding.devModeSection.visibility != View.VISIBLE
            if (!show && settings.enabled) {
                Toast.makeText(this, "Apagá Modo Dev antes de ocultar la sección", Toast.LENGTH_SHORT).show()
                return@setOnLongClickListener true
            }
            settings.unlocked = show
            binding.devModeSection.visibility = if (show) View.VISIBLE else View.GONE
            Toast.makeText(this, if (show) "MODO DEV visible" else "MODO DEV oculto", Toast.LENGTH_SHORT).show()
            true
        }
        binding.devModeSection.visibility = if (settings.unlocked || settings.enabled) View.VISIBLE else View.GONE

        binding.devBridgeUrlInput.setText(settings.baseUrl)
        binding.devBridgeTokenInput.setText(settings.token)
        val saveFields = {
            settings.baseUrl = binding.devBridgeUrlInput.text?.toString().orEmpty().ifBlank { Me2BridgeClient.DEFAULT_BASE_URL }
            settings.token = binding.devBridgeTokenInput.text?.toString().orEmpty()
        }
        val focusSaver = View.OnFocusChangeListener { _, hasFocus -> if (!hasFocus) saveFields() }
        binding.devBridgeUrlInput.onFocusChangeListener = focusSaver
        binding.devBridgeTokenInput.onFocusChangeListener = focusSaver

        devRepoOptions = (listOf("") + settings.knownRepos + listOf(settings.selectedRepo)).filterIndexed { i, v -> i == 0 || v.isNotBlank() }.distinct()
        renderDevRepoSpinner()

        binding.devModeSwitch.setOnCheckedChangeListener(null)
        binding.devModeSwitch.isChecked = settings.enabled
        binding.devModeSwitch.setOnCheckedChangeListener { _, checked ->
            saveFields()
            if (checked && settings.token.isBlank()) {
                Toast.makeText(this, "Pegá primero el token del puente", Toast.LENGTH_SHORT).show()
                binding.devModeSwitch.isChecked = false
                return@setOnCheckedChangeListener
            }
            settings.enabled = checked
            updateDevModeIndicator()
        }

        binding.devTestButton.setOnClickListener {
            saveFields()
            val url = settings.baseUrl
            val token = settings.token
            if (token.isBlank()) {
                binding.devStatusText.text = "Falta el token del puente"
                return@setOnClickListener
            }
            binding.devTestButton.isEnabled = false
            binding.devStatusText.text = "Probando conexión…"
            thread(name = "me2-dev-health") {
                val result = runCatching {
                    val health = Me2BridgeClient.checkHealth(url, token)
                    health to Me2BridgeClient.listRepos(url, token)
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    binding.devTestButton.isEnabled = true
                    result.onSuccess { (health, repos) ->
                        settings.knownRepos = repos.map { it.name }
                        devRepoOptions = (listOf("") + repos.map { it.name }).distinct()
                        renderDevRepoSpinner()
                        binding.devStatusText.text = "OK · " + health.host + " · " + repos.size + " repo(s) en " + health.reposDir
                    }.onFailure { e ->
                        binding.devStatusText.text = "Error: " + devErrorText(e)
                    }
                }
            }
        }

        binding.devNewSessionButton.setOnClickListener {
            val repo = settings.selectedRepo
            settings.clearSessionId(repo)
            Toast.makeText(this, "Nueva sesión para " + repo.ifBlank { "~/proyectos" }, Toast.LENGTH_SHORT).show()
        }
        updateDevModeIndicator()
    }

    private fun renderDevRepoSpinner() {
        val labels = devRepoOptions.map { it.ifBlank { "(sin repo / ~/proyectos)" } }
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        binding.devRepoSpinner.adapter = adapter
        binding.devRepoSpinner.onItemSelectedListener = null
        binding.devRepoSpinner.setSelection(devRepoOptions.indexOf(devSettings.selectedRepo).coerceAtLeast(0))
        binding.devRepoSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                devRepoOptions.getOrNull(position)?.let { devSettings.selectedRepo = it }
                updateDevModeIndicator()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun updateDevModeIndicator() {
        if (!::binding.isInitialized) return
        val on = devModeActive()
        val repo = runCatching { devSettings.selectedRepo }.getOrDefault("").ifBlank { "~/proyectos" }
        binding.devModeBadge.visibility = if (on) View.VISIBLE else View.GONE
        binding.devModeBadge.text = "DEV · " + repo
        binding.messageInput.hint = if (on) "Modo Dev · " + repo else getString(R.string.message_hint)
    }

    private fun devErrorText(e: Throwable): String = when (e) {
        is java.net.SocketTimeoutException -> "la PC no respondió a tiempo (¿Tailscale activo?)"
        is java.net.ConnectException, is java.net.NoRouteToHostException, is java.net.UnknownHostException ->
            "no se pudo conectar con la PC (¿Tailscale activo y el puente corriendo?)"
        else -> (e.javaClass.simpleName + ": " + e.message.orEmpty()).take(160)
    }

    /** Envío en Modo Dev: no guarda nada en la memoria de ME2 ni dispara iniciativa/alarmas. */
    private fun sendDevMessage(content: String) {
        cancelPostPresentationSilence()
        val userBubble = ChatMessage(content, false)
        visibleConversation += userBubble
        devConversation += userBubble
        binding.messageInput.text?.clear()
        stopAwaitingUser()
        playAvatarRequest(MediaRequest(MediaCategoria.CONVERSACION, "PENSANDO"))
        renderConversation(forceBottom = true)

        val settings = devSettings
        val url = settings.baseUrl
        val token = settings.token
        val repo = settings.selectedRepo
        val sessionId = settings.sessionId(repo)
        if (token.isBlank()) {
            appendDevReply("Modo Dev: falta el token del puente (Bitácora → MODO DEV).")
            return
        }
        binding.sendButton.isEnabled = false
        thread(name = "me2-dev-chat") {
            val result = runCatching { Me2BridgeClient.sendChat(url, token, content, repo.ifBlank { null }, sessionId) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                binding.sendButton.isEnabled = true
                result.onSuccess { r ->
                    r.sessionId?.let { settings.saveSessionId(repo, it) }
                    val reply = r.reply.trim()
                    when {
                        r.ok && reply.isNotBlank() -> appendDevReply(reply)
                        r.ok -> appendDevReply("(OpenCode terminó sin texto de respuesta)")
                        else -> {
                            val detalle = r.error?.take(300) ?: "error desconocido"
                            appendDevReply((if (reply.isNotBlank()) reply + "\n\n" else "") + "Modo Dev: OpenCode falló — " + detalle)
                        }
                    }
                }.onFailure { e ->
                    Log.e(TAG, "Modo Dev: falló el envío al puente (" + e.javaClass.simpleName + ")")
                    appendDevReply("Modo Dev: " + devErrorText(e))
                }
            }
        }
    }

    private fun appendDevReply(text: String) {
        val bubble = ChatMessage(text, true, animateTypewriter = true)
        devConversation += bubble
        visibleConversation += bubble
        fallbackToLoopNeutral()
        renderConversation()
    }

    /** true mientras el usuario está mirando el final del chat (o muy cerca): solo entonces se auto-scrollea. */
    private var chatPinnedToBottom = true
    private var lastRenderedCount = 0

    private fun isChatNearBottom(): Boolean {
        val rv = binding.chatRecyclerView
        val lm = rv.layoutManager as? LinearLayoutManager ?: return true
        val count = chatAdapter.itemCount
        if (count == 0) return true
        val last = lm.findLastVisibleItemPosition()
        if (last == RecyclerView.NO_POSITION) return true
        if (last < count - 1) return false
        val lastView = lm.findViewByPosition(last) ?: return true
        // Cerca del final si el borde inferior del último mensaje está a menos de ~96dp del fondo visible.
        val slack = (96 * resources.displayMetrics.density).toInt()
        return lastView.bottom <= rv.height - rv.paddingBottom + slack
    }

    private fun setupChatAutoScroll() {
        val rv = binding.chatRecyclerView
        rv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) chatPinnedToBottom = isChatNearBottom()
            }
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                // Al subir leyendo historial se suelta el anclaje; al volver abajo se recupera.
                if (dy < 0) chatPinnedToBottom = false else if (dy > 0 && isChatNearBottom()) chatPinnedToBottom = true
            }
        })
        // Teclado abre/cierra (adjustResize) o cambia el alto visible: si estaba abajo, seguir abajo.
        rv.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if ((bottom - top) != (oldBottom - oldTop) && chatPinnedToBottom) scrollChatToBottom(smooth = false)
        }
    }

    private fun scrollChatToBottom(smooth: Boolean) {
        val rv = binding.chatRecyclerView
        rv.post {
            val count = chatAdapter.itemCount
            if (count <= 0) return@post
            if (smooth) rv.smoothScrollToPosition(count - 1) else rv.scrollToPosition(count - 1)
            // Asegura que se vea el final del último mensaje aunque sea alto (imagen, traza).
            rv.post {
                val lm = rv.layoutManager as? LinearLayoutManager ?: return@post
                val v = lm.findViewByPosition(count - 1) ?: return@post
                val overflow = v.bottom - (rv.height - rv.paddingBottom)
                if (overflow > 0) rv.scrollBy(0, overflow)
            }
        }
    }

    /**
     * Redibuja el chat. [forceBottom] = true cuando el usuario envía o al cargar el chat.
     * Si llegan mensajes nuevos y el usuario estaba leyendo historial (lejos del final), no se lo arrastra abajo.
     */
    private fun renderConversation(forceBottom: Boolean = false) {
        val previousCount = lastRenderedCount
        val wasNearBottom = chatPinnedToBottom || isChatNearBottom()
        chatAdapter.submitList(visibleConversation.toList())
        val newCount = chatAdapter.itemCount
        lastRenderedCount = newCount
        val grew = newCount > previousCount
        if (forceBottom || previousCount == 0 || !grew || wasNearBottom) {
            if (forceBottom) chatPinnedToBottom = true
            scrollChatToBottom(smooth = grew && previousCount > 0 && !forceBottom)
        }
    }

    private fun maybeAskSilenceCheckIn() {
        if (!::currentSession.isInitialized || !::initiativeStore.isInitialized) return
        val userId = currentSession.id
        // Consultas Room del check-in (cada 30 s) en Dispatchers.IO; la frase se agrega en el hilo principal como antes.
        lifecycleScope.launch {
            val ask = withContext(Dispatchers.IO) {
                runCatching {
                    initiativeStore.isEnabled(userId) && initiativeStore.shouldAskCheckIn(userId) &&
                        initiativeStore.markCheckInAsked(userId).let { true }
                }.getOrDefault(false)
            }
            if (!ask || userId != currentSession.id) return@launch
            appendSilenceCheckIn()
            // After check-in without response, arm 1h countdown toward server eval.
            withContext(Dispatchers.IO) {
                runCatching {
                    initiativeStore.markPostSilenceEvalArmed(userId)
                    initiativeScheduler.schedulePostSilenceEval()
                }
            }
        }
    }

    /**
     * Check-in de silencio: la voz es de Dolphin. Con red no se escribe texto fijo (la evaluación de iniciativa del
     * servidor, ya armada, genera el mensaje con el LLM). Sin red: frase del banco offline aprobado.
     */
    private fun appendSilenceCheckIn() {
        if (backendClient.isConfigured() && backendClient.isOnline(this)) return
        val nombre = currentSession.greetingName
        val phrase = runCatching {
            com.me2.android.offline.OfflinePhrases(this).pick(com.me2.android.offline.OfflinePhraseBank.INICIO, mapOf("nombre" to nombre))
        }.getOrNull() ?: return
        localMemoryStore.appendAssistantMessage(currentSession.id, phrase.text)
        hydrateConversation()
    }

    private fun dispatchChat(
        content: String,
        initiative: JSONObject? = null,
        alarmaRespondida: JSONObject? = null,
        attachedImage: com.me2.android.data.ChatImageHelper.PreparedImage? = null
    ) {
        val backendReady = backendClient.isConfigured() && backendClient.isOnline(this)
        // Demo opens without Google. If backend is up, still hit /chat so LLM can be tested.
        // If backend is down, keep a local demo reply (no crash).
        // Sin red (también en demo): frase offline del banco + mensaje marcado pendiente.
        // También si el último sondeo vio que el backend no responde (red sí, servidor apagado): respuesta amable ya.
        if (!backendClient.isOnline(this) || com.me2.android.net.BackendReachability.reachable == false) {
            if (backendClient.isOnline(this)) com.me2.android.net.BackendReachability.probeNow()
            replyOffline()
            return
        }
        if (currentSession.isDemo && !backendReady) {
            Log.w(TAG, "chat demo sin backend: configurado=${backendClient.isConfigured()}")
            appendAssistantReply(
                getString(R.string.demo_chat_notice),
                "DEMO",
                "DEMO_LOOP",
                typewriter = true
            )
            return
        }
        if (!currentSession.isDemo && !currentSession.isDeviceSession && (currentSession.authToken.isNullOrBlank() && !currentSession.isDeviceSession)) {
            replyOffline()
            return
        }
        if (!backendReady) {
            replyOffline()
            return
        }

        val memorySnapshot = localMemoryStore.load(currentSession.id)
        binding.sendButton.isEnabled = false
        setMainThinking(true)
        val liveRequestId = java.util.UUID.randomUUID().toString()
        val liveSession = currentSession
        startLiveStatus(
            liveRequestId,
            com.me2.android.ui.LiveChatStatus.initialLabel(attachedImage != null, content),
            liveSession
        )
        thread {
            runCatching {
                val diag = com.me2.android.notifications.Me2AlarmDiag.pending(this@MainActivity)
                val projReports = com.me2.android.projects.ProjectReportsStore(this@MainActivity).recentForBackend(currentSession.id)
                backendClient.sendChat(currentSession, memorySnapshot, content, initiative, effectiveLocation(memorySnapshot), alarmaRespondida,
                    calendarStore.backendContext(currentSession.id), diag, projectReports = projReports,
                    imageBase64 = attachedImage?.base64, imageMimeType = attachedImage?.mimeType,
                    requestId = liveRequestId)
                    .also { com.me2.android.notifications.Me2AlarmDiag.ack(this@MainActivity, diag?.length() ?: 0) }
            }.onSuccess { result ->
                runOnUiThread {
                    if (liveStatusRequestId == liveRequestId) stopLiveStatus()
                    binding.sendButton.isEnabled = true
                    setMainThinking(false)
                    applyChatResult(result)
                }
            }.onFailure { error ->
                // Nunca ocultar el error real detrás del aviso del demo.
                Log.e(TAG, "chat: falló el envío al backend (${error.javaClass.simpleName})", error)
                com.me2.android.net.BackendReachability.probeNow()
                runOnUiThread {
                    if (liveStatusRequestId == liveRequestId) stopLiveStatus()
                    binding.sendButton.isEnabled = true
                    setMainThinking(false)
                    if (currentSession.isDemo) {
                        // En debug se agrega el tipo de error (diagnóstico en el teléfono real, sin adb).
                        appendAssistantReply(
                            getString(R.string.demo_chat_notice),
                            "DEMO",
                            "DEMO_LOOP",
                            typewriter = true
                        )
                    } else {
                        replyOffline()
                    }
                }
            }
        }
    }

    /**
     * Respuesta del orquestador → chat/avatar/memoria (compartido por el envío normal y el de pendientes offline).
     * [clearAllPending]: el envío normal desmarca todo lo pendiente (viajó como contexto reciente); el de pendientes
     * ya desmarcó exactamente lo que mandó.
     */
    private fun applyChatResult(result: com.me2.android.net.BackendChatResult, clearAllPending: Boolean = true) {
        adultUnlockedNow = result.adultMode?.unlocked == true
        applyChatActions(result.actions)
        result.memoryFacts?.let { facts ->
            runCatching { localMemoryStore.applyBackendFacts(currentSession.id, facts.gustos, facts.disgustos, facts.ubicacion, facts.notas) }
        }
        if (clearAllPending) runCatching { localMemoryStore.clearPendingMessages(currentSession.id) }
        result.weatherLabel?.let { label ->
            runCatching {
                sessionStorage.saveLastTemperature(label)
                Me2HomeWidgetProvider.refreshAll(this)
            }
        }
        val intensity = result.adultMode?.intensity
        val state = when {
            !intensity.isNullOrBlank() && intensity != "none" && result.adultMode?.unlocked == true ->
                "ADULT_${intensity.uppercase(Locale.getDefault())}"
            else -> result.tone?.uppercase(Locale.getDefault()) ?: "ONLINE"
        }
        val detail = result.videoEtiqueta?.uppercase(Locale.getDefault())
            ?: result.microExpression?.uppercase(Locale.getDefault())
            ?: "SYNC"
        // Modo adulto: la burbuja puede ser solo GIF (formato "gif"); fuera de él siempre hay texto.
        // Desde acá ME2 espera al usuario: al terminar tipeo/reacción → ESPERANDO (ver EsperandoPolicy).
        stopAwaitingUser()
        awaitingUser = true
        lastReplySub = result.audiovisual?.subcategoria
        esperandoSugerido = result.esperando
        scheduleEsperando() // respaldo: si no hubo reacción (directo a neutral), el ESPERANDO ocasional igual llega
        if (result.reply.isNotBlank() && !state.startsWith("ADULT_")) {
            // Tipeo SIEMPRE antes del texto (variante por largo); el texto aparece al terminar el clip; luego la reacción.
            val reply = result.reply
            val cue = result.audiovisual
            playTypingThen(com.me2.android.media.TypingGate.elegir(reply, result.escribiendo),
                AvatarCueMapper.fromCue(cue) ?: AvatarCueMapper.fromLegacy(state, detail)) {
                appendAssistantReply(reply, state, detail, typewriter = true, cue = cue, applyAvatar = false, trace = result.traza)
            }
        } else if (result.reply.isNotBlank() || result.media == null) {
            appendAssistantReply(result.reply, state, detail, typewriter = true, cue = result.audiovisual, trace = result.traza)
        } else {
            applyAssistantAvatarState(state, detail, result.audiovisual)
        }
        applyChatMedia(result)
        startedFromEmptyLocalMemory = false
        result.premiumUntilMillis?.let { premiumUntil ->
            updateCurrentSession(currentSession.copy(premiumUntilMillis = premiumUntil))
        }
        if (com.me2.android.payments.CheckoutWatch.containsCheckoutLink(result.reply)) runCatching { markCheckoutStarted() }
        // El link de pago llega dentro del texto del LLM (clickeable en la burbuja); la palabra
        // clave del modo adulto no se guarda en el teléfono (el backend solo guarda su hash).
    }

    /**
     * Volvió la red: manda los mensajes escritos offline (cola persistida en la memoria local) por el camino normal
     * del /chat, todos juntos y en orden, y muestra la respuesta real del avatar. Sin frases fijas ni promptBlocks.
     * Mientras espera: mismo estado PENSANDO que un envío online; la respuesta se tipea (typewriter) como siempre.
     * Si falla queda todo pendiente (sin texto de error) y se reintenta en el próximo cambio a ACTIVE o al abrir.
     */
    private fun flushPendingOffline() {
        if (!::binding.isInitialized || !::currentSession.isInitialized || !::localMemoryStore.isInitialized) return
        val session = currentSession
        val ready = runCatching { backendClient.isConfigured() && backendClient.isOnline(this) }.getOrDefault(false)
        if (!ready) return
        if (!session.isDemo && !session.isDeviceSession && (session.authToken.isNullOrBlank() && !session.isDeviceSession)) return
        if (com.me2.android.offline.PendingChatGate.inFlight.get()) return
        val store = localMemoryStore
        val userId = session.id
        thread(name = "me2-pendientes-offline") {
            val outcome = runCatching {
                com.me2.android.offline.PendingChatFlusher(
                    loadPending = { store.pendingUserMessages(userId) },
                    send = { message ->
                        val memory = store.load(userId)
                        backendClient.sendChat(session, memory, message, null, effectiveLocation(memory), calendar = calendarStore.backendContext(userId))
                    },
                    markSent = { store.markPendingSent(userId, it) },
                    onSending = { batch ->
                        Log.i(TAG, "pendientes offline: enviando ${batch.count} mensaje(s)")
                        runOnUiThread {
                            if (isDestroyed || userId != currentSession.id) return@runOnUiThread
                            binding.sendButton.isEnabled = false
                            playAvatarRequest(MediaRequest(MediaCategoria.CONVERSACION, "PENSANDO"))
                        }
                    }
                ).flush()
            }.getOrElse { com.me2.android.offline.PendingChatFlusher.Outcome.Failed(com.me2.android.offline.PendingChatFlusher.Batch("", emptySet(), 0), it) }
            when (outcome) {
                is com.me2.android.offline.PendingChatFlusher.Outcome.Sent -> runOnUiThread {
                    if (isDestroyed || userId != currentSession.id) {
                        // La pantalla ya no está: la respuesta igual queda en la memoria local (aparece al volver).
                        runCatching { store.appendAssistantMessage(userId, outcome.result.reply) }
                        return@runOnUiThread
                    }
                    binding.sendButton.isEnabled = true
                    applyChatResult(outcome.result, clearAllPending = false)
                }
                is com.me2.android.offline.PendingChatFlusher.Outcome.Failed -> {
                    Log.e(TAG, "pendientes offline: falló el envío (${outcome.error.javaClass.simpleName}); quedan pendientes", outcome.error)
                    if (outcome.batch.count > 0) runOnUiThread {
                        if (isDestroyed || userId != currentSession.id) return@runOnUiThread
                        binding.sendButton.isEnabled = true
                        fallbackToLoopNeutral(forceReload = !galleryContainsCurrentClip(loopNeutralGallery))
                    }
                }
                else -> Unit
            }
        }
    }

    /** Sin red: el mensaje del usuario queda guardado como pendiente y ME2 responde con el banco offline + clip. */
    private fun replyOffline() {
        stopLiveStatus()
        val userId = currentSession.id
        fullConversation.lastOrNull { !it.fromMe2 }?.let { last ->
            scheduleUserReaction(com.me2.android.ui.ReactionPolicy.offline(fullConversation, last.text, Math.random()))
        }
        val reply = com.me2.android.offline.OfflineChatResponder(
            pick = { cat, vars -> com.me2.android.offline.OfflinePhrases(this).pick(cat, vars) },
            markPending = { localMemoryStore.markLastUserMessagePending(userId) }
        ).respond(
            nombre = currentSession.greetingName,
            fallbackText = getString(R.string.offline_memory_notice)
        )
        typingPending.retener { appendAssistantReply(reply.text, "OFFLINE", "LOCAL", cue = reply.cue, applyAvatar = false) }
        binding.root.removeCallbacks(typingTimeout)
        playOfflineNeutral()
        if (offlineTypingActive) binding.root.postDelayed(typingTimeout, com.me2.android.media.TypingGate.timeoutMs)
        else typingPending.flush()
    }

    /**
     * Sin red: clip "escribiendo" (si hay) mientras se tipea la frase; al terminar ese clip, handleAvatarPlaybackEnded
     * vuelve a LOOP_NEUTRAL y rota sus variantes sin repetir hasta el próximo input. Nunca escribiendo en reposo.
     */
    private fun playOfflineNeutral() {
        if (presentationSequenceActive) return
        val exoPlayer = player ?: return
        val plan = OfflineAvatarPool.planRespuesta(mediaLibrary.recursos(), mediaPermisos(), currentAvatarClipId)
        val tipeo = plan.tipeo
        if (tipeo != null) {
            avatarMode = AvatarState.REACCION // al terminar → LOOP_NEUTRAL (AvatarStateMachine)
            currentRequest = null
            currentAvatarGallery = listOf(mediaLibrary.toClip(tipeo))
            Log.i(TAG, "offline escribiendo clip=${tipeo.id}")
            offlineTypingActive = true
            playAvatarClip(exoPlayer, mediaLibrary.toClip(tipeo))
            return
        }
        val idle = idleGallery
        if (avatarMode == AvatarState.LOOP_NEUTRAL && galleryContainsCurrentClip(idle) && exoPlayer.isPlaying) {
            // Ya está en el loop de reposo sin red: sigue el clip en curso (cortarlo en cada frase era un salto).
            currentAvatarGallery = idle
            runCatching { IdleLoopQueue.retarget(idlePlaylist(exoPlayer), idle) }
            return
        }
        avatarMode = AvatarState.LOOP_NEUTRAL
        currentRequest = null
        currentAvatarGallery = idle
        val clip = plan.neutral?.let(mediaLibrary::toClip) ?: pickNextClip(idle, currentAvatarClipId) ?: return
        Log.i(TAG, "offline neutral clip=${clip.id}")
        playAvatarClip(exoPlayer, clip)
    }

    /** Clip ESCRIBIENDO_* y recién al terminar (o timeout) [deliver]; después [after] (reacción) o fin de respuesta. */
    private fun playTypingThen(typingSub: String, after: MediaRequest?, deliver: () -> Unit) {
        typingPending.retener(deliver)
        binding.root.removeCallbacks(typingTimeout)
        val request = MediaRequest(MediaCategoria.CONVERSACION, typingSub)
        val selection = if (presentationSequenceActive || player == null) null else selectMedia(request)
        if (selection == null) {
            typingPending.flush()
            if (after != null) playAvatarRequest(after) else onReplyFinished()
            return
        }
        pendingAfterTyping = after
        binding.root.postDelayed(typingTimeout, com.me2.android.media.TypingGate.timeoutMs)
        playAvatarSelection(request, selection)
    }

    private fun appendAssistantReply(
        reply: String,
        state: String,
        detail: String,
        typewriter: Boolean = false,
        cue: AudiovisualCue? = null,
        applyAvatar: Boolean = true,
        trace: List<com.me2.android.projects.AgentTraceStep> = emptyList()
    ) {
        // Typewriter lo re-dispara el adapter en bind/tap para cualquier burbuja ME2.
        localMemoryStore.appendAssistantMessage(currentSession.id, reply)
        val me2Reply = ChatMessage(
            reply, true, animateTypewriter = true, trace = trace,
            timestamp = localMemoryStore.lastConversationTimestamp(currentSession.id)
        )
        fullConversation += me2Reply
        visibleConversation += me2Reply
        if (applyAvatar) applyAssistantAvatarState(state, detail, cue)
        renderConversation()
    }

    /** Agrega una burbuja de medio una sola vez aunque el observer de Room ya haya rehidratado la conversación. */
    private fun addMediaBubbleOnce(bubble: ChatMessage) {
        fun same(existing: ChatMessage) = existing.fromMe2 == bubble.fromMe2 &&
            existing.timestamp == bubble.timestamp && existing.text == bubble.text &&
            existing.imagePath == bubble.imagePath && existing.gifUrl == bubble.gifUrl
        if (fullConversation.none(::same)) fullConversation += bubble
        if (visibleConversation.none(::same)) visibleConversation += bubble
    }

    /**
     * Reacción emoji → burbuja del usuario; clip adulto remoto → contenedor del avatar (solo video);
     * GIF → burbuja inline del avatar (solo modo adulto). Nunca GIF en el contenedor de video.
     */
    private fun applyChatMedia(result: com.me2.android.net.BackendChatResult) {
        val adultUnlocked = result.adultMode?.unlocked == true
        scheduleUserReaction(com.me2.android.ui.ReactionPolicy.aceptar(fullConversation, result.reaction))
        ChatMediaRouting.avatarRemoteClipUrl(result.clip, adultUnlocked)?.let { playRemoteAvatarClip(it) }

        // Imagen generada/enviada por ME2: guardar localmente + indexar en galería + mostrar inline.
        val b64 = result.imagenBase64
        val imgUrl = result.imagenUrl
        if (!b64.isNullOrBlank() || !imgUrl.isNullOrBlank()) {
            val prompt = result.imagenPrompt ?: result.reply.take(200)
            val mime = result.imagenMimeType ?: "image/png"
            val token = currentSession.authToken
            val userId = currentSession.id
            thread {
                val bytes = runCatching {
                    when {
                        !b64.isNullOrBlank() -> android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                        !imgUrl.isNullOrBlank() -> backendClient.fetchBytes(imgUrl, token)
                        else -> null
                    }
                }.getOrNull() ?: return@thread
                val localPath = runCatching { com.me2.android.data.ChatImageHelper.saveIncomingImage(this, bytes, mime) }.getOrNull() ?: return@thread
                runCatching { com.me2.android.data.GeneratedGalleryStore(this).add(userId, localPath, prompt, imgUrl) }
                runCatching { localMemoryStore.appendAssistantMessage(userId, "", imagePath = localPath) }
                val imgTs = runCatching { localMemoryStore.lastConversationTimestamp(userId) }.getOrDefault(0L)
                runOnUiThread {
                    if (currentSession.id != userId) return@runOnUiThread
                    addMediaBubbleOnce(ChatMessage("", true, imagePath = localPath, imageUrl = imgUrl, timestamp = imgTs))
                    renderConversation()
                }
            }
        }

        // GIF inline: soporta catálogo adulto legacy (result.media) y catálogo unificado del orquestador (result.gifUrl).
        val legacyGif = ChatMediaRouting.inlineGifUrl(result.media, adultUnlocked)
        val orchestratorGif = ChatMediaRouting.chatGifUrl(result.gifUrl, result.gifCategoria, adultUnlocked)
        val finalGif = legacyGif ?: orchestratorGif
        if (finalGif != null) {
            runCatching { localMemoryStore.appendAssistantMessage(currentSession.id, "", gifUrl = finalGif) }
            val gifBubble = ChatMessage("", true, gifUrl = finalGif, timestamp = localMemoryStore.lastConversationTimestamp(currentSession.id))
            addMediaBubbleOnce(gifBubble)
        }
        renderConversation()
    }

    /** Reacción sutil: aparece poco después (durante el tipeo) con pop-in; se persiste con el mensaje. */
    private fun scheduleUserReaction(emoji: String?) {
        if (emoji == null) return
        val target = fullConversation.lastOrNull { !it.fromMe2 } ?: return
        binding.root.postDelayed({
            if (fullConversation.lastOrNull { !it.fromMe2 } !== target) return@postDelayed
            markLastUserReaction(fullConversation, emoji)
            markLastUserReaction(visibleConversation, emoji)
            runCatching { localMemoryStore.setReactionOnLastUserMessage(currentSession.id, emoji) }
            renderConversation()
        }, com.me2.android.ui.ReactionPolicy.DELAY_MS)
    }

    private fun markLastUserReaction(list: MutableList<ChatMessage>, emoji: String) {
        val idx = list.indexOfLast { !it.fromMe2 }
        if (idx >= 0) list[idx] = list[idx].copy(reaction = emoji, popReaction = true)
    }

    @androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
    private fun playRemoteAvatarClip(url: String) {
        val exoPlayer = player ?: return
        runCatching {
            val headers = currentSession.authToken?.let { mapOf("Authorization" to "Bearer $it") } ?: emptyMap()
            val factory = DefaultHttpDataSource.Factory().setDefaultRequestProperties(headers)
            exoPlayer.setMediaSource(ProgressiveMediaSource.Factory(factory).createMediaSource(MediaItem.fromUri(url)))
            currentAvatarClipId = "remote:$url"
            exoPlayer.prepare()
            exoPlayer.playWhenReady = true
        }.onFailure { Log.w(TAG, "clip remoto no disponible: ${it.javaClass.simpleName}") }
    }

    private fun loadChatGif(url: String, target: ImageView, onResult: ((Boolean) -> Unit)? = null) {
        val expectedTag = target.tag
        val token = currentSession.authToken
        thread {
            val drawable = runCatching {
                val bytes = backendClient.fetchBytes(url, token)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes)))
                } else {
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { android.graphics.drawable.BitmapDrawable(resources, it) }
                }
            }.getOrNull()
            runOnUiThread {
                if (target.tag !== expectedTag) return@runOnUiThread
                if (drawable == null) {
                    target.setImageDrawable(null)
                    onResult?.invoke(false)
                    return@runOnUiThread
                }
                target.setImageDrawable(drawable)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && drawable is AnimatedImageDrawable) {
                    drawable.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                    drawable.start()
                }
                onResult?.invoke(true)
            }
        }
    }

    private fun loadChatImage(pathOrUrl: String, target: ImageView, onResult: ((Boolean) -> Unit)? = null) {
        val expectedTag = target.tag
        val token = currentSession.authToken
        thread {
            val bmp = runCatching {
                if (pathOrUrl.startsWith("http://", true) || pathOrUrl.startsWith("https://", true)) {
                    val bytes = backendClient.fetchBytes(pathOrUrl, token)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                } else {
                    com.me2.android.data.ChatImageHelper.loadBitmap(pathOrUrl, 720)
                }
            }.getOrNull()
            runOnUiThread {
                if (target.tag !== expectedTag) return@runOnUiThread
                if (bmp == null) {
                    target.setImageDrawable(null)
                    onResult?.invoke(false)
                    return@runOnUiThread
                }
                target.setImageBitmap(bmp)
                onResult?.invoke(true)
            }
        }
    }

    private fun openImagePreviewDialog(pathOrUrl: String) {
        val dp = resources.displayMetrics.density
        val imgView = ImageView(this).apply {
            layoutParams = android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                (420 * dp).toInt()
            )
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            setPadding((12 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt())
        }
        loadChatImage(pathOrUrl, imgView)
        val isLocal = !pathOrUrl.startsWith("http://", true) && !pathOrUrl.startsWith("https://", true)
        val builder = androidx.appcompat.app.AlertDialog.Builder(this)
            .setView(imgView)
            .setNegativeButton("Cerrar", null)
        if (isLocal) {
            builder.setPositiveButton("Guardar en el celu") { _, _ ->
                val ok = com.me2.android.data.ChatImageHelper.saveToDeviceGallery(this, pathOrUrl)
                Toast.makeText(
                    this,
                    if (ok) "Imagen guardada en Fotos/ME2" else "No se pudo guardar la imagen",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        builder.show()
    }

    /** "Pasar a Proyecto" en un toque: toma los últimos turnos del chat principal y abre ProjectChatActivity. */
    private fun openPassToProjectDialog() {
        val recent = fullConversation.filter { it.text.isNotBlank() }.takeLast(6)
        val lastUser = recent.lastOrNull { !it.fromMe2 }?.text?.trim().orEmpty()
        val suggestedName = lastUser
            .lowercase(Locale.getDefault())
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }
            .take(48)
            .ifBlank { "Nuevo proyecto desde chat" }
        val contextSummary = recent.joinToString("\n") { m ->
            val who = if (m.fromMe2) "ME2" else "Usuario"
            "$who: ${m.text.take(260)}"
        }.take(1600)

        val dp = resources.displayMetrics.density
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding((18 * dp).toInt(), (12 * dp).toInt(), (18 * dp).toInt(), (6 * dp).toInt())
        }
        val nameInput = android.widget.EditText(this).apply {
            hint = "Nombre del proyecto"
            setText(suggestedName)
        }
        val ideaInput = android.widget.EditText(this).apply {
            hint = "Contexto / idea inicial"
            minLines = 3
            maxLines = 6
            setText(if (lastUser.isNotBlank()) lastUser else contextSummary.take(400))
        }
        box.addView(nameInput)
        box.addView(ideaInput)

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Pasar a Proyecto")
            .setMessage("Se creará un proyecto nuevo con el contexto reciente del chat principal para seguir con el Orquestador.")
            .setView(box)
            .setPositiveButton("Crear y abrir") { _, _ ->
                val nombre = nameInput.text?.toString()?.trim().orEmpty().ifBlank { suggestedName }
                val idea = ideaInput.text?.toString()?.trim().orEmpty()
                val store = com.me2.android.projects.ProjectStore(this)
                val project = store.create(
                    userId = currentSession.id,
                    nombre = nombre,
                    descripcion = idea.ifBlank { "Proyecto originado desde el chat principal de ME2." },
                    repo = "",
                    notas = contextSummary
                )
                val briefing = buildString {
                    append("Contexto traído del chat principal de ME2:\n")
                    if (idea.isNotBlank()) append("Idea principal: $idea\n\n")
                    if (contextSummary.isNotBlank()) append(contextSummary)
                }.trim()
                if (briefing.isNotBlank()) {
                    store.appendMessage(currentSession.id, project.id, "user", briefing)
                    store.appendMessage(
                        currentSession.id,
                        project.id,
                        "assistant",
                        "Recibí el contexto del chat principal para «${project.nombre}». Decime cuál es el primer paso o qué querés que armen Backend, Frontend o Publicidad."
                    )
                }
                startActivity(
                    android.content.Intent(this, com.me2.android.projects.ProjectChatActivity::class.java)
                        .putExtra(com.me2.android.projects.ProjectChatActivity.EXTRA_ID, project.id)
                )
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }
    // --- Mercado Pago: vuelta a la app (me2://pago vía PaymentReturnActivity) ---
    // La URL de vuelta nunca acredita nada: se verifica el payment_id con el backend (que consulta Mercado Pago).
    private val checkoutPrefs by lazy { getSharedPreferences(PREFS_CHECKOUT, MODE_PRIVATE) }
    private var paymentCheckInFlight = false

    private fun markCheckoutStarted() {
        if (!::currentSession.isInitialized) return
        checkoutPrefs.edit()
            .putLong(KEY_CHECKOUT_STARTED, com.me2.android.time.Me2Clock.now())
            .putLong(KEY_CHECKOUT_BASELINE, currentSession.premiumUntilMillis)
            .apply()
    }

    private fun clearCheckoutWatch() {
        runCatching { checkoutPrefs.edit().remove(KEY_CHECKOUT_STARTED).remove(KEY_CHECKOUT_BASELINE).apply() }
    }

    /** true si el intent era una vuelta de pago (aunque no haga falta mostrar nada). Nunca lanza. */
    private fun handlePaymentReturn(intent: Intent): Boolean {
        if (!intent.getBooleanExtra(com.me2.android.payments.PaymentReturnActivity.EXTRA_PAYMENT_RETURN, false)) return false
        val ret = com.me2.android.payments.PaymentReturn.fromParams(
            intent.getStringExtra(com.me2.android.payments.PaymentReturnActivity.EXTRA_ESTADO),
            intent.getStringExtra(com.me2.android.payments.PaymentReturnActivity.EXTRA_PAYMENT_ID),
            intent.getStringExtra(com.me2.android.payments.PaymentReturnActivity.EXTRA_STATUS)
        )
        // Consumida: reabrir desde recientes no la repite.
        intent.removeExtra(com.me2.android.payments.PaymentReturnActivity.EXTRA_PAYMENT_RETURN)
        intent.removeExtra(com.me2.android.payments.PaymentReturnActivity.EXTRA_PAYMENT_ID)
        if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return true
        if (!::currentSession.isInitialized || paymentCheckInFlight) return true
        val session = currentSession
        if ((session.authToken.isNullOrBlank() && !session.isDeviceSession) || !backendClient.isConfigured()) {
            showPaymentOutcome(com.me2.android.payments.PaymentOutcome.Unverified)
            return true
        }
        val before = session.premiumUntilMillis
        paymentCheckInFlight = true
        thread(name = "me2-pago-vuelta") {
            val outcome = runCatching {
                val paymentId = ret.paymentId
                if (paymentId != null) {
                    val r = backendClient.verifyPayment(session, paymentId)
                    com.me2.android.payments.PaymentOutcome.fromVerify(r.premiumActive, r.premiumUntilMillis, r.status)
                } else {
                    val p = backendClient.fetchPremiumStatus(session)
                    com.me2.android.payments.PaymentOutcome.fromPremiumRefresh(ret.estado, before, if (p.active) p.premiumUntilMillis else 0L)
                }
            }.getOrElse { error ->
                Log.w(TAG, "vuelta de pago: no se pudo verificar", error)
                // 4xx: el servidor revisó y no corresponde (ajeno, inexistente, monto); red/5xx: se reintenta al volver.
                if (error is com.me2.android.net.HttpStatusException && error.statusCode in 400..499) {
                    com.me2.android.payments.PaymentOutcome.Failed
                } else {
                    com.me2.android.payments.PaymentOutcome.Unverified
                }
            }
            runOnUiThread {
                paymentCheckInFlight = false
                if (!isFinishing && !isDestroyed) runCatching { showPaymentOutcome(outcome) }
            }
        }
        return true
    }

    /** Volvió a la app con un checkout abierto (≤24 h): si Premium se extendió, avisa. Silencioso si no. */
    private fun maybeRefreshAfterCheckout() {
        if (!::currentSession.isInitialized || paymentCheckInFlight) return
        val started = checkoutPrefs.getLong(KEY_CHECKOUT_STARTED, 0L)
        if (started <= 0L) return
        if (!com.me2.android.payments.CheckoutWatch.isActive(started, com.me2.android.time.Me2Clock.now())) {
            clearCheckoutWatch()
            return
        }
        val session = currentSession
        if ((session.authToken.isNullOrBlank() && !session.isDeviceSession) || !backendClient.isConfigured() || !backendClient.isOnline(this)) return
        val baseline = checkoutPrefs.getLong(KEY_CHECKOUT_BASELINE, 0L)
        paymentCheckInFlight = true
        thread(name = "me2-pago-refresco") {
            val after = runCatching { backendClient.fetchPremiumStatus(session) }
                .getOrNull()?.let { if (it.active) it.premiumUntilMillis else 0L }
            runOnUiThread {
                paymentCheckInFlight = false
                if (isFinishing || isDestroyed || after == null) return@runOnUiThread
                if (after > baseline && after > com.me2.android.time.Me2Clock.now()) {
                    runCatching { showPaymentOutcome(com.me2.android.payments.PaymentOutcome.Approved(after)) }
                }
            }
        }
    }

    private fun showPaymentOutcome(outcome: com.me2.android.payments.PaymentOutcome) {
        val text = when (outcome) {
            is com.me2.android.payments.PaymentOutcome.Approved -> {
                clearCheckoutWatch()
                if (::currentSession.isInitialized && outcome.premiumUntilMillis > currentSession.premiumUntilMillis) {
                    updateCurrentSession(currentSession.copy(premiumUntilMillis = outcome.premiumUntilMillis))
                }
                syncPremiumState()
                val fecha = java.text.SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).apply { timeZone = com.me2.android.time.Me2Clock.ZONE }.format(java.util.Date(outcome.premiumUntilMillis))
                getString(R.string.payment_return_approved, fecha)
            }
            com.me2.android.payments.PaymentOutcome.Pending -> getString(R.string.payment_return_pending)
            com.me2.android.payments.PaymentOutcome.Failed -> getString(R.string.payment_return_failed)
            com.me2.android.payments.PaymentOutcome.Unverified -> getString(R.string.payment_return_unverified)
        }
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    private fun syncPremiumState() {
        if ((currentSession.authToken.isNullOrBlank() && !currentSession.isDeviceSession) || !backendClient.isConfigured() || !backendClient.isOnline(this)) {
            return
        }

        thread {
            runCatching {
                backendClient.fetchPremiumStatus(currentSession)
            }.onSuccess { premium ->
                val updatedSession = currentSession.copy(
                    premiumUntilMillis = if (premium.active) premium.premiumUntilMillis else 0L
                )
                runOnUiThread {
                    updateCurrentSession(updatedSession)
                    backupMaterial = premium.backupMaterial
                    // Estado adulto: solo server-side (no se persiste en el teléfono).
                    if (updatedSession.isPremium && startedFromEmptyLocalMemory) {
                        restorePremiumBackup(silent = true)
                    }
                }
            }
        }
    }

    private fun syncBackendAlarms() {
        if ((currentSession.authToken.isNullOrBlank() && !currentSession.isDeviceSession) || !backendClient.isConfigured() || !backendClient.isOnline(this)) {
            return
        }
        thread {
            runCatching {
                backendClient.listAlarms(currentSession)
            }.onSuccess { alarms ->
                alarms.forEach { alarmScheduler.schedule(it) }
            }
            // Agenda → recordatorios locales (suenan sin red, título = texto del usuario).
            runCatching {
                val eventos = backendClient.listCalendar(currentSession)
                runOnUiThread { for (i in 0 until eventos.length()) eventos.optJSONObject(i)?.let(::scheduleReminderFrom) }
            }
            runCatching { Me2SyncWorker.enqueueIfPending(this) }
        }
    }
    private fun ensureNotificationPermission() {
        if (presentationSequenceActive || notificationPermissionPending || isFinishing) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            maybeRequestLocationPermission()
            return
        }
        notificationPermissionPending = true
        runCatching { notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
            .onFailure { notificationPermissionPending = false }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        intent ?: return
        restoreAvatarPresence()
        if (runCatching { handlePaymentReturn(intent) }.onFailure { Log.e(TAG, "vuelta de pago", it) }.getOrDefault(false)) return
        val eventType = intent.getStringExtra(Me2NotificationCoordinator.EXTRA_EVENT_TYPE) ?: return
        val title = intent.getStringExtra(Me2NotificationCoordinator.EXTRA_TITLE).orEmpty()
        val message = intent.getStringExtra(Me2NotificationCoordinator.EXTRA_MESSAGE).orEmpty()
        val alarmId = intent.getStringExtra(Me2NotificationCoordinator.EXTRA_ALARM_ID)
        val stage = intent.getIntExtra(Me2NotificationCoordinator.EXTRA_STAGE, 0)

        when (eventType) {
            "initiative" -> openInitiative(intent)

            "message" -> {
                appendAssistantReply(
                    message.ifBlank { getString(R.string.notification_message_opened) },
                    "NOTICE",
                    title.ifBlank { "MESSAGE" }
                )
            }

            "alarm" -> {
                appendAssistantReply(
                    message.ifBlank { getString(R.string.notification_alarm_opened) },
                    "NOTICE",
                    "STAGE_$stage"
                )
                if (!alarmId.isNullOrBlank()) {
                    // Abrir la notificación silencia el aviso actual, pero NO responde la alarma: los intentos
                    // siguientes siguen programados hasta que el usuario envíe un INPUT (ver sendMessage).
                    notificationCoordinator.cancelAlarmNotifications(alarmId)
                }
                // Frase offline: trae su pista audiovisual; si no, el intento de despertador correspondiente.
                val cue = cueFromIntent(intent)
                val sub = when (stage) { 1 -> "AVISO_01"; 2 -> "AVISO_02"; else -> "ALARMA" }
                playAvatarRequest(AvatarCueMapper.fromCue(cue) ?: MediaRequest(MediaCategoria.DESPERTADOR, sub))
            }
        }

        intent.removeExtra(Me2NotificationCoordinator.EXTRA_EVENT_TYPE)
    }

    private fun restoreAvatarPresence(forceReload: Boolean = false) {
        if (presentationSequenceActive) return
        if (!sessionStorage.isAvatarVideoEnabled()) return
        if (player == null) {
            setupVideo()
            return
        }
        fallbackToLoopNeutral(
            forceReload = forceReload || !galleryContainsCurrentClip(idleGallery),
            resetStateLabel = currentAvatarClipId == null
        )
    }

    private fun maybePlayPresentation() {
        // Primer contacto (Google y demo/sin login): PRESENTACION_001 (v5, archivo único) desde assets/ME2_MEDIA.
        if (hasPlayedPresentation || sessionStorage.isPresentationIntroCompleted()) {
            setChatInputEnabled(true)
            return
        }
        val memory = runCatching { localMemoryStore.load(currentSession.id) }.getOrNull()
        if (!com.me2.android.media.PresentationGate.shouldPlay(
                currentSession.isDemo, sessionStorage.isPresentationIntroCompleted(),
                memory?.presentationCompletedAt ?: 0L, memory?.conversation?.isEmpty() ?: true)) {
            markPresentationSeen()
            setChatInputEnabled(true)
            return // permisos: ensureNotificationPermission() en onCreate (notificaciones → ubicación)
        }
        val gallery = presentationGallery
        val exoPlayer = player
        if (gallery.isEmpty() || exoPlayer == null) {
            // No clips: do not hard-lock input forever.
            setChatInputEnabled(true)
            return
        }
        hasPlayedPresentation = true
        presentationSequenceActive = true
        presentationClipIndex = 0
        setChatInputEnabled(false)
        avatarMode = AvatarState.PRESENTACION
        currentAvatarGallery = gallery
        playAvatarClip(exoPlayer, gallery.first())
    }

    /** Tablet (sw600dp): limita el ancho del contenedor de video para no recortar la cara con resize_mode=zoom. */
    private fun applyVideoContainerMaxWidth() {
        val maxWidth = resources.getDimensionPixelSize(R.dimen.video_container_max_width)
        if (maxWidth <= 0) return
        val params = binding.videoContainer.layoutParams
        params.width = maxWidth
        binding.videoContainer.layoutParams = params
    }

    private fun setChatInputEnabled(enabled: Boolean) {
        if (!::binding.isInitialized) return
        binding.messageInput.isEnabled = enabled
        binding.messageInput.isFocusable = enabled
        binding.messageInput.isFocusableInTouchMode = enabled
        binding.sendButton.isEnabled = enabled
        if (!enabled) {
            binding.messageInput.clearFocus()
        }
    }

    /** Flag persistido en prefs (commit) y en la memoria local (respaldo cifrado). */
    private fun markPresentationSeen() {
        sessionStorage.setPresentationIntroCompleted(true)
        runCatching { localMemoryStore.markPresentationCompleted(currentSession.id) }
    }

    private fun onPresentationSequenceCompleted() {
        presentationSequenceActive = false
        markPresentationSeen()
        // Recién ahora: notificaciones (alarmas/avisos) y después ubicación, un diálogo por vez.
        ensureNotificationPermission()
        setChatInputEnabled(true)
        runCatching { initiativeStore.observeInteraction(currentSession.id) }
        schedulePostPresentationSilence()
        fallbackToLoopNeutral(forceReload = true)
    }

    private fun schedulePostPresentationSilence() {
        cancelPostPresentationSilence()
        checkInHandler.postDelayed(postPresentationSilenceRunnable, POST_PRESENTATION_SILENCE_MS)
    }

    private fun cancelPostPresentationSilence() {
        checkInHandler.removeCallbacks(postPresentationSilenceRunnable)
    }

    private fun askPostPresentationSilenceCheckIn() {
        if (!::currentSession.isInitialized || !::localMemoryStore.isInitialized) return
        if (presentationSequenceActive) return
        // Skip if user already wrote (or silence already stored).
        val memory = runCatching { localMemoryStore.load(currentSession.id) }.getOrNull() ?: return
        val hasUserMessage = memory.conversation.any { it.role == "user" }
        if (hasUserMessage) return
        if (::initiativeStore.isInitialized) {
            runCatching { initiativeStore.markCheckInAsked(currentSession.id) }
        }
        appendSilenceCheckIn()
        if (::initiativeStore.isInitialized && ::initiativeScheduler.isInitialized) {
            runCatching {
                initiativeStore.markPostSilenceEvalArmed(currentSession.id)
                initiativeScheduler.schedulePostSilenceEval()
            }
        }
    }

    private fun applyAssistantAvatarState(state: String, detail: String, cue: AudiovisualCue? = null) {
        val normalizedState = state.uppercase(Locale.getDefault())
        // Modo adulto: 07_PREMIUM/ADULTO solo con permiso; si no hay recurso, la reacción COQUETA equivalente.
        if (normalizedState.startsWith("ADULT_")) {
            val adult = AvatarCueMapper.adultRequest(normalizedState)
            if (adult != null) {
                val selection = selectMedia(adult)
                if (selection != null) playAvatarSelection(adult, selection)
                else playAvatarRequest(AvatarCueMapper.adultFallback(adult))
                return
            }
        }
        val request = AvatarCueMapper.fromCue(cue) ?: AvatarCueMapper.fromLegacy(state, detail)
        if (request == null) {
            fallbackToLoopNeutral(forceReload = !galleryContainsCurrentClip(loopNeutralGallery))
            return
        }
        playAvatarRequest(request)
    }

    /** Pide categoría+intensidad al selector; si no hay nada válido, vuelve a LOOP_NEUTRAL (nunca vacío). */
    private fun playAvatarRequest(request: MediaRequest) {
        if (presentationSequenceActive) return
        val selection = selectMedia(request)
        if (selection == null) {
            fallbackToLoopNeutral(forceReload = !galleryContainsCurrentClip(loopNeutralGallery))
            return
        }
        playAvatarSelection(request, selection)
    }

    private fun playAvatarSelection(request: MediaRequest, selection: MediaSelection) {
        val exoPlayer = player ?: return
        val recurso = selection.recurso
        if (recurso.categoria == MediaCategoria.LOOP_NEUTRAL) {
            avatarMode = AvatarState.LOOP_NEUTRAL
            currentRequest = null
            currentAvatarGallery = idleGallery
        } else {
            avatarMode = when (recurso.categoria) {
                MediaCategoria.CONVERSACION -> AvatarState.CONVERSACION
                MediaCategoria.DESPERTADOR -> AvatarState.DESPERTADOR
                MediaCategoria.SISTEMA -> AvatarState.SISTEMA
                else -> AvatarState.REACCION
            }
            currentRequest = request
            currentAvatarGallery = listOf(mediaLibrary.toClip(recurso))
        }
        playAvatarClip(exoPlayer, mediaLibrary.toClip(recurso))
    }

    private fun handleAvatarPlaybackEnded() {
        val gallery = currentAvatarGallery.ifEmpty { presentationGallery }
        val transition = AvatarStateMachine.onClipEnded(
            avatarMode,
            presentationHasNext = avatarMode == AvatarState.PRESENTACION && presentationClipIndex + 1 < gallery.size,
            alarmPending = runCatching { alarmScheduler.hasAnswerable(currentSession.id) }.getOrDefault(false)
        )
        val afterTyping = pendingAfterTyping
        if (offlineTypingActive) {
            offlineTypingActive = false
            binding.root.removeCallbacks(typingTimeout)
            typingPending.flush()
        }
        if (avatarMode == AvatarState.CONVERSACION && currentRequest?.subcategoria?.startsWith("ESCRIBIENDO") == true) {
            // El tipeo se reproduce una sola vez por respuesta: luego la reacción o el loop neutral.
            pendingAfterTyping = null
            binding.root.removeCallbacks(typingTimeout)
            typingPending.flush()
            if (afterTyping != null) playAvatarRequest(afterTyping) else onReplyFinished()
            return
        }
        if (avatarMode == AvatarState.CONVERSACION && currentRequest?.subcategoria == EsperandoPolicy.SUBCATEGORIA) {
            // ESPERANDO se reproduce una vez; luego loop neutral y, si la espera sigue, otro ocasional.
            fallbackToLoopNeutral(forceReload = true)
            scheduleEsperando()
            return
        }
        if (avatarMode == AvatarState.REACCION && awaitingUser && transition.next == AvatarState.LOOP_NEUTRAL) {
            onReplyFinished()
            return
        }
        when {
            transition.advancePresentation -> {
                val exoPlayer = player ?: run {
                    onPresentationSequenceCompleted()
                    return
                }
                presentationClipIndex += 1
                playAvatarClip(exoPlayer, gallery[presentationClipIndex])
            }
            transition.presentationCompleted -> onPresentationSequenceCompleted()
            transition.next == AvatarState.CONVERSACION || transition.next == AvatarState.DESPERTADOR ->
                currentRequest?.let { playAvatarRequest(it) } ?: fallbackToLoopNeutral(forceReload = true)
            avatarMode == AvatarState.LOOP_NEUTRAL -> {
                val exoPlayer = player ?: return
                val next = pickNextClip(currentAvatarGallery, currentAvatarClipId) ?: return
                if (next.id == currentAvatarClipId) {
                    // Un solo clip en el loop: se rebobina en vez de recargarlo (sin cuadro congelado entre vueltas).
                    exoPlayer.seekTo(0)
                    exoPlayer.playWhenReady = true
                } else {
                    playAvatarClip(exoPlayer, next)
                }
            }
            else -> fallbackToLoopNeutral(forceReload = true)
        }
    }

    /**
     * Cambio de red: el loop de reposo pasa a 09_SIN_CONEXION (sin red) o vuelve a 01_LOOP_NEUTRAL (con red) al
     * terminar el clip en curso, sin cortarlo. Reacciones/presentación/despertador no se tocan.
     */
    private fun onIdleLoopConnectivity(online: Boolean) {
        deviceOnline = online
        if (!presentationSequenceActive && avatarMode == AvatarState.REACCION && ::mediaLibrary.isInitialized) {
            // Reacción en curso: el reposo que sigue (ya encolado) pasa a la galería nueva.
            player?.let { p -> runCatching { IdleLoopQueue.retarget(idlePlaylist(p), idleGallery) } }
            return
        }
        if (presentationSequenceActive || avatarMode != AvatarState.LOOP_NEUTRAL || !::mediaLibrary.isInitialized) return
        currentAvatarGallery = idleGallery
        Log.i(TAG, "loop de reposo ${if (online) "con red (neutral)" else "sin red"}: ${currentAvatarGallery.size} clips")
        val exoPlayer = player ?: return
        // El encolado pasa a la galería nueva: el cambio ocurre al terminar el clip en curso, sin corte.
        runCatching { IdleLoopQueue.retarget(idlePlaylist(exoPlayer), currentAvatarGallery) }
        // Solo si el reproductor quedó detenido (terminado/sin medio); si está reproduciendo, sigue hasta el fin del clip.
        if (exoPlayer.playbackState == Player.STATE_ENDED || exoPlayer.playbackState == Player.STATE_IDLE) ensureAvatarPlayback()
    }

    /** Terminó la respuesta de ME2 (tipeo + reacción): ESPERANDO si corresponde; si no, loop neutral. */
    private fun onReplyFinished() {
        if (EsperandoPolicy.alTerminarRespuesta(awaitingUser, backendClient.isOnline(this), lastReplySub)) playEsperando()
        else fallbackToLoopNeutral(forceReload = true)
    }

    private fun playEsperando() {
        val recurso = EsperandoPolicy.elegir(mediaLibrary.recursos(), esperandoSugerido, lastEsperandoId, mediaPermisos())
        esperandoSugerido = null // la sugerencia del backend vale solo para el primer ESPERANDO de la espera
        if (recurso == null) {
            fallbackToLoopNeutral(forceReload = !galleryContainsCurrentClip(loopNeutralGallery))
            return
        }
        lastEsperandoId = recurso.id
        playAvatarSelection(MediaRequest(MediaCategoria.CONVERSACION, EsperandoPolicy.SUBCATEGORIA), MediaSelection(recurso, 0))
    }

    private fun scheduleEsperando() {
        esperandoHandler.removeCallbacks(esperandoTick)
        if (!awaitingUser) return
        val delay = EsperandoPolicy.proximaEsperaMs(esperandoRepeticion) ?: return
        esperandoRepeticion += 1
        esperandoHandler.postDelayed(esperandoTick, delay)
    }

    private fun stopAwaitingUser() {
        awaitingUser = false
        esperandoRepeticion = 0
        esperandoHandler.removeCallbacks(esperandoTick)
    }

    private fun fallbackToLoopNeutral(forceReload: Boolean = false, resetStateLabel: Boolean = false) {
        avatarMode = AvatarState.LOOP_NEUTRAL
        currentRequest = null
        currentAvatarGallery = idleGallery
        if (resetStateLabel) {
        }
        ensureAvatarPlayback(forceReload = forceReload)
    }

    private fun ensureAvatarPlayback(forceReload: Boolean = false) {
        val exoPlayer = player ?: return
        val gallery = currentAvatarGallery.ifEmpty { loopNeutralGallery }
        val fallback = gallery.firstOrNull() ?: loopNeutralGallery.firstOrNull() ?: return
        val desiredClip = when {
            forceReload -> pickNextClip(gallery, currentAvatarClipId) ?: fallback
            currentAvatarClipId == null -> pickNextClip(gallery, lastAvatarClipId) ?: fallback
            !galleryContainsCurrentClip(gallery) -> pickNextClip(gallery, currentAvatarClipId) ?: fallback
            else -> gallery.firstOrNull { it.id == currentAvatarClipId } ?: fallback
        }
        if (!forceReload && desiredClip.id == currentAvatarClipId) {
            if (avatarMode == AvatarState.LOOP_NEUTRAL && !presentationSequenceActive) {
                runCatching { IdleLoopQueue.retarget(idlePlaylist(exoPlayer), gallery) }
            }
            exoPlayer.playWhenReady = true
            return
        }
        playAvatarClip(exoPlayer, desiredClip)
    }

    /** Lista de ExoPlayer vista por IdleLoopQueue (ids = GalleryClip.id vía mediaId). */
    private fun idlePlaylist(exoPlayer: ExoPlayer) = object : IdleLoopQueue.Playlist {
        override val currentIndex: Int get() = exoPlayer.currentMediaItemIndex
        override val size: Int get() = exoPlayer.mediaItemCount
        override fun idAt(index: Int): String? = runCatching { exoPlayer.getMediaItemAt(index).mediaId }.getOrNull()
        override fun append(clip: GalleryClip) = exoPlayer.addMediaItem(avatarMediaItem(clip))
        override fun removeRange(from: Int, to: Int) = exoPlayer.removeMediaItems(from, to)
    }

    private fun avatarMediaItem(clip: GalleryClip): MediaItem =
        MediaItem.Builder().setMediaId(clip.id).setUri(clipCatalog.playbackUri(clip)).build()

    /** Transición automática del loop de reposo: actualiza el clip actual y encola el próximo (precargado). */
    private fun onIdleClipAdvanced(mediaItem: MediaItem?) {
        val exoPlayer = player ?: return
        if (presentationSequenceActive) return
        if (avatarMode == AvatarState.REACCION) {
            // Terminó la reacción y siguió sola al clip de reposo encolado (AvatarStateMachine: REACCION → LOOP_NEUTRAL).
            avatarMode = AvatarState.LOOP_NEUTRAL
            currentRequest = null
            currentAvatarGallery = idleGallery
        }
        if (avatarMode != AvatarState.LOOP_NEUTRAL) return
        val id = mediaItem?.mediaId?.takeIf { it.isNotBlank() } ?: return
        lastAvatarClipId = currentAvatarClipId
        currentAvatarClipId = id
        Log.i(TAG, "avatar clip=$id mode=$avatarMode (encadenado)")
        runCatching { mediaHistory.record(id) }
        IdleLoopQueue.onAdvanced(idlePlaylist(exoPlayer), currentAvatarGallery.ifEmpty { idleGallery })
    }

    /** Si el reposo está activo, deja encolado el próximo clip del loop (transición sin cortes). */
    private fun queueNextIdleClip(exoPlayer: ExoPlayer) {
        if (presentationSequenceActive) return
        // Reposo: próximo clip del loop. Reacción: después siempre va el reposo, así que también se encola (sin corte).
        val gallery = when (avatarMode) {
            AvatarState.LOOP_NEUTRAL -> currentAvatarGallery.ifEmpty { idleGallery }
            AvatarState.REACCION -> idleGallery
            else -> return
        }
        runCatching { IdleLoopQueue.queueNext(idlePlaylist(exoPlayer), gallery) }
            .onFailure { Log.w(TAG, "loop de reposo: sin encolado (${it.javaClass.simpleName}); sigue por fin de clip") }
    }

    /**
     * Punto único de cambio de clip. Nunca corte seco: si al actual le queda <= 1,2 s se espera a que termine;
     * si no, fundido de ~400 ms desde el cuadro actual. Solo cuenta el último pedido.
     */
    private fun playAvatarClip(exoPlayer: ExoPlayer, clip: GalleryClip) {
        val playing = exoPlayer.playWhenReady &&
            (exoPlayer.playbackState == Player.STATE_READY || exoPlayer.playbackState == Player.STATE_BUFFERING)
        val duration = exoPlayer.duration
        val remaining = if (duration == androidx.media3.common.C.TIME_UNSET) null else duration - exoPlayer.currentPosition
        dispatchTransition(exoPlayer, transitions.request(clip, playing, remaining))
    }

    private fun dispatchTransition(exoPlayer: ExoPlayer, cmd: com.me2.android.media.TransitionSequencer.Cmd<GalleryClip>) {
        when (cmd) {
            is com.me2.android.media.TransitionSequencer.Cmd.Start -> startAvatarClip(exoPlayer, cmd.clip)
            is com.me2.android.media.TransitionSequencer.Cmd.Crossfade -> crossfadeToClip(exoPlayer, cmd.clip)
            is com.me2.android.media.TransitionSequencer.Cmd.Wait -> runCatching {
                // Sin ítems encolados después del actual: al terminar llega STATE_ENDED y arranca el pendiente.
                val next = exoPlayer.currentMediaItemIndex + 1
                if (exoPlayer.mediaItemCount > next) exoPlayer.removeMediaItems(next, exoPlayer.mediaItemCount)
            }
            else -> Unit
        }
    }

    /**
     * Fundido sin destello ni superposición: TextureView + copia síncrona del cuadro. El secuenciador garantiza
     * que no hay otro fundido en curso, así la foto es siempre UN solo cuadro limpio del clip actual.
     */
    private fun crossfadeToClip(exoPlayer: ExoPlayer, clip: GalleryClip) {
        val token = ++crossfadeToken
        val texture = binding.playerView.videoSurfaceView as? android.view.TextureView
        val frame = texture?.takeIf { it.isAvailable && it.width > 0 && it.height > 0 }
            ?.let { runCatching { it.bitmap }.getOrNull() }
        val overlay = binding.crossfadeOverlay
        if (frame == null) {
            transitions.crossfadeAborted()
            startAvatarClip(exoPlayer, clip)
            return
        }
        overlay.animate().cancel()
        overlay.setImageBitmap(frame)
        overlay.alpha = 1f
        overlay.visibility = View.VISIBLE
        // Respaldo si no llega onRenderedFirstFrame.
        overlay.postDelayed({ if (token == crossfadeToken && transitions.onFirstFrame()) fadeOutCrossfadeOverlay() }, 1500)
        startAvatarClip(exoPlayer, clip)
    }

    private fun fadeOutCrossfadeOverlay() {
        val overlay = binding.crossfadeOverlay
        overlay.animate().cancel()
        overlay.animate().alpha(0f).setDuration(PlaybackTransition.CROSSFADE_MS).withEndAction {
            overlay.visibility = View.GONE
            overlay.setImageDrawable(null)
            overlay.alpha = 1f
            val p = player ?: return@withEndAction
            val playing = p.playWhenReady && (p.playbackState == Player.STATE_READY || p.playbackState == Player.STATE_BUFFERING)
            val d = p.duration
            val rem = if (d == androidx.media3.common.C.TIME_UNSET) null else d - p.currentPosition
            dispatchTransition(p, transitions.onFadeEnd(playing, rem))
            if (p.playbackState == Player.STATE_ENDED && !transitions.overlayVisible && !transitions.hasPending) handleAvatarPlaybackEnded()
        }.start()
    }

    private fun startAvatarClip(exoPlayer: ExoPlayer, clip: GalleryClip) {
        lastAvatarClipId = currentAvatarClipId
        currentAvatarClipId = clip.id
        Log.i(TAG, "avatar clip=${clip.id} mode=$avatarMode")
        runCatching { mediaHistory.record(clip.id) }
        // Volumen completo en todos los clips: la voz solo existe en la presentación y el resto lleva sonido
        // ambiente/onomatopeyas (regla de producto), así que no hay nada que silenciar por categoría.
        exoPlayer.volume = AVATAR_VOLUME
        // setMediaItem reemplaza toda la lista: reacciones/presentación/despertador interrumpen el loop encolado.
        exoPlayer.setMediaItem(avatarMediaItem(clip))
        queueNextIdleClip(exoPlayer)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
    }

    private fun galleryContainsCurrentClip(gallery: List<GalleryClip>): Boolean =
        clipCatalog.containsClip(gallery, currentAvatarClipId)

    /** Anti-repetición inmediata (también entre sesiones: último clip persistido). */
    private fun resolveNextClip(gallery: List<GalleryClip>, previousClipId: String?): GalleryClip? {
        val prev = previousClipId ?: runCatching { mediaHistory.lastClipId() }.getOrNull()
        return com.me2.android.gallery.ClipPicker.pickRandom(gallery, gallery.firstOrNull { it.id == prev })
    }

    /** null si no hay ningún clip (biblioteca vacía): el avatar queda quieto en vez de cerrar la app (B12). */
    private fun pickNextClip(gallery: List<GalleryClip>, previousClipId: String?): GalleryClip? =
        resolveNextClip(gallery, previousClipId)
            ?: resolveNextClip(loopNeutralGallery, previousClipId)
            ?: null.also { Log.w(TAG, "Sin clips disponibles para el avatar") }

    private fun openInitiative(intent: Intent) {
        val userId = intent.getStringExtra(Me2NotificationCoordinator.EXTRA_USER_ID)
        val id = intent.getStringExtra(Me2NotificationCoordinator.EXTRA_INITIATIVE_ID)
        if (userId != currentSession.id || id.isNullOrBlank()) {
            Log.w("Me2Initiative", "Aviso de otra sesion o sin identificador")
            Toast.makeText(this, R.string.initiative_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val initiative = initiativeStore.find(userId, id)
            if (initiative == null || initiative.optString("estado") == "CANCELADA") {
                Toast.makeText(this, R.string.initiative_unavailable, Toast.LENGTH_SHORT).show()
                return
            }
            if (initiative.isNull("abierta")) {
                localMemoryStore.appendInitiativeMessage(userId, id, initiative.getString("mensaje"))
            }
            initiativeStore.opened(userId, id)
            notificationCoordinator.cancelInitiative(userId, id)
            hydrateConversation()
            // Iniciativa del banco offline: pide al selector el clip de su pista (fallback normal, nunca vacío).
            initiative.optJSONObject("contexto")?.optJSONObject("audiovisual")?.let { av ->
                playAvatarRequest(AvatarCueMapper.fromCue(AudiovisualCue(av.optString("categoria"), av.optString("subcategoria").ifBlank { null }, av.optString("intensidad").ifBlank { null }))
                    ?: MediaRequest(MediaCategoria.LOOP_NEUTRAL))
            }
        } catch (error: Exception) {
            Log.e("Me2Initiative", "No se pudo abrir el contexto: ${error.javaClass.simpleName}")
            Toast.makeText(this, R.string.initiative_unavailable, Toast.LENGTH_LONG).show()
        }
    }



    private fun cueFromIntent(intent: Intent): AudiovisualCue? {
        val cat = intent.getStringExtra(Me2NotificationCoordinator.EXTRA_AV_CATEGORIA)?.ifBlank { null } ?: return null
        return AudiovisualCue(cat, intent.getStringExtra(Me2NotificationCoordinator.EXTRA_AV_SUBCATEGORIA), intent.getStringExtra(Me2NotificationCoordinator.EXTRA_AV_INTENSIDAD))
    }

    /**
     * Protocolo despertador: el INPUT del usuario responde las escalaciones en curso (estado persistido).
     * Con red (también en demo, sin cuenta) la respuesta la redacta Dolphin en este mismo turno: se le pasa la alarma
     * respondida como dato y, si hay cuenta, se informa al backend. Sin red queda pendiente de sync y se muestra el
     * clima cacheado. Devuelve la alarma respondida para el contexto de /chat.
     */
    private fun answerPendingAlarms(): JSONObject? {
        val answered = runCatching { alarmScheduler.answerActive(currentSession.id) }.getOrDefault(emptyList())
        if (answered.isEmpty()) return null
        answered.forEach { notificationCoordinator.cancelAlarmNotifications(it.id) }
        val online = backendClient.isConfigured() && backendClient.isOnline(this)
        if (online) {
            answered.filter { it.syncState == StoredAlarmRecord.SYNC_ANSWER && it.remoteId != null }.forEach { r ->
                resolveAlarmEvent(r.remoteId!!, r.firedStage) { Me2AlarmStore(this).remove(r.id) }
            }
            Me2SyncWorker.enqueueIfPending(this)
        } else {
            Me2SyncWorker.enqueueIfPending(this)
            val cached = sessionStorage.loadLastTemperature()
            if (cached.any(Char::isDigit)) appendAssistantReply(cached, "NOTICE", "CLIMA")
        }
        return alarmaRespondidaContext(answered)
    }

    /** Acciones del turno: alarma creada/cancelada en el teléfono, alarma del servidor, evento → recordatorio local. */
    private fun applyChatActions(actions: JSONObject?) {
        actions ?: return
        runCatching {
            actions.optJSONObject("alarma")?.let { a ->
                when (a.optString("accion")) {
                    "crear_local" -> {
                        val hora = a.optString("hora")
                        if (hora.isNotBlank()) {
                            // Textos de los 3 intentos = plan del orquestador (sin red, banco offline al sonar).
                            alarmScheduler.createLocalAlarm(
                                currentSession.id, hora, a.optString("titulo").takeIf { !a.isNull("titulo") }.orEmpty(),
                                com.me2.android.net.AlarmDispatchStage.parsePlan(a.optJSONArray("dispatchPlan")),
                                // Instante absoluto del servidor: la alarma no depende de la hora/zona del teléfono.
                                atMillis = a.optLong("disparoEpochMs", 0L).takeIf { it > 0L }
                            )
                            // Sin permiso de notificaciones la alarma no se ve: se vuelve a pedir en este momento.
                            ensureNotificationPermission()
                        }
                    }
                    "cancelar_local" -> alarmScheduler.findByHour(currentSession.id, a.optString("hora").takeIf { !a.isNull("hora") })
                        .forEach { alarmScheduler.cancelAndSync(it.id); notificationCoordinator.cancelAlarmNotifications(it.id) }
                    "creada" -> syncBackendAlarms()
                }
            }
            // Calendario propio: el evento creado/borrado por chat se guarda en el teléfono; su aviso local se arma o cancela.
            actions.optJSONObject("evento")?.let { evento ->
                val change = runCatching { calendarStore.applyChatAction(currentSession.id, evento) }.getOrNull()
                // Sin cambio local (evento del servidor de clientes viejos, o falla de disco): el aviso igual se arma.
                (change?.created?.toBackendJson() ?: evento.optJSONObject("evento")?.takeIf { change == null })?.let(::scheduleReminderFrom)
                if (evento.optString("accion") == "eliminar_local") {
                    val ids = evento.optJSONArray("ids")
                    for (i in 0 until (ids?.length() ?: 0)) ids?.optString(i)?.takeIf { it.isNotBlank() }?.let { id ->
                        runCatching {
                            // Borrado por chat: se cancelan los dos avisos del evento (24 h antes y a la hora).
                            alarmScheduler.cancelReminder(id)
                            notificationCoordinator.cancelAlarmNotifications(Me2AlarmScheduler.EVENT_PREFIX + id)
                            notificationCoordinator.cancelAlarmNotifications(Me2AlarmScheduler.DAY_BEFORE_PREFIX + id)
                        }
                    }
                }
            }
            // Premium / Modo Adulto exige 18+ y la cuenta no tiene la fecha: se pide ahora el permiso (incremental).
            if (actions.optBoolean("verificarEdad")) requestAgeVerification()
            // Premium local: el estado nuevo (fiscal | proyectos) queda en la memoria local del teléfono (y en el respaldo).
            actions.optJSONObject("premium")?.let { p ->
                val estado = p.optJSONObject("estado")
                if (p.optString("persistidoEn") == "telefono" && estado != null) localMemoryStore.savePremiumModule(currentSession.id, p.optString("modulo"), estado)
            }
            Me2SyncWorker.enqueueIfPending(this)
        }.onFailure { Log.w(TAG, "acciones: ${it.javaClass.simpleName}") }
    }

    /**
     * Autorización incremental del scope de fecha de nacimiento + serverAuthCode (el login no lo pide). Nunca crashea:
     * sin Play Services, sin cuenta o con error, Premium / Modo Adulto quedan bloqueados como antes.
     */
    private fun requestAgeVerification() {
        val webId = ApiConfig.googleWebClientId
        if (ageAuthInFlight || webId.isBlank() || (currentSession.authToken.isNullOrBlank() && !currentSession.isDeviceSession)) return
        ageAuthInFlight = true
        runCatching {
            com.google.android.gms.auth.api.identity.Identity.getAuthorizationClient(this)
                .authorize(com.me2.android.auth.AgeVerification.request(webId, currentSession.email))
                .addOnSuccessListener { r ->
                    val pending = r.pendingIntent
                    if (r.hasResolution() && pending != null) {
                        runCatching { ageAuthLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(pending.intentSender).build()) }
                            .onFailure { ageAuthInFlight = false; Log.w(TAG, "edad: no se pudo abrir el permiso (${it.javaClass.simpleName})") }
                    } else {
                        ageAuthInFlight = false
                        submitAgeCode(r.serverAuthCode)
                    }
                }
                .addOnFailureListener { ageAuthInFlight = false; Log.w(TAG, "edad: autorización falló (${it.javaClass.simpleName})") }
        }.onFailure { ageAuthInFlight = false; Log.w(TAG, "edad: autorización no disponible (${it.javaClass.simpleName})") }
    }

    /** El backend canjea el código y lee la fecha (People API); el próximo turno del flujo Premium ya la usa. */
    private fun submitAgeCode(code: String?) {
        if (code.isNullOrBlank() || (currentSession.authToken.isNullOrBlank() && !currentSession.isDeviceSession)) return
        val session = currentSession
        thread {
            runCatching { backendClient.submitAgeAuthCode(session, code) }
                .onSuccess { Log.i(TAG, "edad: verificación = $it") }
                .onFailure { Log.w(TAG, "edad: el backend no pudo verificar (${it.javaClass.simpleName})") }
        }
    }

    private fun scheduleReminderFrom(evento: JSONObject) {
        val at = runCatching {
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).apply { timeZone = com.me2.android.time.Me2Clock.ZONE }.parse("${evento.optString("fecha")} ${evento.optString("hora", "08:00")}")?.time
        }.getOrNull() ?: return
        alarmScheduler.scheduleReminder(currentSession.id, evento.optString("id").ifBlank { null }, evento.optString("descripcion"), at)
    }

    private fun resolveAlarmEvent(alarmId: String, stage: Int, onReported: () -> Unit = {}) {
        if ((currentSession.authToken.isNullOrBlank() && !currentSession.isDeviceSession) || !backendClient.isConfigured() || !backendClient.isOnline(this)) {
            return
        }
        thread {
            runCatching {
                backendClient.reportAlarmEvent(currentSession, alarmId, stage, "respondio")
            }.onSuccess {
                // Sin texto fijo en el chat: la respuesta a la alarma la redacta Dolphin en el turno del usuario.
                runCatching(onReported)
            }
        }
    }

    /**
     * Sesiones guardadas por versiones anteriores tienen como id el de la cuenta de Google (no el del backend) y
     * todas las rutas /api/.../:userId responden 403. Se consulta /api/auth/me y se migra lo local al userId real.
     */
    private fun reconcileBackendUserId() {
        val session = currentSession
        val token = session.authToken
        if (session.isDemo || token.isNullOrBlank() || !backendClient.isConfigured()) return
        thread {
            val backendId = runCatching { backendClient.fetchAuthenticatedUserId(token) }.getOrNull() ?: return@thread
            if (backendId == session.id) return@thread
            UserIdMigration.migrate(this, session.id, backendId)
            runOnUiThread {
                if (currentSession.id != session.id) return@runOnUiThread
                updateCurrentSession(currentSession.copy(id = backendId))
                runCatching { hydrateConversation() }
            }
        }
    }

    private fun updateCurrentSession(session: UserSession) {
        currentSession = session
        sessionStorage.saveUser(session)
        setupBitacora(session)
    }

    private fun completeSignOut() {
        // Las sesiones no vencen solas: el cierre explícito las revoca en el backend (best effort, en segundo plano).
        currentSession.authToken?.takeIf { it.isNotBlank() && !currentSession.isDemo && backendClient.isConfigured() }?.let { token ->
            thread(name = "me2-logout") { runCatching { backendClient.logout(token) } }
        }
        com.me2.android.net.Me2SessionRecovery.reset()
        val options = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
            .build()
        GoogleSignIn.getClient(this, options)
            .signOut()
            .addOnCompleteListener {
                initiativeScheduler.cancel()
                initiativeStore.clearActiveContext(currentSession.id)
                initiativeStore.records(currentSession.id).forEach {
                    notificationCoordinator.cancelInitiative(currentSession.id, it.getString("id"))
                    initiativeStore.cancelled(currentSession.id, it.getString("id"))
                }
                sessionStorage.clear()
                startActivity(Intent(this, LoginActivity::class.java))
                finish()
            }
    }

    private fun performPremiumBackup(onComplete: (() -> Unit)? = null) {
        if ((currentSession.authToken.isNullOrBlank() && !currentSession.isDeviceSession) || !backendClient.isConfigured() || !backendClient.isOnline(this)) {
            Toast.makeText(this, getString(R.string.premium_backup_failed), Toast.LENGTH_SHORT).show()
            onComplete?.invoke()
            return
        }

        thread {
            runCatching {
                val memory = localMemoryStore.load(currentSession.id)
                val material = backupMaterial ?: backendClient.fetchBackupMaterial(currentSession)
                backupMaterial = material
                val encrypted = premiumBackupCrypto.encrypt(currentSession, memory, material)
                // Hilo en tiempo y espacio (metadato en claro: solo fecha + zona; la ciudad la completa el backend).
                encrypted.put("continuidad", JSONObject().apply {
                    memory.lastInteractionAt()?.let { put("ultimaInteraccionAt", it) }
                    put("lugar", JSONObject().put("zonaHoraria", com.me2.android.time.Me2Clock.ZONE_ID))
                })
                backendClient.uploadEncryptedBackup(currentSession, encrypted)
            }.onSuccess {
                runOnUiThread {
                    Toast.makeText(this, getString(R.string.premium_backup_done), Toast.LENGTH_SHORT).show()
                    onComplete?.invoke()
                }
            }.onFailure {
                runOnUiThread {
                    Toast.makeText(this, getString(R.string.premium_backup_failed), Toast.LENGTH_SHORT).show()
                    onComplete?.invoke()
                }
            }
        }
    }

    private fun restorePremiumBackup(silent: Boolean = false) {
        if ((currentSession.authToken.isNullOrBlank() && !currentSession.isDeviceSession) || !backendClient.isConfigured() || !backendClient.isOnline(this)) {
            if (!silent) {
                Toast.makeText(this, getString(R.string.premium_restore_failed), Toast.LENGTH_SHORT).show()
            }
            return
        }

        thread {
            runCatching {
                val payload = runCatching { backendClient.restoreEncryptedBackup(currentSession, Build.MODEL) }
                    .getOrElse { backendClient.downloadEncryptedBackup(currentSession) }
                val material = backupMaterial ?: backendClient.fetchBackupMaterial(currentSession)
                backupMaterial = material
                payload?.let { premiumBackupCrypto.decrypt(currentSession, it, material) }
            }.onSuccess { memory ->
                runOnUiThread {
                    when {
                        memory == null && !silent -> {
                            Toast.makeText(this, getString(R.string.premium_restore_empty), Toast.LENGTH_SHORT).show()
                        }

                        memory != null -> {
                            localMemoryStore.replace(memory.copy(userId = currentSession.id))
                            // Teléfono nuevo: si el respaldo trae relación previa, la presentación no vuelve a sonar.
                            if (com.me2.android.media.PresentationGate.alreadySeen(memory.presentationCompletedAt, memory.conversation.isEmpty())) {
                                markPresentationSeen()
                                if (presentationSequenceActive) {
                                    presentationSequenceActive = false
                                    avatarMode = AvatarState.LOOP_NEUTRAL
                                    setChatInputEnabled(true)
                                    fallbackToLoopNeutral(forceReload = true)
                                }
                            }
                            startedFromEmptyLocalMemory = false
                            hydrateConversation()
                            if (!silent) {
                                Toast.makeText(this, getString(R.string.premium_restore_done), Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            }.onFailure {
                if (!silent) {
                    runOnUiThread {
                        Toast.makeText(this, getString(R.string.premium_restore_failed), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun refreshProfilePhoto() {
        if (!::binding.isInitialized || !::currentSession.isInitialized) return
        val path = currentSession.photoUrl
        val local = path?.takeIf { it.startsWith("/") || it.startsWith("file:") }?.let { raw ->
            val file = if (raw.startsWith("file:")) File(Uri.parse(raw).path ?: return@let null) else File(raw)
            file.takeIf { it.isFile }
        }
        if (local != null) {
            val bitmap = BitmapFactory.decodeFile(local.absolutePath)
            if (bitmap != null) {
                binding.profileImage.setImageBitmap(bitmap)
                binding.profileImage.visibility = View.VISIBLE
                binding.editProfileButton.visibility = View.GONE
                return
            }
        }
        // Sin foto del usuario: solo marco + lápiz (nunca logo ME2).
        binding.profileImage.setImageDrawable(null)
        binding.profileImage.visibility = View.GONE
        binding.editProfileButton.visibility = View.VISIBLE
    }

    private fun persistProfilePhoto(uri: Uri) {
        val dest = File(filesDir, "profile_photo.jpg")
        contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(dest).use { output -> input.copyTo(output) }
        } ?: error("no input stream")
        currentSession = currentSession.copy(photoUrl = dest.absolutePath)
        sessionStorage.saveUser(currentSession)
    }

}

/** Dato para /chat: la alarma más reciente que el INPUT respondió (hora, título, último intento que sonó). */
internal fun alarmaRespondidaContext(answered: List<StoredAlarmRecord>): JSONObject? {
    val r = answered.filter { it.kind == StoredAlarmRecord.KIND_ALARM }.maxByOrNull { it.firedStage } ?: return null
    return runCatching {
        JSONObject().put("hora", r.hour).put("titulo", r.title).put("intento", r.firedStage.coerceIn(1, 3))
    }.getOrNull()
}
