// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.watch

import java.text.Normalizer

sealed interface ViewStep {
    /** A guide can describe only. It carries no field-edit or submit capability. */
    class Guide(val boxes: List<GuideBox>) : ViewStep
    data class Say(val text: String, val refs: List<Reference>) : ViewStep
    data class Annotate(val marks: List<PageMark>) : ViewStep
    data object ClearMarks : ViewStep
    data class ScrollTo(val elementId: String) : ViewStep
    data class Overlay(val operation: WatchOperation, val elementIds: List<String>, val reason: String?) : ViewStep
}

enum class GuideFrom { LEMMA, YOU, EMPTY }
class GuideLink(val label: String, val tab: String?, val url: String?, val seekSeconds: Int?)
class GuideBox(val elementId: String, val from: GuideFrom, val title: String, val text: String,
               val words: String?, val link: GuideLink? = null)

data class Reference(val number: Int, val elementId: String, val quote: String?)
data class PageMark(val type: MarkType, val target: MarkTarget, val number: Int? = null, val label: String? = null)

enum class MarkType { BOX, UNDERLINE, ARROW, PIN, LABEL }

sealed interface MarkTarget {
    data class Element(val id: String) : MarkTarget
    data class Capture(val id: String, val rect: CaptureRect) : MarkTarget
}

data class CaptureRect(val x: Int, val y: Int, val width: Int, val height: Int)

enum class ViewRefusal(val code: String) {
    DENIED("denied"), NEVER_ASK("never_ask"), SECURE_FIELD("secure_field"),
    TOO_MANY_MARKS("too_many_marks"), LABEL("label"), REGION("region");

    val wireResult: String get() = "refused:$code"
}

data class ViewStepResult(val refusal: ViewRefusal? = null) {
    val wireResult: String get() = refusal?.wireResult ?: "applied"
}

internal val pageMapElementId = Regex("pm:[A-Za-z0-9][A-Za-z0-9_.:-]{0,127}")
internal val captureUuid = Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")
internal const val MAX_MARKS = 12

internal fun String.scalarCount(): Int = codePointCount(0, length)

private val unsafeMarkText = Regex(
    """[<>`\x00-\x1f\x7f-\x9f\u202a-\u202e\u2066-\u2069]|[a-z][a-z0-9+.-]*://|(?:^|\s)//(?=\S)|""" +
        """(?:https?|ftp|file|wss?|mailto|tel|sms|data|javascript|blob|about):(?=\S)|""" +
        """(?:[\p{L}\p{N}](?:[\p{L}\p{N}\p{M}-]{0,61}[\p{L}\p{N}\p{M}])?[.\u3002\uff0e\uff61])+(?:[\p{L}][\p{L}\p{M}]{1,62}|xn--[a-z0-9-]+)(?![\p{L}\p{N}\p{M}-])|""" +
        """(?:^|[^0-9])(?:[0-9]{1,3}\.){3}[0-9]{1,3}(?![0-9])|\[[^\]]+\]\s*(?:\(|\[)|""" +
        """&(?:#[0-9]+|#x[0-9a-f]+|[a-z][a-z0-9]+);|\*\*[^*]+\*\*|__[^_]+__|~~[^~]+~~|""" +
        """(?:^|\s)(?:\*[^*]+\*|_[^_]+_)(?=\s|[.,!?]|$)|^(?:#{1,6}|[-*+])\s""",
    RegexOption.IGNORE_CASE,
)

private val invisibleFormat = Regex("\\p{Cf}")

internal fun validMarkLabel(label: String, maximum: Int = 80): Boolean {
    if (label.scalarCount() !in 1..maximum || unsafeMarkText.containsMatchIn(label)) return false
    val visible = Normalizer.normalize(label, Normalizer.Form.NFKC).replace(invisibleFormat, "")
    return !unsafeMarkText.containsMatchIn(visible)
}

internal fun PageMark.refusal(): ViewRefusal? = when {
    (type == MarkType.PIN && number == null) || (number != null && number < 1) -> ViewRefusal.REGION
    (type == MarkType.LABEL && label == null) || (label != null && !validMarkLabel(label)) -> ViewRefusal.LABEL
    else -> null
}
