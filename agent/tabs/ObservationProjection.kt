// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.tabs

import org.lemma.browser.agent.ElementRef

/** Ephemeral inputs from one audited page map. They never enter a signal or a retained baseline. */
internal class ObservedControl(
    val ref: String,
    val role: String?,
    val name: String?,
    val screened: Boolean,
    val state: Any?,
)

internal class ObservedMedia(
    val elementId: String?,
    val source: String?,
    val kind: String?,
    val seconds: Long?,
    val duration: Long?,
)

internal fun projectControl(
    id: String, condition: DriveWait, controls: Sequence<ObservedControl>,
): ObservationSample {
    val selector = when (condition) {
        is DriveWait.Selector -> condition
        is DriveWait.ValueChange -> condition.selector
        else -> error("A semantic selector is required")
    }
    val entry = controls.unique {
        it.role == selector.role && it.name == selector.name && it.screened && it.role != "frame"
    } ?: return ObservationSample(id, false)
    val target = ElementRef(id, entry.ref)
    val state = if (condition is DriveWait.ValueChange) {
        // Native maps omit disabled=false. Missing checked/selected/expanded/pressed remain unknown.
        if (entry.state == null && condition.state == DriveObservedState.DISABLED) false
        else entry.state as? Boolean
    } else null
    return ObservationSample(id, true, target, state)
}

internal fun projectMedia(
    id: String, condition: DriveWait.MediaReady, entries: Sequence<ObservedMedia>,
): ObservationSample {
    check(condition.elementId.substringAfter("pm:").substringBefore(':') == id.substringBefore(':'))
    val media = entries.unique { it.elementId == condition.elementId } ?: return ObservationSample(id, false)
    check(media.source != "protected")
    val ready = media.source == "direct" && media.kind in setOf("video", "audio") &&
        media.seconds != null && media.duration != null && media.seconds in 0L..media.duration &&
        (condition.atSeconds == null || media.seconds == condition.atSeconds)
    return ObservationSample(id, ready)
}

private fun <T : Any> Sequence<T>.unique(matches: (T) -> Boolean): T? {
    var result: T? = null
    for (entry in this) {
        if (matches(entry)) {
            check(result == null) { "Ambiguous observation target" }
            result = entry
        }
    }
    return result
}
