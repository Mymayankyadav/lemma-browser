// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.history.HistoryEntry

class MemorySignalsTest {
    private val now = 1_800_000_000_000L

    @Test fun weeklyHistoryProducesOnlyChosenCategories() {
        val rows = listOf(
            visit("https://www.youtube.com/watch?v=fixture-one", "Fixture Artist - First Track (Official Video) - YouTube"),
            visit("https://www.youtube.com/watch?v=fixture-two", "Fixture Artist - Second Track (Official Audio) - YouTube"),
            visit("https://www.youtube.com/@fixture", "Fixture Studio - YouTube"),
            visit("https://www.youtube.com/@fixture/videos", "Fixture Studio - YouTube"),
            visit("https://www.google.com/search?q=Grow+orchids&secret=raw-query-marker", "Fixture search"),
            visit("https://duckduckgo.com/?q=grow%20orchids", "Fixture search"),
            visit("https://www.allrecipes.com/a", "First recipe"),
            visit("https://www.allrecipes.com/b", "Second recipe"),
            visit("https://www.bbc.com/a", "First news story"),
            visit("https://www.bbc.com/b", "Second news story", now - MemorySignals.weekMillis - 1),
        )
        val chosen = setOf(MemoryCategory.MUSIC, MemoryCategory.FOOD, MemoryCategory.LEARNING, MemoryCategory.NEWS)
        assertEquals(listOf("Often listen to Fixture Artist", "Often visit Allrecipes", "Repeatedly search for grow orchids"),
            MemorySignals.analyze(rows, chosen, now).map(BrowsingMemory::text))
        assertEquals(listOf("Often watch Fixture Studio"),
            MemorySignals.analyze(rows, setOf(MemoryCategory.HOBBIES), now).map(BrowsingMemory::text))
        assertTrue(MemorySignals.analyze(rows, emptySet(), now).isEmpty())
    }

    @Test fun onlyAnOwnerKeptSummaryCanReachTheUploadBoundary() {
        val first = visit("https://www.google.com/search?q=Grow+orchids&token=raw-a", "Raw fixture title A")
        val second = visit("https://www.google.com/search?q=Grow+orchids&token=raw-b", "Raw fixture title B")
        val rows = listOf(first, second)
        val proposals = MemorySignals.analyze(rows, setOf(MemoryCategory.LEARNING), now)
        val memoryFile = InMemoryFile()
        val inbox = MemoryInbox(memoryFile)
        val uploads = mutableListOf<BrowsingMemory>()
        val sink = KeptMemorySink { uploads.add(it) }

        inbox.propose(proposals)
        assertTrue(inbox.state().pending.isEmpty())
        inbox.choose(setOf(MemoryCategory.LEARNING))
        inbox.propose(proposals)
        val proposal = inbox.state().pending.single()
        assertTrue(uploads.isEmpty())
        assertFalse(inbox.keep(proposal.id, proposal.text, KeptMemorySink { false }))
        assertEquals(listOf(proposal), inbox.state().pending)
        assertTrue(inbox.keep(proposal.id, "I am learning to grow orchids", sink))
        assertFalse(inbox.keep(proposal.id, proposal.text, sink))
        assertEquals(listOf(BrowsingMemory(proposal.id, MemoryCategory.LEARNING, "I am learning to grow orchids")), uploads)
        assertTrue(rows.none { it.address in uploads.toString() || it.id in uploads.toString() || it.title in uploads.toString() })
        assertFalse(uploads.toString().contains("raw-a") || uploads.toString().contains(now.toString()))
        inbox.propose(proposals)
        assertTrue(inbox.state().pending.isEmpty())
    }

    @Test fun videoTitlesAndMusicChannelsWorkAcrossUrlVariants() {
        val rows = listOf(
            visit("https://www.youtube.com/watch?v=clip", "Fixture Woodworking - YouTube"),
            visit("HTTPS://YOUTU.BE/clip", "Fixture Woodworking - YouTube"),
            visit("https://music.youtube.com/channel/fixture", "Fixture Studio - YouTube Music"),
            visit("https://www.youtube.com/user/fixture", "Fixture Studio - Topic - YouTube"),
        )
        assertEquals(
            listOf(MemoryCategory.MUSIC to "Often listen to Fixture Studio", MemoryCategory.HOBBIES to "Rewatch Fixture Woodworking"),
            MemorySignals.analyze(rows, setOf(MemoryCategory.MUSIC, MemoryCategory.HOBBIES), now)
                .map { it.category to it.text },
        )
    }

    @Test fun rejectingAndDisablingCategoriesOnlyChangeLocalState() {
        val rows = listOf(visit("https://www.allrecipes.com/a", "A"), visit("https://www.allrecipes.com/b", "B"))
        val proposal = MemorySignals.analyze(rows, setOf(MemoryCategory.FOOD), now).single()
        val inbox = MemoryInbox(InMemoryFile())
        inbox.choose(setOf(MemoryCategory.FOOD))
        inbox.propose(listOf(proposal))
        inbox.choose(emptySet())
        assertTrue(inbox.state().pending.isEmpty())
        inbox.choose(setOf(MemoryCategory.FOOD))
        inbox.propose(listOf(proposal))
        inbox.reject(proposal.id)
        inbox.propose(listOf(proposal))
        assertTrue(inbox.state().pending.isEmpty())
        assertTrue(inbox.state().kept.isEmpty())
    }

    @Test fun differentVideosWithTheSameTitleAreNotARewatch() {
        val title = "Fixture Woodworking - YouTube"
        val first = visit("https://www.youtube.com/watch?v=clip-one", title)
        val second = visit("https://youtu.be/clip-two", title)
        val categories = setOf(MemoryCategory.HOBBIES)
        assertTrue(MemorySignals.analyze(listOf(first, second), categories, now).isEmpty())
        val repeated = visit("https://m.youtube.com/shorts/clip-one?feature=share", title)
        assertEquals(listOf("Rewatch Fixture Woodworking"),
            MemorySignals.analyze(listOf(first, second, repeated), categories, now).map { it.text })
        assertTrue(MemorySignals.analyze(listOf(
            visit("https://youtube.com/watch", title), visit("https://youtube.com/watch", title)), categories, now).isEmpty())
        assertTrue(MemorySignals.analyze(listOf(
            visit("https://youtube.com/watch?v=clip-one&v=clip-two", title), first), categories, now).isEmpty())
    }

    private fun visit(address: String, title: String, whenMillis: Long = now) =
        HistoryEntry("row-${address.hashCode()}", address, title, whenMillis)

    private class InMemoryFile : MemoryStateFile {
        var snapshot = MemoryInboxState()
        override fun read() = snapshot
        override fun write(state: MemoryInboxState) { snapshot = state }
    }
}
