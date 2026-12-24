// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import org.junit.Assert.*
import org.junit.Test

class FileRulesTest {
    @Test fun fittingFilesComeFirstWithoutDroppingReasons() {
        val rules = FileRules(listOf("application/pdf"), 5_000_000)
        val rows = listOf(Fit.WRONG_KIND, Fit.TOO_LARGE, Fit.OK, Fit.UNKNOWN, Fit.OK)
        assertEquals(listOf(Fit.OK, Fit.OK, Fit.WRONG_KIND, Fit.TOO_LARGE, Fit.UNKNOWN), rules.fittingFirst(rows) { it })
        assertEquals(Fit.WRONG_KIND, rules.check("board.jpg", "image/jpeg", 500))
        assertEquals(Fit.OK, rules.check("notes.pdf", "application/pdf", 5_000_000))
        assertEquals(Fit.TOO_LARGE, rules.check("notes.pdf", "application/pdf", 5_000_001))
        assertEquals(Fit.UNKNOWN, rules.check("notes.pdf", "application/pdf", -1))
    }

    @Test fun usesActualBoxKindsAndNeverInventsALimit() {
        val rules = FileRules(listOf("image/*", ".pdf"), null)
        assertTrue(rules.accepts("essay.PDF", "application/octet-stream"))
        assertEquals(Fit.OK, rules.check("large.jpg", "IMAGE/JPEG", Long.MAX_VALUE))
        assertFalse(rules.accepts("note.pdf.txt", "text/plain"))
        assertFalse(rules.accepts("note.jpg", "application/pdf"))
        assertTrue(FileRules(emptyList(), null).accepts("note", "application/octet-stream"))
        assertTrue(FileRules(listOf("*/*"), null).accepts("any", "any/anything"))
    }
}
