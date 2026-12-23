// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import org.junit.Assert.assertEquals
import org.junit.Test

class PrintPaperTest {
    @Test fun allPaperSizesAreInPdfPoints() {
        assertEquals(
            listOf(595 to 842, 842 to 595, 612 to 792, 792 to 612),
            PrintPaper.entries.map { it.width to it.height },
        )
    }

    @Test fun aNewPreviewStartsUprightWithPicturesAndWithoutAnEndList() {
        val options = PrintOptions()
        val edited = options.copy(paper = PrintPaper.LETTER_ACROSS, pictures = false, links = true)
        assertEquals(PrintOptions(PrintPaper.A4, true, false), options)
        assertEquals(PrintOptions(PrintPaper.LETTER_ACROSS, false, true), edited)
    }
}
