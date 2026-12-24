// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.R

/** The native surface absorbs taps, including taps on links and form controls. The page gets no click. */
internal class HideChooser(
    private val activity: Activity,
    private val page: View,
    privateMode: Boolean,
    count: Int,
    private val select: (String, Double, Double) -> Unit,
    private val confirm: (HiddenBox) -> Unit,
    revealAll: () -> Unit,
) : Dialog(activity) {
    private val panel = FrameLayout(activity)
    private val frame = View(activity)
    private val controls = ScrollView(activity)
    private val title = activity.lineWords(activity.getString(R.string.part_choose),
        LineType(26f, 29f, 640, -.39f), LineWords.white)
    private val more = adjust(true)
    private val less = adjust(false)
    private val save = action(R.string.part_save, true) {
        val current = selection ?: return@action
        busy()
        confirm(current)
    }
    private var selection: HiddenBox? = null
    private var waiting = false
    private var resize: ValueAnimator? = null

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        window?.apply {
            if (privateMode) addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }
        frame.background = activity.lineShape(null, 10, LineFill.marigold, 3)
        frame.visibility = View.INVISIBLE
        panel.addView(frame, FrameLayout.LayoutParams(1, 1))
        panel.setOnTouchListener { _, event ->
            if (!waiting && event.actionMasked == MotionEvent.ACTION_UP && event.pointerCount == 1 &&
                page.isShown && page.width > 0 && page.height > 0) {
                val where = IntArray(2)
                page.getLocationOnScreen(where)
                val x = (event.rawX - where[0]).toDouble() / page.width
                val y = (event.rawY - where[1]).toDouble() / page.height
                if (x >= 0 && x < 1 && y >= 0 && y < 1) {
                    busy()
                    select("choose", x, y)
                }
            }
            true
        }
        val sheet = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val side = dp(20)
            setPadding(side, side, side, side)
            background = activity.lineShape(LineFill.raised, 30).apply {
                val r = dp(30).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            addView(title)
            val words = if (privateMode) R.string.part_temporary else R.string.part_remember
            addView(activity.lineWords(activity.getString(words), LineTypes.read, LineWords.white))
            addView(row().apply {
                addView(more)
                addView(less, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(10) })
                addView(activity.lineWords(activity.getString(R.string.part_size),
                    LineType(17f, 22f), LineWords.white), weight())
                if (count > 0) addView(activity.lineWords(activity.getString(R.string.part_count, count),
                    LineTypes.smallButton, LineWords.white).apply {
                    minimumHeight = dp(48)
                    gravity = Gravity.CENTER
                    setOnClickListener { if (!waiting) { busy(); revealAll() } }
                }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            }, spaced(12))
            addView(row().apply {
                addView(action(R.string.part_cancel, false) { dismiss() })
                addView(save, weight())
            }, spaced(14))
        }
        controls.addView(sheet, MATCH_PARENT, WRAP_CONTENT)
        panel.addView(controls, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        setContentView(panel)
        mark(null)
    }

    override fun onStart() {
        super.onStart()
        window?.setLayout(MATCH_PARENT, MATCH_PARENT)
        controls.post {
            if (isShowing) {
                controls.translationY = controls.height.toFloat()
                animatePanel("hide.choose", 0f)
            }
        }
    }

    private fun animatePanel(name: String, y: Float, finish: () -> Unit = {}) {
        if (!ValueAnimator.areAnimatorsEnabled()) {
            controls.translationY = y
            finish()
            return
        }
        val timing = LineMotion.motions.getValue(name).part("panel.y")
        controls.animate().translationY(y).setDuration(timing.ms.toLong())
            .setInterpolator(curve(timing.curve)).withEndAction { finish() }.start()
    }

    private fun curve(name: String) = LineMotion.curves.getValue(name).let {
        PathInterpolator(it[0], it[1], it[2], it[3])
    }

    private fun dp(value: Int) = activity.lineDp(value)
    private fun row() = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun weight() = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(10) }
    private fun spaced(gap: Int) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(gap) }

    private fun adjust(larger: Boolean) = activity.lineIconButton(
        activity.getString(if (larger) R.string.part_more else R.string.part_less),
        if (larger) Signs.drawable.line_icon_plus else Signs.drawable.line_icon_minus,
        tint = LineWords.white, fill = LineFill.raisedDisc,
    ) {
        busy()
        select(if (larger) "more" else "less", 0.0, 0.0)
    }

    private fun action(label: Int, primary: Boolean, onTap: () -> Unit) =
        activity.lineWords(activity.getString(label), LineTypes.button,
            if (primary) LineWords.onGold else LineWords.white).apply {
            minimumHeight = dp(52)
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(7), dp(20), dp(7))
            background = if (primary) activity.lineShape(LineFill.marigold, 26)
                else activity.lineShape(null, 26, LineEdge.raisedChipEdge, 2)
            setOnClickListener { onTap() }
        }

    private fun View.enable(allowed: Boolean) {
        isEnabled = allowed
        alpha = if (allowed) 1f else .5f
    }

    private fun busy() {
        waiting = true
        more.enable(false)
        less.enable(false)
        save.enable(false)
    }

    fun mark(box: HiddenBox?) {
        waiting = false
        more.enable(box?.more == true)
        less.enable(box?.less == true)
        save.enable(box != null)
        title.setText(if (box == null) R.string.part_choose else R.string.part_box)
        selection = box
        resize?.cancel()
        if (box == null) {
            frame.visibility = View.INVISIBLE
            return
        }
        val here = IntArray(2)
        val there = IntArray(2)
        panel.getLocationOnScreen(here)
        page.getLocationOnScreen(there)
        val dx = there[0] - here[0]
        val dy = there[1] - here[1]
        val to = RectF(
            dx + box.left.coerceIn(0f, 1f) * page.width, dy + box.top.coerceIn(0f, 1f) * page.height,
            dx + box.right.coerceIn(0f, 1f) * page.width, dy + box.bottom.coerceIn(0f, 1f) * page.height,
        )
        val from = RectF(frame.x, frame.y, frame.x + frame.width, frame.y + frame.height)
        fun draw(fraction: Float) {
            fun mix(a: Float, b: Float) = a + fraction * (b - a)
            frame.x = mix(from.left, to.left)
            frame.y = mix(from.top, to.top)
            frame.layoutParams = FrameLayout.LayoutParams(
                mix(from.width(), to.width()).toInt().coerceAtLeast(1),
                mix(from.height(), to.height()).toInt().coerceAtLeast(1),
            )
        }
        if (frame.visibility == View.VISIBLE && ValueAnimator.areAnimatorsEnabled()) {
            val timing = LineMotion.motions.getValue("hide.more").part("hb.width")
            resize = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = timing.ms.toLong()
                interpolator = curve(timing.curve)
                addUpdateListener { draw(it.animatedValue as Float) }
                start()
            }
        } else draw(1f)
        frame.visibility = View.VISIBLE
    }

    fun finishChoice() {
        frame.visibility = View.GONE
        animatePanel("hide.goes", controls.height.toFloat()) { dismiss() }
    }

    override fun dismiss() {
        resize?.cancel()
        controls.animate().cancel()
        super.dismiss()
    }
}
