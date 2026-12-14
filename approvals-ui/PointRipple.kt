// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Build
import android.os.SystemClock
import android.view.View
import org.lemma.browser.agent.DriveKey
import org.lemma.browser.agent.StepKind
import org.lemma.browser.agent.approval.B48StepSummary
import org.lemma.browser.agent.visual.DriveScreenshot
import org.lemma.browser.core.R

/** Only accepts geometry from the exact checked screenshot, not page-supplied pixel data. */
internal fun B48StepSummary.matchesScreenshot(shot: DriveScreenshot): Boolean =
    screenshot == shot.ref && shot.scale.isFinite() && shot.scale > 0f && shot.scale <= 1f && (1f / shot.scale).isFinite() &&
        shot.width > 0 && shot.height > 0 && shot.viewWidth > 0 && shot.viewHeight > 0 &&
        point?.let(shot::contains) == true && (end == null || shot.contains(end))

internal fun DriveChrome.b48Label(kind: StepKind, key: DriveKey? = null): String? = when (kind) {
        StepKind.KEY -> key?.let { context.getString(R.string.b48_press_key, it.wireName) }
            ?: context.getString(R.string.b48_press_unknown_key)
        StepKind.TYPE_FOCUSED -> context.getString(R.string.b48_type_focused)
        StepKind.POINT_TAP -> context.getString(R.string.b48_tap)
        StepKind.POINT_DRAG -> context.getString(R.string.b48_drag)
        StepKind.POINT_SCROLL -> context.getString(R.string.b48_scroll_at)
        StepKind.WAIT -> context.getString(R.string.b48_wait)
        else -> null
    }

/** Passive overlay over the Drive page; never receives touches or synthesizes input. */
internal class PointRipple(
    context: Context,
    private val nowMillis: () -> Long = SystemClock::uptimeMillis,
    private val animationsEnabled: () -> Boolean = {
        Build.VERSION.SDK_INT >= 26 && ValueAnimator.areAnimatorsEnabled()
    },
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private var colors = LemmaTokens.warmPaper

    /** The host's v12 token colours (B48 Part F Done 4), or null for the palette's own. */
    var look: B48V12Look? = null
        set(value) {
            field = value
            invalidate()
        }
    private var startX = 0f
    private var startY = 0f
    private var endX: Float? = null
    private var endY: Float? = null
    private var started: Long? = null
    private var animate = false
    private val finish = Runnable { clear() }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isClickable = false
        isFocusable = false
        visibility = INVISIBLE
    }

    fun setPalette(palette: LemmaColors) {
        colors = palette
        invalidate()
    }

    fun showFromScreenshot(summary: B48StepSummary, source: View, shot: DriveScreenshot?, palette: LemmaColors): Boolean {
        val point = summary.point ?: return false
        if (shot == null || !summary.matchesScreenshot(shot) ||
            source.width != shot.viewWidth || source.height != shot.viewHeight
        ) return false
        val origin = IntArray(2).also(source::getLocationInWindow)
        val overlay = IntArray(2).also(::getLocationInWindow)
        show(point.x / shot.scale + origin[0] - overlay[0], point.y / shot.scale + origin[1] - overlay[1],
            summary.end?.let { it.x / shot.scale + origin[0] - overlay[0] },
            summary.end?.let { it.y / shot.scale + origin[1] - overlay[1] }, palette)
        return visibility == VISIBLE
    }

    fun show(x: Float, y: Float, toX: Float?, toY: Float?, palette: LemmaColors) {
        clear()
        if (!x.isFinite() || !y.isFinite() || x < 0f || y < 0f || x >= width || y >= height) return
        if ((toX == null) != (toY == null) || toX?.isFinite() == false || toY?.isFinite() == false) return
        if (toX != null && toY != null && (toX < 0f || toY < 0f || toX >= width || toY >= height)) return
        startX = x
        startY = y
        endX = toX
        endY = toY
        colors = palette
        animate = animationsEnabled()
        started = nowMillis()
        visibility = VISIBLE
        postDelayed(finish, DURATION_MS)
        invalidate()
    }

    fun clear() {
        removeCallbacks(finish)
        started = null
        visibility = INVISIBLE
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (oldw != 0 && oldh != 0 && (w != oldw || h != oldh)) clear()
    }

    override fun onDetachedFromWindow() {
        clear()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val elapsed = nowMillis() - (started ?: return)
        if (elapsed >= DURATION_MS) return
        val density = resources.displayMetrics.density
        val alpha = if (animate) (255f * (1f - 0.6f * elapsed / DURATION_MS)).toInt() else 255
        fun stroke(color: Long, width: Float) {
            paint.color = color.toInt()
            paint.alpha = alpha
            paint.strokeWidth = width * density
            val x = endX
            val y = endY
            if (x != null && y != null) canvas.drawLine(startX, startY, x, y, paint)
            else canvas.drawCircle(startX, startY, 20.5f * density, paint)
        }
        val tone = B48SurfaceLook.resolve(colors, look)
        stroke(tone.ringHalo.toLong() and 0xFFFFFFFFL, 7f)
        stroke(tone.ring.toLong() and 0xFFFFFFFFL, 3f)
        if (animate) postInvalidateOnAnimation()
    }

    companion object { const val DURATION_MS = 600L }
}
