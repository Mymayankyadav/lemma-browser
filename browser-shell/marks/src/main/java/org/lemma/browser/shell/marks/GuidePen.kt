// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.marks

import org.lemma.browser.agent.watch.GuideBox
import org.lemma.browser.agent.watch.GuideFrom
import org.lemma.browser.agent.watch.ViewStep
import org.lemma.browser.agent.watch.ViewRefusal
import org.lemma.browser.shell.companion.GuidePenHost
import java.time.Instant
import java.text.Normalizer

/** Values stay in the document. Only these facts may be inspected by the phone. */
internal data class PenBox(
    val id: String, val label: String, val kind: String, val required: Boolean, val filled: Boolean,
    val framed: Boolean = false, val secure: Boolean = false, val checkedBefore: Boolean = false,
    val reversed: Boolean = false, val future: Boolean = false, val editable: Boolean = false,
) {
    val ordinaryInput get() = editable && kind in setOf("text", "search", "textarea") && !ownerOnly
    val ownerOnly get() = secure || framed || secretKind.matches(kind) ||
        secretLabel.containsMatchIn(Normalizer.normalize(label, Normalizer.Form.NFKC)
            .replace(Regex("[\\p{Cf}\\p{Mn}]"), "").replace(Regex("[_-]"), " "))

    private companion object {
        val secretKind = Regex("(?i)password|(?:one-time-)?code|otp|pin|card|cc-.*|payment|secret")
        val secretLabel = Regex("(?i)\\b(pass\\s*(?:word|phrase|key|code)|otp|pin|code|card|cvv|cvc|pan|security number|payment|upi|secret|token|2fa|mfa)\\b")
    }
}

internal enum class PenEdit { PUT, TURN, UNTICK, REMOVE }
internal enum class PenResult { APPLIED, CHANGED, WORDS_CHANGED, OWNER, HIDDEN, RULE, RECORD, CLOSED }

/** There is deliberately no operation for clicking, pressing Enter, submitting, or selecting a second box. */
internal class PenTap(val box: PenBox, val action: PenEdit, val words: String?, val ownerWords: Boolean, val version: Long)
internal sealed interface PenIssue {
    val box: PenBox
    class Future(override val box: PenBox) : PenIssue
    class Empty(override val box: PenBox) : PenIssue
    class ShortPage(override val box: PenBox, val page: Int) : PenIssue
}

internal class GuidePen(
    val boxes: List<PenBox>, private val tab: String, private val origin: String, private val privatePage: Boolean,
    private val host: GuidePenHost, private val current: () -> Boolean, private val now: () -> Instant = Instant::now,
) {
    init { require(boxes.isNotEmpty() && boxes.size <= 40 && boxes.distinctBy { it.id }.size == boxes.size) }

    private var guidance = emptyMap<String, GuideBox>()
    private var version = 0L
    private var displayed: PenTap? = null
    private var closed = false
    val answered get() = guidance.isNotEmpty()

    fun show(guide: ViewStep.Guide): ViewRefusal? {
        if (privatePage || closed || !current()) return ViewRefusal.DENIED
        val received = guide.boxes.associateBy { it.elementId }
        if (received.size != guide.boxes.size || received.size !in 1..40) return ViewRefusal.REGION
        for ((id, item) in received) {
            val box = boxes.singleOrNull { it.id == id } ?: return ViewRefusal.REGION
            if (!box.ordinaryInput && item.words != null) return ViewRefusal.SECURE_FIELD
        }
        guidance = received
        version++
        return null
    }

    fun help(box: PenBox): GuideBox? = guidance[box.id]?.takeUnless { box.ownerOnly }
    fun from(box: PenBox) = when {
        box.ownerOnly -> GuideFrom.YOU
        help(box)?.from != null && !(box.required && help(box)?.from == GuideFrom.EMPTY) -> checkNotNull(help(box)).from
        box.required -> GuideFrom.YOU
        else -> GuideFrom.EMPTY
    }

    fun offer(box: PenBox, action: PenEdit, ownerWords: String? = null): PenTap? {
        if (closed || privatePage || !current() || box !in boxes || box.ownerOnly) return null
        val words = when (action) {
            PenEdit.PUT -> (ownerWords ?: help(box)?.words)?.takeIf { box.ordinaryInput && !box.filled && it.isNotBlank() }
                ?: return null
            PenEdit.TURN -> if (box.ordinaryInput && box.reversed) null else return null
            PenEdit.UNTICK -> if (box.checkedBefore && box.kind == "checkbox") null else return null
            PenEdit.REMOVE -> if (box.ordinaryInput && box.filled) ownerWords ?: return null else return null
        }
        return PenTap(box, action, words, action == PenEdit.PUT && ownerWords != null, version).also { displayed = it }
    }

    /** Consume before any callback. A stalled write, a re-entrant tap or a failed audit cannot reuse this offer. */
    fun tap(receipt: PenTap, currentBox: PenBox?, ownerWords: String? = null, write: (PenTap) -> Unit): PenResult {
        if (privatePage || closed || receipt !== displayed) return PenResult.CLOSED
        displayed = null
        if (receipt.box.ownerOnly || currentBox?.ownerOnly == true) return PenResult.OWNER
        if (!current() || currentBox != receipt.box) return PenResult.CHANGED
        if (receipt.version != version || receipt.action == PenEdit.PUT &&
            receipt.words != (if (receipt.ownerWords) ownerWords else help(currentBox)?.words)) return PenResult.WORDS_CHANGED
        if (receipt.words != null && !ordinaryWords(receipt.words)) return PenResult.HIDDEN
        if (!runCatching { host.permits(tab, origin) }.getOrDefault(false)) return PenResult.RULE
        if (!current() || closed || version != receipt.version) return PenResult.CHANGED
        if (!runCatching { host.record(tab, origin, currentBox.label, now()) }.getOrDefault(false)) return PenResult.RECORD
        if (!current() || closed || version != receipt.version) return PenResult.CHANGED
        if (!runCatching { host.permits(tab, origin) }.getOrDefault(false)) return PenResult.RULE
        if (!current() || closed || version != receipt.version) return PenResult.CHANGED
        write(receipt)
        return PenResult.APPLIED
    }

    fun close() {
        closed = true
        guidance = emptyMap()
        displayed = null
    }

    companion object {
        private val hidden = Regex("[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}\\u034f\\u115f\\u1160\\u17b4\\u17b5\\u180b-\\u180f\\u2800\\u3164\\ufe00-\\ufe0f\\uffa0]")
        fun ordinaryWords(words: String) = words.isNotBlank() && words.codePointCount(0, words.length) <= 2_000 &&
            !hidden.containsMatchIn(words) && words.none { it != ' ' && Character.isSpaceChar(it) } &&
            words.codePoints().noneMatch { it in 0xe0000..0xe0fff }

        fun review(boxes: List<PenBox>, shortPages: Map<String, Int> = emptyMap()): List<PenIssue> = buildList {
            for (box in boxes) {
                if (box.future && !box.ownerOnly) add(PenIssue.Future(box))
                val page = shortPages[box.id]
                if (box.kind == "file" && box.filled && page != null && page > 0) add(PenIssue.ShortPage(box, page))
                if (box.required && !box.filled) add(PenIssue.Empty(box))
            }
        }.take(3)
        fun shortPage(counts: List<Int>) = counts.indexOfFirst { it in 0..19 }.takeIf { it >= 0 }?.plus(1)
    }
}
