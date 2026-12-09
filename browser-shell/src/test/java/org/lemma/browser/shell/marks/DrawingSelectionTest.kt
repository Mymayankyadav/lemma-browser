// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.marks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.agent.watch.PageBox
import org.lemma.browser.agent.watch.ViewPageElement
import org.lemma.browser.agent.watch.ViewPageGeometry

class DrawingSelectionTest {
    @Test fun nativeChromeIsMaskedLocallyAndCannotSubstituteForAWebFieldProof() {
        val viewport = PageBox(0.0, 100.0, 200.0, 250.0)
        val strip = PageBox(-8.0, 226.0, 206.0, 256.0)
        val field = PageBox(30.0, 230.0, 60.0, 242.0)
        val page = ViewPageGeometry("page", viewport, mapOf("pm:field" to ViewPageElement(field, secure = true)),
            protectedRegions = listOf(strip))
        assertNull(page.nativeDrawingMasks(emptyList()))
        assertEquals(listOf(PageBox(0.0, 226.0, 200.0, 250.0)), page.nativeDrawingMasks(listOf(field)))
        assertNull(page.copy(protectedRegions = listOf(viewport)).nativeDrawingMasks(listOf(field)))
    }

    @Test fun cropPadsBothAxesAndListsOnlyTouchedOrEnclosedVisibleText() {
        val viewport = PageBox(0.0, 0.0, 200.0, 150.0)
        val contained = ViewPageElement(PageBox(33.0, 40.0, 42.0, 50.0), "Second row")
        val fields = linkedMapOf("pm:row" to contained,
            "pm:secure" to ViewPageElement(PageBox(56.0, 63.0, 68.0, 69.0), secure = true),
            "pm:outside" to ViewPageElement(PageBox(80.0, 90.0, 95.0, 105.0), "Outside"))
        val stroke = DrawingStroke(DrawingTool.BOX, listOf(DrawPoint(20.0, 30.0), DrawPoint(70.0, 75.0)), 4.0, 0)
        val selected = requireNotNull(selectDrawing(ViewPageGeometry("page", viewport, fields), listOf(stroke)))
        assertEquals(PageBox(9.9, 20.65, 80.1, 84.35), selected.bounds)
        assertEquals(listOf("pm:row"), selected.elementIds)
    }

    @Test fun selectsActualPenSegmentsAndClosedLoops() {
        val pen = DrawingStroke(DrawingTool.PEN, listOf(DrawPoint(0.0, 0.0), DrawPoint(100.0, 100.0)), 2.0, 0)
        assertTrue(pen.touches(PageBox(40.0, 35.0, 55.0, 45.0)))
        assertFalse(pen.touches(PageBox(80.0, 10.0, 90.0, 20.0)))
        val loop = pen.copy(points = listOf(DrawPoint(10.0, 10.0), DrawPoint(100.0, 10.0),
            DrawPoint(100.0, 100.0), DrawPoint(10.0, 100.0), DrawPoint(10.0, 11.0)))
        assertTrue(loop.touches(PageBox(35.0, 35.0, 42.0, 42.0)))
        assertNull(selectDrawing(ViewPageGeometry("page", PageBox(200.0, 200.0, 300.0, 300.0), emptyMap()), listOf(loop)))
    }

    @Test fun circledResultHeadingsMustClearThumbnailAndPasswordMasks() {
        val viewport = PageBox(0.0, 0.0, 800.0, 364.0)
        val loop = DrawingStroke(DrawingTool.PEN, listOf(DrawPoint(160.0, 320.0), DrawPoint(616.0, 320.0),
            DrawPoint(616.0, 58.0), DrawPoint(160.0, 58.0), DrawPoint(160.0, 320.0)), 3.0, 0)

        // These are the heading and padded mask bounds from the landscape Live results page.
        fun selectedIds(gap: Double): List<String> {
            val elements = mapOf(
                "pm:lamp" to ViewPageElement(PageBox(224.0, 65.52, 656.0, 87.52), "Desk lamp"),
                "pm:chair" to ViewPageElement(PageBox(224.0, 152.87, 656.0, 174.87), "Reading chair"),
                "pm:password" to ViewPageElement(PageBox(224.0, 174.87 + gap, 419.67, 196.87 + gap), secure = true),
                "pm:book" to ViewPageElement(PageBox(224.0, 240.22, 656.0, 262.22), "Book stand"),
            )
            val thumbnailMask = PageBox(221.0, 84.0 + gap, 291.0, 139.0 + gap)
            val passwordMask = PageBox(221.0, 171.0 + gap, 423.0, 200.0 + gap)
            val page = ViewPageGeometry("page", viewport, elements, secureRegions = listOf(thumbnailMask, passwordMask))
            return requireNotNull(selectDrawing(page, listOf(loop))).elementIds
        }

        assertEquals(listOf("pm:book"), selectedIds(0.0))
        assertEquals(listOf("pm:lamp", "pm:chair", "pm:book"), selectedIds(10.0))
    }

    @Test fun undoRestoresAnErasureAsOneGesture() {
        val pen = DrawingStroke(DrawingTool.PEN, listOf(DrawPoint(1.0, 1.0)), 3.0, 0)
        val second = pen.copy(points = listOf(DrawPoint(3.0, 3.0)))
        val history = DrawingHistory()
        history.add(pen)
        history.add(second)
        history.erase(setOf(pen, second))
        assertTrue(history.strokes.isEmpty())
        history.undo()
        assertEquals(listOf(pen, second), history.strokes)
        history.undo()
        assertEquals(listOf(pen), history.strokes)
    }
}
