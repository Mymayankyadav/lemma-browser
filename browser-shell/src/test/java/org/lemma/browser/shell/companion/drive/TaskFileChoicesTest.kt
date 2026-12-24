// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test
import org.lemma.browser.shell.companion.DriveTaskHeaderState
import org.lemma.browser.shell.profiles.TabProfileKind

class TaskFileChoicesTest {
    private val now = Instant.parse("2026-12-24T09:41:00Z")
    private val main = DriveParticipant(ParticipantRef("p-main"), "Main", ParticipantRole.MAIN, emptyList(), null)
    private val checker = main.copy(ref = ParticipantRef("p-check"), name = "Checker", role = ParticipantRole.REVIEWER)
    private val security = main.copy(ref = ParticipantRef("p-security"), name = "Security", role = ParticipantRole.SECURITY)
    private val file = StagedFile("file", "draft.txt", 4, 238, FileAccess.MAIN_CAN_READ, "You", now.plusSeconds(20))
    private val tab = DriveLiveTab("tab", TabProfileKind.PERSONAL, 3, "https://fixture.invalid")
    private val view = DriveTaskSnapshot(DriveTaskRef("task"), "Submission", DriveTaskHeaderState.PausedTabs(1, 0),
        files = listOf(file), liveTabs = listOf(tab), participants = listOf(main, checker, security),
        generation = 2, sessionRef = "session")
    private val initial = mapOf(file.ref to setOf(main.ref))
    private fun row(forView: DriveTaskSnapshot = view, grants: Map<String, Set<ParticipantRef>> = initial,
                    at: Instant = now) = ReaderChoices.current(forView, file, grants, at)

    @Test fun onlyExactConfirmedReadersAreOnAndUnknownIsNeverOff() {
        val shown = checkNotNull(row())
        assertEquals(file.name, shown.file.name)
        assertEquals(238L, shown.file.size)
        assertEquals(4, shown.file.version)
        assertEquals(listOf(main, checker), shown.people)
        assertTrue(shown.canChange(checker, true))
        assertFalse(shown.canChange(checker, false))
        assertTrue(shown.canChange(main, false))
        assertFalse(shown.canChange(security, true))
        assertNull(row(grants = emptyMap()))
        assertNull(row(grants = mapOf(file.ref to setOf(security.ref))))
        assertTrue(checkNotNull(row(grants = mapOf(file.ref to emptySet()))).allowed.isEmpty())
        val granted = checkNotNull(row(grants = mapOf(file.ref to setOf(main.ref, checker.ref))))
        assertTrue(granted.canChange(checker, false))
        assertFalse(granted.canChange(checker, true))
    }

    @Test fun noTransferBetweenTasksLivesTabsRolesOrVersions() {
        val shown = checkNotNull(row())
        assertNotEquals(shown, row(view.copy(task = DriveTaskRef("next"))))
        assertNotEquals(shown, row(view.copy(generation = 3)))
        assertNotEquals(shown, row(view.copy(sessionRef = "replacement")))
        assertNotEquals(shown, row(view.copy(liveTabs = listOf(tab.copy(version = 4)))))
        assertNull(row(view.copy(liveTabs = listOf(tab.copy(profile = TabProfileKind.PRIVATE)))))
        assertNull(row(view.copy(liveTabs = listOf(tab, tab))))
        assertNull(row(view.copy(files = listOf(file.copy(version = 5)))))
        assertNull(row(view.copy(files = listOf(file, file))))
        assertNull(row(view.copy(participants = listOf(main, main))))
        assertNull(row(view.copy(participants = listOf(main.copy(active = false), checker))))
        assertNull(row(at = file.expiresAt))
        val upload = file.copy(access = FileAccess.UPLOAD_ONLY)
        assertNull(ReaderChoices.current(view.copy(files = listOf(upload)), upload, initial, now))
    }
}
