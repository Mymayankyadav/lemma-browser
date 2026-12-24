// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import org.lemma.browser.approvals.look.Assistant
import org.lemma.browser.agent.watch.ViewSessionMode
import org.lemma.browser.agent.watch.WatchInputState
import org.lemma.browser.rules.Origin
import java.net.URI
import java.time.Instant
import java.util.Locale
import java.util.UUID

const val COMPANION_MAX_ATTACHMENTS = 12
internal const val SELECTION_LIMIT = 8_000
internal const val QUESTION_LIMIT = 2_000
internal const val MAX_FILE_BYTES = 10 * 1024 * 1024

/** Defaults from Settings › Browser › AI in the browser. */
enum class CompanionDefault { NOTHING, SELECTION, VISIBLE_TEXT, PAGE_MAP }

enum class CompanionChip {
    SELECTION, ELEMENT, IMAGE, VIDEO_MOMENT, AREA, WHOLE_PAGE, FILE, ANOTHER_TAB, VISIBLE_TEXT,
    DRAWING,
}

internal fun defaultChip(setting: CompanionDefault, hasSelection: Boolean) = when (setting) {
    CompanionDefault.NOTHING -> null
    CompanionDefault.SELECTION -> CompanionChip.SELECTION.takeIf { hasSelection }
    CompanionDefault.VISIBLE_TEXT -> CompanionChip.VISIBLE_TEXT
    CompanionDefault.PAGE_MAP -> CompanionChip.WHOLE_PAGE
}

internal fun String.limitCharacters(limit: Int): String =
    if (codePointCount(0, length) > limit) substring(0, offsetByCodePoints(0, limit)) else this

internal data class SelectionText(val text: String, val cut: Boolean)

internal fun selectionText(text: String): SelectionText =
    SelectionText(text.limitCharacters(SELECTION_LIMIT), text.codePointCount(0, text.length) > SELECTION_LIMIT)

internal fun validQuestion(value: String): Boolean =
    value.isNotBlank() && value.codePointCount(0, value.length) <= QUESTION_LIMIT &&
        value.none { it.isISOControl() && it !in "\t\r\n" }

data class CompanionTab(val id: String, val group: String, val address: String, val title: String = "")

/** Metadata only: never a capture, full URL, or a tab belonging to another thread. */
internal data class CompanionTurnTab(val tabRef: String, val title: String, val origin: String, val active: Boolean)

internal fun turnTabs(page: CompanionTab, tabs: List<CompanionTab>, access: CompanionAccess): List<CompanionTurnTab> {
    if (access.refusal(page) != null) return emptyList()
    val entries = tabs.filter { it.group == page.group }.toMutableList()
    val index = entries.indexOfFirst { it.id == page.id }
    if (index < 0) entries.add(page)
    else entries[index] = page.copy(title = entries[index].title.ifBlank { page.title })
    return entries.groupBy(CompanionTab::id).values.mapNotNull { matching ->
        val target = matching.singleOrNull() ?: return@mapNotNull null
        if (!CompanionWire.validTabRef(target.id) || access.refusal(target) != null) return@mapNotNull null
        val uri = webUri(target.address) ?: return@mapNotNull null
        val scheme = uri.scheme.lowercase(Locale.ROOT)
        val port = uri.port.takeUnless { it == 443 && scheme == "https" || it == 80 && scheme == "http" } ?: -1
        val origin = URI(scheme, null, uri.host.lowercase(Locale.ROOT), port, null, null, null).toASCIIString()
        val title = target.title.filterNot { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }
            .limitCharacters(300)
        CompanionTurnTab(target.id, title, origin, target.id == page.id)
    }
}

internal fun webUri(address: String): URI? {
    val uri = runCatching { URI(address) }.getOrNull() ?: return null
    return uri.takeIf {
        it.scheme?.lowercase(Locale.ROOT) in setOf("http", "https") &&
            it.host != null && it.rawUserInfo == null && it.port in -1..65535
    }
}

internal fun localPageAddress(uri: URI): String = uri.toASCIIString().substringBefore('?').substringBefore('#')

/** Use the B11 canonical origin for both HTTP and HTTPS representations of a host. */
internal fun policyOrigin(uri: URI): Origin? {
    val host = uri.host.lowercase(Locale.ROOT).trimEnd('.')
    val port = uri.port.takeIf { it > 0 && it != 443 && !(it == 80 && uri.scheme.equals("http", true)) }
    return Origin.parse("https://$host" + (port?.let { ":$it" } ?: ""))
}

internal enum class CaptureRefusal(val wire: String) {
    NEVER_ASK("refused:never_ask"), PRIVATE("refused:private"), UNAVAILABLE("refused:unavailable"),
    LIMIT("refused:limit"),
}

internal class CaptureRefused @JvmOverloads constructor(
    val refusal: CaptureRefusal,
    val stage: String? = null,
    val paintCounters: List<Long> = emptyList(),
) : IllegalStateException(refusal.wire)

internal class CompanionAccess(
    private val requestable: (Origin) -> Boolean,
    private val additionallyOff: (String) -> Boolean = { false },
) {
    fun refusal(tab: CompanionTab?, private: Boolean = false): CaptureRefusal? {
        if (private) return CaptureRefusal.PRIVATE
        val address = tab?.address ?: return CaptureRefusal.UNAVAILABLE
        val uri = webUri(address) ?: return CaptureRefusal.UNAVAILABLE
        if (additionallyOff(address) || policyOrigin(uri)?.let { !requestable(it) } == true) {
            return CaptureRefusal.NEVER_ASK
        }
        return null
    }

    fun captureRefusal(tab: CompanionTab?, private: Boolean = false): CaptureRefusal? =
        refusal(tab, private) ?: CaptureRefusal.UNAVAILABLE.takeIf { tab?.address?.let(CompanionWire::safePage) == null }
}

/** Only an attachment update confirmed by the host can enter Listening. */
data class CompanionAttachment @JvmOverloads constructor(
    val sessionId: UUID,
    val version: Long,
    val expiresAt: Instant,
    val mode: ViewSessionMode = ViewSessionMode.NONE,
    val assistant: Assistant = Assistant.OTHER,
) {
    internal fun sameViewSession(other: CompanionAttachment?): Boolean =
        other != null && sessionId == other.sessionId && version == other.version && mode == other.mode
}

sealed interface CompanionPresence {
    data object HandOff : CompanionPresence
    // Shared Personal call display. None of these is a Watch grant for the selected group.
    data object Waiting : CompanionPresence
    data class Joined(val assistant: Assistant) : CompanionPresence
    data object Nobody : CompanionPresence
    data object Left : CompanionPresence
    data class Listening(val attachment: CompanionAttachment) : CompanionPresence
    data class Lapsed(val at: Instant) : CompanionPresence
}

internal class CompanionPresenceState {
    private var attachment: CompanionAttachment? = null
    var viewInput: WatchInputState? = null
        private set
    private val retired = mutableMapOf<UUID, Long>()
    private var stoppedAt: Instant? = null

    fun confirmed(value: CompanionAttachment?, now: Instant) {
        if (value != null && value.version <= (retired[value.sessionId] ?: -1)) return
        val previous = attachment
        if (value != null && previous?.sessionId == value.sessionId && value.version < previous.version) return
        if (previous != null && (value == null || previous.sessionId != value.sessionId)) retire(previous)
        if (value == null || !value.sameViewSession(previous)) {
            viewInput?.pause()
            viewInput = if (value?.mode == ViewSessionMode.WATCH || value?.mode == ViewSessionMode.LIVE) WatchInputState() else null
        }
        attachment = value
        if (value != null) stoppedAt = null
        else if (previous != null) stoppedAt = minOf(now, previous.expiresAt)
    }

    fun deactivate(now: Instant): CompanionAttachment? {
        val stopped = attachment ?: return null
        retire(stopped)
        stoppedAt = minOf(now, stopped.expiresAt)
        attachment = null
        viewInput?.pause()
        viewInput = null
        return stopped
    }

    fun current(now: Instant): CompanionPresence {
        val active = attachment
        if (active != null && now < active.expiresAt) return CompanionPresence.Listening(active)
        val lapse = active?.expiresAt ?: stoppedAt
        return lapse?.let(CompanionPresence::Lapsed) ?: CompanionPresence.HandOff
    }

    private fun retire(attachment: CompanionAttachment) {
        retired.merge(attachment.sessionId, attachment.version, ::maxOf)
    }
}

data class CompanionReference(val number: Int, val elementId: String, val quote: String? = null)
/** A chat link is display data, never a browser action or a page-supplied command. */
data class CompanionLink(
    val label: String,
    val tabRef: String? = null,
    val url: String? = null,
    val seekSeconds: Double? = null,
) {
    internal fun valid(): Boolean =
        label.isNotBlank() && label.codePointCount(0, label.length) <= 40 &&
            label.none { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' } &&
            (tabRef == null) != (url == null) &&
            (tabRef == null || CompanionWire.validTabRef(tabRef)) &&
            (url == null || CompanionWire.safePage(url) != null) &&
            (seekSeconds == null || seekSeconds.isFinite() && seekSeconds >= 0)

    /** Resolve only to a unique, currently eligible Personal tab in this thread's group.
     * Seeking is not yet supported: do not advertise a link that cannot perform its stated action.
     */
    internal fun openTab(group: String, tabs: List<CompanionTab>, access: CompanionAccess): CompanionTab? {
        if (!valid() || seekSeconds != null) return null
        val matching = if (tabRef != null) tabs.filter { it.id == tabRef }
            else tabs.filter { it.group == group && it.address == url }
        return matching.singleOrNull()?.takeIf { it.group == group && access.refusal(it) == null }
    }
}

data class CompanionAsk(
    val id: String,
    val question: String,
    val choices: List<String>,
    val allowText: Boolean,
    val expiresAt: Instant,
) {
    fun expired(now: Instant): Boolean = now >= expiresAt

    internal fun accepts(reply: String, now: Instant): Boolean =
        !expired(now) && validQuestion(reply) && (allowText || reply in choices)

    internal companion object {
        fun validated(id: String, question: String, choices: List<String>, allowText: Boolean,
                      expiresAt: Instant): CompanionAsk? =
            CompanionAsk(id, question, choices, allowText, expiresAt).takeIf {
                CompanionWire.validTabRef(id) && validQuestion(question) &&
                    choices.size <= 3 && choices.all(::validQuestion)
            }
    }
}

data class CompanionSay @JvmOverloads constructor(
    val text: String,
    val references: List<CompanionReference>,
    val links: List<CompanionLink> = emptyList(),
    val ask: CompanionAsk? = null,
)

/** Display and replay protection only. A cancelled question has no choices or reply authority. */
internal data class CancelledAsk(val id: String, val question: String)

internal data class CompanionMessage @JvmOverloads constructor(
    val question: String? = null,
    val answer: CompanionSay? = null,
    val page: CompanionTab? = null,
    val chips: List<CompanionChip> = emptyList(),
    val referenceSources: Map<String, CompanionTab> = emptyMap(),
    val pinPage: CompanionTab? = null,
    val linkTabs: List<CompanionTab> = emptyList(),
    val askAttachment: CompanionAttachment? = null,
    val drawingPreview: ByteArray? = null,
    val attachmentLabels: Map<CompanionChip, String> = emptyMap(),
    val cancelledAsk: CancelledAsk? = null,
    val numbered: Boolean = false,
)

internal data class CompanionAnswerRoute(
    val topic: Long,
    val page: CompanionTab,
    val sources: Map<String, CompanionTab>,
    val tabs: List<CompanionTab> = emptyList(),
    val numbered: Boolean = false,
) {
    fun from(drafts: List<CaptureDraft>): CompanionAnswerRoute {
        val additions = drafts.flatMap { draft -> draft.elementIds.map { it to draft.page } }
        return copy(sources = sources + additions)
    }
}

internal class CompanionThread {
    val messages = mutableListOf<CompanionMessage>()
    val presence = CompanionPresenceState()
    var topic = 0L
        private set
    var draft: String = ""
        set(value) {
            if (field != value) draftRevision++
            field = value
        }
    var draftRevision = 0L
        private set
    var liveReply: CompanionAnswerRoute? = null
    val answeredAsks = mutableSetOf<String>()
    val answeringAsks = mutableSetOf<String>()

    private fun pending(message: CompanionMessage, now: Instant): Boolean =
        message.answer?.ask?.let { !it.expired(now) && it.id !in answeredAsks } == true

    fun pendingAsk(now: Instant): CompanionMessage? = messages.lastOrNull { pending(it, now) }

    fun hasPendingDecision(tabId: String, now: Instant): Boolean =
        messages.any { it.page?.id == tabId && pending(it, now) }

    fun cancelPendingDecision(tabId: String, now: Instant) {
        for (index in messages.indices) {
            val message = messages[index]
            if (message.page?.id != tabId) continue
            val answer = message.answer ?: continue
            val ask = answer.ask ?: continue
            if (!pending(message, now) && ask.id !in answeringAsks) continue
            answeringAsks.remove(ask.id)
            messages[index] = message.copy(answer = answer.copy(ask = null), askAttachment = null,
                cancelledAsk = CancelledAsk(ask.id, ask.question))
        }
        if (liveReply?.page?.id == tabId) liveReply = null
    }

    /** A completion queued before a switch cannot put the retired reply back into the thread. */
    fun finishReply(id: String, page: CompanionTab, reply: String?): Boolean {
        if (!answeringAsks.remove(id)) return false
        if (reply != null) {
            answeredAsks.add(id)
            messages.add(CompanionMessage(question = reply, page = page))
        }
        return true
    }
    private val turns = mutableMapOf<String, CompanionAnswerRoute>()
    val pendingLaunches = mutableMapOf<CompanionTab, CompanionWire.Turn>()
    var attachOffer: CompanionAttachOffer? = null
    var pendingAttachment: CompanionAttachment? = null

    fun newTopic() {
        messages.clear()
        pendingLaunches.clear()
        liveReply = null
        answeredAsks.clear()
        answeringAsks.clear()
        draft = ""
        topic++
    }

    fun receive(answer: CompanionSay, route: CompanionAnswerRoute, pinPage: CompanionTab? = null,
                askAttachment: CompanionAttachment? = null) {
        val ask = answer.ask
        // A relay replay must not create a second card or bind an old question to a new attachment.
        if (ask != null && seenAsk(ask.id)) return
        messages.add(CompanionMessage(answer = answer, page = route.page, referenceSources = route.sources,
            pinPage = pinPage, linkTabs = route.tabs, askAttachment = askAttachment, numbered = route.numbered))
    }

    private fun seenAsk(id: String) = messages.any { it.answer?.ask?.id == id || it.cancelledAsk?.id == id }

    fun rememberHandOff(code: String, route: CompanionAnswerRoute) {
        turns[code] = route
    }

    fun receiveHandOff(code: String, answer: CompanionSay, pinPage: CompanionTab? = null, allowed: (CompanionTab) -> Boolean): CompanionTab? {
        val turn = turns.remove(code)
        val page = turn?.page ?: pinPage ?: return null
        if (!allowed(page)) return null
        if (turn != null) {
            if (turn.topic == topic) receive(answer, turn, pinPage)
        } else if (topic == 0L && answer.ask?.let { seenAsk(it.id) } != true) {
            // After recreation only the saved page is known. Bind its reference to the live tab on return.
            messages.add(CompanionMessage(answer = answer, pinPage = page))
        }
        return page
    }

    fun messagesFor(page: CompanionTab): List<CompanionMessage> {
        val address = webUri(page.address)?.let(::localPageAddress)
        return messages.mapNotNull { message ->
            val saved = message.pinPage
            when {
                message.page != null -> message
                saved != null && saved.group == page.group && saved.address == address -> message.copy(page = page)
                else -> null
            }
        }
    }
}
