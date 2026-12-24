// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test
import org.lemma.browser.shell.companion.DriveTaskHeaderState
import org.lemma.browser.shell.profiles.TabProfileKind

class TaskFileInputsTest {
    private fun expect(before: String, after: String, vararg expected: Pair<String?, String?>) {
        val rows = compareLines(before, after)
        assertEquals(expected.toList(), rows.map { it.before to it.after })
        assertEquals(if (before.isEmpty()) emptyList() else before.lines(), rows.mapNotNull { it.before })
        assertEquals(if (after.isEmpty()) emptyList() else after.lines(), rows.mapNotNull { it.after })
    }

    @Test fun bothEmpty() = expect("", "")
    @Test fun inserted() = expect("", "one", null to "one")
    @Test fun removed() = expect("one", "", "one" to null)
    @Test fun equalText() = expect("one\ntwo", "one\ntwo", "one" to "one", "two" to "two")
    @Test fun edited() = expect("one", "two", "one" to "two")
    @Test fun middleInsertion() = expect("a\nc", "a\nb\nc", "a" to "a", null to "b", "c" to "c")
    @Test fun duplicateRemoval() = expect("a\na\nb", "a\nb", "a" to "a", "a" to null, "b" to "b")
    @Test fun mixedBreaks() = expect("a\rb\r\n", "a\nb\n", "a" to "a", "b" to "b", "" to "")
    @Test fun trailingBlank() = expect("a", "a\n", "a" to "a", null to "")
    @Test fun unicodeAndSpaces() = expect("नमस्ते\n  4\na\nb", "Hi\n4\na\nb\nx",
        "नमस्ते" to "Hi", "  4" to "4", "a" to "a", "b" to "b", null to "x")

    @Test fun manyReplacementsPreserveBothInputs() {
        val old = List(2000) { "old $it" }
        val new = List(2001) { "new $it" }
        val result = compareLines(old.joinToString("\n"), new.joinToString("\n"))
        assertEquals(old, result.mapNotNull { it.before })
        assertEquals(new, result.mapNotNull { it.after })
    }

    @Test fun keepSourceMetadataWithoutLocalCopyAndNeverInvokeOnRead() {
        var opened = false
        val viewable = DriveSourceLine("Ask", "Letters.pdf", 3) { current, done -> opened = current(); done(null) }
        val remote = DriveSourceLine("Read", "Guide.pdf", 5)
        val lines = TaskFileInputs.sources(listOf(DriveSourceLine("Text", "", 1) { _, _ -> error("No file") },
            viewable, DriveSourceLine("Text", "File", 0), DriveSourceLine("", "File", 1),
            remote, DriveSourceLine("Text", "File\nname", 1)))
        assertEquals(listOf(viewable, remote), lines)
        assertFalse(opened)
        assertNull(remote.openSource)
        checkNotNull(lines.first().openSource)({ true }) { it?.close() }
        assertTrue(opened)
    }

    @Test fun plainTextHasNoInferredPagesAndAnUnrelatedFileCannotOpen() {
        val document = DriveFileVersion("Notes", 2, "First\nSecond")
        assertTrue(TaskFileInputs.sourceMatches(DriveSourceLine("Ask", "Notes", 1), document))
        assertFalse(TaskFileInputs.sourceMatches(DriveSourceLine("Ask", "Notes", 2), document))
        assertFalse(TaskFileInputs.sourceMatches(DriveSourceLine("Ask", "Other", 1), document))
        assertFalse(TaskFileInputs.sourceMatches(DriveSourceLine("Ask", "Notes", 1), DriveFileVersion("Notes", 2)))
    }

    @Test fun exactFileOnlyOnTheVerifiedCurrentPersonalReplacement() {
        val task = DriveTaskRef("test-task")
        val time = Instant.parse("2026-12-24T10:00:00Z")
        val tab = DriveLiveTab("t1", TabProfileKind.PERSONAL, 7, "https://fixture.invalid", "save", mapOf("file" to 5))
        val old = DecisionRequest(task, DecisionRef("review"), 1, "a".repeat(64), DecisionTier.SCREEN_LOCK,
            "Save", tab.ref, tab.profile, tab.version, tab.site, tab.field, "Notes", 4, null, time.plusSeconds(120),
            "Save new version", false, DecisionEffect.SAVE, DecisionState.REPLACED, "file", "session", 2)
        val newer = old.copy(revision = 2, digest = "b".repeat(64), fileVersion = 5,
            state = DecisionState.WAITING, replacementRevision = null)
        val scope = DriveEventScope(task, 1, false, tab.ref, tab.profile, "session")
        val live = DriveTaskSnapshot(task, "Study", DriveTaskHeaderState.Planning, sessionRef = "session",
            liveTabs = listOf(tab), events = listOf(DriveTaskEvent.Decision(scope, old),
                DriveTaskEvent.Decision(scope.copy(sequence = 2), newer)))
        assertEquals(newer, TaskFileInputs.replacement(old, live, time))
        assertNull(TaskFileInputs.replacement(old, live, newer.endsAt))
        assertNull(TaskFileInputs.replacement(old, live.copy(events = live.events.dropLast(1)), time))
        assertNull(TaskFileInputs.replacement(old, live.copy(sessionRef = "other"), time))
        assertNull(TaskFileInputs.replacement(old, live.copy(liveTabs = listOf(tab, tab.copy(ref = "t2"))), time))
        assertNull(TaskFileInputs.replacement(old, live.copy(liveTabs = listOf(tab.copy(profile = TabProfileKind.PRIVATE))), time))
        val first = DriveFileVersion("Notes", 4, "before")
        val second = DriveFileVersion("Notes", 5, "after")
        fun matches(a: DriveFileVersion, b: DriveFileVersion) = TaskFileInputs.matches(DriveVersionPair(a, b), old, newer)
        assertTrue(matches(first, second))
        assertFalse(matches(second, first))
        assertFalse(matches(DriveFileVersion("Other", 4, "before"), second))
        assertFalse(matches(first, DriveFileVersion("Notes", 6, "after")))
        assertFalse(matches(first, DriveFileVersion("Notes", 5)))
    }
}
