// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import org.lemma.browser.approvals.look.Assistant
import java.util.UUID

/** A recipient from the current owner response. Only the configured cloud entry lacks a listener ID. */
data class CompanionRecipient(val assistant: Assistant, val listener: UUID?) {
    val cloud get() = listener == null
    init { require(!cloud || assistant == Assistant.CLAUDE) }
}

enum class CompanionCallPhase {
    NONE, WAITING, JOINED, LEFT, NOBODY, CANCELLED, BUSY, OFTEN, UNCERTAIN, UNAVAILABLE, SETUP, REPLACE,
}

/** The host can return only a reply to this Personal page's own submitted message. */
data class CompanionCallReply(val id: UUID, val text: String) {
    override fun toString() = "CompanionCallReply(redacted)"
}

/** No page data, Watch attachment, private thread or pending words travel in a status read. */
data class CompanionCallStatus(
    val phase: CompanionCallPhase,
    val id: UUID? = null,
    val joined: Assistant? = null,
    val selected: Boolean = false,
    val offers: List<CompanionRecipient> = emptyList(),
    val configured: Boolean = false,
    val busy: Boolean = false,
    val limited: Boolean = false,
    val workPaused: Boolean = false,
    val reply: CompanionCallReply? = null,
) {
    init {
        require((phase == CompanionCallPhase.JOINED) == (joined != null))
        require(!selected || id != null)
        require(reply == null || selected && joined != null)
        require(phase !in setOf(CompanionCallPhase.JOINED, CompanionCallPhase.WAITING) || id != null)
    }
}

enum class CompanionDestination { CLAUDE, CHATGPT, CODEX, ROUTINES, SESSION }
enum class CompanionOpenResult { OPENED, COPIED, FAILED }
enum class CompanionSetupResult { NEED_URL, NEED_TOKEN, CONFIGURED, REMOVED, FAILED }

/** Only native code reads the explicit setup paste. The sheet sees the outcome and no credential. */
interface CompanionCallOptions : AutoCloseable {
    fun open(destination: CompanionDestination, words: String = ""): CompanionOpenResult
    fun paste(done: (CompanionSetupResult) -> Unit)
    fun remove(done: (CompanionSetupResult) -> Unit)
}

/** Personal only. The host checks the current owner, login, device and document on every operation.
 * Observing cannot issue a code, launch another app, join a listener, or start a cloud session. */
interface CompanionCalls {
    fun observe(tab: String, group: String, receive: (CompanionCallStatus) -> Unit): AutoCloseable
    fun call(tab: String, group: String, recipient: CompanionRecipient): Boolean
    fun cancel(tab: String, group: String, id: UUID): Boolean
    fun send(tab: String, group: String, words: String, done: (Boolean) -> Unit)
    fun useCode()
    fun options(tab: String, group: String): CompanionCallOptions? = null
}

/** The call can follow the owner to a fresh Personal page. Individual taps never follow it. */
internal class CompanionCallSession(private val changed: () -> Unit) : AutoCloseable {
    private class Seat(val host: CompanionCalls, val page: CompanionTab, val current: () -> Boolean) {
        var observation: AutoCloseable? = null
        var state: CompanionCallStatus? = null
        var choosing = false
        var cancelling = false
        var sending: Any? = null
    }

    private var seat: Seat? = null
    private fun live(value: Seat) = seat === value && value.current()
    val state get() = seat?.takeIf(::live)?.state
    val page get() = seat?.page
    val pending get() = seat?.let { it.choosing || it.cancelling || it.sending != null } == true

    fun watch(host: CompanionCalls, page: CompanionTab, current: () -> Boolean) {
        if (seat?.let { it.host === host && it.page == page && live(it) } == true) return
        close()
        if (!current()) return
        val value = Seat(host, page, current)
        seat = value
        val observation = host.observe(page.id, page.group) { update ->
            if (!live(value)) return@observe
            val redraw = value.state != update || value.choosing || value.cancelling
            value.choosing = false
            value.cancelling = false
            if (redraw) {
                value.state = update
                changed()
            }
        }
        if (seat === value) value.observation = observation else observation.close()
    }

    fun options(): CompanionCallOptions? {
        val value = seat?.takeIf(::live) ?: return null
        return value.host.options(value.page.id, value.page.group)
    }

    fun choose(offered: CompanionCallStatus, recipient: CompanionRecipient): Boolean {
        val value = seat ?: return false
        if (!live(value) || pending || value.state !== offered || !offered.canChoose ||
            recipient !in offered.offers || recipient.cloud && offered.limited) return false
        value.choosing = true
        if (value.host.call(value.page.id, value.page.group, recipient)) return true
        value.choosing = false
        return false
    }

    fun cancel(offered: CompanionCallStatus): Boolean {
        val value = seat ?: return false
        val id = offered.id ?: return false
        if (!live(value) || value.state !== offered || !offered.canCancel || value.cancelling) return false
        value.cancelling = true
        if (value.host.cancel(value.page.id, value.page.group, id)) return true
        value.cancelling = false
        return false
    }

    /** An explicit Send without context uses the host's words-only Web route. */
    fun send(offered: CompanionCallStatus, words: String, done: (Boolean) -> Unit): Boolean {
        val value = seat ?: return false
        if (!live(value) || pending || value.state !== offered || !offered.canSend ||
            !validQuestion(words)) return false
        val ticket = Any()
        value.sending = ticket
        value.host.send(value.page.id, value.page.group, words) reply@{ ok ->
            if (value.sending !== ticket) return@reply
            value.sending = null
            val same = value.state?.let { it.canSend && it.id == offered.id && it.joined == offered.joined } == true
            if (live(value)) done(ok && !value.cancelling && same)
        }
        return true
    }

    fun useCode(offered: CompanionCallStatus): Boolean {
        val value = seat ?: return false
        if (!live(value) || pending || value.state !== offered || !offered.canUseCode) return false
        value.host.useCode()
        close()
        return true
    }

    override fun close() {
        val old = seat ?: return
        seat = null
        old.observation?.close()
    }
}

internal val CompanionCallStatus.canSend get() = phase == CompanionCallPhase.JOINED && selected
internal val CompanionCallStatus.canCancel get() = selected && phase in
    setOf(CompanionCallPhase.JOINED, CompanionCallPhase.WAITING, CompanionCallPhase.UNCERTAIN)
internal val CompanionCallStatus.canChoose get() = phase in setOf(
    CompanionCallPhase.NONE, CompanionCallPhase.LEFT, CompanionCallPhase.NOBODY, CompanionCallPhase.CANCELLED,
    CompanionCallPhase.OFTEN, CompanionCallPhase.SETUP, CompanionCallPhase.REPLACE,
)
internal val CompanionCallStatus.canUseCode get() = canChoose || phase == CompanionCallPhase.UNAVAILABLE
internal val CompanionCallStatus.canConfigure get() = canChoose && !limited &&
    (phase == CompanionCallPhase.REPLACE || !configured && offers.none { it.cloud })
