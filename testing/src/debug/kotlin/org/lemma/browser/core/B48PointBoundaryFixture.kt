// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import org.lemma.browser.agent.GeckoDriveBrowser
import org.lemma.browser.agent.PageMapper
import org.mozilla.geckoview.WebExtension

/** Instrument the real mapper after posting a proof request but before its reply can be consumed. */
class B48PointBoundaryFixture(browser: GeckoDriveBrowser, extension: WebExtension) : AutoCloseable {
    private val session = checkNotNull(browser.view.session)
    private val mapper = session.webExtensionController.getMessageDelegate(extension, "lemma.page_map") as PageMapper
    private val priorDelay = mapper.proofReplyDelayMillis
    private val priorDispatch = browser.onTrustedDispatch
    private val seat = browser
    var dispatches = 0
        private set
    var invalidations = 0
        private set
    /** B66 · captures begun since [holdPictures]. */
    var pictures = 0
        private set

    init {
        browser.onTrustedDispatch = { step, image ->
            if (image != null) dispatches++
            priorDispatch?.invoke(step, image)
        }
    }

    fun invalidateDuringPrepare() = invalidateDuring("input-point-prepare")
    fun invalidateDuringValidation() = invalidateDuring("input-validate")

    private fun invalidateDuring(request: String) {
        mapper.proofReplyDelayMillis = { operation ->
            if (operation == request) {
                mapper.proofReplyDelayMillis = priorDelay
                invalidations++
                mapper.invalidateDocument()
            }
            0L
        }
    }

    /**
     * B66 · hold the reply that begins a capture, once for each entry and then always by [after]. A hold of more than
     * two seconds lets the page's real proof run out, as a slow device does.
     */
    fun holdPictures(vararg millis: Long, after: Long = 0L) {
        pictures = 0
        mapper.proofReplyDelayMillis = { operation ->
            if (operation == "capture-begin") millis.getOrElse(pictures++) { after } else 0L
        }
    }

    override fun close() {
        mapper.proofReplyDelayMillis = priorDelay
        seat.onTrustedDispatch = priorDispatch
    }
}
