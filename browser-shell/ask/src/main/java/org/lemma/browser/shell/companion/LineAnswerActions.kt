// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import org.lemma.browser.approvals.look.TutorNote
import org.lemma.browser.approvals.look.Undo

/** A tap may prepare one draft. This action has no transport or attachment-writing capability. */
internal class CopyQuestion(
    private val valid: () -> Boolean,
    private val prepare: (String) -> Unit,
) {
    private var opened = false

    fun open(words: String): Boolean {
        if (opened || words.isBlank() || !valid()) return false
        opened = true
        prepare(words)
        return true
    }
}

internal class StudyAnswer(
    private val note: TutorNote,
    private val valid: () -> Boolean,
    private val give: (TutorNote, (Undo?) -> Unit) -> Unit,
    private val destination: (String, Undo) -> Unit,
) {
    private var submitted = false

    fun take() {
        if (submitted || !valid()) return
        submitted = true
        var answered = false
        give(note) { receipt ->
            if (!answered) {
                answered = true
                if (receipt != null && valid()) {
                    var withdrawn = false
                    destination("study", Undo {
                        if (!withdrawn && valid()) {
                            withdrawn = true
                            receipt.undo()
                        }
                    })
                }
            }
        }
    }
}
