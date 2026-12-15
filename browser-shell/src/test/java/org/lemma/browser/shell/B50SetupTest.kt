// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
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
}
