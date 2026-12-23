// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler

/** A failure is eligible exactly once, following a confirmed loss of validation. */
internal class OfflineRecovery {
    private var waiting: BrowserFailure? = null
    private var lost = false

    fun failed(failure: BrowserFailure, validated: Boolean?) {
        waiting = failure.takeIf { it.type == BrowserError.OFFLINE && !it.crashed && it.address != null }
        lost = validated == false
    }

    fun consume(current: BrowserFailure?, validated: Boolean?, foreground: Boolean): String? {
        if (waiting !== current) {
            waiting = null
            return null
        }
        if (validated == false) lost = true
        if (!foreground || !lost || validated != true) return null
        val address = waiting?.address
        waiting = null
        return address
    }
}

/** Read the current default when the notification reaches the UI. An older Wi-Fi callback
 * cannot validate a replacement network or authorize retries after the host detaches. */
internal class ValidatedConnection(
    context: Context,
    private val main: Handler,
    private val changed: (Boolean?) -> Unit,
) : AutoCloseable {
    private val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    private var registered = false
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = update()
        override fun onLost(network: Network) = update()
        override fun onAvailable(network: Network) = update()

        private fun update() {
            main.post { if (registered) changed(validated()) }
        }
    }

    init {
        if (context.checkSelfPermission(Manifest.permission.ACCESS_NETWORK_STATE) == PackageManager.PERMISSION_GRANTED) {
            registered = try {
                manager?.registerDefaultNetworkCallback(callback)
                manager != null
            } catch (_: RuntimeException) { false }
        }
    }

    @SuppressLint("MissingPermission")
    fun validated(): Boolean? {
        if (!registered || manager == null) return null
        return try {
            val network = manager.activeNetwork ?: return false
            val caps = manager.getNetworkCapabilities(network) ?: return null
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } catch (_: SecurityException) { null }
    }

    override fun close() {
        if (!registered) return
        registered = false
        try { manager?.unregisterNetworkCallback(callback) } catch (_: RuntimeException) { }
    }
}
