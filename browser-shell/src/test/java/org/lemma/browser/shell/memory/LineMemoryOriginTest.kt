// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.memory

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.lemma.browser.shell.history.HistoryEntry

class LineMemoryOriginTest {
    private val now = 1_800_000_000_000L
    private val category = MemoryCategory.LEARNING

    @Test fun singlePageTitleAndAddressStayLocalThroughKeepAndSnapshot() {
        val address = "https://khanacademy.org/fixture?local=source"
        val source = listOf(visit("first", address, now - 2), visit("second", address, now - 1))
        val proposed = MemorySignals.withOrigins(source, setOf(category), now)
        val origin = proposed.origins.values.single()
        assertEquals(1, origin.pageCount)
        assertEquals("Fixture lesson", origin.title)
        assertEquals(address, origin.address)
        assertEquals(listOf("first", "second"), origin.visits.map { it.id })
        val file = Snapshot()
        val inbox = MemoryInbox(file)
        inbox.choose(setOf(category))
        inbox.propose(proposed, inbox.proposalRevision())
        val memory = inbox.state().pending.single()
        val sent = mutableListOf<BrowsingMemory>()
        assertTrue(inbox.keep(memory.id, "My lesson note", KeptMemorySink { sent.add(it) }))
        assertEquals(origin, inbox.state().origins[memory.id])
        assertEquals("My lesson note", sent.single().text)
        assertFalse(sent.toString().contains(address))
        assertFalse(sent.toString().contains("Fixture lesson"))
        assertEquals(proposed.origins, MemoryOriginCodec.read(JSONArray(MemoryOriginCodec.write(proposed.origins).toString())))
        assertTrue(MemoryOriginCodec.read(null).isEmpty())
    }

    @Test fun multiplePagesKeepTheirCountAndVisitIdentityWithoutDuplicatingAddresses() {
        val visits = listOf(visit("a", "https://khanacademy.org/a", now - 3),
            visit("b", "https://khanacademy.org/b", now - 2), visit("c", "https://khanacademy.org/a", now - 1))
        val result = MemorySignals.withOrigins(visits, setOf(category), now)
        val origin = result.origins.values.single()
        assertEquals(2, origin.pageCount)
        assertNull(origin.address)
        assertNull(origin.title)
        assertEquals(3, origin.visits.size)
        assertEquals(MemorySignals.analyze(visits, setOf(category), now), result.memories)
    }

    @Test fun noteCountsAndDeletionUseOnlyTheInclusiveChosenWindow() {
        val inbox = inbox()
        add(inbox, "before", now - 11)
        add(inbox, "start", now - 10)
        add(inbox, "end", now)
        add(inbox, "future", now + 1)
        inbox.propose(listOf(note("undated")))
        assertEquals(2, inbox.countNotes(now - 10, now))
        assertEquals(2, inbox.clearNotes(now - 10, now))
        assertEquals(0, inbox.countNotes(now - 10, now))
        assertEquals(setOf("before", "future", "undated"), inbox.state().pending.map { it.id }.toSet())
        assertEquals(setOf("before", "future"), inbox.state().origins.keys)
        assertEquals(3, inbox.clearNotes(Long.MIN_VALUE, Long.MAX_VALUE))
        assertEquals(0, inbox.countNotes(Long.MIN_VALUE, Long.MAX_VALUE))
    }

    @Test fun clearingHistoryUsesSourceTimeInsteadOfNoteTimeAndKeepsUnrelatedNotes() {
        val inbox = inbox()
        add(inbox, "related", now, sourceAt = now - 100)
        add(inbox, "unrelated", now, sourceAt = now - 10)
        assertEquals(1, inbox.clearSourceHistory(now - 100, now - 100))
        assertEquals(listOf("unrelated"), inbox.state().pending.map { it.id })
        assertFalse("related" in inbox.state().origins)
        assertEquals(0, inbox.clearSourceVisits(setOf("missing")))
        assertEquals(1, inbox.clearSourceVisits(setOf("visit-unrelated")))
        assertTrue(inbox.state().pending.isEmpty())
    }

    @Test fun clearRetiresAnUncommittedKeepItsUndoAndItsRestartMarker() {
        val file = Snapshot()
        val inbox = MemoryInbox(file)
        inbox.choose(setOf(category))
        add(inbox, "draft", now)
        val change = inbox.keepForUndo("draft", "Owner's words")!!
        assertEquals(1, inbox.countNotes(now, now))
        assertEquals(1, inbox.clearNotes(now, now))
        var deliveries = 0
        assertTrue(inbox.commit(change, KeptMemorySink { deliveries++; true }))
        assertFalse(inbox.undo(change))
        assertEquals(0, deliveries)
        assertTrue(inbox.state().uncommittedKeeps.isEmpty())
        assertTrue(MemoryInbox(file).state().pending.isEmpty())
        assertTrue(MemoryInbox(file).state().kept.isEmpty())
    }

    @Test fun sourceDeletionAlsoRetiresHiddenRejectedAndRemovedUndoRows() {
        val inbox = inbox()
        add(inbox, "reject", now)
        add(inbox, "remove", now)
        val rejected = inbox.rejectForUndo("reject")!!
        assertTrue(inbox.keep("remove", "Kept locally", null))
        val removed = inbox.removeForUndo("remove")!!
        assertTrue(inbox.state().origins.isEmpty())
        assertEquals(0, inbox.clearSourceVisits(setOf("visit-reject", "visit-remove")))
        assertFalse(inbox.undo(rejected))
        assertFalse(inbox.undo(removed))
        assertTrue(inbox.state().pending.isEmpty())
        assertTrue(inbox.state().kept.isEmpty())
    }

    @Test fun ordinaryUndoRestoresItsLocalSourceWithoutSharingIt() {
        val inbox = inbox()
        add(inbox, "undo", now)
        val expected = inbox.state().origins["undo"]
        val rejected = inbox.rejectForUndo("undo")!!
        assertTrue(inbox.state().origins.isEmpty())
        assertTrue(inbox.undo(rejected))
        assertEquals(expected, inbox.state().origins["undo"])
    }

    @Test fun aHistoryReadCapturedBeforeEvenAnEmptyClearCannotReturnNotesLater() {
        val inbox = inbox()
        val revision = inbox.proposalRevision()
        assertEquals(0, inbox.clearSourceHistory(now - 5, now))
        inbox.propose(proposal("late", now), revision)
        assertTrue(inbox.state().pending.isEmpty())
        inbox.propose(proposal("fresh", now), inbox.proposalRevision())
        assertEquals(listOf("fresh"), inbox.state().pending.map { it.id })
    }

    @Test fun historyUndoOrAnotherAnalysisCannotRegenerateAClearedNote() {
        val inbox = inbox()
        val proposal = proposal("gone", now)
        inbox.propose(proposal, inbox.proposalRevision())
        inbox.clearSourceHistory(now, now)
        inbox.propose(proposal, inbox.proposalRevision())
        assertTrue(inbox.state().pending.isEmpty())
        assertTrue(inbox.state().origins.isEmpty())
    }

    @Test fun legacyProposalsAndHistoryDeletionDoNotInventOrRemoveUndatedSources() {
        val inbox = inbox()
        inbox.propose(listOf(note("legacy")))
        assertTrue(inbox.state().origins.isEmpty())
        assertEquals(0, inbox.clearSourceHistory(Long.MIN_VALUE, Long.MAX_VALUE))
        assertEquals(listOf(note("legacy")), inbox.state().pending)
        assertEquals(0, inbox.countNotes(now - 1, now))
        assertEquals(1, inbox.countNotes(Long.MIN_VALUE, Long.MAX_VALUE))
    }

    private fun inbox() = MemoryInbox(Snapshot()).also { it.choose(setOf(category)) }
    private fun note(id: String) = BrowsingMemory(id, category, "Fixture $id")
    private fun proposal(id: String, at: Long, sourceAt: Long = at) = MemoryProposals(listOf(note(id)),
        mapOf(id to MemoryOrigin(at, 1, "Fixture source", "https://example.invalid/$id", listOf(MemorySourceVisit("visit-$id", sourceAt)))))
    private fun add(inbox: MemoryInbox, id: String, at: Long, sourceAt: Long = at) =
        inbox.propose(proposal(id, at, sourceAt), inbox.proposalRevision())
    private fun visit(id: String, address: String, at: Long) = HistoryEntry(id, address, "Fixture lesson", at)
    private class Snapshot : MemoryStateFile {
        private var value = MemoryInboxState()
        override fun read() = value
        override fun write(state: MemoryInboxState) { value = state }
    }
}
