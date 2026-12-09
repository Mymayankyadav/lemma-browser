// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.agent.CompanionJpeg
import org.lemma.browser.agent.watch.CaptureRect
import org.lemma.browser.agent.watch.PageBox

class DrawingAttachmentTest {
    @Test fun stagedSizeSelectsTheEncodedFrameAndItsMatchingAnchor() {
        val page = CompanionTab("lesson", "class", "https://fixture.invalid/book?private-note", "Raw title")
        val source = PageLabel("https://fixture.invalid/book", "Book")
        val crop = DrawingImage(CompanionJpeg(byteArrayOf(1), 40, 30, emptyList()), emptyList(),
            listOf(CaptureRect(0, 3, 5, 7)), PageBox(25.0, 50.0, 45.0, 65.0))
        val whole = DrawingImage(CompanionJpeg(byteArrayOf(2), 200, 100, emptyList()), emptyList(),
            listOf(CaptureRect(50, 23, 5, 7)), PageBox(0.0, 40.0, 100.0, 90.0))
        val attachment = DrawingAttachment(crop, whole, listOf(DrawingElement("pm:row", "Second row")),
            listOf("Compare"), 3, "document", "layout", source)
        val draft = attachment.asDraft(page)
        assertEquals(CaptureKind.AREA, draft.kind)
        assertEquals(source.url, draft.safeUrl)
        assertEquals(source.title, draft.safeTitle)
        assertEquals("Second row", draft.text)
        assertEquals(listOf("pm:row"), draft.elementIds)
        assertEquals(mapOf("pm:row" to "Second row"), draft.elementNames)
        assertSame(crop.encoded, draft.jpeg)
        assertTrue(draft.sharesViewTargetsWith(page))
        assertFalse(draft.sharesViewTargetsWith(page.copy(id = "another-tab")))
        assertFalse(draft.copy(drawing = null).sharesViewTargetsWith(page))
        assertFalse(draft.copy(elementIds = emptyList()).sharesViewTargetsWith(page))
        assertTrue(draft.copy(kind = CaptureKind.PAGE, drawing = null).sharesViewTargetsWith(page))

        val staged = CompanionDrafts(null).apply { openSheet() }
        assertTrue(staged.stage(CompanionChip.DRAWING, listOf(draft)))
        val expanded = draft.withDrawingSize(true)
        assertTrue(staged.stage(CompanionChip.DRAWING, listOf(expanded)))
        assertEquals(listOf(expanded), staged.chips.values.flatten())
        assertSame(whole.encoded, expanded.jpeg)
        val choice = requireNotNull(expanded.drawing)
        val anchor = choice.attachment.anchor(choice.expanded)
        assertEquals(whole.pageBounds, anchor.pageBounds)
        assertEquals(200, anchor.width)
        assertEquals(100, anchor.height)
        assertEquals(listOf(PageBox(50.0, 23.0, 55.0, 30.0)), anchor.redactedPixels)
        assertEquals("document", anchor.documentId)
        assertEquals("layout", anchor.layoutId)
        assertEquals(draft, expanded.withDrawingSize(false))
        staged.closeSheet()
        assertTrue(staged.chips.isEmpty())
    }
}
