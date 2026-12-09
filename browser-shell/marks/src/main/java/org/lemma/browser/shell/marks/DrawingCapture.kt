// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.marks

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import org.lemma.browser.agent.CompanionMask
import org.lemma.browser.agent.CompanionMaskReason
import org.lemma.browser.agent.CompanionPixels
import org.lemma.browser.agent.CompanionRect
import org.lemma.browser.agent.watch.CaptureRect
import org.lemma.browser.agent.watch.PageBox
import org.lemma.browser.agent.watch.ViewPageGeometry
import org.lemma.browser.agent.watch.ViewPageState
import org.lemma.browser.shell.companion.DrawingAttachment
import org.lemma.browser.shell.companion.DrawingElement
import org.lemma.browser.shell.companion.DrawingImage
import org.lemma.browser.shell.companion.DrawingRedaction
import org.lemma.browser.shell.companion.DrawingRedactionReason
import org.mozilla.geckoview.GeckoView
import java.util.concurrent.CompletableFuture
import kotlin.math.ceil
import kotlin.math.floor

/** The classified rectangle supplied by the Companion capture path, in document CSS pixels. */
data class DrawingMask(val region: PageBox, val reason: DrawingRedactionReason? = null)

/** A redacted, unencoded Gecko frame. The original's ownership stays with the capture provider. */
class RedactedDrawingFrame private constructor(
    internal val pixels: Bitmap,
    val page: ViewPageGeometry,
    private val masks: List<DrawingMask>,
) : AutoCloseable {
    internal fun attachment(strokes: List<DrawingStroke>): DrawingAttachment? {
        val selected = selectDrawing(page, strokes) ?: return null
        val bounds = PageBox(0.0, 0.0, pixels.width.toDouble(), pixels.height.toDouble())
        val copy = pixels.copy(Bitmap.Config.ARGB_8888, true) ?: return null
        try {
            val canvas = Canvas(copy)
            paintStrokes(canvas, selected.strokes, page.viewport, bounds)
            paintMasks(canvas, page.viewport, bounds, masks)
            val crop = pixelRect(page.viewport.project(selected.bounds, bounds), copy.width, copy.height)
            val whole = Rect(0, 0, copy.width, copy.height)
            val cropped = encode(copy, crop) ?: return null
            return DrawingAttachment(
                cropped, if (whole == crop) cropped else encode(copy, whole) ?: return null,
                selected.elementIds.map { id -> DrawingElement(id, page.elements.getValue(id).text) },
                selected.strokes.mapNotNull(DrawingStroke::label), selected.strokes.size, page.documentId, page.layoutId,
            )
        } finally {
            copy.recycle()
        }
    }

    private fun encode(source: Bitmap, crop: Rect): DrawingImage? {
        if (crop.isEmpty) return null
        val sourceBounds = PageBox(0.0, 0.0, source.width.toDouble(), source.height.toDouble())
        val pageCrop = sourceBounds.project(crop.box(), page.viewport)
        val proof = masks.map { mask -> CompanionMask(page.viewport.project(mask.region, sourceBounds).companion(),
            CompanionMaskReason.entries.firstOrNull { it.wire == mask.reason?.wireName }) }
        val jpeg = CompanionPixels.page(source, source.width.toFloat(), source.height.toFloat(), crop.box().companion(), proof)
            ?: return null
        val redactions = jpeg.redactions.mapNotNull { mask ->
            val reason = DrawingRedactionReason.entries.firstOrNull { it.wireName == mask.reason?.wire } ?: return@mapNotNull null
            val rect = mask.rect
            DrawingRedaction(CaptureRect(rect.left.toInt(), rect.top.toInt(),
                (rect.right - rect.left).toInt(), (rect.bottom - rect.top).toInt()), reason)
        }
        // Regions without a wire reason must still prevent marks over their pixels.
        val bounds = PageBox(0.0, 0.0, jpeg.width.toDouble(), jpeg.height.toDouble())
        val painted = masks.mapNotNull { mask ->
            val region = pixelRect(pageCrop.project(mask.region, bounds).inset(-4.0), jpeg.width, jpeg.height)
            if (region.isEmpty) null else CaptureRect(region.left, region.top, region.width(), region.height())
        }
        return DrawingImage(jpeg.bytes, jpeg.width, jpeg.height, redactions, (painted + redactions.map { it.rect }).distinct(), pageCrop)
    }

    override fun close() = pixels.recycle()

    companion object {
        /** The B34 verifier already checked the compositor frame and painted unreadable regions. */
        internal fun fromCompanion(bitmap: Bitmap, page: ViewPageGeometry, redactions: List<CompanionMask>): RedactedDrawingFrame? {
            val image = PageBox(0.0, 0.0, bitmap.width.toDouble(), bitmap.height.toDouble())
            val classified = redactions.map { mask ->
                val rect = mask.rect
                val box = PageBox(rect.left.toDouble(), rect.top.toDouble(), rect.right.toDouble(), rect.bottom.toDouble())
                if (!image.contains(box)) return null
                DrawingMask(image.project(box, page.viewport),
                    DrawingRedactionReason.entries.firstOrNull { it.wireName == mask.reason?.wire })
            }
            val unmapped = (page.secureRegions + page.elements.values.filter { it.secure }.map { it.bounds } + page.protectedRegions)
                .filter { region -> classified.none { it.region.contains(region) } }.map { DrawingMask(it) }
            return redact(bitmap, page, classified + unmapped)
        }

        /**
         * Capture from the owner's mounted Gecko surface. Companion supplies its preflight mask and
         * a verifier for the compositor frame before any pixels can reach the drawing overlay.
         */
        fun capture(
            view: GeckoView,
            current: () -> ViewPageState,
            masks: List<DrawingMask>,
            verifyFrame: (Bitmap) -> CompletableFuture<Boolean>,
        ): CompletableFuture<RedactedDrawingFrame?> {
            val session = view.session
            val result = CompletableFuture<RedactedDrawingFrame?>()
            val state = current()
            val page = state.page
            if (state.neverAsk || state.privateTab || state.approvalWaiting || state.sheetOpen || page == null ||
                session == null || session.settings.usePrivateMode || !session.isOpen || !view.isShown) {
                result.complete(null)
                return result
            }
            val plan = masks.toList()
            val main = Handler(Looper.getMainLooper())
            try {
                view.capturePixels().accept({ bitmap ->
                    if (bitmap == null) {
                        result.complete(null)
                    } else {
                        val confirmation = try {
                            verifyFrame(bitmap)
                        } catch (failure: RuntimeException) {
                            CompletableFuture<Boolean>().apply { completeExceptionally(failure) }
                        }
                        confirmation.whenComplete { confirmed, failure ->
                            main.post {
                                try {
                                    val now = current()
                                    val redacted = if (failure == null && confirmed == true && view.session === session &&
                                        session.isOpen && view.isShown && !now.neverAsk && !now.privateTab &&
                                        !now.approvalWaiting && !now.sheetOpen && now.page == page) {
                                        redact(bitmap, page, plan)
                                    } else null
                                    if (!result.complete(redacted)) redacted?.close()
                                } catch (error: RuntimeException) {
                                    result.completeExceptionally(error)
                                } finally {
                                    bitmap.recycle()
                                }
                            }
                        }
                    }
                }, { result.complete(null) })
            } catch (failure: RuntimeException) {
                result.completeExceptionally(failure)
            }
            return result
        }

        /**
         * Shared native redaction after the Companion has matched the capture to its classification.
         * Refuse incomplete or malformed bounds. Paint on a software copy before scaling or encoding.
         */
        internal fun redact(raw: Bitmap, page: ViewPageGeometry, masks: List<DrawingMask>): RedactedDrawingFrame? {
            if (raw.isRecycled || !page.viewport.valid || masks.any { !it.region.valid } ||
                raw.width.toLong() * raw.height > 16_000_000L) return null
            val protected = page.secureRegions + page.elements.values.filter { it.secure }.map { it.bounds } +
                page.protectedRegions
            if (protected.any { region ->
                    val visible = page.viewport.intersect(region)
                    !region.valid || visible != null && masks.none { it.region.contains(visible) }
                }) return null
            val copy = raw.copy(Bitmap.Config.ARGB_8888, true) ?: return null
            val size = PageBox(0.0, 0.0, copy.width.toDouble(), copy.height.toDouble())
            paintMasks(Canvas(copy), page.viewport, size, masks)
            // Treat coverage classified by B34 as secure even if the page map omitted it.
            val covered = page.copy(secureRegions = page.secureRegions + masks.map(DrawingMask::region))
            return RedactedDrawingFrame(copy, covered, masks.toList())
        }
    }
}

private fun paintMasks(canvas: Canvas, source: PageBox, output: PageBox, masks: List<DrawingMask>) {
    val opaque = Paint().apply { color = Color.BLACK }
    for (mask in masks) {
        val projected = source.project(mask.region, output)
        val rect = pixelRect(projected.inset(-4.0), output.right.toInt(), output.bottom.toInt())
        if (!rect.isEmpty) canvas.drawRect(rect, opaque)
    }
}

private fun pixelRect(box: PageBox, width: Int, height: Int) = Rect(
    floor(box.left).toInt().coerceIn(0, width), floor(box.top).toInt().coerceIn(0, height),
    ceil(box.right).toInt().coerceIn(0, width), ceil(box.bottom).toInt().coerceIn(0, height),
)

private fun Rect.box() = PageBox(left.toDouble(), top.toDouble(), right.toDouble(), bottom.toDouble())

private fun PageBox.companion() = CompanionRect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())
