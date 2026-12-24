// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals.look

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import org.lemma.browser.core.R

/** Only the middle scrolls. A downward drag is taken over when that content reaches the top. */
class LineSheet @JvmOverloads constructor(
    context: Context,
    title: CharSequence,
    private val content: View,
    subtitle: CharSequence? = null,
    footer: View? = null,
    private val opener: View? = null,
    private val assistant: Boolean = false,
    private val viewportHeight: Int? = null,
) : Dialog(context) {
    private val backdrop = FrameLayout(context)
    private val scrim = View(context)
    private val heading = context.lineWords(title, if (assistant) LineTypes.assistant else LineTypes.sheet, balanced = true)
    private val handle = View(context).apply { background = context.lineShape(LineFill.handle, 3); alpha = .32f }
    private val scroll = ScrollView(context).apply {
        if (viewportHeight == null) addView(content, MATCH_PARENT, WRAP_CONTENT)
    }
    private val sheet = object : LinearLayout(context) {
        private var down = 0f
        private var last = 0L
        private var dragging = false
        private var bodyGesture = false
        private var start = 0f

        override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
            if (alongside) return false
            // A composer owns the rest of the viewport and scrolls its own conversation.
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                bodyGesture = viewportHeight != null && event.y >= content.top
            }
            if (bodyGesture) return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    down = event.rawY
                    last = event.eventTime
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (scroll.canScrollVertically(-1)) down = event.rawY
                    if (event.rawY - down > context.lineDp(LineMotion.number("distances.touchMoves.px"))) {
                        start = translationY
                        dragging = true
                        clock.cancel()
                        return true
                    }
                }
            }
            return false
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!dragging) return super.onTouchEvent(event)
            val dy = event.rawY - down
            translationY = (start + dy).coerceIn(0f, height.toFloat())
            scrim.alpha = 1f - translationY / height.coerceAtLeast(1)
            when (event.actionMasked) {
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val speed = dy / context.resources.displayMetrics.density / (event.eventTime - last).coerceAtLeast(1)
                    dragging = false
                    if (event.actionMasked == MotionEvent.ACTION_UP &&
                        (dy > height * LineMotion.number("distances.pullSheetDown.share") ||
                            speed > LineMotion.number("distances.pullSheetDown.orSpeed"))
                    ) dismiss() else move(true)
                }
            }
            return true
        }
    }
    private val clock = LineClock(backdrop)
    private var leaving = false
    private var alongside = false
    private var headingRow: LinearLayout? = null
    val acceptingInput: Boolean get() = isShowing && !leaving

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        val wide = context.resources.configuration.screenWidthDp >= 700
        backdrop.setPadding(0, context.lineDp(44), 0, if (wide) context.lineDp(16) else 0)
        backdrop.clipToPadding = false
        val shade = if (assistant) (if (context.lineNight) .6f else .42f) else (if (context.lineNight) .72f else .5f)
        val scrimColour = LineFill.scrim.of(context) and 0xffffff or ((shade * 255).toInt() shl 24)
        scrim.setBackgroundColor(scrimColour)
        scrim.setOnClickListener { dismiss() }
        scrim.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        backdrop.addView(scrim, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply {
            topMargin = -backdrop.paddingTop
            bottomMargin = -backdrop.paddingBottom
        })
        sheet.apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            lineBox(title)
            val radius = context.lineDp(30).toFloat()
            background = context.lineShape(LineFill.sheet, 30).apply {
                if (!wide) cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
            }
            clipToOutline = true
            handle.visibility = if (wide) View.GONE else View.VISIBLE
            addView(handle, LinearLayout.LayoutParams(context.lineDp(44), context.lineDp(5)).apply {
                topMargin = context.lineDp(8)
                gravity = Gravity.CENTER_HORIZONTAL
            })
            val header = context.row().apply {
                setPadding(context.lineDp(20), context.lineDp(if (wide) 16 else 3), context.lineDp(10), context.lineDp(8))
                addView(context.column().apply {
                    addView(heading, full())
                    if (subtitle != null) addView(context.lineWords(subtitle, LineTypes.second, LineWords.quiet), full())
                }, weight())
                addView(context.lineIconButton(context.getString(R.string.line_close), R.drawable.line_icon_close,
                    if (assistant) 24 else 25) { dismiss() })
            }
            headingRow = header
            addView(header, full())
            if (viewportHeight != null) {
                addView(content, LinearLayout.LayoutParams(MATCH_PARENT, viewportHeight, 1f))
            } else {
                scroll.inset(20, 0)
                addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
            }
            if (footer != null) addView(footer, full()) else setPadding(0, 0, 0, context.lineDp(if (assistant) 12 else 24))
        }
        val width = when {
            wide -> context.lineDp(440)
            context.resources.configuration.screenWidthDp > 560 -> context.lineDp(560)
            else -> MATCH_PARENT
        }
        backdrop.addView(sheet, FrameLayout.LayoutParams(width, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        setContentView(backdrop)
        window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setWindowAnimations(0)
            setLayout(MATCH_PARENT, MATCH_PARENT)
        }
    }

    /** Reuses the open conversation and its editor when the available window becomes wide or narrow. */
    fun tabletSide(width: Int?, height: Int = MATCH_PARENT, top: Int = 0) {
        val side = width != null
        if (!side && !alongside) return
        alongside = side
        val wide = context.resources.configuration.screenWidthDp >= 700
        backdrop.setPadding(0, if (side) 0 else context.lineDp(44), 0,
            if (!side && wide) context.lineDp(16) else 0)
        scrim.visibility = if (side) View.GONE else View.VISIBLE
        handle.visibility = if (side || wide) View.GONE else View.VISIBLE
        val radius = context.lineDp(30).toFloat()
        sheet.background = context.lineShape(if (side) LineFill.band else LineFill.sheet, if (side) 0 else 30).apply {
            if (!side && !wide) cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
        }
        headingRow?.setPadding(context.lineDp(if (side) 24 else 20),
            context.lineDp(if (side) 22 else if (wide) 16 else 3),
            context.lineDp(if (side) 12 else 10), context.lineDp(if (side) 12 else 8))
        val normalWidth = when {
            wide -> context.lineDp(440)
            context.resources.configuration.screenWidthDp > 560 -> context.lineDp(560)
            else -> MATCH_PARENT
        }
        sheet.layoutParams = FrameLayout.LayoutParams(if (side) MATCH_PARENT else normalWidth,
            if (side) MATCH_PARENT else WRAP_CONTENT,
            if (side) Gravity.TOP or Gravity.END else Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        window?.apply {
            if (side) addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
            else clearFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
            setGravity(if (side) Gravity.TOP or Gravity.END else Gravity.CENTER)
            attributes = attributes.apply { y = if (side) top else 0 }
            setLayout(width ?: MATCH_PARENT, if (side) height else MATCH_PARENT)
        }
    }

    /** Bound the entire answer, including its heading. Only the inner conversation scrolls. */
    fun besideWords(screenTop: Int, height: Int) {
        if (viewportHeight == null || alongside) return
        val origin = IntArray(2).also(backdrop::getLocationOnScreen)
        val margins = sheet.layoutParams as FrameLayout.LayoutParams
        margins.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        margins.topMargin = screenTop - origin[1] - backdrop.paddingTop
        margins.height = height
        sheet.layoutParams = margins
        scrim.visibility = View.INVISIBLE
    }

    fun viewport(height: Int) {
        if (viewportHeight == null) return
        val params = content.layoutParams
        if (params.height != height) {
            params.height = height
            content.layoutParams = params
        }
    }

    fun replaceTitle(words: CharSequence) {
        heading.lineText(words, if (assistant) LineTypes.assistant else LineTypes.sheet,
            LineWords.words.of(context), context.fonts())
        heading.lineBox(words)
        sheet.lineBox(words)
        scroll.scrollTo(0, 0)
        heading.requestFocus()
    }

    override fun onStart() {
        super.onStart()
        leaving = false
        heading.isFocusableInTouchMode = true
        heading.requestFocus()
        scrim.alpha = 0f
        sheet.alpha = 0f
        backdrop.post {
            if (!isShowing || leaving) return@post
            sheet.translationY = sheet.height.toFloat()
            sheet.alpha = 1f
            move(true)
        }
    }

    /** Retire the sheet before a host-owned approval, file picker or account action opens its window. */
    fun dismissImmediately() {
        if (!isShowing) return
        leaving = true
        clock.cancel()
        super.dismiss()
        opener?.requestFocus()
    }

    override fun dismiss() {
        if (!isShowing || leaving) return
        leaving = true
        move(false)
    }

    private fun move(open: Boolean) {
        val y = sheet.translationY
        val alpha = scrim.alpha
        val endY = if (open) 0f else sheet.height.toFloat()
        val endAlpha = if (open) 1f else 0f
        clock.play(if (open) "sheet.up" else "sheet.down",
            "sheet.h" to { p -> sheet.translationY = y + p * (endY - y) },
            "scrim" to { p -> scrim.alpha = alpha + p * (endAlpha - alpha) },
        ) {
            if (!open) {
                super.dismiss()
                opener?.requestFocus()
            }
        }
    }
}
