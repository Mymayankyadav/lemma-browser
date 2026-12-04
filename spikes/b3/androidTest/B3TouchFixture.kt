// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.graphics.PointF
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import org.mozilla.geckoview.GeckoView
import kotlin.math.abs

/** Observes input at the owned view without intercepting it. All observation state is UI-thread confined. */
internal class B3TouchFixture(private val view: GeckoView) {
    data class Delivery(
        val marked: Boolean,
        val action: Int,
        val downTime: Long,
        val touchscreen: Boolean,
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
