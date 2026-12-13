// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.marks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.agent.watch.PageBox
import org.lemma.browser.shell.R

/** B45 · Draw to Ask: Ask is available once ink is on the page, and the frozen frame may arrive later. */
class B45DrawAskTest {
    private val viewport = PageBox(0.0, 0.0, 360.0, 640.0)

    @Test fun inkIsRecordedBeforeTheFrozenFrameArrivesAndNeverWithoutAPage() {
        assertEquals(viewport, inkViewport(null, viewport))
        assertEquals("The frame's viewport wins once it is there", PageBox(0.0, 10.0, 360.0, 650.0),
            inkViewport(PageBox(0.0, 10.0, 360.0, 650.0), viewport))
        assertNull("Nothing can be drawn on a page that cannot be mapped", inkViewport(null, null))
    }

    @Test fun askIsEnabledOnceStrokesExistEvenWithoutAFrame() {
        assertTrue(askEnabled(inkOnPage = true, awaitingFrame = false))
        assertFalse(askEnabled(inkOnPage = false, awaitingFrame = false))
        assertFalse("A tap is already taken while the capture runs", askEnabled(inkOnPage = true, awaitingFrame = true))
    }

    @Test fun askWithAFrameGoesAtOnceAndWithoutOneWaitsForIt() {
        assertEquals(AskTap.ASK_NOW, DrawAskGate().tap(hasFrame = true, inkOnPage = true))
        val gate = DrawAskGate()
        assertEquals(AskTap.WAIT_FOR_FRAME, gate.tap(hasFrame = false, inkOnPage = true))
        assertTrue(gate.awaiting)
        assertEquals("A second tap changes nothing", AskTap.NOTHING, gate.tap(hasFrame = false, inkOnPage = true))
        assertEquals(AskTap.NOTHING, DrawAskGate().tap(hasFrame = true, inkOnPage = false))
    }

    @Test fun aFrameOfTheSameViewportCompletesTheWaitingAsk() {
        val gate = DrawAskGate()
        gate.tap(hasFrame = false, inkOnPage = true)
        assertEquals(FrameArrival.ASK_NOW, gate.frameArrived(viewport, PageBox(0.5, 0.0, 360.5, 640.0)))
        assertFalse(gate.awaiting)
    }

    @Test fun aFrameOfAnotherViewportNeverTakesStrokesItWasNotDrawnFor() {
        val gate = DrawAskGate()
        gate.tap(hasFrame = false, inkOnPage = true)
        assertEquals(FrameArrival.PAGE_MOVED, gate.frameArrived(viewport, PageBox(0.0, 200.0, 360.0, 840.0)))
        assertFalse(gate.awaiting)
    }

    @Test fun aFrameThatArrivesWithNoAskWaitingJustShows() {
        assertEquals(FrameArrival.SHOWN, DrawAskGate().frameArrived(viewport, viewport))
    }

    @Test fun aFailedCaptureReleasesTheAsk() {
        val gate = DrawAskGate()
        gate.tap(hasFrame = false, inkOnPage = true)
        gate.failed()
        assertEquals(AskTap.WAIT_FOR_FRAME, gate.tap(hasFrame = false, inkOnPage = true))
    }

    @Test fun theToolbarSaysWhyThereIsNoFrameYet() {
        assertEquals(DrawWait.PAGE_MAP, drawWait(pageRead = false, surfaceMatches = false))
        assertEquals(DrawWait.SETTLING, drawWait(pageRead = true, surfaceMatches = false))
        assertEquals(DrawWait.CAPTURING, drawWait(pageRead = true, surfaceMatches = true))
        assertEquals(R.string.b45_draw_reading, DrawWait.PAGE_MAP.message)
        assertEquals(3, DrawWait.values().map { it.message }.toSet().size)
    }
}
