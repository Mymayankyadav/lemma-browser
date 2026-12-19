// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import java.util.UUID

/** Cookies on 127.0.0.1 span ports. Only pages belonging to this root may receive its seed. */
internal class B49RootSite(port: Int) {
    val storageKey = "b49root-" + UUID.randomUUID()
    private val directory = "/$storageKey"
    val address = "http://127.0.0.1:$port$directory"
    val seedCookie = "$storageKey=seed; Path=$directory/"

    fun route(target: String?): String? =
        target?.takeIf { it.startsWith("$directory/") }?.removePrefix(directory)
}
