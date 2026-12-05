// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.content.Context

/** The foreground host owns this manager. Give lookup callers only [lookupSessions]. */
class ProfileManager @JvmOverloads constructor(
    context: Context,
    prototypeGate: LookupPrototypeGate? = null,
) {
    private val prototype = LookupPrototypeHost(context.applicationContext, prototypeGate)

    fun openPersonal(context: Context, uri: String, onTitle: (String) -> Unit): BrowserPage =
        BrowserPage(context, BrowserProfile.Personal, uri, onTitle)

    /** Observe top-level locations without exposing the personal session to the manual shell. */
    fun openPersonal(
        context: Context,
        uri: String,
        onTitle: (String) -> Unit,
        onLocation: (String) -> Unit,
    ): BrowserPage = BrowserPage(context, BrowserProfile.Personal, uri, onTitle, onLocation)

    /** Open an embeddable page inside an existing Strict host. Other hosts must use [StrictPrivateEntry]. */
    fun openPrivate(context: Context, uri: String, onTitle: (String) -> Unit): BrowserPage =
        BrowserPage(context, BrowserProfile.Private, uri, onTitle)

    val lookupSessions: LookupSessions = LookupSessions(prototype::open)

    /** The host calls this on Stop, revocation or loss of foreground authorization. */
    fun stopLookupPrototype() = prototype.stop()
}

internal class BrowserProfile private constructor(val id: String, val isPrivate: Boolean) {
    companion object {
        val Personal = BrowserProfile("personal", false)
        val Private = BrowserProfile("private", true)
        private val lookupId = Regex("ai:[a-z0-9][a-z0-9_-]{0,63}")

        fun lookup(id: String): BrowserProfile {
            require(lookupId.matches(id)) { "Expected an ai: profile ID" }
            return BrowserProfile(id, true)
        }
    }
}
