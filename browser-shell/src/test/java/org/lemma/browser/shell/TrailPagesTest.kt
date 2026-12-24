// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.chrome.NavigationState
import org.lemma.browser.shell.omnibox.BrowserSearchEngine

class TrailPagesTest {
    private val now = 1_785_690_000L
    private val initial = ManualTab("active", "https://reading.invalid/current", "Current", now)
    private val before = TabSnapshot(41, listOf(initial), initial.id)
    private val five = (1..5).map {
        NavigationState.Entry(it, "https://reading.invalid/article/$it", "Textile history $it")
    }
    private val proposal get() = checkNotNull(TrailPages.prepare(five.asReversed(), false))

    @Test fun allFiveBackEntriesBecomeLazyPagesInVisitOrderWithoutTheSearchOrCurrentPage() {
        val navigation = NavigationState().apply {
            hasNativeHome = true
            currentIndex = 6
            entries = listOf(NavigationState.Entry(0, "https://www.google.com/search?q=thread", "Search")) +
                five + listOf(NavigationState.Entry(6, checkNotNull(initial.address), "Current"),
                    NavigationState.Entry(7, "https://reading.invalid/future", "After Forward"))
        }
        val trail = checkNotNull(TrailPages.prepare(navigation.list(true, "New page"), false))
        assertEquals(5, trail.size)
        assertEquals("Textile history", trail.nameSuggestion)
        var index = 0
        val after = checkNotNull(trail.append(before, checkNotNull(trail.nameSuggestion), TabGroupColour.BLUE, now) {
            "made-" + (++index)
        })
        assertEquals(listOf(initial), before.tabs)
        assertTrue(before.groups.isEmpty())
        assertEquals(before.revision, after.revision)
        assertSame(initial, after.tabs.first())
        assertEquals(before.selected, after.selected)
        assertEquals(before.recentlyClosed, after.recentlyClosed)
        val group = after.groups.single()
        assertTrue(group.fromTrail)
        assertEquals(now, group.madeAt)
        assertEquals(five.map { it.address }, after.tabs.drop(1).map { it.address })
        assertEquals(five.map { it.title }, after.tabs.drop(1).map { it.title })
        assertTrue(after.tabs.drop(1).all { it.groupId == group.id && it.lastTouchedAt == now })
        assertEquals(6, after.tabs.map { it.id }.distinct().size)
    }

    @Test fun everySupportedEngineIsExcludedEvenAfterThePreferredEngineChanges() {
        val custom = "https://search.invalid/find/%s"
        val entries = BrowserSearchEngine.entries.mapIndexed { i, engine ->
            NavigationState.Entry(i, checkNotNull(engine.searchAddress("red thread", custom)), "Search")
        }
        assertNull(TrailPages.prepare(entries, false, custom))
        val normal = NavigationState.Entry(9, "https://reading.invalid/article?q=thread", "An article")
        assertEquals(1, TrailPages.prepare(entries + normal, false, custom)?.size)
    }

    @Test fun repeatedVisitsStaySeparateWhileNativeAndUnsafeAddressesStayOut() {
        val ignored = listOf(NATIVE_NEW_TAB_ADDRESS, "", "about:blank", "file:///tmp/page",
            "https://person@reading.invalid/", "javascript:void(0)", "content://fixture/page")
        val entries = ignored.mapIndexed { i, item -> NavigationState.Entry(i, item, "Rejected") }
        assertNull(TrailPages.prepare(entries, false))
        val one = five.first()
        val again = one.copy(index = 9, title = "Later")
        val pages = checkNotNull(TrailPages.prepare(listOf(again) + entries + one, false))
        var number = 0
        val next = checkNotNull(pages.append(before, "History", TabGroupColour.BLUE, now) { (++number).toString() })
        assertEquals(listOf(one.title, again.title), next.tabs.drop(1).map { it.title })
        assertEquals(listOf(one.address, one.address), next.tabs.drop(1).map { it.address })
    }

    @Test fun anExistingNameReusesItsGroupAndPreservesItsOriginalOriginAndColour() {
        val existing = TabGroup("old", "Textile History", TabGroupColour.TEAL, madeAt = now - 30)
        var serial = 0
        val result = checkNotNull(proposal.append(before.copy(groups = listOf(existing)), " textile history ",
            TabGroupColour.PINK, now) { "tab-" + (++serial) })
        assertSame(existing, result.groups.single())
        assertFalse(result.groups.single().fromTrail)
        assertTrue(result.tabs.drop(1).all { it.groupId == existing.id })
        assertEquals(5, serial)
    }

    @Test fun privateNavigationAndOverflowNeverCreateEvenPartOfAGroup() {
        assertNull(TrailPages.prepare(five, true))
        assertNull(TrailPages.prepare(emptyList(), false))
        val crowded = before.copy(tabs = List(MAX_TABS - 4) { initial.copy(id = "page-$it") })
        assertNull(proposal.append(crowded, "Group", TabGroupColour.BLUE, now) { error("Full") })
        assertNull(proposal.append(before, " ", TabGroupColour.BLUE, now) { error("No name") })
        assertNull(proposal.append(before, "Name", TabGroupColour.BLUE, now) { initial.id })
        assertNull(proposal.append(before, "Name", TabGroupColour.BLUE, now) { "repeated" })
        assertEquals(listOf(initial), before.tabs)
    }

    @Test fun appNameIsCopiedOnceForThatTabAndNeverIntoAnotherTabOrPrivateWindow() {
        val context = TrailOpener()
        val label = StringBuilder("Mail")
        context.pending = label
        label.append(" extra")
        context.consume(initial.id, false, now)
        assertNull(context.pending)
        val source = checkNotNull(context.source(initial.id, false))
        assertEquals("Mail", source.label)
        assertEquals(now, source.openedAt)
        assertNull(context.source(initial.id, true))
        context.consume("other", false, now + 1)
        assertNull(context.source("other", false))
        context.prune(setOf("other"))
        assertNull(context.source(initial.id, false))
        assertNull(TrailOpener().source(initial.id, false))
    }

    @Test fun cancelledPrivateAndInvalidOpenerLabelsAreConsumedWithoutLeavingAPendingSource() {
        val context = TrailOpener()
        context.pending = "Camera"
        context.consume(null, false, now)
        assertNull(context.pending)
        context.pending = "Camera"
        context.consume(initial.id, true, now)
        assertNull(context.source(initial.id, false))
        assertNull(context.pending)
        for (label in listOf("", "https://fixture.invalid", "bad\nlabel", "bad\u202elabel", "x".repeat(121))) {
            context.pending = label
            context.consume(initial.id, false, now)
            assertNull(context.source(initial.id, false))
            assertNull(context.pending)
        }
    }

    @Test fun onlyLivePersonalSourcesSurviveAndClosureDropsThem() {
        val context = TrailOpener()
        context.pending = "Mail"
        context.consume("first", false, now)
        context.pending = "Messages"
        context.consume("second", false, now + 10)
        context.prune(setOf("first"))
        assertNull(context.source("second", false))
        assertNull(context.source("first", true))
        assertEquals("Mail", context.source("first", false)?.label)
        context.pending = "Photos"
        context.clear()
        assertNull(context.pending)
        assertNull(context.source("first", false))
        context.pending = "Camera"
        context.consume("first", false, now + 20)
        assertEquals("Camera", context.source("first", false)?.label)
    }

    @Test fun controllerKeepsTheWholeTrailOnceOnlyWithPersonalLookAndUndoesTheExactWrite() {
        var writes = 0
        val tabs = ManualTabs(before, retainLastTab = true, save = { _, _ -> writes++ }, now = { now })
        assertNull(tabs.keepTrail(proposal, "Reading", TabGroupColour.BLUE))
        assertEquals(0, writes)
        tabs.lineLook = { true }
        val edit = checkNotNull(tabs.keepTrail(proposal, "Reading", TabGroupColour.BLUE))
        assertEquals(1, writes)
        assertEquals(initial.id, tabs.snapshot.selected)
        assertEquals(five.map { it.address }, tabs.snapshot.tabs.drop(1).map { it.address })
        assertTrue(tabs.undoGrouping(edit))
        assertEquals(before.tabs, tabs.snapshot.tabs)
        assertEquals(2, writes)
        assertFalse(tabs.undoGrouping(edit))
        val privateTray = ManualTabs(retainLastTab = false).apply { lineLook = { true } }
        assertNull(privateTray.keepTrail(proposal, "Private", TabGroupColour.BLUE))
    }
}
