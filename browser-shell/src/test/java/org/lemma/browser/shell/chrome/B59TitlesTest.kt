// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.lemma.browser.agent.DriveTab
import org.lemma.browser.agent.tabs.DriveTabBinding
import org.lemma.browser.agent.tabs.DriveTabIdentity
import org.lemma.browser.agent.tabs.DriveTabProfile
import org.lemma.browser.approvals.DriveGroupPresentation
import org.lemma.browser.approvals.DriveGroupRow

/** B59: a tab's page title in the words of the owner's tab group, when the group was given one. */
class B59TitlesTest {
    private val model = DriveGroupPresentation.from("Application", (1..2).map { n ->
        DriveTab("t$n", "Title from the browser", true, n == 2, DriveTabIdentity(DriveTabBinding("t$n", 1,
            if (n == 1) DriveTabProfile.PERSONAL else DriveTabProfile.PRIVATE), "root-$n", null), false)
    }, mapOf("t2" to "File located"))

    @Test fun aTabWithoutATitleKeepsItsWords() {
        for (none in listOf(null, "", "  \n ", "\u200b", "\u202e")) {
            assertEquals(listOf("Personal 1 · Ready", "Private 2 · Preview hidden · Selected · File located"), model.rows.map { it.tileWords(none) })
            assertEquals(listOf("Personal 1 · Ready", "Private 2 · Selected · File located"), model.rows.map { it.activityWords(none) })
        }
    }

    @Test fun theTitleStandsRightAfterTheNumber() {
        assertEquals("Private 2 · Program guide · Preview hidden · Selected · File located", model.rows[1].tileWords("Program guide"))
        assertEquals("Private 2 · Program guide · Selected · File located", model.rows[1].activityWords("Program guide"))
        assertEquals("Personal 1 · Program guide · Ready", model.rows[0].tileWords("Program guide"))
    }

    @Test fun aTitleIsOneLineOfPlainText() {
        assertEquals("Program guide 2027", DriveGroupRow.plainTitle("  Program\u0000\n\tguide\u2028\u202e2027\u2069 "))
        assertEquals("\u0915\u094d\u200d\u0937", DriveGroupRow.plainTitle("\u0915\u094d\u200d\u0937"))
        val long = "\ud83d\udcc4".repeat(200)
        assertEquals("\ud83d\udcc4".repeat(120), DriveGroupRow.plainTitle(long))
        assertNull(DriveGroupRow.plainTitle(" \u200b\u2066 "))
    }

    @Test fun theBrowsersOwnTabRecordNeverSuppliesATitle() {
        assertFalse((listOf(model.toString()) + model.rows.flatMap { listOf(it.toString(), it.tileWords(), it.activityWords()) })
            .any { "Title from the browser" in it })
    }
}
