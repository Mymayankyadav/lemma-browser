// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.FrameLayout
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.approvals.look.LineEdge
import org.lemma.browser.approvals.look.LineFill
import org.lemma.browser.approvals.look.LineStrip
import org.lemma.browser.approvals.look.LineTypes
import org.lemma.browser.approvals.look.LineWords
import org.lemma.browser.approvals.look.lineAppearance
import org.lemma.browser.approvals.look.lineDp
import org.lemma.browser.approvals.look.lineShape

/** A non-interactive overlay. Never crop, transform or intercept the live browser's surface. */
internal class DriveRim(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Path()

    init {
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = GONE
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        edge.reset()
        val inset = context.lineDp(6).toFloat()
        val radius = context.lineDp(18).toFloat()
        if (w <= inset * 2 || h <= inset * 2) return
        edge.fillType = Path.FillType.EVEN_ODD
        edge.addRect(0f, 0f, w.toFloat(), h.toFloat(), Path.Direction.CW)
        edge.addRoundRect(RectF(inset, inset, w - inset, h - inset), radius, radius, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        paint.color = LineEdge.goldEdge.of(context)
        canvas.drawPath(edge, paint)
    }
}

/** Keep real native buttons for dispatch, accessibility and the protected Stop hit test. */
internal fun DriveChrome.createLineBand(
    mode: DriveMode,
    presentation: DriveBandPresentation,
    action: Button?,
    stopDescription: String,
    stop: () -> Unit,
    pausedAside: Boolean,
    activity: () -> Unit,
): V8DriveBand {
    val tone = when {
        presentation.amber -> LineStrip.State.NEEDS_OWNER
        mode == DriveMode.YOU_ARE_DRIVING && !pausedAside -> LineStrip.State.OWNER
        else -> LineStrip.State.WORK
    }
    fun Button.prepare(side: Int) = apply {
        lineDriveControl(text.toString())
        background = context.lineShape(LineFill.fieldButton, 26)
        lineAppearance(LineTypes.button, LineWords.buttonWords)
        setPadding(dp(side), dp(6), dp(side), dp(6))
    }
    val stopButton = button("Stop", stopDescription, danger = true, press = stop).prepare(4)
    val ring = FrameLayout(context).apply { visibility = View.GONE }
    val strip = LineStrip(
        context, tone, presentation.title, presentation.detail, null, null, stop,
        progress = ring, nativeAction = action?.prepare(12), nativeStop = stopButton,
    )
    strip.copy.apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        for (i in 0 until childCount) getChildAt(i).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    val frame = object : FrameLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            // Constrain only the scrolling explanation, even on a turned phone at 200% type.
            val max = MeasureSpec.getSize(heightMeasureSpec)
            val bounded = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.AT_MOST && max > 0)
                MeasureSpec.makeMeasureSpec(maxOf(max / 2, context.lineDp(184)).coerceAtMost(max), MeasureSpec.AT_MOST)
            else heightMeasureSpec
            super.onMeasure(widthMeasureSpec, bounded)
        }
    }
    frame.addView(strip, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    var shown: DriveStepProgress? = null
    val title = strip.copy.getChildAt(0) as android.widget.TextView
    return V8DriveBand(frame, stopButton, strip.copy, strip.explanation) { next ->
        if (title.text.toString() != next.title) title.text = next.title
        val step = next.progress
        if (shown != step) {
            shown = step
            ring.removeAllViews()
            ring.visibility = if (step == null) View.GONE else View.VISIBLE
            if (step != null) {
                val count = context.getString(org.lemma.browser.core.R.string.line_drive_step_count, step.step, step.total)
                ring.addView(LineStrip.progress(context, tone, step.step - 1, step.total, count, activity))
            }
        }
    }.also { it.update(presentation) }
}
