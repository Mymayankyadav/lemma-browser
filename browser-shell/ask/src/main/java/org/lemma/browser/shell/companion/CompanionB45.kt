// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import org.lemma.browser.shell.R

/**
 * B45: the decisions behind the Claude surfaces, kept free of views so JVM tests can pin them.
 * The panel and the browser only draw and wire what these return.
 */

/** Why the Ask sheet has nothing to ask about, from the refusal the access rules give for the current page. */
internal fun askUnavailable(refusal: CaptureRefusal?): AskUnavailable? = when (refusal) {
    null -> null
    CaptureRefusal.NEVER_ASK -> AskUnavailable.NEVER_ASK
    else -> AskUnavailable.PAGE
}

/** The title and detail the unavailable state shows (the frame's state, never an empty sheet). */
internal data class UnavailableCopy(val title: Int, val detail: Int)

internal fun AskUnavailable?.copy(): UnavailableCopy = when (this) {
    AskUnavailable.NEVER_ASK -> UnavailableCopy(R.string.companion_never, R.string.b45_unavailable_never)
    else -> UnavailableCopy(R.string.b45_unavailable_title, R.string.b45_unavailable_page)
}

internal enum class OverflowAction { NEW_TOPIC, PEEK, HALF, FULL, HIDE }

/** The Companion's "…" rows in order. A docked side panel has no sheet heights to choose. */
internal fun overflowActions(side: Boolean): List<OverflowAction> = buildList {
    add(OverflowAction.NEW_TOPIC)
    if (!side) {
        add(OverflowAction.PEEK)
        add(OverflowAction.HALF)
        add(OverflowAction.FULL)
    }
    add(OverflowAction.HIDE)
}

/** Add context as a list of choices uses the v12 sheet whenever the v12 look is on, and the platform dialog otherwise. */
internal fun usesV12ChoiceSheet(v12Look: Boolean): Boolean = v12Look

