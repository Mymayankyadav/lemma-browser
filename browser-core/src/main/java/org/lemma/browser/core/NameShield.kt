// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.annotation.TargetApi
import android.app.Activity
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Window
import android.view.WindowManager

/** The parts of a window that decide what a screenshot or the Recents picture can hold. */
interface ShieldedWindow {
    fun protect(on: Boolean)
    /** Runs [task] on the UI thread once a frame drawn after this call is on the screen; never, if none is drawn. */
    fun afterNextFrame(task: () -> Unit)
}

/**
 * B60: Private names may stand in a Personal window only while Android withholds that window from screenshots and
 * Recents. The protection comes one drawn frame before the names and leaves only after a frame without them. It
 * changes the live window, so nothing is rebuilt.
 */
class NameShield(private val window: ShieldedWindow) {
    private enum class State { OFF, RISING, UP, FALLING }

    private var state = State.OFF
    /** A frame with the protection is on the screen. Another reason's flag does not count: it may be new as well. */
    private var covered = false
    private var turn = 0

    /** Names may be on the screen now. */
    val up: Boolean get() = state == State.UP

    /** Protects the window, then calls [ready]. A later [raise] or [lower] replaces a call that is still waiting. */
    fun raise(ready: () -> Unit) {
        if (state == State.UP) {
            ready()
            return
        }
        val current = ++turn
        if (state == State.OFF) window.protect(true)
        if (covered) {
            state = State.UP
            ready()
            return
        }
        state = State.RISING
        window.afterNextFrame {
            if (current != turn) return@afterNextFrame
            covered = true
            state = State.UP
            ready()
        }
    }

    /** Call after every view has let go of the names. */
    fun lower() {
        if (state == State.OFF || state == State.FALLING) return
        state = State.FALLING
        val current = ++turn
        window.afterNextFrame {
            if (current != turn) return@afterNextFrame
            state = State.OFF
            covered = false
            window.protect(false)
        }
    }
}

/**
 * One window has one protection flag and may have several reasons for it. The flag goes with the last reason, and a
 * flag that the host set before the first one stays. UI thread only.
 */
class WindowProtection(private val read: () -> Boolean, private val write: (Boolean) -> Unit) {
    private val reasons = mutableSetOf<Any>()
    private var hosts = false

    fun hold(reason: Any) {
        if (reasons.isEmpty()) hosts = read()
        if (reasons.add(reason) && !hosts) write(true)
    }

    fun release(reason: Any) {
        if (reasons.remove(reason) && reasons.isEmpty() && !hosts) write(false)
    }

    companion object {
        /** Kept on the window itself, so that it lives exactly as long. */
        fun of(window: Window): WindowProtection = window.decorView.getTag(R.id.b60_window_protection) as? WindowProtection
            ?: WindowProtection({ window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0 }) { on ->
                window.setFlags(if (on) WindowManager.LayoutParams.FLAG_SECURE else 0, WindowManager.LayoutParams.FLAG_SECURE)
            }.also { window.decorView.setTag(R.id.b60_window_protection, it) }
    }
}

@TargetApi(Build.VERSION_CODES.Q)
class ActivityShieldedWindow(private val activity: Activity) : ShieldedWindow {
    private val main = Handler(Looper.getMainLooper())
    private val protection get() = WindowProtection.of(activity.window)

    override fun protect(on: Boolean) = if (on) protection.hold(this) else protection.release(this)

    override fun afterNextFrame(task: () -> Unit) {
        val decor = activity.window.decorView
        // Committed means handed to the compositor. The pause lets it replace the older frame on the screen as well.
        decor.viewTreeObserver.registerFrameCommitCallback { main.postDelayed(task, SETTLE_MILLIS) }
        decor.invalidate()
    }

    private companion object {
        const val SETTLE_MILLIS = 50L
    }
}
