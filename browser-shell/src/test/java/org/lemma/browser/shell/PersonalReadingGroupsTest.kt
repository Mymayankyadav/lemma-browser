// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.*
import org.junit.Test
import org.lemma.browser.shell.profiles.TabProfile
import org.lemma.browser.shell.profiles.TabProfileKind

class PersonalReadingGroupsTest {
    private val group = TabGroup("g", "Reading", TabGroupColour.GREEN)
    private val first = ManualTab("a", "https://one.invalid/", "Title", groupId = "g")
    private val second = ManualTab("b", "https://two.invalid/", "https://two.invalid/", groupId = "g")
    private val tray = TabSnapshot(4L, listOf(first, second), "a", listOf(group),
        parked = listOf(StoredAway(ManualTab("hidden", title = "Hidden", groupId = "g"), 0, 5L)))

    @Test fun excludesPrivateAndUnverifiedMembersAndNeverFillsMissingTitlesWithAnAddress() {
        val members = tray.readingLabels(false, { true }, "Page").single().pages
        assertEquals(listOf(ReadingPage("a", "Title"), ReadingPage("b", "Page")), members)
        assertTrue(tray.readingLabels(false, { it != "b" }, "Page").isEmpty())
        assertTrue(tray.readingLabels(true, { error("Private tray reached the profile store") }, "Page").isEmpty())
    }

    @Test fun onlyCurrentPersonalParentsCreateAnOpenerRelationship() {
        val first = TabProfile("source", TabProfileKind.PERSONAL, 2, null, null, "personal")
        val next = TabProfile("child", TabProfileKind.PERSONAL, 1, "source", 2, "personal")
        val profiles = mapOf("a" to first, "b" to next)
        assertEquals(mapOf("b" to "a"), personalOpeners(profiles, false))
        assertTrue(personalOpeners(profiles, true).isEmpty())
        assertTrue(personalOpeners(profiles + ("b" to next.copy(openerVersion = 1)), false).isEmpty())
        assertTrue(personalOpeners(profiles + ("a" to first.copy(kind = TabProfileKind.PRIVATE)), false).isEmpty())
    }
}
