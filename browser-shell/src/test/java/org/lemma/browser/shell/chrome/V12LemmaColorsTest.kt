// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import org.junit.Assert.assertEquals
import org.junit.Test
import org.lemma.browser.approvals.LemmaTokens

/** B43 VP05: browsing memories on the v12 tokens keep the colour bits LemmaColors' readers expect. */
class V12LemmaColorsTest {
    @Test
    fun theMemoryPagesTakeTheV12PageInkAndAccent() {
        val base = LemmaTokens.warmPaper
        for (palette in listOf(V12Tokens.day, V12Tokens.night)) {
            val colors = palette.lemmaColors(base)
            assertEquals(palette.page, colors.surfacePage.toInt())
            assertEquals(palette.surface, colors.surfaceRaised.toInt())
            assertEquals(palette.hairline, colors.borderSubtle.toInt())
            assertEquals(palette.text, colors.textPrimary.toInt())
            assertEquals(palette.muted, colors.textSecondary.toInt())
            assertEquals(palette.accent, colors.actionBg.toInt())
            assertEquals(palette.onAccent, colors.textOnAction.toInt())
            // The stored values stay unsigned ARGB, as the token tables write them.
            assertEquals(0xFFL, colors.surfacePage ushr 24)
            assertEquals(base.statusDangerSolid, colors.statusDangerSolid)
        }
    }
}
