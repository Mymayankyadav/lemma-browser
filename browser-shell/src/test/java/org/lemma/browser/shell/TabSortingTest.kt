// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TabSortingTest {
    private fun tab(id: String, title: String = "", address: String = "https://$id.example/page", touched: Long = 0) =
        ManualTab(id, address, title, touched)

    @Test fun tenPagesSuggestThreeGroupsAndLeaveTheirStateUnchanged() {
        val tabs = listOf(
            tab("a", "Kettles", "https://shop.example/a"),
            tab("b", "Teapots", "https://shop.example/b"),
            tab("c", "Overview"), tab("d", "Article"),
            tab("e", "Topology introduction"), tab("f", "Topology exercises"), tab("g", "Topology diagrams"),
            tab("h", "Weather"), tab("i", "Timetable"), tab("j", "Dictionary"),
        )
        val before = tabs.map { it.copy() }
        val result = TabSorting.suggest(tabs, false, openerByTab = mapOf("d" to "c"))
        assertEquals(tabs.map { it.id }, result.examinedIds)
        assertEquals(listOf(listOf("a", "b"), listOf("c", "d"), listOf("e", "f", "g")), result.groups.map { it.ids })
        assertEquals(before, tabs)
        assertTrue(tabs.all { it.groupId == null })
        assertTrue(result.duplicates.isEmpty())
    }

    @Test fun privateAndExistingGroupsAreExcludedAlongWithTaskAndPutAwayIds() {
        val tabs = listOf(
            tab("a", address = "https://same.example/a"), tab("b", address = "https://same.example/b"),
            tab("grouped", address = "https://same.example/a").copy(groupId = "owner-group"),
            tab("task", address = "https://same.example/a"), tab("away", address = "https://same.example/a"),
        )
        assertEquals(TabSortingSuggestion(), TabSorting.suggest(tabs, true))
        val result = TabSorting.suggest(tabs, false, setOf("task", "away"))
        assertEquals(listOf("a", "b"), result.examinedIds)
        assertEquals(listOf(listOf("a", "b")), result.groups.map { it.ids })
        assertTrue(result.duplicates.isEmpty())
        assertEquals("owner-group", tabs[2].groupId)
    }

    @Test fun sharedWordUsesDistinctTitlesAndTheExactFortyPercentBoundary() {
        val titles = listOf("Orbital Orbital diagrams", "ORBITAL mechanics", "Algebra", "Biology", "Geometry")
        val tabs = titles.mapIndexed { index, title -> tab("p$index", title) }
        assertEquals(listOf(listOf("p0", "p1")), TabSorting.suggest(tabs, false).groups.map { it.ids })
        assertTrue(TabSorting.suggest(tabs.dropLast(1), false).groups.isEmpty())
        val short = tabs.map { it.copy(title = it.title.replace("Orbital", "Sky").replace("ORBITAL", "SKY")) }
        assertTrue(TabSorting.suggest(short, false).groups.isEmpty())
        val numbers = tabs.map { it.copy(title = it.title.replace("Orbital", "731904").replace("ORBITAL", "731904")) }
        assertTrue(TabSorting.suggest(numbers, false).groups.isEmpty())
    }

    @Test fun openerRelationshipsAreTransitiveAndNeverPullInAnExcludedParent() {
        val tabs = listOf(tab("a"), tab("b"), tab("c"), tab("d"), tab("outside").copy(groupId = "existing"))
        val result = TabSorting.suggest(tabs, false, openerByTab = mapOf("b" to "a", "c" to "b", "d" to "outside"))
        assertEquals(listOf(listOf("a", "b", "c")), result.groups.map { it.ids })
        assertEquals(listOf("a", "b", "c", "d"), result.examinedIds)
    }

    @Test fun sitePairsAreStableAndOnlySixGroupsAreOffered() {
        val tabs = (0 until 7).flatMap { group ->
            listOf(tab("${group}a", address = "https://site$group.example/a"), tab("${group}b", address = "https://SITE$group.example/b"))
        }
        val result = TabSorting.suggest(tabs, false)
        assertEquals(14, result.examinedIds.size)
        assertEquals((0 until 6).map { listOf("${it}a", "${it}b") }, result.groups.map { it.ids })
        assertEquals(result, TabSorting.suggest(tabs, false))
    }

    @Test fun duplicateIgnoresOnlyFragmentAndKeepsTheNewestUse() {
        val tabs = listOf(
            tab("old", address = "https://page.example/read?q=1#top", touched = 3),
            tab("new", address = "https://page.example/read?q=1#bottom", touched = 9),
            tab("query", address = "https://page.example/read?q=2", touched = 15),
            tab("scheme", address = "http://page.example/read?q=1", touched = 20),
            tab("spelling", address = "https://PAGE.example/read?q=1", touched = 30),
        )
        val result = TabSorting.suggest(tabs, false, selectedId = "old")
        assertEquals(listOf(TabSortingDuplicate("new", listOf("old"))), result.duplicates)
        assertEquals(5, tabs.size)
    }

    @Test fun duplicateTiesKeepTheSelectedPageThenTheFirstPage() {
        val tabs = listOf("a", "b", "c").map { tab(it, address = "https://same.example/", touched = 10) }
        assertEquals(listOf(TabSortingDuplicate("b", listOf("a", "c"))), TabSorting.suggest(tabs, false, selectedId = "b").duplicates)
        assertEquals(listOf(TabSortingDuplicate("a", listOf("b", "c"))), TabSorting.suggest(tabs, false).duplicates)
    }

    @Test fun nativeHomesAndUnloadedPagesAreNotDuplicateWebPages() {
        val tabs = listOf(
            tab("a", address = NATIVE_NEW_TAB_ADDRESS), tab("b", address = NATIVE_NEW_TAB_ADDRESS),
            tab("c", address = "about:blank"), tab("d", address = "about:blank"),
            tab("e").copy(address = null), tab("f").copy(address = null),
        )
        val result = TabSorting.suggest(tabs, false)
        assertEquals(6, result.examinedIds.size)
        assertTrue(result.groups.isEmpty())
        assertTrue(result.duplicates.isEmpty())
    }

    @Test fun namesComeFromLongestPhraseMostSharedWordAndCommonSiteInThatOrder() {
        val tabs = listOf(
            tab("a", "Covering spaces and algebra", "https://math.example/a"),
            tab("b", "Covering spaces through algebra", "https://math.example/b"),
            tab("c", "Algebra for curves", "https://math.example/c"),
        )
        assertEquals(listOf("Covering spaces", "algebra", "math.example"), TabSorting.names(tabs))
    }

    @Test fun namesUseAContiguousRunAndCountEachTitleOnlyOnce() {
        val tabs = listOf(
            tab("a", "Alpha gamma delta repeat repeat repeat"),
            tab("b", "Alpha gamma delta other"),
            tab("c", "Other result"), tab("d", "Other answer"),
        )
        assertEquals(listOf("Alpha gamma delta", "other"), TabSorting.names(tabs))
    }

    @Test fun equivalentNamesAppearOnceAndNoSharedNameLeavesAnEmptyProposal() {
        assertEquals(listOf("Étoile"), TabSorting.names(listOf(tab("a", "Étoile"), tab("b", "étoile"))))
        assertTrue(TabSorting.names(listOf(tab("a", "Kettles"), tab("b", "Diagrams"))).isEmpty())
        assertTrue(TabSorting.names(emptyList()).isEmpty())
        assertEquals(listOf("same.example"), TabSorting.names(listOf(tab("a", address = "https://same.example/a"), tab("b", address = "https://same.example/b"))))
    }

    @Test fun aMissingSiteNeverMakesACommonSiteName() {
        assertTrue(TabSorting.names(listOf(tab("a", "Kettles"), tab("b", "Diagrams").copy(address = null))).isEmpty())
        assertTrue(TabSorting.names(listOf(tab("a", address = NATIVE_NEW_TAB_ADDRESS))).isEmpty())
    }
}
