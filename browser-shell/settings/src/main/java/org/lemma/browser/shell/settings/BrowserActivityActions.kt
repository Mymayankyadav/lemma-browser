// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.settings

/** Activity callbacks provided by a browser shell with B32 wiring. */
interface BrowserActivityActions {
    fun openExternalAddress(location: String)
    fun onUserLeaveHint()
}
