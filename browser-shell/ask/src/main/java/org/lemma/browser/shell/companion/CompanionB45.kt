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


/** The longest prompt, in code points, the hand-off link carries. The link is a URL, and long ones are cut by the chat app. */
internal const val HANDOFF_PROMPT_LIMIT = 3_600

private const val HANDOFF_ATTACHMENT_LIMIT = 1_500

/**
 * B45: what Send to Claude hands to Claude when Lemma cannot carry the question itself (not attached and no hand-off
 * turn, no transport, or a failed send): the question first, then the page title and address, then the text of each
 * attachment. Pictures and files cannot travel in a link; the prompt says so and the owner pastes them in the chat.
 * The question is never trimmed. Attachments are cut to fit [HANDOFF_PROMPT_LIMIT] code points.
 */
internal fun handoffPrompt(question: String, label: PageLabel, drafts: List<CaptureDraft>): String {
    val url = CompanionWire.safePage(label.url).orEmpty()
    val title = label.title.limitCharacters(200).replace(Regex("\\s+"), " ").trim()
    val head = StringBuilder(question)
    if (url.isNotEmpty() || title.isNotEmpty()) {
        head.append("\n\nAbout this page: ")
        head.append(if (title.isNotEmpty() && url.isNotEmpty()) "$title ($url)" else title.ifEmpty { url })
    }
    val parts = mutableListOf<String>()
    val notIncluded = mutableListOf<String>()
    for (draft in drafts) {
        val name = draft.kind.handoffName()
        val body = draft.text?.takeIf { it.isNotBlank() } ?: draft.outline?.takeIf { it.isNotBlank() }
        if (body == null) {
            notIncluded.add(name)
        } else {
            val where = draft.safeTitle.limitCharacters(120).replace(Regex("\\s+"), " ").trim()
            parts.add("$name${if (where.isNotEmpty()) " from \"$where\"" else ""}:\n" + body.trim().limitCharacters(HANDOFF_ATTACHMENT_LIMIT))
        }
    }
    fun budgetLeft(prefix: String) = HANDOFF_PROMPT_LIMIT - prefix.codePointCount(0, prefix.length)
    val out = StringBuilder(head)
    if (parts.isNotEmpty()) {
        out.append("\n\nAttached context:")
        for (part in parts) {
            val room = budgetLeft(out.toString()) - 2
            if (room < 40) break
            val cut = part.limitCharacters(room)
            out.append("\n\n").append(if (cut.length < part.length) cut.trimEnd() + "…" else cut)
        }
    }
    if (notIncluded.isNotEmpty()) {
        out.append("\n\nNot included (paste in the chat): ").append(notIncluded.distinct().joinToString(", "))
    }
    return out.toString()
}

private fun CaptureKind.handoffName() = when (this) {
    CaptureKind.SELECTION -> "Selected text"
    CaptureKind.ELEMENT -> "Element"
    CaptureKind.IMAGE -> "Image"
    CaptureKind.VIDEO_MOMENT -> "Video moment"
    CaptureKind.AREA -> "Area of the page"
    CaptureKind.PAGE -> "Page text"
    CaptureKind.FILE -> "File"
}

/** Whether a failed Send reaches Claude through the hand-off link: every failure does except the owner's own refusals. */
internal fun handoffFallbackApplies(failure: Throwable?): Boolean {
    if (failure == null) return false
    return (failure as? CaptureRefused ?: failure.cause as? CaptureRefused) == null
}

internal enum class HandoffOutcome { HOST, LINK, FAILED }

/** The host's hand-off link first (it knows the Claude app), then the same link through the system. */
internal fun openHandoff(
    prompt: String,
    hostOpen: (String) -> Boolean,
    linkOpen: (String) -> Boolean,
    link: (String) -> String,
): HandoffOutcome = when {
    runCatching { hostOpen(prompt) }.getOrDefault(false) -> HandoffOutcome.HOST
    runCatching { linkOpen(link(prompt)) }.getOrDefault(false) -> HandoffOutcome.LINK
    else -> HandoffOutcome.FAILED
}

// ---- Add context on a real page: why a pick failed, said plainly ----

internal const val MAX_PORT_MESSAGE = 140_000
internal const val STAGE_NOT_READY = "not-ready"
internal const val STAGE_TIMEOUT = "timeout"
internal const val STAGE_TOO_LARGE = "too-large"

/** Reading the page and verifying a picture are separate budgets: a busy page (video, feeds) needs longer than a label. */
internal fun requestTimeoutMs(operation: String): Long = when (operation) {
    "page", "picker", "target", "begin", "reveal" -> 8_000L
    else -> 3_200L
}

/** What the owner is told when Add context could not prepare an attachment, in order of how specific the cause is. */
internal enum class PrepareFailure(val message: Int, val title: Int = R.string.b45_pick_failed_title) {
    NO_SELECTION(R.string.b45_no_selection, R.string.b45_no_selection_title),
    NOT_READY(R.string.b45_pick_unreadable),
    TOO_SLOW(R.string.b45_pick_slow),
    TOO_LARGE(R.string.b45_pick_large),
    PAGE_CHANGED(R.string.b45_pick_changed),
    PICTURE(R.string.b45_pick_picture),
    VIDEO(R.string.b45_pick_video),
    GENERIC(R.string.companion_pick_failed),
}

private val pictureStages = setOf("paint-pending", "mutated", "capture-error", "seal", "transaction", "layout", "mask-coverage",
    "end", "viewport", "retired", "plan", "cover-insert", "cover-unavailable", "event", "node-limit", "classifier")

internal fun refusedOf(failure: Throwable?): CaptureRefused? {
    var current = failure
    repeat(6) {
        if (current == null) return null
        (current as? CaptureRefused)?.let { return it }
        current = current?.cause
    }
    return null
}

internal fun prepareFailure(failure: Throwable?, chip: CompanionChip?): PrepareFailure {
    val refused = refusedOf(failure)
    val stage = refused?.stage
    return when {
        stage == STAGE_NOT_READY -> PrepareFailure.NOT_READY
        stage == STAGE_TIMEOUT -> PrepareFailure.TOO_SLOW
        stage == STAGE_TOO_LARGE -> PrepareFailure.TOO_LARGE
        // Anything else that ends a Selection means no usable selection (the page map answers nothing or an empty text).
        chip == CompanionChip.SELECTION -> PrepareFailure.NO_SELECTION
        stage in pictureStages -> if (chip == CompanionChip.VIDEO_MOMENT) PrepareFailure.VIDEO else PrepareFailure.PICTURE
        stage == "document" || stage == "page" || stage == "picker" || stage == "target" || stage == "begin" -> PrepareFailure.PAGE_CHANGED
        chip == CompanionChip.VIDEO_MOMENT && refused != null -> PrepareFailure.VIDEO
        else -> PrepareFailure.GENERIC
    }
}
