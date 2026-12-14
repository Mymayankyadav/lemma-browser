// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Build
import android.os.SystemClock
import android.view.View
import org.lemma.browser.agent.approval.B48StepSummary
import org.lemma.browser.agent.visual.DriveScreenshot

/** Only accepts geometry from the exact checked screenshot, not page-supplied pixel data. */
internal fun B48StepSummary.matchesScreenshot(shot: DriveScreenshot): Boolean =
    screenshot == shot.ref && shot.scale.isFinite() && shot.scale > 0f &&
        shot.width > 0 && shot.height > 0 && shot.viewWidth > 0 && shot.viewHeight > 0 &&
        point?.let(shot::contains) == true && (end == null || shot.contains(end))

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
            else canvas.drawCircle(startX, startY, 24f * density, paint)
        }
        stroke(colors.surfaceRaised, 5f)
        stroke(colors.trustAi, 3f)
        if (animate) postInvalidateOnAnimation()
    }

    companion object { const val DURATION_MS = 600L }
}
