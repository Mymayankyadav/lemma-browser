// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.watch

import org.lemma.browser.rules.Origin
import java.net.URI
import java.util.Locale

enum class WatchAction { READ, VIEW }

/** The trusted owner host supplies its current per-site decisions; page content supplies none. */
fun interface WatchPolicy {
    fun allows(origin: Origin, action: WatchAction): Boolean
}

internal fun WatchPolicy.permits(origin: Origin?, privateTab: Boolean, action: WatchAction): Boolean =
    !privateTab && origin != null && runCatching {
        allows(origin, WatchAction.READ) && (action == WatchAction.READ || allows(origin, WatchAction.VIEW))
    }.getOrDefault(false)

internal fun watchOrigin(uri: URI): Origin? {
    if (!uri.scheme.equals("https", ignoreCase = true) || uri.host == null || uri.rawUserInfo != null) return null
    val suffix = if (uri.port in setOf(-1, 443)) "" else ":${uri.port}"
    return Origin.parse("https://${uri.host.lowercase(Locale.ROOT)}$suffix")
}
