// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import java.net.IDN
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.history.HistoryAddressVisits

class LookAlikeTest {
    private fun visit(host: String, count: Long = 1, time: Long = 1) =
        HistoryAddressVisits("https://$host/lesson?draft=1", count, time)

    private fun compare(name: String, old: String) =
        LookAlike.check("https://$name/index", false) { listOf(visit(old, 12)) }

    @Test fun twentyDifferentResemblancesAreLocalEvidenceOnly() {
        val pairs = listOf(
            "campus-login.example" to "campus.example",
            "topolgy.example" to "topology.example",
            "topollogy.example" to "topology.example",
            "topolpgy.example" to "topology.example",
            "topolgoy.example" to "topology.example",
            "garden.example" to "garden.test",
            "lab.garden.example" to "lab.garden.test",
            "f00d.example" to "food.example",
            "be11.example" to "bell.example",
            "rnernory.example" to "memory.example",
            "vvindovv.example" to "window.example",
            "tèxtíle.example" to "textile.example",
            "c\u0430m\u0440us.example" to "campus.example",
            "f\u03bfr\u0435st.example" to "forest.example",
            "\u0441\u043east.example" to "coast.example",
            "\u03b1l\u03c1ha.example" to "alpha.example",
            "\u0455\u0455ort.example" to "ssort.example",
            "st\u03c5d\u0443.example" to "study.example",
            "m\u03b9\u0445.example" to "mix.example",
            "library.example" to "libraryy.example",
        )
        assertEquals(20, pairs.size)
        for ((candidate, old) in pairs) {
            assertEquals(old, NameEvidence(old, 12, false), compare(candidate, old))
            assertEquals(old, NameEvidence(old, 12, false), compare(IDN.toASCII(candidate), old))
        }
    }

    @Test fun wholeLabelsMatterAndAnUnrelatedNameDoesNotAppearInTheWarning() {
        for ((candidate, old) in listOf(
            "topic.example" to "garden.example", "campus.example.test" to "campus.example",
            "x.campus.example" to "campus.example", "education.test" to "edition.example",
            "login-campus-backup.example" to "campus.example", "lab.tools.example" to "shop.tools.example",
            "campus-near.example" to "campus.example",
        )) assertEquals(candidate, NameEvidence(visited = false), compare(candidate, old))
    }

    @Test fun privateUnknownAndUnsupportedRequestsCannotReadPersonalHistory() {
        fun noRead(): List<HistoryAddressVisits> = error("No history access here")
        assertEquals(NameEvidence(), LookAlike.check("https://campus.example/", true, ::noRead))
        for (address in listOf(null, "", "file:///page", "about:blank", "https://person@campus.example/",
            "https://127.0.0.1/", "https://[::1]/", "https://single/")) {
            assertEquals(NameEvidence(), LookAlike.check(address, false, ::noRead))
        }
        assertEquals(NameEvidence(), LookAlike.check("https://campus.example/", false) { null })
    }

    @Test fun exactVisitAndSimilarHistoryAreIndependentAndNoPathLeavesTheComparison() {
        val records = listOf(
            visit("campus-login.example", 1), visit("www.campus.example", 9), visit("campus.example", 2),
            HistoryAddressVisits("http://campus.example/second#words", 1, 4),
        )
        val answer = LookAlike.check("https://campus-login.example/new", false) { records }
        assertEquals(NameEvidence("campus.example", 12, true), answer)
        assertFalse(answer.toString().contains("draft"))
        assertEquals(NameEvidence(visited = true), compare("WWW.CAMPUS.example.", "campus.example"))
        assertNull(compare("campus.example", "campus.example").similarHost)
    }

    @Test fun unsupportedRowsCannotEstablishAnAbsenceOrSupplyAnUnsafeDisplayName() {
        val records = listOf(visit("person@campus.example", 100), visit("campuses.example", 0))
        assertEquals(NameEvidence(), LookAlike.check("https://campus-login.example/", false) { records })
        val complete = LookAlike.check("https://campus-login.example/", false) { emptyList() }
        assertEquals(false, complete.visited)
        val present = LookAlike.check("https://campus.example/", false) { records + visit("campus.example") }
        assertEquals(true, present.visited)
    }

    @Test fun mostVisitedThenMostRecentThenAlphabeticalBreakTies() {
        val records = listOf(visit("hill.example", 1, 100), visit("mill.example", 4, 1),
            visit("pill.example", 4, 4), visit("fill.example", 4, 4))
        for (rows in listOf(records, records.reversed())) {
            val result = LookAlike.check("https://till.example/", false) { rows }
            assertEquals("fill.example", result.similarHost)
            assertEquals(4L, result.similarVisits)
        }
    }

    @Test fun theDnsSuggestionRemainsNarrowerThanWarningEvidence() {
        val history = listOf("https://topology.example/chapter?word=paper")
        for (name in listOf("topolgy", "topolpgy", "topollogy", "topolgoy")) {
            assertEquals("topology.example", nearbyHost("https://$name.example/", history))
        }
        assertNull(nearbyHost("https://topology.test/", history))
        assertNull(nearbyHost("https://topolgy.example/", listOf("http://topology.example/")))
        assertNull(nearbyHost("https://topolgy.example/", listOf("https://user@topology.example/")))
        assertTrue(compare("topology.test", "topology.example").similarHost != null)
    }
}
