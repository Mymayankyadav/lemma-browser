// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.content.Context

/** The foreground host owns this manager. Give lookup callers only [lookupSessions]. */
class ProfileManager(context: Context) {
    private val applicationContext = context.applicationContext

    fun openPersonal(context: Context, uri: String, onTitle: (String) -> Unit): BrowserPage =
        BrowserPage(context, BrowserProfile.Personal, uri, onTitle)

    fun openPrivate(context: Context, uri: String, onTitle: (String) -> Unit): BrowserPage =
        BrowserPage(context, BrowserProfile.Private, uri, onTitle)

    val lookupSessions: LookupSessions = LookupSessions { profileId, uri, onTitle ->
        val profile = BrowserProfile.lookup(profileId)
        val session = BrowserRuntime.open(applicationContext, profile, onTitle)
        try {
            session.setActive(true)
            session.loadUri(uri)
        } catch (failure: Exception) {
            session.close()
            throw failure
        }
        AutoCloseable {
            BrowserRuntime.requireUiThread()
            if (session.isOpen) session.close()
        }
    }
}

/** Open a headless page in a named AI context. Open and close on the UI thread. */
fun interface LookupSessions {
    fun open(profileId: String, uri: String, onTitle: (String) -> Unit): AutoCloseable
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
