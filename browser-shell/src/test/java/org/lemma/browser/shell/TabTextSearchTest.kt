// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.*
import org.junit.Test
import org.lemma.browser.shell.pagetools.ReadingProgress

class TabTextSearchTest {
    @Test fun threeLettersInPersonalAreRequiredBeforeLookingUpAnyCopy() {
        assertNull(mentionPrefix("co", false))
        assertNull(mentionPrefix("21a", false))
        assertNull(mentionPrefix("cover label", false))
        assertNull(mentionPrefix("cover", true))
        assertNull(mentionPrefix("/cover", false))
        assertEquals("cov", mentionPrefix(" cov ", false))
        assertEquals("été", mentionPrefix("été", false))
    }

    @Test fun matchingCountsBeginningOfWordsAndIgnoresCase() {
        val page = (List(7) { "Covered. COVERING." } + listOf("discover", "uncovered", "recover")).joinToString(" ")
        val prefix = checkNotNull(mentionPrefix("cover", false))
        assertEquals(14, ReadingProgress.mentionsIn(page, prefix))
        assertEquals(1, ReadingProgress.mentionsIn("Été", "été"))
    }
}
