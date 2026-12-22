// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.tabs

/**
 * B60: page titles for the owner's own screen, on the UI thread. They are kept apart from [org.lemma.browser.agent.DriveTab]
 * on purpose: reports, the task thread, participants, the audit and the Companion read that type, and never this one.
 */
interface DriveTabTitles {
    /** Titles of the documents that are open now. A tab without a title of its own is missing. */
    fun read(): Map<DriveTabBinding, String>

    /** One listener, the owner's screen. Null ends it. */
    fun watch(changed: (() -> Unit)?)
}
