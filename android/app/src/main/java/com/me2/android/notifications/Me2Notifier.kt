package com.me2.android.notifications

import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.me2.android.R
import com.me2.android.projects.ProjectChatActivity

/**
 * Notificaciones locales de tareas largas del equipo de agentes y builds de GitHub Actions.
 */
object Me2Notifier {
    const val CHANNEL_ID = "me2_tasks"
    private const val CHANNEL_NAME = "Tareas y compilaciones de ME2"
    private const val PREFS_NAME = "me2_notif_prefs"
    private const val KEY_ASKED = "asked_post_notifications"
    const val REQ_POST_NOTIFICATIONS = 4201

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Avisos cuando el Orquestador o una compilación de GitHub Actions finalizan"
            enableVibration(true)
        }
        manager.createNotificationChannel(channel)
    }

    fun hasPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    /** Pide POST_NOTIFICATIONS en Android 13+ una sola vez, de forma respetuosa y sin insistir. */
    fun requestPermissionIfNeeded(activity: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (hasPermission(activity)) return
        val prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_ASKED, false)) return
        prefs.edit().putBoolean(KEY_ASKED, true).apply()
        ActivityCompat.requestPermissions(
            activity,
            arrayOf(Manifest.permission.POST_NOTIFICATIONS),
            REQ_POST_NOTIFICATIONS
        )
    }

    fun notifyTeamFinished(context: Context, projectId: String, projectName: String, success: Boolean) {
        if (!hasPermission(context)) return
        ensureChannel(context)
        val safeName = projectName.ifBlank { "tu proyecto" }
        val title = if (success) "Orquestador terminó en $safeName" else "Orquestador finalizó en $safeName"
        val body = if (success) {
            "El equipo completó tu pedido. Tocá para ver el resultado."
        } else {
            "La tarea cerró con un aviso. Tocá para revisar el chat."
        }
        showProjectNotification(context, projectId, 7100 + (projectId.hashCode() and 0x3FF), title, body)
    }

    fun notifyBuildFinished(
        context: Context,
        projectId: String,
        projectName: String,
        success: Boolean,
        runName: String? = null
    ) {
        if (!hasPermission(context)) return
        ensureChannel(context)
        val safeName = projectName.ifBlank { "tu proyecto" }
        val statusLabel = if (success) "Éxito" else "Error"
        val title = "Build de $safeName: $statusLabel"
        val wf = runName?.takeIf { it.isNotBlank() } ?: "GitHub Actions"
        val body = if (success) {
            "$wf compiló correctamente. Tocá para ver los artefactos."
        } else {
            "$wf falló. Tocá para auto-corregir con el equipo."
        }
        showProjectNotification(context, projectId, 8200 + (projectId.hashCode() and 0x3FF), title, body)
    }

    private fun showProjectNotification(
        context: Context,
        projectId: String,
        notifId: Int,
        title: String,
        body: String
    ) {
        val intent = Intent(context, ProjectChatActivity::class.java).apply {
            putExtra(ProjectChatActivity.EXTRA_ID, projectId)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            context,
            notifId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pi)
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(notifId, notification)
        }
    }
}
