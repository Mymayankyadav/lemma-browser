// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.animation.ValueAnimator
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import android.test.InstrumentationTestCase
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.approvals.look.LineTiles

/** Synthetic native rows. The owner changes its list before the animation is started. */
@Suppress("DEPRECATION")
class B69AwayMotionTest : InstrumentationTestCase() {
    private class Scene(val activity: LinePartsActivity) {
        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val viewport = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val motion = LineTiles.Away(root, viewport)
        val rows = linkedMapOf<String, View>()
        var completions = 0

        init {
            root.addView(viewport, LinearLayout.LayoutParams(-1, 0, 1f))
            activity.setContentView(root)
        }

        fun row(key: String) = TextView(activity).apply {
            text = key
            setTextColor(Color.BLACK)
            setBackgroundColor(Color.WHITE)
            viewport.addView(this, LinearLayout.LayoutParams(-1, 80))
            rows[key] = this
        }

        fun replace(keys: List<String>) {
            rows.clear()
            viewport.removeAllViews()
            keys.forEach(::row)
        }

        fun notice() = TextView(activity).apply {
            text = "Three pages put away. Bring back"
            root.addView(this, LinearLayout.LayoutParams(-1, 52))
        }

        fun layout() {
            val width = root.width.coerceAtLeast(320)
            val height = root.height.coerceAtLeast(480)
            root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, width, height)
        }

        fun start(message: View?) {
            motion.play(rows.toMap(), message) { completions++ }
            layout()
            root.viewTreeObserver.dispatchOnPreDraw()
        }
    }

    private fun scene(test: (Scene) -> Unit) {
        val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, LinePartsActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as LinePartsActivity
        var scene: Scene? = null
        try {
            instrumentation.runOnMainSync { scene = Scene(activity) }
            instrumentation.waitForIdleSync()
            var result: Result<Unit>? = null
            instrumentation.runOnMainSync { result = runCatching { test(checkNotNull(scene)) } }
            checkNotNull(result).getOrThrow()
        } finally {
            instrumentation.runOnMainSync { scene?.motion?.finish(); activity.finish() }
        }
    }

    fun testAllChosenRowsLeaveTogetherAndFinishReleasesThemOnce() = scene { s ->
        val selected = setOf("t:one", "t:two", "t:three")
        s.replace(selected.toList() + "t:stays")
        s.layout()
        val old = selected.map { s.rows.getValue(it) }
        s.motion.begin(s.rows.toMap(), selected, false)
        s.replace(listOf("t:stays"))
        val message = s.notice()
        s.start(message)
        assertEquals(listOf("t:stays"), s.rows.keys.toList())
        if (ValueAnimator.areAnimatorsEnabled()) {
            assertTrue(s.motion.running)
            old.forEach { assertNotNull(it.parent); assertNotSame(s.viewport, it.parent) }
            assertEquals(0f, message.alpha, 0f)
        } else assertEquals(1, s.completions)
        s.motion.finish()
        s.motion.finish()
        assertFalse(s.motion.running)
        assertEquals(1, s.completions)
        old.forEach { assertNull(it.parent); assertNull(it.clipBounds) }
        assertEquals(52, message.layoutParams.height)
        assertEquals(1f, message.alpha, 0f)
        assertEquals(0f, s.rows.getValue("t:stays").translationY, 0f)
    }

    fun testBringBackStartsAtDisplayedRowsAndNoticeThenRestoresProperties() = scene { s ->
        val keys = setOf("t:one", "t:two", "t:three")
        s.replace(keys.toList() + "t:stays")
        s.layout()
        val old = keys.map { s.rows.getValue(it) as TextView }
        s.motion.begin(s.rows.toMap(), keys, false)
        s.replace(listOf("t:stays"))
        val message = s.notice()
        s.start(message)
        if (ValueAnimator.areAnimatorsEnabled()) {
            // Put real native properties at an intermediate displayed state without a wall-clock race.
            old.forEach { it.clipBounds = Rect(0, 0, it.width, 31); it.setTextColor(Color.argb(102, 0, 0, 0)) }
            message.layoutParams = message.layoutParams.apply { height = 18 }
            message.alpha = .4f
            s.motion.begin(s.rows.toMap(), keys, true, message, message)
            s.replace(keys.toList() + "t:stays")
            s.start(message)
            keys.forEach {
                val row = s.rows.getValue(it) as TextView
                assertEquals(31, checkNotNull(row.clipBounds).bottom)
                assertEquals(102, Color.alpha(row.currentTextColor))
            }
            assertEquals(18, message.layoutParams.height)
            assertEquals(.4f, message.alpha, 0f)
            s.motion.finish()
            assertEquals(2, s.completions)
            keys.forEach {
                val row = s.rows.getValue(it) as TextView
                assertNull(row.clipBounds)
                assertEquals(Color.BLACK, row.currentTextColor)
                assertEquals(0f, row.translationY, 0f)
            }
        } else {
            assertFalse(s.motion.running)
            assertEquals(1, s.completions)
        }
    }

    fun testDetachingBeforeTheNextDrawEndsThePendingTransition() = scene { s ->
        s.replace(listOf("t:one", "t:stays"))
        s.layout()
        s.motion.begin(s.rows.toMap(), setOf("t:one"), false)
        s.replace(listOf("t:stays"))
        val message = s.notice()
        s.motion.play(s.rows.toMap(), message) { s.completions++ }
        s.activity.setContentView(View(s.activity))
        assertFalse(s.motion.running)
        assertEquals(1, s.completions)
        assertEquals(1f, message.alpha, 0f)
        assertEquals(52, message.layoutParams.height)
    }
}
