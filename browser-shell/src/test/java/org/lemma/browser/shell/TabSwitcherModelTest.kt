// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TabSwitcherModelTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun hostGroupSupportsClaudeBadgeAndAllEightColours() {
        val model = ManualTabs(retainLastTab = true)
        val group = model.tabGroups.create("Claude · Compare records", TabGroupColour.PURPLE, "claude")
        assertEquals(group, model.snapshot.groups.single())
        assertEquals("claude", group.badge)
        assertEquals("Claude · Compare records", group.name)
        assertTrue(group.collapsed)
        assertEquals(8, TabGroupColour.entries.size)
        TabGroupColour.entries.forEach { colour ->
            model.changeGroupColour(group.id, colour)
            assertEquals(colour, model.snapshot.groups.single().colour)
        }
        model.renameGroup(group.id, "Comparison")
        model.setGroupCollapsed(group.id, false)
        assertEquals(group.copy(name = "Comparison", colour = TabGroupColour.GREY, collapsed = false),
            model.snapshot.groups.single())
    }

    @Test fun dragGroupsOnlyAfterFiveHundredContinuousMillisecondsOverOneCard() {
        val model = threeTabs()
        val dwell = TabDragDwell()
        fun hover(target: String?, time: Long) {
            if (dwell.hover(target, time)) model.groupTogether("1", checkNotNull(target), "Fixture group")
        }
        hover("2", 1_000)
        hover("2", 1_499)
        assertTrue(model.snapshot.groups.isEmpty())
        hover("3", 1_500)
        hover(null, 1_800)
        hover("3", 2_000)
        hover("3", 2_499)
        assertTrue(model.snapshot.groups.isEmpty())
        hover("3", 2_500)
        val group = model.snapshot.groups.single()
        assertEquals(listOf("1", "3"), model.snapshot.tabs.filter { it.groupId == group.id }.map(ManualTab::id))
        assertFalse(dwell.hover("3", 3_000))
    }

    @Test fun ungroupKeepsTabsOpenInTheirExistingOrder() {
        val model = threeTabs()
        model.remember("1", ARTICLE)
        val before = model.snapshot
        val group = model.createGroup("Work", TabGroupColour.GREEN, listOf("1", "3"))
        assertEquals(listOf(group.id, null, group.id), model.snapshot.tabs.map(ManualTab::groupId))
        model.ungroup(group.id)
        assertEquals(before.tabs, model.snapshot.tabs)
        assertEquals(before.selected, model.snapshot.selected)
        assertTrue(model.snapshot.groups.isEmpty())
    }

    @Test fun reorderedTabsKeepTheirIdsAndSelectionWhenReloaded() {
        val file = File(folder.root, "tabs")
        val store = PersonalTabStore(file, START)
        val model = ManualTabs(retainLastTab = true, save = store::save)
        model.initialize()
        repeat(3) { model.open() }
        val original = model.snapshot.tabs.map(ManualTab::id)
        model.reorder(original.last(), original.first())
        model.reorder(original[1], original[2])
        val restored = ManualTabs(restored = PersonalTabStore(file, START).load(), retainLastTab = true)
        assertEquals(listOf(original[3], original[0], original[2], original[1]), restored.snapshot.tabs.map(ManualTab::id))
        assertEquals(original.last(), restored.snapshot.selected)
    }

    @Test fun inactiveCutoffHonoursEachPreferenceAndKeepsPinnedFirstAndActive() {
        var clock = 40 * DAY_MILLIS
        val ages = listOf(31, 30, 21, 14, 7, 6)
        val tabs = ages.map { age -> ManualTab("age-$age", lastTouchedAt = clock - age * DAY_MILLIS) }
        val model = ManualTabs(restored = TabSnapshot(1, tabs, tabs.last().id), retainLastTab = true, now = { clock })
        model.pin("age-30", true)
        model.reorder("age-6", "age-30")
        assertEquals("age-30", model.snapshot.tabs.first().id)
        for (days in listOf(7, 14, 21, 30)) {
            assertEquals(ages.filter { it >= days && it != 30 }.toSet(), model.inactiveTabs(days)
                .map { it.id.removePrefix("age-").toInt() }.toSet())
        }
        assertTrue(model.inactiveTabs(0).isEmpty())
        clock += DAY_MILLIS
        model.select("age-31")
        assertFalse(model.inactiveTabs(7).any { it.id == "age-31" })
        assertEquals(tabs.size, model.snapshot.tabs.size)
    }

    @Test fun shortDropOutOfExpandedGroupChangesVisibleOrderAndSurvivesRestart() {
        var persisted: TabSnapshot? = null
        val persistence = object : PersonalTabStore.Persistence {
            override fun load() = persisted
            override fun save(previous: TabSnapshot, next: TabSnapshot) {
                assertEquals(persisted?.revision ?: 0L, previous.revision)
                persisted = next
            }
            override fun close() = Unit
        }
        val file = File(folder.root, "reordered-group")
        val store = PersonalTabStore(file, START, persistence)
        val model = ManualTabs(retainLastTab = true, save = store::save)
        model.initialize()
        repeat(2) { model.open() }
        val (first, member, outside) = model.snapshot.tabs.map(ManualTab::id)
        val group = model.createGroup("Reading", TabGroupColour.BLUE, listOf(first, member))
        model.setGroupCollapsed(group.id, false)
        model.reorder(member, outside)
        val restarted = ManualTabs(restored = PersonalTabStore(file, START, persistence).load(), retainLastTab = true)
        for (snapshot in listOf(model.snapshot, restarted.snapshot)) {
            assertEquals(listOf(first, outside, member), groupedTabOrder(snapshot.tabs).map(ManualTab::id))
            assertNull(snapshot.tabs.single { it.id == member }.groupId)
            assertEquals(group.id, snapshot.tabs.single { it.id == first }.groupId)
            assertEquals(outside, snapshot.selected)
        }
    }

    @Test fun shortDropsUseRenderedGroupBoundariesAndNeverJoinTheTargetGroup() {
        val tabs = listOf("source", "b1", "between", "b2").map(::ManualTab)
        val model = ManualTabs(restored = TabSnapshot(1, tabs, "source"), retainLastTab = true)
        val group = model.createGroup("B", TabGroupColour.GREEN, listOf("b1", "b2"))
        model.reorder("source", "b1")
        assertEquals(listOf("b1", "b2", "source", "between"), model.snapshot.tabs.map(ManualTab::id))
        assertNull(model.snapshot.tabs.single { it.id == "source" }.groupId)
        model.reorder("source", "b2")
        assertEquals(listOf("source", "b1", "b2", "between"), model.snapshot.tabs.map(ManualTab::id))
        model.reorder("b2", "b1")
        assertEquals(listOf("source", "b2", "b1", "between"), model.snapshot.tabs.map(ManualTab::id))
        assertEquals(listOf("b2", "b1"), model.snapshot.tabs.filter { it.groupId == group.id }.map(ManualTab::id))
    }

    @Test fun separatedMembersUseVisualDirectionAndInactiveMembersCannotAnchorADrop() {
        val model = threeTabs()
        model.createGroup("A", TabGroupColour.PINK, listOf("1", "3"))
        assertEquals(listOf("1", "3", "2"), groupedTabOrder(model.snapshot.tabs).map(ManualTab::id))
        model.reorder("3", "2")
        assertEquals(listOf("1", "2", "3"), model.snapshot.tabs.map(ManualTab::id))
        assertNull(model.snapshot.tabs.last().groupId)

        val withInactive = threeTabs()
        val group = withInactive.createGroup("A", TabGroupColour.PINK, listOf("1", "3"))
        withInactive.reorder("3", "2", groupMembers = setOf("2", "3"))
        assertEquals(listOf("1", "3", "2"), withInactive.snapshot.tabs.map(ManualTab::id))
        assertNull(withInactive.snapshot.tabs.single { it.id == "3" }.groupId)
        assertEquals(group.id, withInactive.snapshot.tabs.single { it.id == "1" }.groupId)
    }

    @Test fun flatSearchOrDisabledGroupsReorderWithoutChangingStoredMembership() {
        val model = threeTabs()
        val group = model.createGroup("A", TabGroupColour.ORANGE, listOf("1", "2"))
        model.reorder("2", "3", grouped = false)
        assertEquals(listOf("1", "3", "2"), model.snapshot.tabs.map(ManualTab::id))
        assertEquals(group.id, model.snapshot.tabs.last().groupId)
    }

    @Test fun searchMatchesTitleAndHostCaseInsensitively() {
        val model = threeTabs()
        model.remember("1", ARTICLE)
        model.rememberTitle("1", "Training Manual")
        model.remember("2", "https://records.example.invalid/secret-path")
        model.rememberTitle("3", "Meeting agenda")
        assertEquals(listOf("1"), model.search(" training ").map(ManualTab::id))
        assertEquals(listOf("2"), model.search("RECORDS.EXAMPLE").map(ManualTab::id))
        assertTrue(model.search("secret-path").isEmpty())
        assertEquals(model.snapshot.tabs, model.search(""))
    }

    @Test fun closeAllAtCapacityAndUndoRestoreSelectionGroupsAndTabMetadata() {
        val model = ManualTabs(retainLastTab = true, now = { DAY_MILLIS }, startPage = START)
        repeat(MAX_TABS - 1) { model.open() }
        val ids = model.snapshot.tabs.map(ManualTab::id)
        model.remember(ids.first(), ARTICLE)
        model.rememberTitle(ids.first(), "Article")
        model.pin(ids.first(), true)
        val group = model.createGroup("Reading", TabGroupColour.BLUE, ids.takeLast(3), "claude")
        model.setGroupCollapsed(group.id, true)
        val before = model.snapshot
        val undo = checkNotNull(model.closeTabs(ids))
        val replacement = model.snapshot.tabs.single()
        assertFalse(replacement.id in ids)
        model.remember(replacement.id, START)
        model.rememberTitle(replacement.id, "Start page")
        assertEquals(MAX_TABS, model.snapshot.recentlyClosed.size)
        assertTrue(model.restore(undo))
        assertEquals(before.copy(revision = model.snapshot.revision), model.snapshot)
        assertFalse(model.restore(undo))
    }

    @Test fun reopeningClosedGroupAfterProcessRestartRestoresItsMembersAndBadge() {
        val model = threeTabs()
        val group = model.createGroup("Reading", TabGroupColour.TEAL, listOf("1", "3"), "claude")
        model.setGroupCollapsed(group.id, true)
        val survivingGroup = model.createGroup("Reference", TabGroupColour.PURPLE, listOf("2"))
        val before = model.snapshot
        val closed = checkNotNull(model.closeGroup(group.id))
        assertTrue(closed.isGroup)
        assertEquals(listOf("2"), model.snapshot.tabs.map(ManualTab::id))
        assertEquals(listOf(survivingGroup), model.snapshot.groups)
        val restarted = ManualTabs(restored = model.snapshot, retainLastTab = true)
        assertTrue(restarted.restore(restarted.snapshot.recentlyClosed.single()))
        assertEquals(before.copy(revision = restarted.snapshot.revision), restarted.snapshot)
    }

    @Test fun recentContainsOnlyTheNewestTwentyFivePersonalTabOrGroupEntries() {
        val model = ManualTabs(retainLastTab = true)
        val closed = List(27) { index ->
            val id = checkNotNull(model.snapshot.selected)
            if (index % 2 == 0) {
                val group = model.createGroup("Group $index", TabGroupColour.ORANGE, listOf(id))
                checkNotNull(model.closeGroup(group.id))
            } else {
                checkNotNull(model.close(id))
            }
        }
        assertEquals(closed.takeLast(MAX_RECENTLY_CLOSED).reversed(), model.snapshot.recentlyClosed)
        assertFalse(model.restore(closed.first()))
        val latest = model.snapshot.recentlyClosed.first()
        assertTrue(model.restore(latest))
        assertFalse(latest in model.snapshot.recentlyClosed)
    }

    @Test fun privateCloseIsMemoryOnlyAndMoveOutDoesNotPopulateRecentlyClosed() {
        var privateSaves = 0
        val private = ManualTabs(retainLastTab = false, save = { _, _ -> privateSaves++ })
        private.initialize()
        val id = checkNotNull(private.snapshot.selected)
        private.remember(id, ARTICLE)
        val undo = checkNotNull(private.close(id))
        assertTrue(private.snapshot.tabs.isEmpty())
        assertTrue(private.snapshot.recentlyClosed.isEmpty())
        val personal = threeTabs()
        assertFalse(personal.restore(undo))
        assertTrue(private.restore(undo))
        assertEquals(ARTICLE, private.snapshot.tabs.single().address)
        assertEquals(0, privateSaves)
        personal.removeForPrivate(listOf("1", "3"))
        assertEquals(listOf("2"), personal.snapshot.tabs.map(ManualTab::id))
        assertTrue(personal.snapshot.recentlyClosed.isEmpty())
    }

    @Test fun partialMoveReportsOnlyAcceptedInputIndices() {
        val private = ManualTabs(retainLastTab = false)
        repeat(MAX_TABS - 2) { private.open() }
        val accepted = private.openAddresses(listOf(ARTICLE, START))
        assertEquals(setOf(0), accepted)
        assertEquals(MAX_TABS, private.snapshot.tabs.size)
        assertEquals(ARTICLE, private.snapshot.tabs.last().address)
        assertNull(private.snapshot.tabs.first().address)
    }

    @Test fun moveKeepsThePendingCloseUndoAndRestoresOnlyTheClosedTabs() {
        val model = ManualTabs(retainLastTab = true)
        repeat(3) { model.open() }
        val ids = model.snapshot.tabs.map(ManualTab::id)
        val undo = checkNotNull(model.closeTabs(ids.take(2)))
        model.removeForPrivate(listOf(ids[3]))
        assertTrue(model.restore(undo))
        assertEquals(ids.take(3), model.snapshot.tabs.map(ManualTab::id))
        assertTrue(model.snapshot.recentlyClosed.isEmpty())
    }

    @Test fun allTimeDeletionClearsRecentGroupsAndTheBatchUndoAcrossRestart() {
        var saved: TabSnapshot? = null
        val model = ManualTabs(retainLastTab = true, save = { _, next -> saved = next })
        repeat(4) { model.open() }
        val ids = model.snapshot.tabs.map(ManualTab::id)
        val group = model.createGroup("Closed group", TabGroupColour.GREEN, ids.take(2))
        val closedGroup = checkNotNull(model.closeGroup(group.id))
        val batchUndo = checkNotNull(model.closeTabs(ids.drop(2).take(2)))
        val oldRecent = model.snapshot.recentlyClosed
        assertEquals(3, oldRecent.size)

        model.clearBrowsingData(listOf(ids.last()), allTime = true)

        assertTrue(model.snapshot.recentlyClosed.isEmpty())
        assertTrue(model.snapshot.groups.isEmpty())
        assertEquals(1, model.snapshot.tabs.size)
        assertFalse(model.snapshot.tabs.single().id in ids)
        assertFalse(model.restore(batchUndo))
        assertFalse(model.restore(closedGroup))
        oldRecent.forEach { assertFalse(model.restore(it)) }
        val restarted = ManualTabs(restored = checkNotNull(saved), retainLastTab = true)
        assertTrue(restarted.snapshot.recentlyClosed.isEmpty())
        oldRecent.forEach { assertFalse(restarted.restore(it)) }
    }

    @Test fun allTimeDeletionClearsRecentEvenWithoutMatchingOpenTabs() {
        val model = threeTabs()
        val closed = checkNotNull(model.close("1"))
        val open = model.snapshot.tabs
        model.clearBrowsingData(emptyList(), allTime = true)
        assertEquals(open, model.snapshot.tabs)
        assertTrue(model.snapshot.recentlyClosed.isEmpty())
        assertFalse(model.restore(closed))
    }

    @Test fun rangedDeletionPreservesEarlierRecentTabs() {
        val model = threeTabs()
        val closed = checkNotNull(model.close("1"))
        model.clearBrowsingData(listOf("3"), allTime = false)
        assertEquals(listOf("2"), model.snapshot.tabs.map(ManualTab::id))
        assertEquals(listOf(closed), model.snapshot.recentlyClosed)
        assertTrue(model.restore(closed))
    }

    @Test fun failedAllTimeSaveKeepsThePreviousSnapshotAndUndo() {
        var fail = false
        val model = ManualTabs(retainLastTab = true, save = { _, _ ->
            if (fail) throw java.io.IOException("Synthetic persistence failure")
        })
        val closed = checkNotNull(model.close(checkNotNull(model.snapshot.selected)))
        val before = model.snapshot
        fail = true
        org.junit.Assert.assertThrows(java.io.IOException::class.java) {
            model.clearBrowsingData(before.tabs.map(ManualTab::id), allTime = true)
        }
        assertEquals(before, model.snapshot)
        fail = false
        assertTrue(model.restore(closed))
    }

    @Test fun recentRestorePreservesAReplacementThatNavigatedBackToStart() {
        val model = ManualTabs(retainLastTab = true, startPage = START)
        val original = model.snapshot.tabs.single().id
        model.remember(original, ARTICLE)
        val closed = checkNotNull(model.close(original))
        val replacement = model.snapshot.tabs.single().id
        model.remember(replacement, START)
        model.touch(replacement)
        model.remember(replacement, "$ARTICLE?synthetic=secret#chapter")
        model.remember(replacement, START)
        assertTrue(model.restore(closed))
        assertEquals(setOf(original, replacement), model.snapshot.tabs.map(ManualTab::id).toSet())
        assertEquals(START, model.snapshot.tabs.single { it.id == replacement }.address)
    }

    @Test fun recentRestoreRetainsTheFullQueryOnlyInMemory() {
        val model = ManualTabs(retainLastTab = true)
        val id = model.snapshot.tabs.single().id
        val address = "$ARTICLE?synthetic=secret#chapter"
        model.remember(id, address)
        val entry = checkNotNull(model.close(id))
        assertEquals(address, entry.tabs.single().address)
        assertTrue(model.restore(entry))
        assertEquals(address, model.snapshot.tabs.single().address)
    }

    @Test fun groupProjectionIncludesPinsAndEmptyHostGroupsAndExcludesInactiveMembers() {
        val old = TabGroup("old", "Old", TabGroupColour.GREY)
        val mixed = TabGroup("mixed", "Mixed", TabGroupColour.BLUE)
        val empty = TabGroup("empty", "Claude", TabGroupColour.PURPLE, "claude")
        val pinned = TabGroup("pinned", "Pinned", TabGroupColour.GREEN)
        val activeTab = ManualTab("active", groupId = mixed.id)
        val pins = listOf(ManualTab("pin-mixed", groupId = mixed.id, pinned = true),
            ManualTab("pin-1", groupId = pinned.id, pinned = true), ManualTab("pin-2", groupId = pinned.id, pinned = true))
        val all = pins + listOf(activeTab, ManualTab("old-1", groupId = old.id), ManualTab("old-2", groupId = mixed.id))
        val projection = visibleTabGroups(listOf(old, mixed, empty, pinned), listOf(activeTab), all)
        assertEquals(setOf(mixed, empty, pinned), projection.keys)
        assertEquals(listOf(pins.first(), activeTab), projection[mixed])
        assertEquals(pins.drop(1), projection[pinned])
        assertTrue(projection.getValue(empty).isEmpty())
    }

    @Test fun fullGroupAfterRestartCanRestoreAfterClosingTheCurrentTab() {
        val model = ManualTabs(retainLastTab = true)
        repeat(MAX_TABS - 1) { model.open() }
        val ids = model.snapshot.tabs.map(ManualTab::id)
        val group = model.createGroup("All tabs", TabGroupColour.GREEN, ids)
        val closed = checkNotNull(model.closeGroup(group.id))
        val restarted = ManualTabs(restored = model.snapshot, retainLastTab = true)
        assertFalse(restarted.restore(closed))
        // The capacity notice asks to close existing tabs. The fresh start placeholder
        // produced by that close must not make the full group permanently unrestorable.
        restarted.close(checkNotNull(restarted.snapshot.selected))
        assertTrue(restarted.restore(closed))
        assertEquals(ids, restarted.snapshot.tabs.map(ManualTab::id))
        assertEquals(listOf(group), restarted.snapshot.groups)
    }

    @Test fun emptyHostGroupClosesAndUndoesWithoutChangingItsTabsOrBadge() {
        val model = threeTabs()
        val before = model.snapshot.tabs
        val group = model.tabGroups.create("Claude fixture", TabGroupColour.PURPLE, "claude")
        val closed = checkNotNull(model.closeGroup(group.id))
        assertTrue(model.snapshot.groups.isEmpty())
        assertEquals(before, model.snapshot.tabs)
        assertTrue(model.restore(closed))
        assertEquals(listOf(group), model.snapshot.groups)
        assertEquals(before, model.snapshot.tabs)
    }

    private fun threeTabs(): ManualTabs = ManualTabs(
        retainLastTab = true, newId = (1..3).map(Int::toString).iterator()::next,
    ).apply { repeat(2) { open() } }

    private companion object {
        const val START = "https://start.example.invalid/"
        const val ARTICLE = "https://study.example.invalid/article"
    }
}
