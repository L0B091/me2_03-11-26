package com.me2.android.data

data class UserSession(
    val displayName: String,
    val email: String,
    val id: String,
    val authToken: String? = null,
    val photoUrl: String? = null,
    val emailVerified: Boolean = false,
    val premiumUntilMillis: Long = 0L,
    val usageMinutes: Long = 0L
) {
    val isPremium: Boolean
        get() = premiumUntilMillis > com.me2.android.time.Me2Clock.now()

    /** Acceso a funciones Premium: Premium real, o todo habilitado mientras el gating está apagado (ME2_ALL_FEATURES_FREE). */
    val accesoPremium: Boolean
        get() = com.me2.android.BuildConfig.ME2_ALL_FEATURES_FREE || isPremium

    /** Temporary aesthetic-preview session (no Google / backend token). */
    val isDemo: Boolean
        get() = id == DEMO_USER_ID

    val isDeviceSession: Boolean
        get() = id.startsWith(DEVICE_ID_PREFIX)

    /** Id aleatorio del dispositivo (sin prefijo), para el header X-ME2-Device-Id. */
    val deviceId: String?
        get() = if (isDeviceSession) id.removePrefix(DEVICE_ID_PREFIX) else null

    /** Nombre para saludos offline: primer nombre real; nunca el rótulo de la sesión demo ("Vista previa"). */
    val greetingName: String?
        get() = if (isDemo) null else displayName.trim().substringBefore(' ').ifBlank { null }

    companion object {
        const val DEMO_USER_ID = "demo-preview-local"

        const val DEVICE_ID_PREFIX = "dev_"

        /** Sesión local por dispositivo (sin Google ni token): el backend la identifica por X-ME2-Device-Id. */
        fun deviceSession(deviceId: String): UserSession = UserSession(displayName = "", email = "", id = DEVICE_ID_PREFIX + deviceId)

        /** Local-only session so MainActivity can open without OAuth. */
        fun demoPreview(): UserSession = UserSession(
            displayName = "Vista previa",
            email = "vista.previa@me2.demo",
            id = DEMO_USER_ID,
            authToken = null,
            photoUrl = null,
            emailVerified = false,
            premiumUntilMillis = 0L,
            usageMinutes = 0L
        )
    }
}
