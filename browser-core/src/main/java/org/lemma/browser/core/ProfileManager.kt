// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.content.Context
import org.mozilla.geckoview.GeckoSession

/** The foreground host owns this manager. Give lookup callers only [lookupSessions]. */
class ProfileManager @JvmOverloads constructor(
    context: Context,
    prototypeGate: LookupPrototypeGate? = null,
) {
    private val prototype = LookupPrototypeHost(context.applicationContext, prototypeGate)

    fun openPersonal(context: Context, uri: String, onTitle: (String) -> Unit): BrowserPage =
        BrowserPage(context, BrowserProfile.Personal, uri, onTitle)

    fun openPersonal(context: Context, uri: String, events: BrowserPage.Events): BrowserPage =
        BrowserPage(context, BrowserProfile.Personal, uri, events)

    /**
     * On the UI thread, take the exact open Personal session returned by Drive.
     * No navigation is issued. The returned page owns the session and must be closed by
     * the ordinary tab host. A refusal returns null and leaves the current owner alone.
     */
    fun adoptPersonal(context: Context, session: GeckoSession, events: BrowserPage.Events): BrowserPage? =
        BrowserPage.adoptPersonal(context, session, events)

    /** Clear the previous process's Strict profile before admitting any Private tab. */
    fun preparePrivateProcess(context: Context) {
        BrowserRuntime.preparePrivateProcess(context)
    }

    /** Open an embeddable page inside an existing Strict host. Other hosts must use [StrictPrivateEntry]. */
    fun openPrivate(context: Context, uri: String, onTitle: (String) -> Unit): BrowserPage =
        BrowserPage(context, BrowserProfile.Private, uri, onTitle)

    fun openPrivate(context: Context, uri: String, events: BrowserPage.Events): BrowserPage =
        BrowserPage(context, BrowserProfile.Private, uri, events)

    /** A root context is ephemeral and may only be opened in the dedicated Strict host. */
    fun openPrivateRoot(context: Context, uri: String, rootId: String, events: BrowserPage.Events): BrowserPage =
        BrowserPage(context, BrowserProfile.privateRoot(rootId), uri, events)

    /** Clear only this retired Strict context, never another tab's context. */
    fun clearPrivateRoot(context: Context, rootId: String) {
        BrowserRuntime.clearPrivateRoot(context, BrowserProfile.privateRoot(rootId))
    }

    val lookupSessions: LookupSessions = LookupSessions(prototype::open)

    /** The host calls this on Stop, revocation or loss of foreground authorization. */
    fun stopLookupPrototype() = prototype.stop()
}

internal class BrowserProfile private constructor(val id: String, val isPrivate: Boolean) {
    val isStrictPrivate: Boolean get() = this === Private || privateRootId.matches(id)

    companion object {
        private val privateRootId = Regex("private-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        val Personal = BrowserProfile("personal", false)
        val Private = BrowserProfile("private", true)
        private val lookupId = Regex("ai:[a-z0-9][a-z0-9_-]{0,63}")

        fun privateRoot(id: String): BrowserProfile {
            require(privateRootId.matches(id)) { "Expected a temporary Strict profile ID" }
            return BrowserProfile(id, true)
        }

        fun lookup(id: String): BrowserProfile {
            require(lookupId.matches(id)) { "Expected an ai: profile ID" }
            return BrowserProfile(id, true)
        }
    }
}
