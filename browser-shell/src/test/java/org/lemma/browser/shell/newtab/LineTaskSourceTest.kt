// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.newtab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.lemma.browser.approvals.look.Assistant
import org.lemma.browser.shell.companion.DriveTaskHeaderState
import org.lemma.browser.shell.companion.drive.DriveLiveTab
import org.lemma.browser.shell.companion.drive.DriveTaskRef
import org.lemma.browser.shell.companion.drive.DriveTaskSnapshot
import org.lemma.browser.shell.profiles.TabProfileKind

class LineTaskSourceTest {
    private val task = DriveTaskRef("task")
    private val active = DriveTaskSnapshot(task, "Reading", DriveTaskHeaderState.Planning,
        generation = 1, assistant = Assistant.CHATGPT,
        liveTabs = listOf(DriveLiveTab("first", TabProfileKind.PERSONAL, 1, "one.invalid"),
            DriveLiveTab("second", TabProfileKind.PRIVATE, 1, "two.invalid")))

    @Test fun noPrivatePageCountsOrRowAfterStop() {
        val row = checkNotNull(active.lineTask(null))
        assertEquals(1, row.pages)
        assertEquals(Assistant.CHATGPT, row.assistant)
        assertNull(active.lineTask(task))
        assertNull(active.copy(title = "").lineTask(null))
    }

    @Test fun rechecksTheOwnerAndGenerationBeforeOpening() {
        val first = checkNotNull(active.lineTask(null))
        var live: LineTask? = first
        var opens = 0
        val feed = LineTaskSource({ live }, { opens++ })
        val received = mutableListOf<LineTask?>()
        val subscription = feed.listen { received.add(it) }
        feed.open(first)
        assertEquals(1, opens)
        live = first.copy(generation = 2)
        feed.open(first)
        assertEquals(live, received.last())
        live = null
        feed.refresh()
        assertNull(received.last())
        assertEquals(3, received.size)
        subscription.close()
        live = first
        feed.open(first)
        assertEquals(1, opens)
    }
}
