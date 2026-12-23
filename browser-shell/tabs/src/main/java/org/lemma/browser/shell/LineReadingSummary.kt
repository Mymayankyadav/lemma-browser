// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.lemma.browser.shell.history.ReadState
import org.lemma.browser.shell.history.ReadingPosition
import org.lemma.browser.shell.history.minutesLeft
import org.lemma.browser.shell.history.readState

internal data class LineReadingStatus(
    val fullMinutes: Int?,
    val progress: ReadState,
    val neverScrolled: Boolean,
    val minutesLeft: Int?,
)

internal data class LineReadingSummary(
    val totalMinutesLeft: Int?,
    val rows: Map<String, LineReadingStatus>,
)

/**
 * The caller looks up the normalized history address in a single Personal
 * snapshot. Only tab IDs and the facts needed to draw their labels leave it.
 * No estimate is shown when the group has no measurable unfinished text.
 */
internal fun lineReadingSummary(
    tabs: List<ManualTab>,
    privateMode: Boolean,
    scrolled: (String) -> Boolean? = { null },
    position: (String) -> ReadingPosition?,
): LineReadingSummary {
    if (privateMode) return LineReadingSummary(null, emptyMap())
    val rows = linkedMapOf<String, LineReadingStatus>()
    var total = 0L
    for (tab in tabs) {
        if (tab.id in rows) continue
        val saved = tab.address?.takeIf {
            it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true)
        }?.let(position)?.takeIf { it.percent in 0..100 }
        val progress = readState(saved?.percent)
        val full = saved?.let { minutesLeft(it.words, 0) }
        val left = if (saved == null || progress == ReadState.READ) null else minutesLeft(saved.words, saved.percent)
        // The first screen already contributes to percent. Only an explicit
        // observation for this saved address can say nothing below it was seen.
        val neverScrolled = saved != null && progress != ReadState.READ &&
            (scrolled(saved.address) ?: saved.scrolled) == false
        rows[tab.id] = LineReadingStatus(full, progress, neverScrolled, left)
        if (left != null) total += left
    }
    return LineReadingSummary(total.takeIf { it > 0 }?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt(), rows)
}
