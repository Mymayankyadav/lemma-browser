// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

/** Trusted host policy for a foreground navigation. Null means no additional denial. */
fun interface BrowserNavigationRules {
    fun denialReason(address: String): String?
}

/** A failed host rule evaluation denies navigation; it never bypasses the existing delegates. */
internal fun navigationDenial(rules: BrowserNavigationRules?, address: String, unavailableReason: String): String? {
    if (rules == null) return null
    return try {
        rules.denialReason(address)?.ifBlank { unavailableReason }?.take(1000)
    } catch (_: Exception) {
        unavailableReason
    }
}
