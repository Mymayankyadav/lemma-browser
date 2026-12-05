// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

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

/** The debug fixture host supplies its current authorization and closes on Stop or revocation. */
fun interface LookupPrototypeGate {
    fun allows(): Boolean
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

    /** Notify the foreground owner when the tab is closed or its isolated process retires. */
    fun onClosed(listener: () -> Unit)

    override fun close()
}

/** A scoped attachment to one AI page. Closing this handle takes back control. */
interface LookupPrototypeControl : AutoCloseable {
    fun followSyntheticTarget(): Boolean
    override fun close()
}
