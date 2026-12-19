// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.visual

object ScreenshotMarksTest {
    @JvmStatic
    fun main(args: Array<String>) {
        val rect = ScreenshotMarks.Box(2, 2, 14, 14)
        val secret = ScreenshotMarks.Box(30, 30, 60, 60)
        val targets = listOf(
            ScreenshotMarks.Target("e12", rect),
            ScreenshotMarks.Target("e14", rect),
            ScreenshotMarks.Target("e15", secret),
            ScreenshotMarks.Target("e16", ScreenshotMarks.Box(95, 95, 100, 100)),
            ScreenshotMarks.Target("e17", ScreenshotMarks.Box(101, 2, 110, 14)),
        )
        val marks = ScreenshotMarks.layout(targets, 100, 100, listOf(secret))
        check(marks.map { it.number } == listOf(12, 14, 16))
        check(marks.map { it.ref } == listOf("e12", "e14", "e16"))
        check(marks[0].rect.left == 2 && marks[0].rect.top == 2)
        check(marks[1].rect.left > marks[0].rect.left || marks[1].rect.top > marks[0].rect.top)
        for ((index, mark) in marks.withIndex()) {
            check(mark.rect.left >= 0 && mark.rect.top >= 0 && mark.rect.right <= 100 && mark.rect.bottom <= 100)
            check(!mark.rect.overlaps(secret))
            check(marks.take(index).none { it.rect.overlaps(mark.rect) })
        }
        val padded = ScreenshotMarks.Box(27, 27, 63, 63)
        val range = ScreenshotMarks.layout(listOf(targets[2]), 100, 100, listOf(padded), externallyPlaced = setOf("e15"))
            .single { it.ref == "e15" }
        check(range.rect.bottom == padded.top && !range.rect.overlaps(padded))
        val narrow = ScreenshotMarks.layout(targets.take(2), 35, 80, emptyList())
        check(narrow.size == 2 && narrow[1].rect.top > narrow[0].rect.top)
    }
}
