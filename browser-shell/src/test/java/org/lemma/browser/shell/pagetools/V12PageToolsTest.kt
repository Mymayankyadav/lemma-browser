// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import java.io.File
import kotlin.math.pow
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** B43 VP03 · the reader's v12 text panel (assets-v12 frame v9-b10). */
class V12PageToolsTest {
    @Test fun theTextSizePercentagesAreReaderCssSizesAgainstTheRegularSize() {
        val css = File("pagetools/reader/reader.css").readText()
        fun size(selector: String) = Regex(Regex.escape(selector) + """\s*\{[^}]*--reading-size:\s*([0-9.]+)rem""")
            .find(css)?.groupValues?.get(1)?.toDouble() ?: error("No --reading-size for $selector")
        val regular = size(":root")
        val sizes = listOf(size(":root[data-size=\"small\"]"), regular, size(":root[data-size=\"large\"]"),
            size(":root[data-size=\"largest\"]"))
        assertEquals(sizes.map { (it / regular * 100).roundToInt() }, ReaderStyle.PERCENTS)
        val style = ReaderStyle()
        assertEquals("The panel opens at the regular size", 100, style.sizePercent)
        assertEquals(ReaderStyle.PERCENTS.size, style.sizeCount)
    }

    @Test fun theThemeTilesAreTheFrameOrderInTheirOwnReadableColours() {
        assertEquals(listOf(ReaderTheme.DAY, ReaderTheme.SEPIA, ReaderTheme.NIGHT), V12ReaderTiles.order)
        assertEquals(ReaderTheme.entries.toSet(), V12ReaderTiles.order.toSet())
        assertEquals(listOf(0xFFFFFF, 0xEFE3C8, 0x1F1F1F), V12ReaderTiles.order.map { V12ReaderTiles.fill(it) and 0xFFFFFF })
        for (theme in V12ReaderTiles.order) {
            assertTrue("$theme tile label", contrast(V12ReaderTiles.ink(theme), V12ReaderTiles.fill(theme)) >= 4.5)
        }
    }

    private fun contrast(first: Int, second: Int): Double {
        val (light, dark) = listOf(luminance(first), luminance(second)).sortedDescending()
        return (light + 0.05) / (dark + 0.05)
    }

    private fun luminance(color: Int): Double {
        fun channel(shift: Int): Double {
            val value = (color shr shift and 0xFF) / 255.0
            return if (value <= 0.03928) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }
}
