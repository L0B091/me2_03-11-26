package com.me2.android.net

import android.content.Context
import com.me2.android.data.SessionStorage

/** Id de dispositivo de la sesión local (login con Google apagado), para el header X-ME2-Device-Id. */
object DeviceIdentity {
    @Volatile private var app: Context? = null
    fun init(context: Context) { app = context.applicationContext }

    fun id(): String? {
        val ctx = app ?: return null
        return runCatching { SessionStorage(ctx).loadUser()?.deviceId }.getOrNull()
    }
}
