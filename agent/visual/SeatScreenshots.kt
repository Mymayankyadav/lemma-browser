// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.visual

import org.lemma.browser.agent.ScreenshotRef

/** One instance per Drive seat, used only on its UI thread. */
class SeatScreenshots : DriveScreenshots, AutoCloseable {
    private val retained = linkedMapOf<ScreenshotRef, DriveScreenshot>()
    private var staged: DriveScreenshot? = null
    private var sequence = 0L
    private var closed = false

    /** Reserve an ID even if capture fails; never reuse an issued ID. */
    fun nextRef(): ScreenshotRef? {
        if (closed || sequence >= 9_999_999_999L) return null
        discardStaged()
        return ScreenshotRef("s${++sequence}")
    }

    /** Own an unpublished screenshot, inaccessible through the point-step interface. */
    internal fun stage(screenshot: DriveScreenshot): Boolean {
        if (closed || screenshot.pixels.isRecycled || screenshot.ref.id != "s$sequence" ||
            retained.containsKey(screenshot.ref)) return false
        discardStaged()
        staged = screenshot
        return true
    }

    internal fun discardStaged() {
        staged?.pixels?.recycle()
        staged = null
    }

    internal fun discardStaged(image: DriveScreenshot) {
        if (staged === image) discardStaged()
    }

    /** Adopt pixels only after the guarded read is authorized for publication. */
    fun retain(screenshot: DriveScreenshot): Boolean {
        if (closed || screenshot.pixels.isRecycled ||
            screenshot.ref.id != "s$sequence" || retained.containsKey(screenshot.ref)) return false
        if (staged !== screenshot) return false
        staged = null
        retained[screenshot.ref] = screenshot
        while (retained.size > DriveScreenshots.KEPT) {
            val oldest = retained.keys.first()
            retained.remove(oldest)?.pixels?.recycle()
        }
        return true
    }

    /** A point step must name the seat's latest screenshot, not an older tab's. */
    override fun latest(tabId: String): DriveScreenshot? =
        retained.values.lastOrNull()?.takeIf { it.tabId == tabId && !it.pixels.isRecycled }

    override fun get(ref: ScreenshotRef): DriveScreenshot? =
        retained[ref]?.takeUnless { it.pixels.isRecycled }

    fun clear() {
        discardStaged()
        retained.values.forEach { it.pixels.recycle() }
        retained.clear()
    }

    override fun close() {
        closed = true
        clear()
    }
}
