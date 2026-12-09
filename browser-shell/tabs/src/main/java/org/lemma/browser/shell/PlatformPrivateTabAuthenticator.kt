// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.annotation.TargetApi
import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.KeyGenerator

/** One platform prompt or credential activity owned by the current Private window. */
@Suppress("DEPRECATION")
internal class PlatformPrivateTabAuthenticator(
    private val activity: Activity,
    private val isHostResumed: () -> Boolean,
) : PrivateTabAuthenticator {
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executor { main.post(it) }
    private var result: ((Boolean) -> Unit)? = null
    private var prompt: CancellationSignal? = null
    private var credentialRequest: Int? = null
    private var credentialCoveredHost = false
    private var credentialReturnedBeforeResume = false

    val waitingForCredential: Boolean
        get() = credentialRequest != null || credentialReturnedBeforeResume

    override fun authenticate(result: (Boolean) -> Unit) {
        cancel()
        this.result = result
        val keyguard = activity.getSystemService(KeyguardManager::class.java)
        if (keyguard?.isDeviceSecure != true) {
            complete(false)
            return
        }
        when (privateAuthMethod(Build.VERSION.SDK_INT)) {
            PrivateAuthMethod.BIOMETRIC_OR_CREDENTIAL -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) modernPrompt() else complete(false)
            }
            PrivateAuthMethod.STRONG_BIOMETRIC_THEN_CREDENTIAL -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) legacyPrompt() else complete(false)
            }
            PrivateAuthMethod.CREDENTIAL -> showCredential()
        }
    }

    @TargetApi(Build.VERSION_CODES.R)
    private fun modernPrompt() {
        val signal = CancellationSignal()
        prompt = signal
        try {
            BiometricPrompt.Builder(activity)
                .setTitle(activity.getText(R.string.private_tab_lock_unlock))
                .setAllowedAuthenticators(
                    BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL,
                )
                .build()
                .authenticate(signal, executor, object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        if (prompt === signal) complete(isHostResumed())
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        if (prompt === signal) complete(false)
                    }
                })
        } catch (_: RuntimeException) {
            complete(false)
        }
    }

    @TargetApi(Build.VERSION_CODES.P)
    private fun legacyPrompt() {
        // API 28/29 has no strength selector. A per-use AndroidKeyStore operation requires Class 3.
        val cipher = runCatching { strongBiometricCipher() }.getOrNull()
        if (cipher == null) {
            showCredential()
            return
        }
        val signal = CancellationSignal()
        prompt = signal
        try {
            BiometricPrompt.Builder(activity)
                .setTitle(activity.getText(R.string.private_tab_lock_unlock))
                .setNegativeButton(activity.getText(R.string.private_tab_lock_use_credential), executor) { _, _ ->
                    useCredential(signal)
                }
                .build()
                .authenticate(
                    BiometricPrompt.CryptoObject(cipher), signal, executor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                            if (prompt === signal) complete(isHostResumed() && result.cryptoObject?.cipher != null)
                        }

                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                            if (prompt !== signal) return
                            when (errorCode) {
                                BiometricPrompt.BIOMETRIC_ERROR_CANCELED,
                                BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED -> complete(false)
                                else -> useCredential(signal)
                            }
                        }
                    },
                )
        } catch (_: RuntimeException) {
            useCredential(signal)
        }
    }

    private fun strongBiometricCipher(): Cipher {
        val key = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(BIOMETRIC_KEY, KeyProperties.PURPOSE_ENCRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_CBC)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_PKCS7)
                    .setUserAuthenticationRequired(true)
                    .setUserAuthenticationValidityDurationSeconds(-1)
                    .build(),
            )
        }.generateKey()
        return Cipher.getInstance("AES/CBC/PKCS7Padding").apply { init(Cipher.ENCRYPT_MODE, key) }
    }

    private fun useCredential(signal: CancellationSignal) {
        if (prompt !== signal) return
        prompt = null
        signal.cancel()
        showCredential()
    }

    private fun showCredential() {
        if (!isHostResumed()) {
            complete(false)
            return
        }
        try {
            val keyguard = activity.getSystemService(KeyguardManager::class.java)
            val intent = keyguard?.createConfirmDeviceCredentialIntent(
                activity.getText(R.string.private_tab_lock_unlock), null,
            )
            val request = credentialRequests.getAndIncrement()
            if (intent == null || request !in 1..0xffff) {
                complete(false)
                return
            }
            credentialRequest = request
            activity.startActivityForResult(intent.addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION), request)
        } catch (_: RuntimeException) {
            complete(false)
        }
    }

    fun onHostPause() {
        if (waitingForCredential) credentialCoveredHost = true
    }

    fun onHostResume() {
        if (credentialReturnedBeforeResume) complete(true)
    }

    fun onHostFocus() {
        val abandoned = credentialRequest ?: return
        if (!credentialCoveredHost) return
        complete(false)
        runCatching { activity.finishActivity(abandoned) }
    }

    fun onActivityResult(request: Int, code: Int) {
        if (request != credentialRequest) return
        credentialRequest = null
        if (code != Activity.RESULT_OK || isHostResumed()) {
            complete(code == Activity.RESULT_OK)
            return
        }
        // The platform delivers a credential result before resuming its owner. Do not retain a
        // successful result if that immediate foreground handoff is interrupted.
        credentialReturnedBeforeResume = true
        val callback = result
        main.post {
            if (result === callback && credentialReturnedBeforeResume) complete(isHostResumed())
        }
    }

    override fun cancel() {
        val signal = prompt
        val request = credentialRequest
        clear()
        if (signal != null) runCatching { signal.cancel() }
        if (request != null) runCatching { activity.finishActivity(request) }
    }

    private fun complete(success: Boolean) {
        val callback = result
        clear()
        callback?.invoke(success)
    }

    private fun clear() {
        result = null
        prompt = null
        credentialRequest = null
        credentialCoveredHost = false
        credentialReturnedBeforeResume = false
    }

    private companion object {
        const val BIOMETRIC_KEY = "org.lemma.browser.privateTabUnlock"
        val credentialRequests = AtomicInteger(1)
    }
}
