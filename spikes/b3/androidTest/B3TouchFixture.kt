// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.graphics.Matrix
import android.graphics.PointF
import android.graphics.RectF
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import java.util.concurrent.FutureTask
import kotlin.math.abs

internal fun findGeckoView(root: View): GeckoView? {
    if (root is GeckoView) return root
    if (root is ViewGroup) {
        for (index in 0 until root.childCount) findGeckoView(root.getChildAt(index))?.let { return it }
    }
    return null
}

// The compositor can move before a DOM scroll event and its title report arrive.
internal fun GeckoSession.matchesDocumentScroll(position: PointF): Boolean {
    val clientOrigin = floatArrayOf(0f, 0f)
    val pagePosition = floatArrayOf(position.x, position.y)
    val transform = Matrix()
    getClientToSurfaceMatrix(transform)
    transform.mapPoints(clientOrigin)
    getPageToSurfaceMatrix(transform)
    transform.mapPoints(pagePosition)
    return abs(clientOrigin[0] - pagePosition[0]) <= 1f && abs(clientOrigin[1] - pagePosition[1]) <= 1f
}

internal fun <T> Instrumentation.onUi(action: () -> T): T {
    val task = FutureTask(action)
    runOnMainSync(task)
    return task.get()
}

internal fun GeckoView.queueText(
    instrumentation: Instrumentation,
    text: String,
    editorFocused: () -> Boolean,
    beforeCommit: () -> Unit = {},
): FutureTask<Boolean>? {
    if (!editorFocused()) return null
    val connection = plainTextConnection() ?: return null
    val inputHandler = connection.handler ?: handler ?: return null
    return FutureTask {
        val focused = if (Looper.myLooper() == Looper.getMainLooper()) editorFocused()
        else instrumentation.onUi(editorFocused)
        if (!focused || plainTextConnection() !== connection) false else {
            beforeCommit()
            connection.commitText(text, 1)
        }
    }.also { check(inputHandler.post(it)) }
}

private fun GeckoView.plainTextConnection(): InputConnection? {
    val editor = EditorInfo()
    val connection = onCreateInputConnection(editor) ?: return null
    val type = editor.inputType and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)
    // Focus may arrive before Gecko initializes the selection. Plain text has no special variation.
    return connection.takeIf {
        type == InputType.TYPE_CLASS_TEXT && editor.initialSelStart >= 0 && editor.initialSelEnd >= 0
    }
}

/** Observes input at the owned view without intercepting it. All observation state is UI-thread confined. */
internal class B3TouchFixture(private val view: GeckoView) {
    data class Delivery(
        val marked: Boolean,
        val action: Int,
        val downTime: Long,
        val touchscreen: Boolean,
        val pointerCount: Int,
        val local: PointF,
        val screen: PointF,
    )

    private val deliveries = mutableListOf<Delivery>()
    private var fixtureEvent: MotionEvent? = null

    val count: Int get() = deliveries.size

    init {
        // The sample leaves this listener unset. The exact, synchronous event marker is never sent to Gecko.
        view.setOnTouchListener { _, event ->
            val delivery = Delivery(
                event === fixtureEvent,
                event.actionMasked,
                event.downTime,
                event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN),
                event.pointerCount,
                PointF(event.x, event.y),
                PointF(event.rawX, event.rawY),
            )
            deliveries.add(delivery)
            if (delivery.action == MotionEvent.ACTION_DOWN || delivery.action == MotionEvent.ACTION_UP) {
                val source = if (delivery.marked) "fixture-command" else "unmarked-platform-input"
                Log.i("LemmaB3", "native_touch source=$source action=${MotionEvent.actionToString(delivery.action)}")
            }
            false
        }
    }

    fun since(index: Int): List<Delivery> = deliveries.subList(index, deliveries.size).toList()

    fun observedSingleGesture(marked: Boolean, target: RectF, downTime: Long?): Boolean {
        if (deliveries.size < 2) return false
        val down = deliveries.first()
        return down.action == MotionEvent.ACTION_DOWN && deliveries.last().action == MotionEvent.ACTION_UP &&
            (downTime == null || down.downTime == downTime) && target.contains(down.local.x, down.local.y) &&
            deliveries.subList(1, deliveries.lastIndex).all { it.action == MotionEvent.ACTION_MOVE } &&
            deliveries.all { it.marked == marked && it.touchscreen && it.pointerCount == 1 && it.downTime == down.downTime }
    }

    fun dispatch(downTime: Long, action: Int, local: PointF) {
        val origin = IntArray(2)
        view.getLocationOnScreen(origin)
        val screen = PointF(local.x + origin[0], local.y + origin[1])
        val event = pointerEvent(downTime, action, screen)
        event.offsetLocation(-origin[0].toFloat(), -origin[1].toFloat())
        val before = count
        check(fixtureEvent == null)
        fixtureEvent = event
        try {
            check(view.dispatchTouchEvent(event)) { "The owned fixture view refused action $action" }
        } finally {
            fixtureEvent = null
            event.recycle()
        }
        val delivery = since(before).single()
        check(delivery.marked && delivery.action == action && delivery.downTime == downTime && delivery.touchscreen &&
            delivery.local.near(local) && delivery.screen.near(screen)
        ) { "The owned view did not observe the marked fixture touch at its local and screen coordinates" }
    }

    fun close() {
        view.setOnTouchListener(null)
    }

    companion object {
        fun sendPlatformPointer(instrumentation: Instrumentation, downTime: Long, action: Int, screen: PointF) {
            val event = pointerEvent(downTime, action, screen)
            try {
                instrumentation.sendPointerSync(event)
            } finally {
                event.recycle()
            }
        }

        private fun pointerEvent(downTime: Long, action: Int, screen: PointF): MotionEvent =
            MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, screen.x, screen.y, 0).also {
                it.source = InputDevice.SOURCE_TOUCHSCREEN
            }

        private fun PointF.near(other: PointF): Boolean =
            abs(x - other.x) < 1 && abs(y - other.y) < 1
    }
}
