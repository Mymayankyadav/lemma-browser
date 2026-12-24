// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities

internal const val DOWNLOAD_WIFI_THRESHOLD = 100_000_000L

/** One owner's Now action applies only to this transfer, never to later downloads. */
internal class DownloadWifiRule(private val enabled: Boolean) {
    var ownerOverride = false
        private set

    fun needsWifi(totalBytes: Long?, copied: Long = 0): Boolean = enabled && !ownerOverride &&
        ((totalBytes ?: 0) > DOWNLOAD_WIFI_THRESHOLD || copied > DOWNLOAD_WIFI_THRESHOLD)

    fun now(): Boolean {
        if (!enabled || ownerOverride) return false
        ownerOverride = true
        return true
    }
}

/** Observe only while a Line network transfer may need the metered-connection rule. */
internal interface DownloadConnection {
    fun unmetered(): Boolean
    fun observe(active: Boolean)
}

internal class DownloadNetwork(context: Context, private val changed: () -> Unit) : DownloadConnection {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private var observing = false
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = changed()
        override fun onLost(network: Network) = changed()
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = changed()
    }

    override fun unmetered(): Boolean = runCatching {
        val network = manager.activeNetwork ?: return@runCatching false
        val capabilities = manager.getNetworkCapabilities(network) ?: return@runCatching false
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }.getOrDefault(false)

    override fun observe(active: Boolean) {
        if (active == observing) return
        if (active) {
            observing = runCatching { manager.registerDefaultNetworkCallback(callback) }.isSuccess
        } else {
            runCatching { manager.unregisterNetworkCallback(callback) }
            observing = false
        }
    }
}
