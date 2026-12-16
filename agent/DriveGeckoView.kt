// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent

import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PointF
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.SparseArray
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewStructure
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import android.view.autofill.AutofillValue
import android.widget.FrameLayout
import org.lemma.browser.agent.approval.PasskeyPrompt
import org.mozilla.geckoview.Autofill
import org.mozilla.geckoview.GeckoView
import java.lang.ref.WeakReference

class AndroidDriveScheduler : DriveScheduler {
    private val handler = Handler(Looper.getMainLooper())
    override fun nowMillis(): Long = SystemClock.elapsedRealtime()

    override fun after(delayMillis: Long, action: () -> Unit): AutoCloseable {
        val task = Runnable(action)
        handler.postDelayed(task, delayMillis)
        return AutoCloseable { handler.removeCallbacks(task) }
    }

    override fun dispatch(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else handler.post(action)
    }
}

/** Owner input enters through dispatch. The runner uses the owned Gecko input path below dispatch. */
class DriveGeckoView(context: Context) : GeckoView(context) {
    internal var ownerAction: ((PauseReason) -> Unit)? = null
    internal var windowFocusAction: ((Boolean) -> Unit)? = null
    internal var detachedAction: (() -> Unit)? = null
    internal var securePromptOwnsFocus: (() -> Boolean)? = null
    private var keyboardMode = DriveMode.YOU_ARE_DRIVING
    private var handOffInput = false

    internal val ownerKeyboardAllowed: Boolean get() = when (keyboardMode) {
        DriveMode.DRIVING, DriveMode.WAITING_FOR_YOU -> false
        DriveMode.YOUR_TURN -> handOffInput
        DriveMode.YOU_ARE_DRIVING, DriveMode.STOPPED -> true
    }

    internal fun updateKeyboardMode(mode: DriveMode) {
        keyboardMode = mode
        handOffInput = false
    }

    internal var secureAutofillOnly = false
    private var secureAutofill: AutofillGate? = null
    private var autofillStructure: AutofillStructure? = null

    private class AutofillStructure(val session: WeakReference<Autofill.Session>, val id: Int) {
        fun matches(gate: AutofillGate) = session.get() === gate.session && id == gate.id
    }

    private class AutofillGate(
        val session: Autofill.Session,
        val id: Int,
        val submit: (() -> Boolean) -> Unit,
        var received: Boolean = false,
    )

    internal fun armSecureAutofill(
        session: Autofill.Session,
        id: Int,
        submit: (() -> Boolean) -> Unit,
    ): AutoCloseable {
        check(secureAutofillOnly && secureAutofill == null)
        val gate = AutofillGate(session, id, submit)
        secureAutofill = gate
        return AutoCloseable {
            if (secureAutofill === gate) {
                secureAutofill = null
                if (autofillStructure?.matches(gate) == true) autofillStructure = null
            }
        }
    }

    override fun onProvideAutofillVirtualStructure(structure: ViewStructure, flags: Int) {
        val source = if (secureAutofillOnly) session?.autofillSession else null
        val identity = source?.focusedData?.id
        super.onProvideAutofillVirtualStructure(structure, flags)
        if (secureAutofillOnly) {
            autofillStructure = if (source != null && identity != null && session?.autofillSession === source) {
                AutofillStructure(WeakReference(source), identity)
            } else null
        }
    }

    override fun autofill(values: SparseArray<AutofillValue>) {
        if (!secureAutofillOnly) {
            super.autofill(values)
            return
        }
        val gate = secureAutofill ?: return
        if (gate.received || autofillStructure?.matches(gate) != true || session?.autofillSession !== gate.session) return
        val approved = values[gate.id] ?: return
        gate.received = true
        // Keep the Android value opaque and forward only the approved virtual field.
        gate.submit {
            if (secureAutofill !== gate || autofillStructure?.matches(gate) != true || session?.autofillSession !== gate.session) {
                false
            } else {
                val scoped = SparseArray<AutofillValue>(1)
                scoped.put(gate.id, approved)
                super.autofill(scoped)
                true
            }
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) handOffInput = true
        ownerAction?.invoke(PauseReason.TOUCH)
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_SCROLL) ownerAction?.invoke(PauseReason.TOUCH)
        return super.dispatchGenericMotionEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) handOffInput = true
        ownerAction?.invoke(PauseReason.KEY)
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyPreIme(keyCode: Int, event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) handOffInput = true
        ownerAction?.invoke(PauseReason.KEY)
        return super.onKeyPreIme(keyCode, event)
    }

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider? {
        val provider = super.getAccessibilityNodeProvider() ?: return null
        if (keyboardMode != DriveMode.YOUR_TURN || handOffInput) return provider
        // TalkBack and Switch Access can activate a Gecko virtual editor without a touch or key.
        return object : AccessibilityNodeProvider() {
            override fun performAction(id: Int, action: Int, args: Bundle?): Boolean {
                val handled = provider.performAction(id, action, args)
                if (handled) when (action) {
                    AccessibilityNodeInfo.ACTION_FOCUS, AccessibilityNodeInfo.ACTION_CLICK,
                    AccessibilityNodeInfo.ACTION_LONG_CLICK, AccessibilityNodeInfo.ACTION_SET_TEXT,
                    AccessibilityNodeInfo.ACTION_PASTE -> handOffInput = true
                }
                return handled
            }
            override fun createAccessibilityNodeInfo(id: Int) = provider.createAccessibilityNodeInfo(id)
            override fun findAccessibilityNodeInfosByText(text: String?, id: Int) = provider.findAccessibilityNodeInfosByText(text, id)
            override fun findFocus(focus: Int) = provider.findFocus(focus)
            override fun addExtraDataToAccessibilityNodeInfo(id: Int, info: AccessibilityNodeInfo, key: String, args: Bundle?) =
                provider.addExtraDataToAccessibilityNodeInfo(id, info, key, args)
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        windowFocusAction?.invoke(hasWindowFocus)
    }

    override fun onDetachedFromWindow() {
        detachedAction?.invoke()
        super.onDetachedFromWindow()
    }

    internal fun touch(downTime: Long, action: Int, point: PointF): Boolean =
        touch(downTime, action, point, SystemClock.uptimeMillis())

    internal fun touch(downTime: Long, action: Int, point: PointF, eventTime: Long): Boolean {
        val location = IntArray(2)
        getLocationOnScreen(location)
        val event = MotionEvent.obtain(
            downTime, eventTime, action, point.x + location[0], point.y + location[1], 0,
        )
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        event.offsetLocation(-location[0].toFloat(), -location[1].toFloat())
        return try {
            super.onTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    /**
     * B48 Part C · one native key event, as a hardware keyboard would deliver it. It goes straight to Gecko's key
     * handling, past this view's own Owner-input hooks, so a key Claude presses never pauses Drive as an Owner key does.
     * The caller has already verified the recipient and armed the page's key boundary.
     */
    internal fun key(downTime: Long, action: Int, keyCode: Int, metaState: Int): Boolean {
        val event = KeyEvent(downTime, SystemClock.uptimeMillis(), action, keyCode, 0, metaState,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
        return if (action == KeyEvent.ACTION_DOWN) super.onKeyDown(keyCode, event) else super.onKeyUp(keyCode, event)
    }

    internal fun focusEditorAt(point: PointF): Boolean {
        // Touch targeting can reach the previous editor's caret handle over a neighboring
        // field. Gecko routes a native mouse button to the proved point without touch adjustment.
        val pointer = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_MOUSE
        }
        val coords = MotionEvent.PointerCoords().apply {
            x = point.x
            y = point.y
        }
        val down = SystemClock.uptimeMillis()
        fun dispatch(action: Int, buttons: Int): Boolean {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1, arrayOf(pointer),
                arrayOf(coords), 0, buttons, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
            return try { super.onTouchEvent(event) } finally { event.recycle() }
        }
        return dispatch(MotionEvent.ACTION_DOWN, MotionEvent.BUTTON_PRIMARY) && dispatch(MotionEvent.ACTION_UP, 0)
    }

    internal fun keyboardVisible(): Boolean {
        val insets = rootWindowInsets ?: return false
        if (Build.VERSION.SDK_INT >= 30) return insets.isVisible(WindowInsets.Type.ime())
        val visible = Rect()
        getWindowVisibleDisplayFrame(visible)
        val root = rootView
        return root.height - visible.height() - insets.stableInsetTop - insets.stableInsetBottom >
            100 * resources.displayMetrics.density
    }
}

/** Routes input aimed at owner chrome through the same gate as input aimed at Gecko. */
class DriveInputFrame(
    context: Context,
    private val ownerAction: (PauseReason) -> Unit,
    private val touchCommand: (MotionEvent) -> Boolean = { false },
    private val keyCommand: (KeyEvent) -> Boolean = { false },
) : FrameLayout(context) {
    private var handledGesture = false

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            handledGesture = touchCommand(event)
            if (!handledGesture) ownerAction(PauseReason.TOUCH)
        }
        if (handledGesture) {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                handledGesture = false
            }
            return true
        }
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_SCROLL) ownerAction(PauseReason.TOUCH)
        return super.dispatchGenericMotionEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (keyCommand(event)) return true
            ownerAction(PauseReason.KEY)
        }
        return super.dispatchKeyEvent(event)
    }
}

/** Bind to the browser activity and close with the seat. Supply the seat's current native passkey review. */
class DriveLifecycle(
    private val activity: Activity,
    private val view: DriveGeckoView,
    private val passkeyApproval: () -> PasskeyPrompt?,
    private val onBrowserAvailable: () -> Unit,
    private val pause: (PauseReason) -> Unit,
) : Application.ActivityLifecycleCallbacks, AutoCloseable {
    constructor(activity: Activity, view: DriveGeckoView, pause: (PauseReason) -> Unit) :
        this(activity, view, { null }, {}, pause)

    private var resumed = activity.hasWindowFocus()
    private var closed = false
    private var windowExitPending = false
    internal var onWindowExit: () -> Unit = {}
    private val windowEvents = Handler(Looper.getMainLooper())
    private var keyboard = view.keyboardVisible()
    private val keyguard = activity.getSystemService(KeyguardManager::class.java)
    private val power = activity.getSystemService(PowerManager::class.java)
    private val keyboardObserver = ViewTreeObserver.OnGlobalLayoutListener {
        val visible = view.keyboardVisible()
        if (visible != keyboard) {
            keyboard = visible
            if (visible && (view.hasWindowFocus() || !waitingForAuthenticator())) pause(exitReason(PauseReason.KEYBOARD))
            if (!visible) notifyAvailable()
        }
    }
    private val lockObserver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) pause(PauseReason.LOCKED)
        }
    }

    init {
        activity.application.registerActivityLifecycleCallbacks(this)
        activity.registerReceiver(lockObserver, IntentFilter(Intent.ACTION_SCREEN_OFF))
        activity.window.decorView.viewTreeObserver.addOnGlobalLayoutListener(keyboardObserver)
        view.ownerAction = pause
        view.detachedAction = { leaveWindow(PauseReason.LEFT) }
        view.windowFocusAction = ::windowFocusChanged
    }

    private fun windowFocusChanged(focused: Boolean) {
        if (focused) {
            passkeyApproval()?.observeWindowFocus(true)
            notifyAvailable()
        } else if (waitingForAuthenticator()) {
            passkeyApproval()?.observeWindowFocus(false)
        } else {
            val reason = lifecycleReason(PauseReason.WINDOW_FOCUS)
            if (reason == PauseReason.WINDOW_FOCUS) pause(reason)
            else leaveWindow(reason)
        }
    }

    // Android is traversing the view hierarchy when Gecko dispatches a window event.
    // Retire input authority now and let the state change redraw the chrome after traversal.
    private fun leaveWindow(reason: PauseReason) {
        if (windowExitPending) return
        windowExitPending = true
        onWindowExit()
        windowEvents.post {
            try {
                if (!closed) pause(exitReason(reason))
            } finally {
                windowExitPending = false
            }
        }
    }

    private fun notifyAvailable() {
        windowEvents.post { if (isAvailable()) onBrowserAvailable() }
    }

    // A18's SystemUI window can take focus and open its own keyboard while the
    // activity stays resumed. Only the current sheet's signing attempt can wait.
    private fun waitingForAuthenticator(): Boolean = eligibleWindow() && passkeyApproval()?.awaitingNativeWindow == true

    private fun lifecycleReason(reason: PauseReason): PauseReason {
        val actual = if (activity.isFinishing || activity.isDestroyed) PauseReason.LEFT else exitReason(reason)
        val trusted = runCatching { view.securePromptOwnsFocus?.invoke() == true }.getOrDefault(false)
        return driveLifecycleReason(actual, trusted)
    }

    private fun exitReason(fallback: PauseReason): PauseReason = when {
        activity.isInPictureInPictureMode -> PauseReason.PICTURE_IN_PICTURE
        !power.isInteractive || keyguard.isKeyguardLocked -> PauseReason.LOCKED
        else -> fallback
    }

    private fun eligibleWindow(): Boolean = !closed && !windowExitPending && resumed && !activity.isFinishing && !activity.isDestroyed &&
        !activity.isInPictureInPictureMode && power.isInteractive && !keyguard.isKeyguardLocked &&
        view.isAttachedToWindow && view.windowVisibility == View.VISIBLE && view.isShown && view.isEnabled

    fun isAvailable(): Boolean = eligibleWindow() && view.hasWindowFocus() && !view.keyboardVisible()

    /** Forward the activity's PiP callback for immediate state and the specific reason. */
    fun onPictureInPictureModeChanged(inPip: Boolean) {
        if (inPip) pause(PauseReason.PICTURE_IN_PICTURE)
    }

    override fun onActivityResumed(activity: Activity) {
        if (activity === this.activity) resumed = true
    }

    override fun onActivityPaused(activity: Activity) {
        if (activity !== this.activity) return
        resumed = false
        pause(lifecycleReason(PauseReason.WINDOW_FOCUS))
    }

    override fun onActivityStopped(activity: Activity) {
        if (activity !== this.activity) return
        resumed = false
        pause(lifecycleReason(PauseReason.ACTIVITY_STOP))
    }

    override fun onActivityDestroyed(activity: Activity) {
        if (activity === this.activity) close()
    }

    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    override fun close() {
        if (closed) return
        closed = true
        windowEvents.removeCallbacksAndMessages(null)
        pause(PauseReason.LEFT)
        view.ownerAction = null
        view.windowFocusAction = null
        view.detachedAction = null
        view.securePromptOwnsFocus = null
        activity.window.decorView.viewTreeObserver.removeOnGlobalLayoutListener(keyboardObserver)
        activity.unregisterReceiver(lockObserver)
        activity.application.unregisterActivityLifecycleCallbacks(this)
    }
}
