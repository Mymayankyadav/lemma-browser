// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history

import org.junit.Assert.assertEquals
import org.junit.Test

class HistoryVisitsTest {
    private val page = "https://example.invalid/search?q=orchids"
    private val rows = linkedMapOf<String, Pair<String, String>>()
    private var nextId = 0
    private val visits = HistoryVisits(
        { address, title -> (++nextId).toString().also { rows[it] = address to title } },
        { id, title -> rows.computeIfPresent(id) { _, row -> row.first to title } },
    )

    @Test fun eachSuccessfulLoadOfTheSameAddressCreatesOneVisit() {
        visits.onPageStart(page)
        visits.onLocation(page)
        visits.onLocation(page)
        visits.onTitle("First search")
        visits.onPageStop(true)
        visits.onLocation(page)
        visits.onPageStop(true)
        assertEquals(listOf(page to "First search"), rows.values.toList())

        visits.onPageStart(page)
        visits.onTitle("Previous document before the new location")
        visits.onLocation(page)
        visits.onPageStop(true)
        assertEquals(listOf(page to "First search", page to ""), rows.values.toList())
        visits.onTitle("Second search")
        assertEquals(listOf(page to "First search", page to "Second search"), rows.values.toList())

        rows.clear()
        visits.onPageStart(page)
        visits.onPageStop(true)
        assertEquals(listOf(page to ""), rows.values.toList())
    }

    @Test fun onlyTheFinalSuccessfulAddressIsRecorded() {
        val redirect = "https://example.invalid/redirect"
        visits.onPageStart(redirect)
        visits.onLocation(redirect)
        visits.onTitle("Redirect page")
        visits.onLocation(page)
        visits.onPageStop(true)

        val failed = "https://example.invalid/failed"
        visits.onPageStart(failed)
        visits.onLocation(failed)
        visits.onPageStop(false)
        visits.onLocation(failed)
        visits.onTitle("Error page")

        visits.onPageStart("about:blank")
        visits.onLocation("about:blank")
        visits.onPageStop(true)
        assertEquals(listOf(page to ""), rows.values.toList())
    }

    @Test fun sameDocumentLocationChangesKeepTheDocumentTitle() {
        visits.onPageStart(page)
        visits.onLocation(page)
        visits.onTitle("Search")
        visits.onPageStop(true)

        val fragment = "$page#results"
        visits.onLocation(fragment)
        visits.onLocation(fragment)
        assertEquals(listOf(page to "Search", fragment to "Search"), rows.values.toList())
        visits.onTitle("Results")
        assertEquals(listOf(page to "Search", fragment to "Results"), rows.values.toList())
        val route = "https://example.invalid/search?q=lilies"
        visits.onLocation(route)
        assertEquals(route to "Results", rows.values.last())
    }

    @Test fun failedAndNonWebDocumentsDoNotLendTheirTitleToLaterVisits() {
        visits.onPageStart(page)
        visits.onLocation(page)
        visits.onTitle("Search")
        visits.onPageStop(true)
        visits.onPageStart("https://example.invalid/failed")
        visits.onLocation("https://example.invalid/failed")
        visits.onPageStop(false)
        visits.onTitle("Error page")
        visits.onLocation("https://example.invalid/failed#fragment")
        assertEquals("", rows.values.last().second)
        visits.onPageStart("about:blank")
        visits.onLocation("about:blank")
        visits.onTitle("Internal page")
        visits.onPageStop(true)
        visits.onTitle("Late internal title")
        visits.onLocation("https://example.invalid/new")
        assertEquals("", rows.values.last().second)
    }
}
