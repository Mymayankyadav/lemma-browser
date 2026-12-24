// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import org.lemma.browser.approvals.look.LineServices
import org.lemma.browser.approvals.look.OtherDevice
import org.lemma.browser.approvals.look.TutorNote
import org.lemma.browser.approvals.look.Undo

/** One opened page sheet. The app owns the account, the list of other devices and all network calls. */
internal class SharePageTargets(
    private val services: LineServices,
    private val current: () -> Boolean,
    private val onUi: (() -> Unit) -> Unit,
) {
    private var requested = false
    private var offered: List<OtherDevice>? = null
    private var submitted = false
    private var completed = false

    val tutorAvailable get() = services.giveToTutor != null && current()

    fun devices(show: (List<OtherDevice>) -> Unit) {
        val read = services.devices ?: return
        if (services.sendPage == null || requested || !current()) return
        requested = true
        read { devices ->
            val rows = devices.asSequence().filter { it.id.isNotBlank() && it.name.isNotBlank() }
                .distinctBy { it.id }.take(3).toList()
            onUi {
                if (offered != null) return@onUi
                offered = rows
                if (!submitted && current() && rows.isNotEmpty()) show(rows)
            }
        }
    }

    fun send(device: OtherDevice, address: String, title: String, done: (Boolean) -> Unit) {
        val send = services.sendPage ?: return
        if (offered?.any { it === device } != true || !begin()) return
        send(device, address, title) { accepted -> finish { done(accepted) } }
    }

    fun give(address: String, title: String, done: (Undo?) -> Unit) {
        val give = services.giveToTutor ?: return
        if (!begin()) return
        give(TutorNote(listOf(title to address))) { receipt ->
            finish {
                var withdrawn = false
                done(receipt?.let {
                    Undo {
                        if (!withdrawn && current()) {
                            withdrawn = true
                            it.undo()
                        }
                    }
                })
            }
        }
    }

    private fun begin(): Boolean {
        if (submitted || !current()) return false
        submitted = true
        return true
    }

    private fun finish(done: () -> Unit) = onUi {
        if (!completed) {
            completed = true
            if (current()) done()
        }
    }
}
