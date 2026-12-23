// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals.look

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Where a line goes. The app gives it an Android path, a test writes it down. All numbers are dp. */
interface LinePen {
    fun moveTo(x: Float, y: Float)
    fun lineTo(x: Float, y: Float)
    fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float)
    fun close()
}

/** One dot on a drawing. */
data class LineDot(val x: Float, val y: Float, val radius: Float, val kind: Kind) {
    enum class Kind { DONE, NOW, TO_COME, YOURS }
}

/**
 * The drawings that code makes: one line with loops, and dots on it. A closed loop with a dot is done, the large dot is
 * now, a small dot is still to come. Sizes and places are those of the targets; the companion has one entry for each use.
 */
data class LineLoops(
    /** Loops and dots together. */
    val all: Int,
    /** Closed loops, from the left. */
    val done: Int,
    /** From one dot to the next. */
    val spacing: Float,
    val height: Float,
    /** Width of the line. */
    val line: Float,
    /** Radius of a small dot. The dot for "now" is 1.9 times as large. */
    val dot: Float,
    /** Whether the first dot that is not done is the one of now. */
    val now: Boolean = true,
    /** Room left of the first loop and right of the last one. */
    val side: Float = 3f,
    /** Whether the last part is his own to do: a white dot in a broken ring, 549. */
    val lastIsYours: Boolean = false,
) {
    init { require(all >= 1 && done in 0..all) }

    val width: Float get() = spacing * all + 2 * side

    fun dots(): List<LineDot> = List(all) { i ->
        when {
            i < done -> LineDot(x(i), height / 2, dot, LineDot.Kind.DONE)
            lastIsYours && i == all - 1 -> LineDot(x(i), height / 2, YOURS_RADIUS, LineDot.Kind.YOURS)
            i == done && now -> LineDot(x(i), height / 2, dot * 1.9f, LineDot.Kind.NOW)
            else -> LineDot(x(i), height / 2, dot, LineDot.Kind.TO_COME)
        }
    }

    /** The closed line around the done loops. It crosses itself once between two loops. */
    fun draw(pen: LinePen) {
        if (done == 0) return
        val y = height / 2
        val r = spacing * .4f
        if (done == 1) return circle(pen, x(0), y, r)
        val half = r / 2
        val near = spacing * .1625f
        val rise = spacing * .2157f
        pen.moveTo(x(0) - r, y)
        pen.cubicTo(x(0) - r, y - half, x(0) - half, y - r, x(0), y - r)
        var side = -1f
        for (i in 0 until done - 1) {
            val c = x(i) + spacing / 2
            pen.cubicTo(x(i) + half, y + side * r, c - near, y + side * rise, c, y)
            pen.cubicTo(c + near, y - side * rise, x(i + 1) - half, y - side * r, x(i + 1), y - side * r)
            side = -side
        }
        val end = x(done - 1)
        pen.cubicTo(end + half, y + side * r, end + r, y + side * half, end + r, y)
        pen.cubicTo(end + r, y - side * half, end + half, y - side * r, end, y - side * r)
        side = -side
        for (i in done - 1 downTo 1) {
            val c = x(i) - spacing / 2
            pen.cubicTo(x(i) - half, y + side * r, c + near, y + side * rise, c, y)
            pen.cubicTo(c - near, y - side * rise, x(i - 1) + half, y - side * r, x(i - 1), y - side * r)
            side = -side
        }
        pen.cubicTo(x(0) - half, y + side * r, x(0) - r, y + side * half, x(0) - r, y)
        pen.close()
    }

    private fun x(i: Int) = spacing / 2 + side + spacing * i

    companion object {
        /** The white dot of the part that is his, and the ring around it: radius, width, dash and gap as parts of the spacing. */
        const val YOURS_RADIUS = 9.5f

        /** A task at work: 519 to 529, and the docked page of 449. Up to six steps; for more use [LineShare]. */
        fun steps(done: Int, all: Int) = LineLoops(all, done, 19f, 46f, 2.7f, 2.4f)

        /** The pen: one loop for each box of the form, 83 to 90. */
        fun pen(done: Int, all: Int) = LineLoops(all, done, 17f, 36f, 2.7f, 2.4f)

        /** How far you read the page on the first page, 420. Always eight. */
        fun read(done: Int) = LineLoops(8, done, 19f, 32f, 2.7f, 2.6f)

        /** How far you read a page of the reading list, 443. A short page has fewer dots: see [dotsFor]. */
        fun readSmall(done: Int, all: Int) = LineLoops(all, done, 15f, 26f, 2.3f, 2.2f)

        /** The dots of a page in the reading list: 2 for a page of up to three minutes, one more for each two minutes, 5 at most. */
        fun dotsFor(minutes: Int) = (1 + minutes / 2).coerceIn(2, 5)

        /** The head of one group, 506: one dot for each page, closed if it is read, at most six. */
        fun pages(read: Int, all: Int) = LineLoops(all.coerceIn(1, 6), read.coerceIn(0, all.coerceIn(1, 6)), 26f, 46f, 3.2f, 3f)

        /** A group that is read every week, 509: all loops closed. */
        fun everyWeek(pages: Int) = LineLoops(pages.coerceIn(1, 5), pages.coerceIn(1, 5), 25f, 46f, 3.2f, 3f, now = false)

        /** The same group while it is being read, 510 and `group-watch`. */
        fun reading(done: Int, all: Int) = LineLoops(all.coerceIn(1, 5), done.coerceIn(0, all.coerceIn(1, 5)), 23f, 44f, 3f, 2.8f)

        /** A longer search, 465. Always eight: the share of the pages that are read. */
        fun search(done: Int) = LineLoops(8, done, 43f, 52f, 4f, 4f)

        /** A task on a tablet, 560. */
        fun wide(done: Int, all: Int) = LineLoops(all, done, 34f, 54f, 4f, 3.6f)

        /** An order that is placed, 539: all closed. */
        fun ordered() = LineLoops(5, 5, 30f, 46f, 4f, 3.4f, now = false)

        /** Ready for you, 549: every part is closed but the last, which is his. */
        fun ready(all: Int = 5) = LineLoops(all, all - 1, 62f, 92f, 5.5f, 5.5f, now = false, side = 15f, lastIsYours = true)

        /** The head of a group in All pages, 487: one loop for each page that is not open, at most four. */
        fun group(pages: Int) = LineLoops(pages.coerceIn(1, 4), pages.coerceIn(1, 4), 18f, 36f, 2.6f, 2.3f, now = false)

        /** The head of a band in All groups, 503. */
        fun band(pages: Int) = LineLoops(pages.coerceIn(1, 4), pages.coerceIn(1, 4), 21f, 38f, 2.9f, 2.6f, now = false)

        /** The list on a tablet, 485. */
        fun side(pages: Int) = LineLoops(pages.coerceIn(1, 4), pages.coerceIn(1, 4), 17f, 32f, 2.5f, 2.2f, now = false)

        /** The strip of a group above the bar, `bar-group`. */
        fun strip(pages: Int) = LineLoops(pages.coerceIn(1, 3), pages.coerceIn(1, 3), 14f, 28f, 2.3f, 2.3f, now = false)

        /** Claude's pages in the same four places: the closed loops are the steps that are done. */
        fun LineLoops.ofTask(done: Int, all: Int) = copy(all = all.coerceIn(1, 4), done = done.coerceIn(0, all.coerceIn(1, 4)))

        internal fun circle(pen: LinePen, x: Float, y: Float, r: Float) {
            val k = r * .5523f
            pen.moveTo(x - r, y)
            pen.cubicTo(x - r, y - k, x - k, y - r, x, y - r)
            pen.cubicTo(x + k, y - r, x + r, y - k, x + r, y)
            pen.cubicTo(x + r, y + k, x + k, y + r, x, y + r)
            pen.cubicTo(x - k, y + r, x - r, y + k, x - r, y)
            pen.close()
        }
    }
}

/** More than six steps: one loop of 26 that fills up, the rest of it dotted (`work-many`). */
data class LineShare(val done: Int, val all: Int) {
    init { require(all >= 1 && done in 0..all) }

    val size: Float get() = 26f
    val radius: Float get() = 10f
    val line: Float get() = 2.7f

    /** The part that is drawn as a line, clockwise from the top, in degrees. */
    val sweep: Float get() = 360f * done / all

    /** The dot in the middle, in the colour of now. */
    val dot: Float get() = 3.6f

    /** The dotted rest: round dots 5.7 apart on the same circle. */
    val gap: Float get() = 5.7f
}

/** The line that runs around the inside of the bar while a page loads, from the middle of its left end, clockwise. */
data class LineRound(val width: Float, val height: Float = 60f) {
    val inset: Float get() = 6.5f
    val line: Float get() = 2.5f

    /** The gold dot at its head. */
    val head: Float get() = 5f

    val length: Float get() = 2 * (width - 2 * inset - 2 * radius) + (2 * Math.PI * radius).toFloat()
    private val radius: Float get() = height / 2 - inset

    fun draw(pen: LinePen) {
        val r = radius
        val k = r * .5523f
        val y = height / 2
        val left = inset + r
        val right = width - inset - r
        pen.moveTo(inset, y)
        pen.cubicTo(inset, y - k, left - k, inset, left, inset)
        pen.lineTo(right, inset)
        pen.cubicTo(right + k, inset, width - inset, y - k, width - inset, y)
        pen.cubicTo(width - inset, y + k, right + k, height - inset, right, height - inset)
        pen.lineTo(left, height - inset)
        pen.cubicTo(left - k, height - inset, inset, y + k, inset, y)
        pen.close()
    }

    /** Where the head is when [part] (0 to 1) of the page is here. */
    fun headAt(part: Float): Pair<Float, Float> {
        val r = radius
        var rest = part.coerceIn(0f, 1f) * length
        val quarter = (Math.PI * r / 2).toFloat()
        val straight = width - 2 * inset - 2 * r
        fun on(cx: Float, from: Double, way: Float): Pair<Float, Float> {
            val a = from + way / r
            return (cx + r * cos(a).toFloat()) to (height / 2 + r * sin(a).toFloat())
        }
        if (rest <= quarter) return on(inset + r, Math.PI, rest)
        rest -= quarter
        if (rest <= straight) return (inset + r + rest) to inset
        rest -= straight
        if (rest <= 2 * quarter) return on(width - inset - r, -Math.PI / 2, rest)
        rest -= 2 * quarter
        if (rest <= straight) return (width - inset - r - rest) to (height - inset)
        rest -= straight
        return on(inset + r, Math.PI / 2, rest)
    }
}

/**
 * Pages in rows of five, 457: one line, never two, runs round every page that is back.
 * A page that is missing stays a dot. At most ten; the caller passes the first ten.
 */
class LineGrid(private val back: List<Boolean>) {
    private val columns = 5
    private val spacing = 44f
    val line = 4.2f
    val dot = 4.4f
    val width: Float get() = spacing * back.size.coerceAtMost(columns) + 6f
    val height: Float get() = spacing * rows + 4f
    private val rows get() = (back.size + columns - 1) / columns

    private fun x(i: Int) = spacing / 2 + 3 + spacing * (i % columns)
    private fun y(i: Int) = spacing / 2 + 2 + spacing * (i / columns)

    fun dots(): List<LineDot> = back.mapIndexed { i, isBack ->
        LineDot(x(i), y(i), dot, if (isBack) LineDot.Kind.DONE else LineDot.Kind.NOW)
    }

    private fun closed(i: Int) = i >= 0 && back.getOrElse(i) { false }

    /** Whether the line goes through the middle between page [i] and the one beside it, or runs back round its own dot. */
    private fun beside(i: Int, right: Int): Boolean {
        val column = i % columns + right
        return column in 0 until columns && closed(i + right)
    }

    /**
     * The places where the line changes the row. Chosen so that it stays one line (or as few as a gap allows) and changes
     * the row as often as it can; the place it leaves out is the one nearest to the middle.
     */
    private val changes: Set<Int> = run {
        val places = (0 until back.size - columns).filter { closed(it) && closed(it + columns) }
        val sets = (0 until (1 shl places.size)).map { mask -> places.filterIndexed { n, _ -> (mask shr n) and 1 == 1 }.toSet() }
        sets.minWith(compareBy({ lines(it) }, { places.size - it.size }, { set -> (places - set).sumOf { abs(it - columns / 2) } }))
    }

    private fun below(i: Int, down: Int) = below(i, down, changes)
    private fun below(i: Int, down: Int, changes: Set<Int>) = (if (down > 0) i else i - columns) in changes

    /** How many closed lines the quarters make. */
    private fun lines(changes: Set<Int>): Int {
        val parent = IntArray(back.size * 4) { it }
        fun root(q: Int): Int = if (parent[q] == q) q else root(parent[q]).also { parent[q] = it }
        fun quarter(i: Int, right: Int, down: Int) = i * 4 + (right + 1) + (down + 1) / 2
        for (i in back.indices) if (back[i]) for (right in intArrayOf(-1, 1)) for (down in intArrayOf(-1, 1)) {
            val here = root(quarter(i, right, down))
            val next = if (beside(i, right)) quarter(i + right, -right, -down) else quarter(i, right, -down)
            parent[here] = root(next)
            val other = if (below(i, down, changes)) quarter(i + down * columns, -right, -down) else quarter(i, -right, down)
            parent[root(quarter(i, right, down))] = root(other)
        }
        return back.indices.filter { back[it] }.flatMap { i -> (0..3).map { root(i * 4 + it) } }.toSet().size
    }

    /** Four quarters for each page. A quarter goes to the crossing if the line changes there, else round the dot. */
    fun draw(pen: LinePen) {
        val far = spacing / 2
        val round = spacing * .4f
        val near = spacing * (.5f - .1625f)
        val rise = spacing * .2157f
        for (i in back.indices) if (back[i]) for (right in intArrayOf(-1, 1)) for (down in intArrayOf(-1, 1)) {
            val beside = beside(i, right)
            val below = below(i, down)
            pen.moveTo(x(i) + right * if (beside) far else round, y(i))
            pen.cubicTo(
                x(i) + right * if (beside) near else round, y(i) + down * if (beside) rise else round / 2,
                x(i) + right * if (below) rise else round / 2, y(i) + down * if (below) near else round,
                x(i), y(i) + down * if (below) far else round,
            )
        }
    }
}

/** Draws [LineGrid]: line and dots in one colour, a missing page in the other. */
class LineGridDrawable(private val grid: LineGrid, private val density: Float, private val colour: Int, private val missing: Int) : Drawable() {
    private val path = Path().also { grid.draw(AndroidPen(it)) }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = grid.line
        strokeCap = Paint.Cap.ROUND
        color = colour
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(canvas: Canvas) {
        val saved = canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(density, density)
        canvas.drawPath(path, stroke)
        for (dot in grid.dots()) {
            fill.color = if (dot.kind == LineDot.Kind.DONE) colour else missing
            canvas.drawCircle(dot.x, dot.y, dot.radius, fill)
        }
        canvas.restoreToCount(saved)
    }

    override fun getIntrinsicWidth() = Math.round(grid.width * density)
    override fun getIntrinsicHeight() = Math.round(grid.height * density)
    override fun setAlpha(alpha: Int) { stroke.alpha = alpha; fill.alpha = alpha }
    override fun setColorFilter(filter: ColorFilter?) { stroke.colorFilter = filter; fill.colorFilter = filter }

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** Draws [LineLoops] with the colours of its place. All colours are ARGB; [density] is dp to pixels. */
class LineLoopsDrawable(
    private val loops: LineLoops,
    private val density: Float,
    lineColour: Int,
    private val doneColour: Int,
    private val nowColour: Int,
    private val nextColour: Int,
) : Drawable() {
    private val path = Path().also { loops.draw(AndroidPen(it)) }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = loops.line
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = lineColour
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(canvas: Canvas) {
        val saved = canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(density, density)
        canvas.drawPath(path, stroke)
        for (dot in loops.dots()) {
            fill.color = when (dot.kind) {
                LineDot.Kind.DONE -> doneColour
                LineDot.Kind.NOW -> nowColour
                LineDot.Kind.TO_COME, LineDot.Kind.YOURS -> nextColour
            }
            canvas.drawCircle(dot.x, dot.y, dot.radius, fill)
            if (dot.kind == LineDot.Kind.YOURS) {
                stroke.strokeWidth = loops.line / 2
                stroke.pathEffect = DashPathEffect(floatArrayOf(loops.spacing * .07f, loops.spacing * .1f), 0f)
                canvas.drawCircle(dot.x, dot.y, loops.spacing * .4f, stroke)
                stroke.strokeWidth = loops.line
                stroke.pathEffect = null
            }
        }
        canvas.restoreToCount(saved)
    }

    override fun getIntrinsicWidth() = Math.round(loops.width * density)
    override fun getIntrinsicHeight() = Math.round(loops.height * density)
    override fun setAlpha(alpha: Int) { stroke.alpha = alpha; fill.alpha = alpha }
    override fun setColorFilter(filter: ColorFilter?) { stroke.colorFilter = filter; fill.colorFilter = filter }

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** Draws [LineShare]: the done part as a line, the rest as dots, the dot of now in the middle. */
class LineShareDrawable(
    private val share: LineShare,
    private val density: Float,
    private val lineColour: Int,
    private val nowColour: Int,
    private val nextColour: Int,
) : Drawable() {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = share.line
        strokeCap = Paint.Cap.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = nowColour }
    private val dots = DashPathEffect(floatArrayOf(.01f, share.gap), 0f)

    override fun draw(canvas: Canvas) {
        val saved = canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(density, density)
        val c = share.size / 2
        val r = share.radius
        stroke.color = nextColour
        stroke.pathEffect = dots
        canvas.drawArc(c - r, c - r, c + r, c + r, 0f, 359.9f, false, stroke)
        stroke.color = lineColour
        stroke.pathEffect = null
        if (share.done > 0) canvas.drawArc(c - r, c - r, c + r, c + r, -90f, share.sweep, false, stroke)
        canvas.drawCircle(c, c, share.dot, fill)
        canvas.restoreToCount(saved)
    }

    override fun getIntrinsicWidth() = Math.round(share.size * density)
    override fun getIntrinsicHeight() = Math.round(share.size * density)
    override fun setAlpha(alpha: Int) { stroke.alpha = alpha; fill.alpha = alpha }
    override fun setColorFilter(filter: ColorFilter?) { stroke.colorFilter = filter; fill.colorFilter = filter }

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** Draws [LineRound] up to [part]. */
class LineRoundDrawable(
    private val round: LineRound,
    private val density: Float,
    lineColour: Int,
    headColour: Int,
) : Drawable() {
    /** 0 to 1. */
    var part: Float = 0f
        set(value) { field = value.coerceIn(0f, 1f); invalidateSelf() }

    private val whole = Path().also { round.draw(AndroidPen(it)) }
    private val measure = PathMeasure(whole, false)
    private val piece = Path()
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = round.line
        strokeCap = Paint.Cap.ROUND
        color = lineColour
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = headColour }

    override fun draw(canvas: Canvas) {
        val saved = canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(density, density)
        if (part > 0f) {
            piece.rewind()
            measure.getSegment(0f, measure.length * part, piece, true)
            canvas.drawPath(piece, stroke)
            val (x, y) = round.headAt(part)
            canvas.drawCircle(x, y, round.head, fill)
        }
        canvas.restoreToCount(saved)
    }

    override fun getIntrinsicWidth() = Math.round(round.width * density)
    override fun getIntrinsicHeight() = Math.round(round.height * density)
    override fun setAlpha(alpha: Int) { stroke.alpha = alpha; fill.alpha = alpha }
    override fun setColorFilter(filter: ColorFilter?) { stroke.colorFilter = filter; fill.colorFilter = filter }

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

private class AndroidPen(private val path: Path) : LinePen {
    override fun moveTo(x: Float, y: Float) = path.moveTo(x, y)
    override fun lineTo(x: Float, y: Float) = path.lineTo(x, y)
    override fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float) = path.cubicTo(x1, y1, x2, y2, x, y)
    override fun close() = path.close()
}
