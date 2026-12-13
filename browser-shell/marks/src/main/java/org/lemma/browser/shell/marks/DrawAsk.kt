// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.marks

import org.lemma.browser.agent.watch.PageBox
import org.lemma.browser.shell.R
import kotlin.math.abs

/**
 * B45: Draw to Ask without depending on the frozen frame arriving first. Strokes are recorded against the page
 * viewport the owner sees (the frame's when it is there, the live one before), Ask is available as soon as ink
 * is on the page, and a frame that arrives later completes a waiting Ask when it shows the same viewport.
 */

/** What the toolbar says while the frozen frame is not there yet. */
internal enum class DrawWait(val message: Int) {
    PAGE_MAP(R.string.b45_draw_reading),
    SETTLING(R.string.b45_draw_settling),
    CAPTURING(R.string.b45_draw_capturing),
}

internal fun drawWait(pageRead: Boolean, surfaceMatches: Boolean): DrawWait = when {
    !pageRead -> DrawWait.PAGE_MAP
    !surfaceMatches -> DrawWait.SETTLING
    else -> DrawWait.CAPTURING
}

/** The viewport new ink is recorded in: the frozen frame's, else the live page's, else none (nothing can be drawn). */
internal fun inkViewport(frame: PageBox?, live: PageBox?): PageBox? = frame ?: live

/** Ask is available once some ink is on the page; a tap while the capture is running is already taken. */
internal fun askEnabled(inkOnPage: Boolean, awaitingFrame: Boolean): Boolean = inkOnPage && !awaitingFrame

internal enum class AskTap { ASK_NOW, WAIT_FOR_FRAME, NOTHING }

internal enum class FrameArrival { ASK_NOW, PAGE_MOVED, SHOWN }

/** The two moments of one Ask: the owner's tap and the frame's arrival. */
internal class DrawAskGate {
    var awaiting = false
        private set

    fun tap(hasFrame: Boolean, inkOnPage: Boolean): AskTap = when {
        !inkOnPage || awaiting -> AskTap.NOTHING
        hasFrame -> AskTap.ASK_NOW
        else -> {
            awaiting = true
            AskTap.WAIT_FOR_FRAME
        }
    }

    /** [drawnIn] is the viewport the ink was recorded in. A frame of another viewport never takes strokes it was not drawn for. */
    fun frameArrived(drawnIn: PageBox?, frame: PageBox): FrameArrival {
        if (!awaiting) return FrameArrival.SHOWN
        awaiting = false
        return if (drawnIn == null || sameViewport(drawnIn, frame)) FrameArrival.ASK_NOW else FrameArrival.PAGE_MOVED
    }

    fun failed() { awaiting = false }
}

internal fun sameViewport(a: PageBox, b: PageBox, tolerance: Double = 1.0): Boolean =
    abs(a.left - b.left) <= tolerance && abs(a.top - b.top) <= tolerance &&
        abs(a.right - b.right) <= tolerance && abs(a.bottom - b.bottom) <= tolerance
