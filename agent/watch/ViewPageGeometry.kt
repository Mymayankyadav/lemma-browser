// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.watch

import kotlin.math.max
import kotlin.math.min

/** Bounds in document CSS pixels, except where explicitly described as image or view pixels. */
data class PageBox(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    val width: Double get() = right - left
    val height: Double get() = bottom - top
    val centerX: Double get() = (left + right) / 2
    val centerY: Double get() = (top + bottom) / 2
    val valid: Boolean get() = listOf(left, top, right, bottom).all(Double::isFinite) && width > 0 && height > 0

    fun contains(box: PageBox): Boolean =
        valid && box.valid && left <= box.left && top <= box.top && right >= box.right && bottom >= box.bottom

    fun intersects(box: PageBox): Boolean =
        left < box.right && box.left < right && top < box.bottom && box.top < bottom

    fun intersect(box: PageBox): PageBox? =
        PageBox(max(left, box.left), max(top, box.top), min(right, box.right), min(bottom, box.bottom))
            .takeIf { it.valid }

    fun inset(distance: Double) = PageBox(left + distance, top + distance, right - distance, bottom - distance)

    /** Project a rectangle in this coordinate space into another rectangle. */
    fun project(box: PageBox, into: PageBox): PageBox = PageBox(
        into.left + (box.left - left) / width * into.width,
        into.top + (box.top - top) / height * into.height,
        into.left + (box.right - left) / width * into.width,
        into.top + (box.bottom - top) / height * into.height,
    )
}

data class ViewPageElement(
    val bounds: PageBox,
    val text: String = "",
    val secure: Boolean = false,
    val watchItem: WatchItemAnchor? = null,
)

/** A reference from the same BF4 Watch snapshot, when the element is also a Watch result. */
data class WatchItemAnchor(val snapshot: String, val ref: String)

/** Published by the trusted page-map and native browser chrome on the UI thread. */
data class ViewPageGeometry(
    val documentId: String,
    val viewport: PageBox,
    val elements: Map<String, ViewPageElement>,
    val secureRegions: List<PageBox> = emptyList(),
    val protectedRegions: List<PageBox> = emptyList(),
    /** Stable through scrolling. The page-map host changes it whenever document geometry moves. */
    val layoutId: String? = null,
) {
    fun overlapsSecure(box: PageBox): Boolean =
        secureRegions.any(box::intersects) || elements.values.any { it.secure && box.intersects(it.bounds) }
}

/** Origin and dimensions of an owner-shared frozen image, recorded by the phone on Send. */
data class FrozenCapture(
    val documentId: String,
    val pageBounds: PageBox,
    val width: Int,
    val height: Int,
    val redactedPixels: List<PageBox>,
    val layoutId: String?,
) {
    internal fun resolve(rect: CaptureRect): PageBox? {
        val image = PageBox(0.0, 0.0, width.toDouble(), height.toDouble())
        val requested = rect.box()
        return if (pageBounds.valid && image.contains(requested)) image.project(requested, pageBounds) else null
    }
}

internal fun CaptureRect.box() =
    PageBox(x.toDouble(), y.toDouble(), x.toDouble() + width, y.toDouble() + height)
