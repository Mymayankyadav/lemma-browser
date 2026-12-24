// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals.look

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.accessibility.AccessibilityManager
import android.widget.LinearLayout

/** Owned by the bar's vertical stack. Replacing a notice also replaces its timer and undo action. */
class LineNote(context: Context) : LinearLayout(context) {
    private val clock = LineClock(this)
    private val expire = Runnable { hide() }
    private var created = 0L
    private var editing = false

    init {
        visibility = GONE
        gravity = Gravity.CENTER_VERTICAL
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        setPadding(context.lineDp(20), context.lineDp(8), context.lineDp(6), 0)
        setBackgroundColor(LineFill.ground.of(context))
    }

    fun show(words: CharSequence, button: CharSequence? = null, action: (() -> Unit)? = null, icon: Int? = null) {
        removeCallbacks(expire)
        clock.cancel()
        removeAllViews()
        created = SystemClock.elapsedRealtime()
        if (icon != null) addView(context.lineIcon(icon, 24))
        addView(context.lineWords(words, LineType(17f, 22f, 500), balanced = true), weight().apply {
            marginStart = if (icon == null) 0 else context.lineDp(12)
            marginEnd = context.lineDp(12)
        })
        if (button != null && action != null) addView(LineButtons.button(context, button, LineButtons.Style.NOTE) {
            removeCallbacks(expire)
            removeAllViews()
            visibility = GONE
            action()
        })
        if (!editing) reveal()
    }

    fun editing(open: Boolean) {
        if (editing == open) return
        editing = open
        if (open) {
            clock.cancel()
            visibility = GONE
            removeCallbacks(expire)
        } else if (childCount > 0) {
            if (SystemClock.elapsedRealtime() - created > 10_000) removeAllViews() else reveal()
        }
    }

    private fun reveal() {
        visibility = VISIBLE
        alpha = 0f
        val rise = context.lineDp(LineMotion.number("distances.riseBar.px"))
        clock.play("say", "msg.h" to { p -> translationY = (1f - p) * rise }, "msg.o" to { p -> alpha = p })
        val timeout = LineMotion.ms("lineLives").toInt()
        val manager = context.getSystemService(AccessibilityManager::class.java)
        val duration = if (Build.VERSION.SDK_INT >= 29 && manager != null) {
            manager.getRecommendedTimeoutMillis(timeout, AccessibilityManager.FLAG_CONTENT_TEXT or
                AccessibilityManager.FLAG_CONTENT_CONTROLS or AccessibilityManager.FLAG_CONTENT_ICONS)
        } else timeout
        postDelayed(expire, duration.toLong())
    }

    fun hide() {
        removeCallbacks(expire)
        val old = alpha
        val y = translationY
        val rise = context.lineDp(LineMotion.number("distances.riseBar.px"))
        clock.play("unsay", "msg.h" to { p -> translationY = y + p * (rise - y) },
            "msg.o" to { p -> alpha = old * (1f - p) }) {
            visibility = GONE
            removeAllViews()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(expire)
        removeAllViews()
        visibility = GONE
    }
}
