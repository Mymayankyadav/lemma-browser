// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

internal interface PrivateTabAuthenticator {
    /** Calls back on the activity thread, with true only after successful system authentication. */
    fun authenticate(result: (Boolean) -> Unit)
    fun cancel()
}

internal enum class PrivateAuthMethod { BIOMETRIC_OR_CREDENTIAL, STRONG_BIOMETRIC_THEN_CREDENTIAL, CREDENTIAL }

internal enum class PrivateTabSurface { LOCKED, UNSUPPORTED, TABS }

// Authentication is available throughout minSdk, even where the core cannot yet create Strict pages.
internal fun privateTabSurface(api: Int, locked: Boolean): PrivateTabSurface = when {
    locked -> PrivateTabSurface.LOCKED
    api < 29 -> PrivateTabSurface.UNSUPPORTED
    else -> PrivateTabSurface.TABS
}

/** Both direct open and switcher entry configure future new tabs; a move carries no such setting. */
internal fun privateLaunchStartPage(configuresStartPage: Boolean, addresses: List<String>): String? =
    addresses.firstOrNull()?.takeIf { configuresStartPage }

internal fun privateAuthMethod(api: Int): PrivateAuthMethod = when {
    api >= 30 -> PrivateAuthMethod.BIOMETRIC_OR_CREDENTIAL
    api >= 28 -> PrivateAuthMethod.STRONG_BIOMETRIC_THEN_CREDENTIAL
    else -> PrivateAuthMethod.CREDENTIAL
}

/** The activity owns this state and dispatches lifecycle and authentication events on its main thread. */
internal class PrivateTabLock(
    private val authenticator: PrivateTabAuthenticator,
    private val onChanged: () -> Unit,
) {
    var isLocked = false
        private set
    var authenticationFailed = false
        private set
    val isAuthenticating: Boolean get() = attempt != null
    val canRenderThumbnails: Boolean get() = foreground && !isLocked

    private var away = false
    private var foreground = false
    private var attempt: Any? = null
    private var verified = false

    fun enter(lockOnLeave: Boolean) {
        if (away && lockOnLeave) isLocked = true
        away = false
        onChanged()
    }

    fun setForeground(active: Boolean) {
        foreground = active && !away
        unlockIfVerified()
        onChanged()
    }

    fun leave(lockOnLeave: Boolean, credentialHandoff: Boolean = false) {
        away = true
        foreground = false
        if (lockOnLeave) isLocked = true
        if (!credentialHandoff) {
            val wasAuthenticating = isAuthenticating
            attempt = null
            verified = false
            authenticationFailed = false
            if (wasAuthenticating) authenticator.cancel()
        }
        onChanged()
    }

    fun unlock() {
        if (!foreground || !isLocked || isAuthenticating) return
        val token = Any()
        attempt = token
        verified = false
        authenticationFailed = false
        onChanged()
        authenticator.authenticate { success ->
            if (attempt !== token) return@authenticate
            if (success) {
                verified = true
                unlockIfVerified()
            } else {
                attempt = null
                verified = false
                authenticationFailed = true
            }
            onChanged()
        }
    }

    private fun unlockIfVerified() {
        if (!foreground || !verified) return
        attempt = null
        verified = false
        isLocked = false
    }
}
