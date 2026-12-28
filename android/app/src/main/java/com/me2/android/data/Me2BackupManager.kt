package com.me2.android.data

import android.content.Context
import com.me2.android.projects.ProjectHistoryEntry
import com.me2.android.projects.ProjectHistoryStore
import com.me2.android.projects.ProjectMainReport
import com.me2.android.projects.ProjectReportsStore
import com.me2.android.projects.ProjectStore
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class BackupImportSummary(
    val projectsRestored: Int,
    val mainMessagesRestored: Int,
    val historyEntriesRestored: Int,
    val reportsRestored: Int,
    val galleryEntriesRestored: Int
)

/**
 * Backup cifrado local (.me2backup) de chats principales, proyectos, historiales, reportes y galería generada.
 * Seguridad:
 * - Cifrado autenticado AES-256-GCM + derivación PBKDF2WithHmacSHA256 con sal e IV aleatorios por archivo.
 * - NUNCA incluye tokens de GitHub ni credenciales de Conectores.
 */
class Me2BackupManager(private val context: Context) {

    fun exportPayloadJson(userId: String): JSONObject {
        val mainChat = MainChatStore(context).load(userId)
        val projects = ProjectStore(context).list(userId)
        val historyStore = ProjectHistoryStore(context)
        val reports = ProjectReportsStore(context).list(userId)
        val gallery = GeneratedGalleryStore(context).listAllForBackup(userId)

        val mainChatJson = JSONObject().apply {
            put("hiddenThrough", mainChat?.hiddenThrough ?: 0L)
            put("conversation", JSONArray().apply {
                mainChat?.conversation?.forEach { e ->
                    put(JSONObject().apply {
                        put("role", e.role)
                        put("text", e.text)
                        put("timestamp", e.timestamp)
                        e.initiativeId?.let { put("initiativeId", it) }
                        e.reaction?.let { put("reaction", it) }
                        if (e.pending) put("pendiente", true)
                        e.imagePath?.let { put("imagePath", it) }
                        e.gifUrl?.let { put("gifUrl", it) }
                    })
                }
            })
        }

        val projectsArr = JSONArray()
        val historyMap = JSONObject()
        for (p in projects) {
            projectsArr.put(ProjectStore.toJson(p))
            val entries = historyStore.list(userId, p.id)
            if (entries.isNotEmpty()) {
                historyMap.put(p.id, JSONArray().apply {
                    entries.forEach { h ->
                        put(JSONObject().apply {
                            put("id", h.id)
                            put("projectId", h.projectId)
                            put("ts", h.ts)
                            put("agente", h.agente)
                            put("servicio", h.servicio)
                            put("titulo", h.titulo)
                            put("detalle", h.detalle)
                            put("repo", h.repo)
                            put("path", h.path)
                            put("commitSha", h.commitSha)
                            put("previousContent", h.previousContent ?: JSONObject.NULL)
                            put("existedBefore", h.existedBefore)
                            put("externalId", h.externalId)
                            put("undoable", h.undoable)
                            put("undone", h.undone)
                        })
                    }
                })
            }
        }

        val reportsArr = JSONArray().apply {
            reports.forEach { r ->
                put(JSONObject().apply {
                    put("id", r.id)
                    put("projectId", r.projectId)
                    put("projectName", r.projectName)
                    put("summary", r.summary)
                    put("createdAt", r.createdAt)
                    put("delivered", r.delivered)
                })
            }
        }

        val galleryArr = JSONArray().apply {
            gallery.forEach { g ->
                put(JSONObject().apply {
                    put("id", g.id)
                    put("localPath", g.localPath)
                    put("prompt", g.prompt)
                    put("timestamp", g.timestamp)
                    g.remoteUrl?.let { put("remoteUrl", it) }
                })
            }
        }

        return JSONObject().apply {
            put("schemaVersion", 1)
            put("exportedAt", System.currentTimeMillis())
            put("tokensIncluded", false)
            put("mainChat", mainChatJson)
            put("projects", projectsArr)
            put("projectHistory", historyMap)
            put("projectReports", reportsArr)
            put("generatedGallery", galleryArr)
        }
    }

    fun exportEncrypted(userId: String, passphrase: String): ByteArray {
        val payload = exportPayloadJson(userId).toString()
        return encryptPayload(payload, passphrase).toByteArray(Charsets.UTF_8)
    }

    fun importEncrypted(userId: String, bytes: ByteArray, passphrase: String): BackupImportSummary {
        val plaintext = decryptPayload(bytes.toString(Charsets.UTF_8), passphrase)
        val root = JSONObject(plaintext)

        var mainMessagesRestored = 0
        root.optJSONObject("mainChat")?.let { mc ->
            val arr = mc.optJSONArray("conversation") ?: JSONArray()
            val incoming = (0 until arr.length()).mapNotNull { i ->
                val item = arr.optJSONObject(i) ?: return@mapNotNull null
                val text = item.optString("text")
                val imagePath = item.optString("imagePath").takeIf { it.isNotBlank() }
                val gifUrl = item.optString("gifUrl").takeIf { it.isNotBlank() }
                if (text.isBlank() && imagePath == null && gifUrl == null) null else LocalConversationEntry(
                    role = item.optString("role", "user"),
                    text = text,
                    timestamp = item.optLong("timestamp", 0L),
                    initiativeId = item.optString("initiativeId").takeIf { it.isNotBlank() },
                    reaction = item.optString("reaction").takeIf { it.isNotBlank() },
                    pending = item.optBoolean("pendiente", false),
                    imagePath = imagePath,
                    gifUrl = gifUrl
                )
            }
            if (incoming.isNotEmpty()) {
                val mainStore = MainChatStore(context)
                val existing = mainStore.load(userId)
                val merged = ((existing?.conversation ?: emptyList()) + incoming)
                    .distinctBy { Triple(it.timestamp, it.role, it.text) }
                    .sortedBy { it.timestamp }
                    .takeLast(MainChatStore.MAX)
                val hiddenThrough = maxOf(existing?.hiddenThrough ?: 0L, mc.optLong("hiddenThrough", 0L))
                mainStore.save(userId, merged, hiddenThrough)
                mainMessagesRestored = incoming.size
            }
        }

        val projectsArr = root.optJSONArray("projects") ?: JSONArray()
        val incomingProjects = (0 until projectsArr.length()).mapNotNull { i ->
            projectsArr.optJSONObject(i)?.let { ProjectStore.fromJson(it) }
        }
        val projectsRestored = ProjectStore(context).mergeFromBackup(userId, incomingProjects)

        var historyRestored = 0
        val historyStore = ProjectHistoryStore(context)
        val historyObj = root.optJSONObject("projectHistory")
        if (historyObj != null) {
            val keys = historyObj.keys()
            while (keys.hasNext()) {
                val projId = keys.next()
                val arr = historyObj.optJSONArray(projId) ?: continue
                val entries = (0 until arr.length()).mapNotNull { i ->
                    val o = arr.optJSONObject(i) ?: return@mapNotNull null
                    ProjectHistoryEntry(
                        id = o.optString("id"),
                        projectId = o.optString("projectId", projId),
                        ts = o.optLong("ts", 0L),
                        agente = o.optString("agente", "orquestador"),
                        servicio = o.optString("servicio", "github"),
                        titulo = o.optString("titulo", ""),
                        detalle = o.optString("detalle", ""),
                        repo = o.optString("repo", ""),
                        path = o.optString("path", ""),
                        commitSha = o.optString("commitSha", ""),
                        previousContent = if (o.has("previousContent") && !o.isNull("previousContent")) o.optString("previousContent") else null,
                        existedBefore = o.optBoolean("existedBefore", false),
                        externalId = o.optString("externalId", ""),
                        undoable = o.optBoolean("undoable", false),
                        undone = o.optBoolean("undone", false)
                    )
                }
                historyRestored += historyStore.mergeFromBackup(userId, projId, entries)
            }
        }

        val reportsArr = root.optJSONArray("projectReports") ?: JSONArray()
        val incomingReports = (0 until reportsArr.length()).mapNotNull { i ->
            val o = reportsArr.optJSONObject(i) ?: return@mapNotNull null
            val summary = o.optString("summary").trim()
            if (summary.isBlank()) null else ProjectMainReport(
                id = o.optString("id"),
                projectId = o.optString("projectId"),
                projectName = o.optString("projectName"),
                summary = summary,
                createdAt = o.optLong("createdAt", 0L),
                delivered = o.optBoolean("delivered", false)
            )
        }
        val reportsRestored = ProjectReportsStore(context).mergeFromBackup(userId, incomingReports)

        val galleryArr = root.optJSONArray("generatedGallery") ?: JSONArray()
        val incomingGallery = (0 until galleryArr.length()).mapNotNull { i ->
            val o = galleryArr.optJSONObject(i) ?: return@mapNotNull null
            val path = o.optString("localPath")
            if (path.isBlank()) null else GeneratedImageEntry(
                id = o.optString("id"),
                localPath = path,
                prompt = o.optString("prompt"),
                timestamp = o.optLong("timestamp", 0L),
                remoteUrl = o.optString("remoteUrl").takeIf { it.isNotBlank() }
            )
        }
        val galleryRestored = GeneratedGalleryStore(context).mergeFromBackup(userId, incomingGallery)

        return BackupImportSummary(
            projectsRestored = projectsRestored,
            mainMessagesRestored = mainMessagesRestored,
            historyEntriesRestored = historyRestored,
            reportsRestored = reportsRestored,
            galleryEntriesRestored = galleryRestored
        )
    }

    companion object {
        const val FORMAT = "me2-backup"
        const val VERSION = 1
        private const val KDF_ITERATIONS = 150_000
        private const val SALT_BYTES = 16
        private const val IV_BYTES = 12

        fun suggestedFileName(): String {
            val stamp = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
            return "me2-backup-$stamp.me2backup"
        }

        fun encryptPayload(plaintextJson: String, passphrase: String): String {
            val pass = passphrase.trim()
            require(pass.length >= 6) { "La clave debe tener al menos 6 caracteres." }
            val rng = SecureRandom()
            val salt = ByteArray(SALT_BYTES).also { rng.nextBytes(it) }
            val iv = ByteArray(IV_BYTES).also { rng.nextBytes(it) }
            val key = deriveKey(pass, salt, KDF_ITERATIONS)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
            val ciphertext = cipher.doFinal(plaintextJson.toByteArray(Charsets.UTF_8))

            return JSONObject().apply {
                put("format", FORMAT)
                put("version", VERSION)
                put("createdAt", System.currentTimeMillis())
                put("kdf", "PBKDF2WithHmacSHA256")
                put("iterations", KDF_ITERATIONS)
                put("salt", b64Encode(salt))
                put("iv", b64Encode(iv))
                put("ciphertext", b64Encode(ciphertext))
            }.toString()
        }

        fun decryptPayload(encryptedText: String, passphrase: String): String {
            val pass = passphrase.trim()
            require(pass.isNotEmpty()) { "Ingresá la clave del backup." }
            val env = JSONObject(encryptedText)
            require(env.optString("format") == FORMAT) { "El archivo no es un backup válido de ME2." }
            val iterations = env.optInt("iterations", KDF_ITERATIONS).coerceIn(10_000, 600_000)
            val salt = b64Decode(env.getString("salt"))
            val iv = b64Decode(env.getString("iv"))
            val ciphertext = b64Decode(env.getString("ciphertext"))
            val key = deriveKey(pass, salt, iterations)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            return cipher.doFinal(ciphertext).toString(Charsets.UTF_8)
        }

        private fun deriveKey(passphrase: String, salt: ByteArray, iterations: Int): SecretKeySpec {
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            val spec = PBEKeySpec(passphrase.toCharArray(), salt, iterations, 256)
            return SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
        }

        private const val B64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

        internal fun b64Encode(input: ByteArray): String {
            val out = StringBuilder(((input.size + 2) / 3) * 4)
            var i = 0
            while (i < input.size) {
                val b0 = input[i++].toInt() and 0xFF
                val b1 = if (i < input.size) input[i++].toInt() and 0xFF else -1
                val b2 = if (i < input.size) input[i++].toInt() and 0xFF else -1
                out.append(B64_ALPHABET[b0 shr 2])
                out.append(B64_ALPHABET[((b0 and 0x03) shl 4) or (if (b1 >= 0) b1 shr 4 else 0)])
                out.append(if (b1 >= 0) B64_ALPHABET[((b1 and 0x0F) shl 2) or (if (b2 >= 0) b2 shr 6 else 0)] else '=')
                out.append(if (b2 >= 0) B64_ALPHABET[b2 and 0x3F] else '=')
            }
            return out.toString()
        }

        internal fun b64Decode(input: String): ByteArray {
            val clean = input.filter { !it.isWhitespace() }
            require(clean.length % 4 == 0) { "Base64 inválido" }
            val pad = when {
                clean.endsWith("==") -> 2
                clean.endsWith("=") -> 1
                else -> 0
            }
            val out = ByteArray((clean.length / 4) * 3 - pad)
            var outIdx = 0
            var i = 0
            while (i < clean.length) {
                val c0 = b64Val(clean[i++])
                val c1 = b64Val(clean[i++])
                val c2 = if (clean[i] == '=') -1 else b64Val(clean[i])
                i++
                val c3 = if (clean[i] == '=') -1 else b64Val(clean[i])
                i++
                out[outIdx++] = ((c0 shl 2) or (c1 shr 4)).toByte()
                if (c2 >= 0 && outIdx < out.size) out[outIdx++] = (((c1 and 0x0F) shl 4) or (c2 shr 2)).toByte()
                if (c3 >= 0 && outIdx < out.size) out[outIdx++] = (((c2 and 0x03) shl 6) or c3).toByte()
            }
            return out
        }

        private fun b64Val(c: Char): Int = when (c) {
            in 'A'..'Z' -> c - 'A'
            in 'a'..'z' -> c - 'a' + 26
            in '0'..'9' -> c - '0' + 52
            '+' -> 62
            '/' -> 63
            else -> throw IllegalArgumentException("Carácter Base64 inválido: $c")
        }
    }
}