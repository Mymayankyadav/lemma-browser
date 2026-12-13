// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import org.junit.Assert.assertEquals
import org.junit.Test

class B47CompanionAddMenuTest {
    @Test fun allAvailableItemsFollowTheSettledOrder() {
        assertEquals(listOf(CompanionChip.SELECTION, CompanionChip.ELEMENT, CompanionChip.IMAGE,
            CompanionChip.VIDEO_MOMENT, CompanionChip.DRAWING, CompanionChip.WHOLE_PAGE,
            CompanionChip.ANOTHER_TAB, CompanionChip.FILE),
            companionAddItems(true, true, true, true, true, true, true))
    }

    @Test fun unavailableItemsAreOmittedRatherThanDisabled() {
        assertEquals(listOf(CompanionChip.WHOLE_PAGE),
            companionAddItems(false, false, false, false, false, false, false))
        assertEquals(listOf(CompanionChip.IMAGE, CompanionChip.WHOLE_PAGE, CompanionChip.FILE),
            companionAddItems(false, false, true, false, false, false, true))
    }
}
