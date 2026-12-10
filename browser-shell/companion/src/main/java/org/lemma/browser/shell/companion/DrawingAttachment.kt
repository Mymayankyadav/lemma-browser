// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import org.lemma.browser.agent.CompanionJpeg
import org.lemma.browser.agent.watch.CaptureRect
import org.lemma.browser.agent.watch.FrozenCapture
import org.lemma.browser.agent.watch.PageBox

class DrawingAttachment internal constructor(
    val cropped: DrawingImage,
    val wholeScreen: DrawingImage,
    val elements: List<DrawingElement>,
    val labels: List<String>,
    val markCount: Int,
    private val documentId: String,
    private val layoutId: String?,
    private val pageLabel: PageLabel,
) {
    fun image(expanded: Boolean): DrawingImage = if (expanded) wholeScreen else cropped

    /** Stage exactly one local area image with the sanitized source label from the frozen frame. */
    internal fun asDraft(page: CompanionTab, expanded: Boolean = false): CaptureDraft {
        return CaptureDraft(
            page, CaptureKind.AREA, pageLabel.url, pageLabel.title,
            text = elements.map(DrawingElement::text).filter(String::isNotBlank)
                .joinToString("\n").limitCharacters(SELECTION_LIMIT).takeIf(String::isNotEmpty),
            elementIds = elements.map(DrawingElement::elementId),
            elementNames = elements.associate { it.elementId to it.text },
            jpeg = image(expanded).encoded,
            drawing = DrawingChoice(this, expanded),
        )
    }

    /** Register with the ID assigned on Send, using the same image the owner chose to share. */
    fun anchor(expanded: Boolean): FrozenCapture = image(expanded).let { image ->
        FrozenCapture(documentId, image.pageBounds, image.width, image.height, image.maskedPixels.map { rect ->
            PageBox(rect.x.toDouble(), rect.y.toDouble(), rect.x.toDouble() + rect.width, rect.y.toDouble() + rect.height)
        }, layoutId)
    }
}

internal data class DrawingChoice(val attachment: DrawingAttachment, val expanded: Boolean)

internal fun CaptureDraft.withDrawingSize(expanded: Boolean): CaptureDraft =
    drawing?.attachment?.asDraft(page, expanded) ?: this

data class DrawingElement(val elementId: String, val text: String)

enum class DrawingRedactionReason(val wireName: String) {
    PASSWORD("password"), OTP("otp"), PIN("pin"), CARD("card"), PAYMENT("payment"),
}

data class DrawingRedaction(val rect: CaptureRect, val reason: DrawingRedactionReason)

class DrawingImage internal constructor(
    internal val encoded: CompanionJpeg,
    val redactions: List<DrawingRedaction>,
    internal val maskedPixels: List<CaptureRect>,
    internal val pageBounds: PageBox,
) {
    val jpeg: ByteArray get() = encoded.bytes
    val width: Int get() = encoded.width
    val height: Int get() = encoded.height
}
