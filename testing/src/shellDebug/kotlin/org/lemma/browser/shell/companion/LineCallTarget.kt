// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.content.Context
import android.view.ViewGroup
import org.lemma.browser.approvals.look.Assistant
import java.util.UUID

/** Exercise the real sheet without an account, clipboard, app launch or network connection. */
object LineCallTarget {
    fun sheet(context: Context, phase: CompanionCallPhase, configured: Boolean = true, offline: Boolean = false): ViewGroup {
        val listener = CompanionRecipient(Assistant.CHATGPT, UUID.randomUUID())
        val offers = if (configured) listOf(listener, CompanionRecipient(Assistant.CLAUDE, null)) else listOf(listener)
        val presented = when (phase) {
            CompanionCallPhase.WAITING -> CompanionCallStatus(phase, UUID.randomUUID(), selected = true)
            CompanionCallPhase.JOINED -> CompanionCallStatus(phase, UUID.randomUUID(), Assistant.CHATGPT, true)
            else -> CompanionCallStatus(phase, offers = offers, configured = configured)
        }
        val actions = object : LineCallSheet.Actions {
            override fun current(state: CompanionCallStatus) = state === presented
            override fun dismiss() = error("Unexpected dismissal")
            override fun refresh() = error("Unexpected refresh")
            override fun notice(label: Int) = error("Unexpected notice")
            override fun choose(state: CompanionCallStatus, recipient: CompanionRecipient) = error("Unexpected call")
            override fun cancel(state: CompanionCallStatus) = error("Unexpected cancel")
            override fun code(state: CompanionCallStatus) = error("Unexpected code")
            override fun draft(words: String) = error("Unexpected draft")
            override fun send(state: CompanionCallStatus, words: String) = error("Unexpected send")
        }
        val options = object : CompanionCallOptions {
            override fun open(destination: CompanionDestination, words: String): CompanionOpenResult = error("Unexpected app")
            override fun paste(done: (CompanionSetupResult) -> Unit) = error("Unexpected paste")
            override fun remove(done: (CompanionSetupResult) -> Unit) = error("Unexpected removal")
            override fun close() = Unit
        }
        return LineCallSheet(context, actions, options, null).apply {
            render(presented, "Example", wordsOnly = true, code = true, pending = false, offline = offline)
        }
    }
}
