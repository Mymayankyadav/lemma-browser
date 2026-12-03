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

    fun openPrivate(context: Context, uri: String, onTitle: (String) -> Unit): BrowserPage =
        BrowserPage(context, BrowserProfile.Private, uri, onTitle)

    val lookupSessions: LookupSessions = LookupSessions(prototype::open)

    /** The host calls this on Stop, revocation or loss of foreground authorization. */
    fun stopLookupPrototype() = prototype.stop()
}

/** The debug fixture host supplies its current authorization and closes on Stop or revocation. */
fun interface LookupPrototypeGate {
    fun allows(): Boolean
}

/** Open a headless fixture in a named AI context. Call on the UI thread. */
fun interface LookupSessions {
    /** The returned lease can cancel a pending request. Control requires an OPENED result. */
    fun open(
        profileId: String,
        uri: String,
        onOpen: LookupPrototypeOpenCallback,
        onTitle: (String) -> Unit,
    ): LookupPrototypeSession
}

/** One terminal result on the UI thread for each request admitted by the host. */
fun interface LookupPrototypeOpenCallback {
    fun onResult(result: LookupPrototypeOpenResult)
}

enum class LookupPrototypeOpenResult {
    OPENED,
    AT_CAPACITY,
    UNAVAILABLE,
    TIMED_OUT,
    CANCELLED,
}

/** Bounded control seam for the approved synthetic prototype. Call on the UI thread. */
interface LookupPrototypeSession : AutoCloseable {
    fun attachSyntheticControl(gate: LookupPrototypeGate): LookupPrototypeControl?
    override fun close()
}

/** A scoped attachment to one AI page. Closing this handle takes back control. */
interface LookupPrototypeControl : AutoCloseable {
    fun followSyntheticTarget(): Boolean
    override fun close()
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
