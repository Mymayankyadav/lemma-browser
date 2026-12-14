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

    @Test fun anotherTabChoicesExcludeOtherGroupsRefusalsAndAmbiguousIds() {
        val page = CompanionTab("one", "group", "https://fixture.invalid/one")
        val allowed = CompanionTab("two", "group", "https://fixture.invalid/two")
        val outside = CompanionTab("three", "other", "https://fixture.invalid/three")
        val refused = CompanionTab("four", "group", "https://fixture.invalid/four")
        val duplicate = CompanionTab("five", "group", "https://fixture.invalid/five")
        assertEquals(listOf(allowed), companionOtherTabs(page,
            listOf(page, allowed, outside, refused, duplicate, duplicate.copy(group = "other"))) { it != refused })
    }

    @Test fun unavailableItemsAreOmittedRatherThanDisabled() {
        assertEquals(listOf(CompanionChip.WHOLE_PAGE),
            companionAddItems(false, false, false, false, false, false, false))
        assertEquals(listOf(CompanionChip.IMAGE, CompanionChip.WHOLE_PAGE, CompanionChip.FILE),
            companionAddItems(false, false, true, false, false, false, true))
    }
}
