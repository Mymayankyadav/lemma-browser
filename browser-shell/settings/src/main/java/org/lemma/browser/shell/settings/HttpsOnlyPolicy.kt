// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.settings

internal data class HttpsOnlyPermissionChanges(val remove: Set<String>, val allow: Set<String>)

/** Gecko serializes permission principals as display URLs (including a trailing slash). */
internal fun httpsOnlyPermissionChanges(
    storedUrls: Collection<String>,
    exceptions: OriginExceptions,
): HttpsOnlyPermissionChanges {
    val stored = storedUrls.mapNotNull(BrowserOrigin::parse).filter { it.scheme == "http" }
        .mapTo(linkedSetOf(), BrowserOrigin::value)
    val desired = exceptions.origins.filter { it.scheme == "http" }.mapTo(linkedSetOf(), BrowserOrigin::value)
    return HttpsOnlyPermissionChanges(remove = stored - desired, allow = desired - stored)
}
