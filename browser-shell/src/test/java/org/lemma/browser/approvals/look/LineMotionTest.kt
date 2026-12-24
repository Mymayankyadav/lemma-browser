// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals.look

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LineMotionTest {
    @Test fun generatedTableMatchesEverySourceEntry() {
        val source = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
            .map { it.resolve("approvals-ui/look/motion.json") }.first { it.isFile }
        val table = File(source.parentFile, "LineMotion.kt")
        val process = ProcessBuilder("python3", File(source.parentFile, "motion.py").absolutePath, "--check")
            .redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(output, 0, process.waitFor())
        val sourceText = source.readText()
        val parts = LineMotion.motions.values.flatMap { it.parts }
        assertEquals(Regex(""""part"\s*:""").findAll(sourceText).count(), parts.size)
        assertEquals(134, LineMotion.motions.size)
        assertEquals(7, LineMotion.curves.size)
        assertTrue(table.isFile)
        for (part in parts) {
            assertTrue(part.curve in LineMotion.curves)
            assertTrue(part.start >= 0 && part.ms >= 0)
        }
        assertEquals(.3f, LineMotion.number("distances.pullSheetDown.share"), 0f)
        assertEquals(6000L, LineMotion.ms("lineLives"))
        assertEquals(600L, LineMotion.ms("sheetWaits"))
    }

    @Test fun eachTrackEndsExactlyAndStaysQuiet() {
        for ((name, motion) in LineMotion.motions) {
            for (part in motion.parts) {
                assertEquals(name, 1f, part.fraction(motion.ms.toLong()), 0f)
                assertEquals(name, 1f, part.fraction(motion.ms + 100L), 0f)
                assertEquals(name, 0f, part.fraction(part.start - 1L), 0f)
                if (part.ms > 0) {
                    val times = listOf(0, 25, 50, 75, 100).map { part.fraction(part.start + part.ms * it / 100L) }
                    assertTrue(name, times.zipWithNext().all { (a, b) -> a <= b && a >= 0f && b <= 1f })
                }
            }
        }
    }

    @Test fun specificTracksTakePriorityOverWildcards() {
        val open = LineMotion.motions.getValue("bar.open")
        assertEquals(220, open.part("op").ms)
        assertEquals("loop.*", open.part("loop.s").name)
        assertEquals("*", open.part("none").name)
        assertEquals(130, LineMotion.motions.getValue("bar.type").part("ln").ms)
    }
}
