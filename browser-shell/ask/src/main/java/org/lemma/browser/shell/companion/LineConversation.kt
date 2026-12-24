// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import java.time.Instant

/** A tap on an older sheet is never a choice to send to a new listener or another page. */
internal data class LineDestination(val page: CompanionTab, val listener: CompanionAttachment) {
    fun accepts(current: CompanionTab?, connection: CompanionAttachment?, now: Instant): Boolean =
        current == page && connection == listener && now < listener.expiresAt
}

/** No optional permission or unknown network state leaves transport checks authoritative. */
@SuppressLint("MissingPermission")
internal fun Context.lineOffline(): Boolean {
    if (checkSelfPermission(Manifest.permission.ACCESS_NETWORK_STATE) != PackageManager.PERMISSION_GRANTED) return false
    val manager = getSystemService(ConnectivityManager::class.java) ?: return false
    return try { manager.activeNetwork == null } catch (_: SecurityException) { false }
}
