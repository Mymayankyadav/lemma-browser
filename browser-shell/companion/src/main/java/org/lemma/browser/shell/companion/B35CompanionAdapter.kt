// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import org.lemma.browser.agent.watch.ViewPageState
import org.lemma.browser.shell.marks.RedactedDrawingFrame
import java.util.concurrent.CompletableFuture

/** B34's owner-side boundary. All three calls stay local. Only Companion Send publishes a capture. */
interface CompanionDrawingHost {
    /** Current tab, page-map geometry, attached session and protected-surface state from the owner host. */
    fun pageState(): ViewPageState

    /** The current Gecko frame through B34's pre-encode redaction path. No capture ID is created here. */
    fun captureForDrawing(): CompletableFuture<RedactedDrawingFrame?>

    /** Open the Companion with the local Drawing chip. */
    fun addDrawing(attachment: DrawingAttachment)
}
