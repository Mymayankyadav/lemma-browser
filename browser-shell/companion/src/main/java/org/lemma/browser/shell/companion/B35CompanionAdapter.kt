// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import org.lemma.browser.agent.watch.CaptureRect
import org.lemma.browser.agent.watch.FrozenCapture
import org.lemma.browser.agent.watch.PageBox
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

class DrawingAttachment internal constructor(
    val cropped: DrawingImage,
    val wholeScreen: DrawingImage,
    val elements: List<DrawingElement>,
    val labels: List<String>,
    val markCount: Int,
    private val documentId: String,
    private val layoutId: String?,
) {
    fun image(expanded: Boolean): DrawingImage = if (expanded) wholeScreen else cropped

    /** Register with the ID assigned on Send, using the same image the owner chose to share. */
    fun anchor(expanded: Boolean): FrozenCapture = image(expanded).let { image ->
        FrozenCapture(documentId, image.pageBounds, image.width, image.height, image.maskedPixels.map { rect ->
            PageBox(rect.x.toDouble(), rect.y.toDouble(), rect.x.toDouble() + rect.width, rect.y.toDouble() + rect.height)
        }, layoutId)
    }
}

data class DrawingElement(val elementId: String, val text: String)

enum class DrawingRedactionReason(val wireName: String) {
    PASSWORD("password"), OTP("otp"), PIN("pin"), CARD("card"), PAYMENT("payment"),
}

data class DrawingRedaction(val rect: CaptureRect, val reason: DrawingRedactionReason)

class DrawingImage internal constructor(
    val jpeg: ByteArray,
    val width: Int,
    val height: Int,
    val redactions: List<DrawingRedaction>,
    internal val maskedPixels: List<CaptureRect>,
    internal val pageBounds: PageBox,
)
