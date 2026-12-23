// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.omnibox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.approvals.look.Way

class LineWaysTest {
    @Test fun scrollHintUsesMeasuredRowsAndKeepsTheBestWhole() {
        val heights = intArrayOf(82, 66, 92, 66)
        assertEquals(306, placeListHeight(350, heights))
        assertEquals(194, placeListHeight(200, heights))
        assertEquals(115, placeListHeight(190, heights))
        assertEquals(99, placeListHeight(99, heights))
        assertEquals(50, placeListHeight(50, heights))
    }

    private fun way(path: String, also: List<String> = emptyList(), seen: Long? = null) =
        Way(path, path.substringAfterLast('/'), path, "globe", also = also, seen = seen)

    private val table = listOf(
        way("/today", also = listOf("home")),
        way("/today/day", also = listOf("calendar")),
        way("/today/week"),
        way("/today/month"),
        way("/today/coming-up", also = listOf("agenda")),
        way("/today/tasks", also = listOf("todo")),
        way("/today/focus", also = listOf("timer")),
        way("/today/what-needs-you", also = listOf("inbox", "approvals")),
        way("/today/close-the-day", also = listOf("evening")),
        way("/tutor", also = listOf("study")),
        way("/tutor/linear-algebra", seen = 900L),
        way("/tutor/linear-algebra/cards"),
        way("/tutor/linear-algebra/sources"),
        way("/tutor/real-analysis", seen = 500L),
        way("/tutor/real-analysis/cards"),
        way("/tutor/differential-geometry-of-curves-and-surfaces", seen = 800L),
        way("/tutor/रैखिक-बीजगणित"),
        way("/tutor/cards"),
        way("/tutor/library", also = listOf("reader", "books"), seen = 700L),
        way("/tutor/library/difference-equations"),
        way("/tutor/library/differential-forms-a-slow-and-careful-first-course", seen = 300L),
        way("/tutor/atlas"),
        way("/tutor/review"),
        way("/life"),
        way("/life/money"),
        way("/life/money/bills"),
        way("/life/mail"),
        way("/life/sleep"),
        way("/life/notebook", also = listOf("notes")),
        way("/life/memory"),
        way("/web", also = listOf("browser")),
        way("/web/arxiv"),
        way("/web/reading-list"),
        way("/web/history"),
        way("/web/stars", also = listOf("bookmarks")),
        way("/settings", also = listOf("preferences")),
        way("/settings/tutor"),
        way("/settings/reminders"),
        way("/settings/study-and-review"),
    )
    private val commands = listOf("task", "note", "timer", "log", "review", "read", "settings", "research")

    @Test fun sharedPathOrdering() {
        fun expect(input: String, rows: List<String>, best: String?, opens: String?,
            words: List<String> = emptyList(), runs: String? = null) {
            val hit = checkNotNull(LineWays.find(table, input, commands))
            assertEquals(input, rows, hit.rows.map { it.path })
            assertEquals(input, best, hit.best?.path)
            assertEquals(input, opens, hit.opens?.path)
            assertEquals(input, words, hit.words)
            assertEquals(input, runs, hit.runs)
        }

        assertNull(LineWays.find(table, "chai 40 cash", commands))
        assertNull(LineWays.find(table, "", commands))
        expect("/", listOf("/today", "/tutor", "/life", "/web", "/settings"), null, null)
        expect("//", listOf("/today", "/tutor", "/life", "/web", "/settings"), null, null)
        expect("/tutor", listOf("/settings/tutor"), "/tutor", "/tutor")
        expect("/tutor/", listOf("/tutor/linear-algebra", "/tutor/real-analysis", "/tutor/differential-geometry-of-curves-and-surfaces", "/tutor/रैखिक-बीजगणित", "/tutor/cards", "/tutor/library", "/tutor/atlas", "/tutor/review"), null, "/tutor")
        expect("/TUTOR/", listOf("/tutor/linear-algebra", "/tutor/real-analysis", "/tutor/differential-geometry-of-curves-and-surfaces", "/tutor/रैखिक-बीजगणित", "/tutor/cards", "/tutor/library", "/tutor/atlas", "/tutor/review"), null, "/tutor")
        expect("/tu/", listOf("/tutor/linear-algebra", "/tutor/real-analysis", "/tutor/differential-geometry-of-curves-and-surfaces", "/tutor/रैखिक-बीजगणित", "/tutor/cards", "/tutor/library", "/tutor/atlas", "/tutor/review"), null, "/tutor")
        expect("/li", listOf("/web/reading-list", "/life", "/tutor/library"), "/tutor/linear-algebra", "/tutor/linear-algebra")
        expect("/Li", listOf("/web/reading-list", "/life", "/tutor/library"), "/tutor/linear-algebra", "/tutor/linear-algebra")
        expect("/lin alg", listOf(), "/tutor/linear-algebra", "/tutor/linear-algebra")
        expect("/linear-algebra", listOf(), "/tutor/linear-algebra", "/tutor/linear-algebra")
        expect("/linear algebra", listOf(), "/tutor/linear-algebra", "/tutor/linear-algebra")
        expect("/algebra", listOf(), "/tutor/linear-algebra", "/tutor/linear-algebra")
        expect("/tu/li", listOf("/tutor/library"), "/tutor/linear-algebra", "/tutor/linear-algebra")
        expect("/t/l/c", listOf("/tutor/linear-algebra/cards"), "/tutor/library/differential-forms-a-slow-and-careful-first-course", "/tutor/library/differential-forms-a-slow-and-careful-first-course")
        expect("/cards", listOf("/tutor/linear-algebra/cards", "/tutor/real-analysis/cards"), "/tutor/cards", "/tutor/cards")
        expect("/tutor/cards", listOf("/tutor/linear-algebra/cards", "/tutor/real-analysis/cards"), "/tutor/cards", "/tutor/cards")
        expect("/tutor/linear-algebra/", listOf("/tutor/linear-algebra/cards", "/tutor/linear-algebra/sources"), null, "/tutor/linear-algebra")
        expect("/tutor/linear-algebra/cards", listOf(), "/tutor/linear-algebra/cards", "/tutor/linear-algebra/cards")
        expect("/diff", listOf("/tutor/library/difference-equations", "/tutor/library/differential-forms-a-slow-and-careful-first-course"), "/tutor/differential-geometry-of-curves-and-surfaces", "/tutor/differential-geometry-of-curves-and-surfaces")
        expect("/re", listOf("/tutor/library", "/settings/study-and-review", "/settings/reminders", "/web/reading-list", "/tutor/review"), "/tutor/real-analysis", "/tutor/real-analysis", listOf("review", "read", "research"))
        expect("/read", listOf("/tutor/library", "/web/reading-list"), null, null, runs = "read")
        expect("/read ", listOf("/tutor/library", "/web/reading-list"), null, null, runs = "read")
        assertNull(LineWays.find(table, "/read hatcher", commands))
        expect("/reader", listOf(), "/tutor/library", "/tutor/library")
        expect("/settings ", listOf(), "/settings", "/settings", listOf("settings"))
        expect("/inbox", listOf(), "/today/what-needs-you", "/today/what-needs-you")
        expect("/needs", listOf(), "/today/what-needs-you", "/today/what-needs-you")
        expect("/note", listOf(), "/life/notebook", "/life/notebook", listOf("note"))
        expect("/note ", listOf(), null, null, listOf("note"))
        expect("/tut", listOf("/settings/tutor"), "/tutor", "/tutor")
        expect("/rev", listOf("/settings/study-and-review"), "/tutor/review", "/tutor/review", listOf("review"))
        expect("/review", listOf("/settings/study-and-review"), "/tutor/review", "/tutor/review", listOf("review"))
        assertNull(LineWays.find(table, "/review 10", commands))
        expect("/review ", listOf("/settings/study-and-review"), "/tutor/review", "/tutor/review", listOf("review"))
        expect("/ta", listOf(), "/today/tasks", "/today/tasks", listOf("task"))
        expect("/task", listOf(), "/today/tasks", "/today/tasks", listOf("task"))
        expect("/task ", listOf(), null, null, listOf("task"))
        assertNull(LineWays.find(table, "/task buy graph paper", commands))
        expect("/tim", listOf(), "/today/focus", "/today/focus", listOf("timer"))
        expect("/set", listOf(), "/settings", "/settings", listOf("settings"))
        assertNull(LineWays.find(table, "/settings privacy", commands))
        expect("/kettel", listOf(), null, null)
        expect("/life/mo/", listOf("/life/money/bills"), null, "/life/money")
        expect("/life/money", listOf(), "/life/money", "/life/money")
        expect("/m", listOf("/life/memory", "/today/month", "/life/money"), "/life/mail", "/life/mail")
        expect("/घर", listOf(), null, null)
        expect("/रै", listOf(), "/tutor/रैखिक-बीजगणित", "/tutor/रैखिक-बीजगणित")
        expect("/today/calendar", listOf(), "/today/day", "/today/day")
        expect("/x/li", listOf(), null, null)
        expect("/tutor/kettel", listOf(), null, null)
    }

    @Test fun namesAndDuplicatePaths() {
        assertEquals("linear-algebra", LineWays.pathPart("Linear Algebra"))
        assertEquals("rings-and-modules", LineWays.pathPart("Rings & Modules"))
        assertEquals("noethers-theorem", LineWays.pathPart("Noether’s theorem"))
        assertEquals("what-needs-you", LineWays.pathPart("What needs you"))
        assertEquals("etale-cohomology", LineWays.pathPart("Étale cohomology"))
        assertEquals("c-algebras", LineWays.pathPart("C*-algebras"))
        assertEquals("रैखिक-बीजगणित", LineWays.pathPart("रैखिक बीजगणित"))
        assertEquals("real-analysis", LineWays.pathPart("  Real   Analysis  "))
        assertEquals("life-work", LineWays.pathPart("Life/Work"))
        assertEquals("数学分析", LineWays.pathPart("数学分析"))
        assertEquals("page", LineWays.pathPart("!!!"))
        assertEquals(listOf("/tutor/topology", "/tutor/topology-2", "/tutor/topology-3"),
            LineWays.ownPaths(List(3) { way("/tutor/topology") }).map { it.path })
    }

    @Test fun nativeBarHasNoCommands() {
        for (input in listOf("/read", "/timer 25", "/task example")) {
            val result = checkNotNull(LineWays.find(table, input))
            assertTrue(result.words.isEmpty())
            assertNull(result.runs)
        }
        assertNull(LineWays.find(table, "https://test.example/path"))
    }

    @Test fun liveTableDropsOldLinksAndPrivatePages() {
        val link = Way("/web/old", "Old", "https://old.example/", "globe")
        val result = LineWays.table(listOf(way("/web"), link), listOf(
            OmniboxTab("a", "https://a.example/", "First"),
            OmniboxTab("b", "https://b.example/", "Second", privateMode = true),
            OmniboxTab("c", "javascript:example", "Invalid"),
        ))
        assertEquals(listOf("/web", "/web/first"), result.map { it.path })
        assertEquals("https://a.example/", result.last().to)
    }
}
