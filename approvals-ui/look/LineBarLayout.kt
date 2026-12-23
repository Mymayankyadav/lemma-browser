// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals.look

/** All distances here are measured pixels. Give way according to actual content, including scaled text. */
object LineBarLayout {
    data class Fit(val round: Boolean, val extra: Boolean, val asideWidth: Int)

    fun fit(
        available: Int, disc: Int, gap: Int, button: Int,
        microphone: Boolean, clear: Boolean, extra: Boolean, aside: Int,
    ): Fit {
        val compulsory = 1 + (if (microphone) 1 else 0) + (if (clear) 1 else 0)
        val total = compulsory * disc + (compulsory - 1) * gap
        fun needed(action: Int, optional: Boolean, parked: Int): Int =
            total + (if (parked > 0) parked + gap else 0) +
                (if (action > 0) action + gap else 0) + (if (optional) disc + gap else 0)
        val round = button > 0 && needed(button, extra, aside) > available
        val action = if (round) disc else button
        val showExtra = extra && needed(action, true, aside) <= available
        val width = if (aside > disc && needed(action, showExtra, aside) > available) disc else aside
        return Fit(round, showExtra, width)
    }
}
