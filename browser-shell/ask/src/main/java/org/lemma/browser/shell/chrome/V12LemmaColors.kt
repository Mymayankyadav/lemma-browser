// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import org.lemma.browser.approvals.LemmaColors

/**
 * B43 VP05: the kit's LemmaColors surfaces (browsing memories, their editor and undo bar) drawn on the v12 tokens:
 * page, surface and sunken fills, hairline and border edges, text / muted / tertiary ink, the accent for actions
 * and links, its soft tint for selection, and the status colours. Anything v12 has no token for keeps its value.
 */
internal fun V12Palette.lemmaColors(base: LemmaColors): LemmaColors {
    fun argb(color: Int): Long = color.toLong() and 0xFFFFFFFFL
    fun status(color: Int, fallback: Long): Long = if (color == 0) fallback else argb(color)
    return base.copy(
        surfacePage = argb(page),
        surfaceSunken = argb(sunken),
        surfaceRaised = argb(surface),
        surfaceOverlay = argb(surface),
        surfaceTrack = argb(sunken),
        surfaceLifted = argb(surface),
        surfaceMuted = argb(sunken),
        borderSubtle = argb(hairline),
        borderDefault = argb(border),
        borderStrong = argb(border),
        textPrimary = argb(text),
        textSecondary = argb(muted),
        textTertiary = argb(tertiary),
        textOnAction = argb(onAccent),
        actionBg = argb(accent),
        selectionSubtle = argb(accentSoft),
        selectionFg = argb(accentInk),
        focusRing = argb(accent),
        linkFg = argb(accent),
        statusSuccess = status(success, base.statusSuccess),
        statusWarning = status(warning, base.statusWarning),
        statusDanger = status(danger, base.statusDanger),
    )
}
