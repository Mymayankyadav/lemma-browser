// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.marks

import org.lemma.browser.agent.watch.PageBox
import org.lemma.browser.agent.watch.ViewPageElement
import org.lemma.browser.agent.watch.ViewPageGeometry
import kotlin.math.hypot
import kotlin.math.max

internal enum class DrawingTool { PEN, HIGHLIGHTER, BOX, ARROW, TEXT, ERASER }

internal data class DrawPoint(val x: Double, val y: Double) {
    fun distance(other: DrawPoint): Double = hypot(x - other.x, y - other.y)
}

internal data class DrawingStroke(
    val tool: DrawingTool,
    val points: List<DrawPoint>,
    val width: Double,
    val color: Int,
    val label: String? = null,
    val labelBounds: PageBox? = null,
) {
    val bounds: PageBox
        get() {
            if (labelBounds != null) return labelBounds
            val extents = if (tool == DrawingTool.ARROW) points + arrowWings() else points
            return PageBox(extents.minOf { it.x }, extents.minOf { it.y },
                extents.maxOf { it.x }, extents.maxOf { it.y }).inset(-width / 2)
        }

    fun touches(box: PageBox): Boolean {
        if (!bounds.intersects(box)) return false
        if (tool == DrawingTool.BOX || tool == DrawingTool.TEXT) return true
        val generous = box.inset(-width / 2)
        if (points.size == 1) return generous.around(points.first())
        if (points.zipWithNext().any { (first, second) -> generous.intersectsSegment(first, second) }) return true
        if (tool == DrawingTool.ARROW) return arrowWings().any { wing -> generous.intersectsSegment(points.last(), wing) }
        return points.size > 3 && points.first().distance(points.last()) <= max(width * 4, 1.0) &&
            pointInLoop(DrawPoint(box.centerX, box.centerY))
    }

    fun arrowWings(): List<DrawPoint> {
        val first = points.first()
        val last = points.last()
        val distance = first.distance(last)
        if (distance == 0.0) return emptyList()
        val arm = minOf(width * 4, distance / 2)
        val dx = (last.x - first.x) / distance * arm
        val dy = (last.y - first.y) / distance * arm
        return listOf(DrawPoint(last.x - dx - dy / 2, last.y - dy + dx / 2),
            DrawPoint(last.x - dx + dy / 2, last.y - dy - dx / 2))
    }

    private fun pointInLoop(point: DrawPoint): Boolean {
        var inside = false
        var previous = points.last()
        for (next in points) {
            if ((next.y > point.y) != (previous.y > point.y) &&
                point.x < (previous.x - next.x) * (point.y - next.y) / (previous.y - next.y) + next.x) {
                inside = !inside
            }
            previous = next
        }
        return inside
    }
}

private fun PageBox.around(point: DrawPoint) = point.x in left..right && point.y in top..bottom

private fun PageBox.intersectsSegment(first: DrawPoint, second: DrawPoint): Boolean {
    if (around(first) || around(second)) return true
    val dx = second.x - first.x
    val dy = second.y - first.y
    if (dx != 0.0 && listOf(left, right).any { x ->
        val t = (x - first.x) / dx
        t in 0.0..1.0 && first.y + t * dy in top..bottom
    }) return true
    return dy != 0.0 && listOf(top, bottom).any { y ->
        val t = (y - first.y) / dy
        t in 0.0..1.0 && first.x + t * dx in left..right
    }
}

internal class DrawingHistory {
    private val undo = ArrayDeque<List<DrawingStroke>>()
    var strokes = emptyList<DrawingStroke>()
        private set

    fun add(stroke: DrawingStroke) {
        if (strokes.size >= 200) return
        replace(strokes + stroke)
    }

    fun erase(erased: Set<DrawingStroke>) {
        if (erased.isNotEmpty()) replace(strokes - erased)
    }

    fun undo() {
        undo.removeLastOrNull()?.let { strokes = it }
    }

    private fun replace(next: List<DrawingStroke>) {
        if (undo.size == 200) undo.removeFirst()
        undo.addLast(strokes)
        strokes = next
    }
}

internal data class DrawingSelection(val strokes: List<DrawingStroke>, val bounds: PageBox, val elementIds: List<String>)

/** Web fields need B34's compositor proof. Gecko pixels behind native chrome need an additional local mask. */
internal fun ViewPageGeometry.nativeDrawingMasks(classified: List<PageBox>): List<PageBox>? {
    if (!viewport.valid || classified.any { !it.valid }) return null
    val sensitive = secureRegions + elements.values.filter(ViewPageElement::secure).map(ViewPageElement::bounds)
    if (sensitive.any { region ->
            val visible = viewport.intersect(region)
            !region.valid || visible != null && classified.none { it.contains(visible) }
        }) return null
    if (protectedRegions.any { !it.valid || it.contains(viewport) }) return null
    return protectedRegions.mapNotNull(viewport::intersect)
}

internal fun selectDrawing(page: ViewPageGeometry, drawing: List<DrawingStroke>): DrawingSelection? {
    val strokes = drawing.filter { it.bounds.intersects(page.viewport) }
    if (strokes.isEmpty()) return null
    val bounds = PageBox(strokes.minOf { it.bounds.left }, strokes.minOf { it.bounds.top },
        strokes.maxOf { it.bounds.right }, strokes.maxOf { it.bounds.bottom })
    val nearby = PageBox(bounds.left - bounds.width * 0.15, bounds.top - bounds.height * 0.15,
        bounds.right + bounds.width * 0.15, bounds.bottom + bounds.height * 0.15)
    val cropped = page.viewport.intersect(nearby) ?: return null
    val elements = page.elements.filter { (_, element) ->
        val visible = page.viewport.intersect(element.bounds)
        visible != null && !element.secure && !page.overlapsSecure(visible) && strokes.any { it.touches(visible) }
    }.keys.toList()
    return DrawingSelection(strokes, cropped, elements)
}
