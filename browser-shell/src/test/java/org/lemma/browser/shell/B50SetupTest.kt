// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.lemma.browser.shell.companion.DriveTaskHeaderState
import org.lemma.browser.shell.companion.description
import org.lemma.browser.shell.companion.drivePreparationTask
import org.lemma.browser.shell.companion.drive.DriveTaskDraft
import org.lemma.browser.shell.companion.drive.FileAccess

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

    @Test fun headerRepresentsPlanningAndTrustedPausedCounts() {
        assertEquals("Planning · No active Drive session", DriveTaskHeaderState.Planning.description())
        assertEquals("Paused · 4 tabs · 3 private", DriveTaskHeaderState.PausedTabs(4, 3).description())
        assertEquals("Paused · 1 decision waiting", DriveTaskHeaderState.PausedDecisions(1).description())
        assertEquals("Paused · 2 decisions waiting", DriveTaskHeaderState.PausedDecisions(2).description())
        assertThrows(IllegalArgumentException::class.java) { DriveTaskHeaderState.PausedTabs(1, 2) }
        assertThrows(IllegalArgumentException::class.java) { DriveTaskHeaderState.PausedDecisions(0) }
    }
}
