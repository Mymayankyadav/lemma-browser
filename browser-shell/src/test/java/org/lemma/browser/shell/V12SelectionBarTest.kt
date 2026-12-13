// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** B43 · the text selection bar in the v12 look (frame v9-b08). */
class V12SelectionBarTest {
    private val registryOrder = listOf(
        MenuIds.SelectionCopy, MenuIds.SelectionSearch, MenuIds.SelectionAsk, MenuIds.SelectionExplain,
        MenuIds.SelectionTranslate, MenuIds.SelectionDefine, MenuIds.Highlight, MenuIds.MakeCard,
        MenuIds.SelectionShare, MenuIds.SelectionSelectAll,
    )

    @Test fun theFirstSevenCellsAreTheFramesAndNoActionIsHidden() {
        val rows = V12SelectionBar.rows(registryOrder + "extension.lookup")
        assertEquals(listOf(MenuIds.SelectionCopy, MenuIds.SelectionSearch, MenuIds.SelectionAsk, MenuIds.SelectionExplain), rows[0])
        assertEquals(listOf(MenuIds.SelectionTranslate, MenuIds.Highlight, MenuIds.MakeCard, MenuIds.SelectionDefine), rows[1])
        assertEquals(listOf(MenuIds.SelectionShare, MenuIds.SelectionSelectAll, "extension.lookup"), rows[2])
        assertEquals((registryOrder + "extension.lookup").toSet(), rows.flatten().toSet())
        assertTrue(rows.all { it.size <= V12SelectionBar.COLUMNS })
    }

    @Test fun aPrivateTabsShorterListKeepsItsOrder() {
        // Private tabs offer no Ask, Explain, Define, Highlight or Make a card.
        val private = listOf(MenuIds.SelectionCopy, MenuIds.SelectionSearch, MenuIds.SelectionTranslate,
            MenuIds.SelectionShare, MenuIds.SelectionSelectAll)
        assertEquals(listOf(listOf(MenuIds.SelectionCopy, MenuIds.SelectionSearch, MenuIds.SelectionTranslate, MenuIds.SelectionShare),
            listOf(MenuIds.SelectionSelectAll)), V12SelectionBar.rows(private))
    }

    @Test fun theBarIsTheFramesWidthUnlessThePageIsNarrower() {
        assertEquals(990, V12SelectionBar.width(2000, 3f))
        assertEquals(900, V12SelectionBar.width(900, 3f))
        assertEquals(990, V12SelectionBar.width(0, 3f))
        assertTrue(V12SelectionBar.CELL >= 44)
    }

    @Test fun theTextAndAskReadOnTheBarByDayAndNight() {
        listOf(V12SelectionBar.DAY, V12SelectionBar.NIGHT).forEach { colors ->
            assertTrue(contrast(colors.text, colors.fill) >= 4.5)
            assertTrue(contrast(colors.ask, colors.fill) >= 4.5)
        }
    }

    private fun contrast(a: Int, b: Int): Double {
        fun luminance(color: Int): Double {
            fun channel(value: Int): Double = (value / 255.0).let { if (it <= 0.03928) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
            return 0.2126 * channel(color shr 16 and 0xFF) + 0.7152 * channel(color shr 8 and 0xFF) + 0.0722 * channel(color and 0xFF)
        }
        val (light, dark) = listOf(luminance(a), luminance(b)).sortedDescending()
        return (light + 0.05) / (dark + 0.05)
    }
}
