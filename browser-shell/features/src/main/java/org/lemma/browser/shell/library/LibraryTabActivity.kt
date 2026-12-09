// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.library

/** Restoring a saved page is not new activity; subsequent successful loads are, even at the same URL. */
internal class LibraryTabActivity(private val used: () -> Unit) {
    private var restoring = true

    fun locationChanged(valid: Boolean) {
        if (!restoring && valid) used()
    }

    fun loaded(success: Boolean, valid: Boolean) {
        if (!restoring && success && valid) used()
        restoring = false
    }
}
