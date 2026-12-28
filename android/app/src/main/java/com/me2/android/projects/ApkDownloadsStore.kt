package com.me2.android.projects

import android.content.Context
import java.io.File

/** APKs descargados por ME2, guardados en la carpeta privada de la app (filesDir/apks), expuesta vía FileProvider. */
object ApkDownloadsStore {
    data class LocalApk(val file: File, val name: String, val sizeBytes: Long, val modifiedAt: Long)

    fun dir(context: Context): File = File(context.filesDir, "apks").apply { mkdirs() }

    fun list(context: Context): List<LocalApk> =
        (dir(context).listFiles() ?: emptyArray())
            .filter { it.isFile && it.name.endsWith(".apk", ignoreCase = true) }
            .sortedByDescending { it.lastModified() }
            .map { LocalApk(it, it.name, it.length(), it.lastModified()) }

    /** Nombre de archivo seguro (sin rutas) y siempre terminado en .apk. */
    fun safeName(raw: String?, fallback: String = "app.apk"): String {
        val base = (raw ?: "").substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]+"), "_").trimStart('.')
        val n = base.ifBlank { fallback }
        return if (n.endsWith(".apk", ignoreCase = true)) n else "$n.apk"
    }

    /** Destino sin pisar un archivo existente: agrega " (2)", " (3)"… */
    fun uniqueTarget(context: Context, name: String): File {
        val d = dir(context)
        val safe = safeName(name)
        var f = File(d, safe)
        var i = 2
        val stem = safe.dropLast(4)
        while (f.exists()) { f = File(d, "$stem ($i).apk"); i++ }
        return f
    }

    fun delete(file: File): Boolean = file.isFile && file.name.endsWith(".apk", true) && file.delete()

    fun formatSize(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    /** Repos disponibles: los de los proyectos del usuario + los de su cuenta de GitHub, sin repetir. */
    fun reposDisponibles(proyectos: List<String>, cuenta: List<String>, preseleccionado: String? = null): List<String> {
        val ok = Regex("^[\\w.-]+/[\\w.-]+$")
        val all = (listOfNotNull(preseleccionado?.takeIf { it.isNotBlank() }) + proyectos + cuenta)
            .map { it.trim() }.filter { ok.matches(it) }
        return all.distinct()
    }
}
