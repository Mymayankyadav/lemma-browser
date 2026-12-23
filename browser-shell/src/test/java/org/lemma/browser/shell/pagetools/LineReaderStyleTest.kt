// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import java.io.File
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Test

class LineReaderStyleTest {
    @Test fun sizeLabelsTrackTheReaderPaperScale() {
        val style = ReaderStyle()
        val css = File("pagetools/reader/reader.css").readText()
        val sizes = (0 until style.sizeCount).map { index ->
            style.size = index
            val selector = """:root[data-line][data-size="${style.sizeValue}"]"""
            css.substringAfter(selector).substringAfter("--reading-size: ").substringBefore("rem").toDouble()
        }
        assertEquals(22.0, sizes[1] * 16, 0.001)
        assertEquals(ReaderStyle.PERCENTS, sizes.map { (it / sizes[1] * 100).roundToInt() })
    }
}
