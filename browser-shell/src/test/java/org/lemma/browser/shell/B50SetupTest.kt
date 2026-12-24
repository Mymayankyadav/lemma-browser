// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.companion.DriveTaskHeaderState
import org.lemma.browser.shell.companion.description
import org.lemma.browser.shell.companion.drivePreparationTask
import org.lemma.browser.shell.companion.drive.DriveTaskDraft
import org.lemma.browser.shell.companion.drive.FileAccess
import org.lemma.browser.shell.companion.drive.SetupPicker

class B50SetupTest {
    @Test fun draftSeparatesGoalAndPublicBriefAndLimitsTitle() {
        val draft = checkNotNull(DriveTaskDraft.fromGoal("a".repeat(500), "Public research only"))
        assertEquals(80, draft.title.length)
        assertEquals(500, draft.goal.length)
        assertEquals("Public research only", draft.publicBrief)
        assertNull(DriveTaskDraft.fromGoal("goal")?.publicBrief)
        assertNull(DriveTaskDraft.fromGoal("a".repeat(501)))
        assertNull(DriveTaskDraft.fromGoal("goal", "b".repeat(501)))
        assertNull(DriveTaskDraft.fromGoal("   "))
        assertNull(DriveTaskDraft.fromGoal("goal\u0000"))
        assertThrows(IllegalArgumentException::class.java) { DriveTaskDraft("title", "a".repeat(501)) }
    }

    @Test fun limitsCountUnicodeCodePoints() {
        val emoji = "\ud83d\ude00"
        val draft = checkNotNull(DriveTaskDraft.fromGoal(emoji.repeat(500)))
        assertEquals(80, draft.title.codePointCount(0, draft.title.length))
        assertNotNull(DriveTaskDraft.fromGoal(emoji.repeat(500)))
        assertNull(DriveTaskDraft.fromGoal(emoji.repeat(501)))
    }

    @Test fun accessChipsHaveDistinctExplicitHostAccess() {
        assertEquals("Main can read", FileAccess.MAIN_CAN_READ.label)
        assertEquals("read", FileAccess.MAIN_CAN_READ.wire)
        assertEquals("Upload only", FileAccess.UPLOAD_ONLY.label)
        assertEquals("upload", FileAccess.UPLOAD_ONLY.wire)
    }
    @Test fun driveRouteIsDefaultOffAndExplicitlyOptedIn() {
        var opened = 0
        assertNull(drivePreparationTask { opened++ })
        val route = checkNotNull(drivePreparationTask(enabled = true) { opened++ })
        assertEquals("drive", route.id)
        assertEquals("Prepare a task or work in a tab", route.label)
        assertEquals(0, opened)
        route.run()
        assertEquals(1, opened)
    }

    @Test fun onlyItsOwnFilePickerKeepsTheSheetForOneTrip() {
        fun picker() = SetupPicker().apply { ask() }
        assertFalse("Another way of leaving", SetupPicker().covers(resumed = false, ended = false))
        val trip = picker()
        // The first check after the press can still find the sheet in front.
        trip.returned()
        repeat(3) { assertTrue(trip.covers(resumed = false, ended = false)) }
        trip.answered()
        assertTrue("The file arrives before the activity resumes", trip.covers(resumed = false, ended = false))
        repeat(3) { assertTrue("The window appears after the activity resumes", trip.covers(resumed = true, ended = false)) }
        trip.returned()
        assertFalse("The next departure", trip.covers(resumed = false, ended = false))

        val brief = picker()
        assertTrue(brief.covers(resumed = false, ended = false))
        assertTrue(brief.covers(resumed = true, ended = false))
        assertFalse("Leaving before the window appears", brief.covers(resumed = false, ended = false))
        for (resumed in listOf(false, true)) {
            val locked = picker()
            assertTrue(locked.covers(resumed = false, ended = false))
            assertFalse("Locked, closing, bubble or picture-in-picture", locked.covers(resumed, ended = true))
            assertFalse(locked.covers(resumed = false, ended = false))
        }
        assertFalse("Hidden without a picker", picker().covers(resumed = true, ended = false))
        val refused = picker()
        refused.answered()
        assertFalse("The picker did not open", refused.covers(resumed = false, ended = false))
    }

    @Test fun headerRepresentsPlanningAndTrustedPausedCounts() {
        assertEquals("Planning · No active Drive session", DriveTaskHeaderState.Planning.description())
        assertEquals("Paused · 4 tabs · 3 private", DriveTaskHeaderState.PausedTabs(4, 3).description())
        assertEquals("Paused · 1 decision waiting", DriveTaskHeaderState.PausedDecisions(1).description())
        assertEquals("Paused · 2 decisions waiting", DriveTaskHeaderState.PausedDecisions(2).description())
        assertThrows(IllegalArgumentException::class.java) { DriveTaskHeaderState.PausedTabs(1, 2) }
        assertThrows(IllegalArgumentException::class.java) { DriveTaskHeaderState.PausedDecisions(0) }
    }
}
