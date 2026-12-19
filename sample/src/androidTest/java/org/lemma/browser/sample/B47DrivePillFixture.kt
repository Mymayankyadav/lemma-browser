// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsAnimation
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import org.lemma.browser.agent.DriveApproval
import org.lemma.browser.agent.DriveAudit
import org.lemma.browser.agent.DriveAuditEvent
import org.lemma.browser.agent.DriveHandOff
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.DriveState
import org.lemma.browser.agent.PauseReason
import org.lemma.browser.agent.StepKind
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.approvals.BrowserSurfaceOptions
import org.lemma.browser.approvals.BrowserSurfaceTheme
import org.lemma.browser.approvals.DriveChrome
import org.lemma.browser.approvals.DriveActivityLog
import org.lemma.browser.approvals.DriveOrderConfirmation
import org.lemma.browser.approvals.DriveSetupPreset
import org.lemma.browser.approvals.DriveSetupRequest
import org.lemma.browser.approvals.LemmaTokens
import org.lemma.browser.approvals.WatchSessionPresentation
import org.lemma.browser.core.R as CoreR
import org.lemma.browser.shell.R as ShellR
import org.lemma.browser.shell.omnibox.AddressBarPosition
import org.lemma.browser.shell.omnibox.ToolbarShortcut
import org.lemma.browser.shell.profiles.ProfileSwitchHost
import org.lemma.browser.shell.profiles.TabProfileKind
import java.util.concurrent.CompletableFuture
import kotlin.math.roundToInt

/** Runs in the existing B45 Drive instrumentation entry point, before its real Gecko workflow. */
internal object B47DrivePillFixture {
    fun run(activity: MainActivity, test: Instrumentation) {
        val scheduler = FixtureScheduler()
        val options = BrowserSurfaceOptions(enabled = true, theme = BrowserSurfaceTheme.DAY, v12 = true)
        val palette = options.palette(false)
        lateinit var chrome: DriveChrome
        lateinit var page: View
        lateinit var toolbar: ToolbarAccess
        lateinit var ask: View
        var mode = DriveMode.STOPPED
        var expiry = 0L
        var takeOvers = 0
        var stops = 0
        var watchStops = 0
        var watchTakeOvers = 0
        val input = mutableListOf<PauseReason>()
        var setupStarts = 0
        fun update(next: DriveMode) {
            mode = next
            chrome.update(DriveState(next), "Claude", "Fixture task", if (next == DriveMode.STOPPED) 0L else expiry)
        }
        fun start(remaining: Long = 23 * 60_000L) {
            expiry = scheduler.nowMillis() + remaining
            update(DriveMode.DRIVING)
        }
        fun pill() = checkNotNull(chrome.findViewById<TextView>(CoreR.id.b47c_session_pill))
        fun noPill() {
            check(chrome.findViewById<View>(CoreR.id.b47c_session_pill) == null)
            check(chrome.findViewById<View>(ShellR.id.browser_ask) === ask && ask.isShown)
            check((page.parent as View).foreground == null)
        }
        fun row(label: String) = chrome.descendants().filterIsInstance<Button>().single {
            it.isShown && it.contentDescription == label && it.text.toString() == label
        }
        try {
            onUi(test) {
                chrome = DriveChrome(activity, LemmaTokens.warmPaper, scheduler,
                    { takeOvers++; update(DriveMode.YOU_ARE_DRIVING) }, {}, { stops++; update(DriveMode.STOPPED) },
                    { _, _ -> false }, { CompletableFuture.completedFuture(null) }, { CompletableFuture.completedFuture(null) },
                    ownerInput = { reason ->
                        input.add(reason)
                        // Match the existing runner's synchronous owner-input pause; the new control must not bypass it.
                        if (mode == DriveMode.DRIVING) update(DriveMode.YOU_ARE_DRIVING)
                    })
                chrome.setBrowserSurfaceOptions(options)
                page = View(activity).apply { setBackgroundColor(palette.surfacePage.toInt()) }
                chrome.setBrowserView(page)
                toolbar = ToolbarAccess(activity)
                chrome.setToolbar(toolbar.host)
                // Android 15 draws edge to edge (targetSdk 35): a host keeps the browser chrome off the system bars, as
                // the tab view does, so the pill at the foot of the chrome is not under the navigation bar and a real
                // tap reaches this app's window.
                activity.setContentView(SetupHost(activity).apply {
                    setOnApplyWindowInsetsListener { host, insets ->
                        val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                        host.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                        insets
                    }
                    addView(chrome, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                })
                ask = checkNotNull(chrome.findViewById(ShellR.id.browser_ask))
                chrome.setSessionPillListener(toolbar::overrideAsk)
                start(22 * 60_000L + 1)
            }
            test.waitForIdleSync()
            onUi(test) {
                val shown = pill()
                check(shown.text.toString() == "✦ 23 min")
                check(shown.contentDescription == "Claude is driving, 23 minutes left. Take over or stop.")
                check(shown.height == dp(activity, 48) && shown.width >= dp(activity, 48))
                check(shown.isShown && shown.isClickable)
                check(shown.parent === chrome.findViewById<View>(ShellR.id.browser_v12_close).parent)
                val row = shown.parent as ViewGroup
                check(row.indexOfChild(shown) == 3)
                val profile = checkNotNull(chrome.findViewById<View>(ShellR.id.b49_profile_switch))
                check(profile.parent === row && row.indexOfChild(profile) == 2)
                check(profile.isShown && profile.contentDescription == "Personal, switch to Private")
                check(profile.width >= dp(activity, 48) && profile.height >= dp(activity, 48))
                check(chrome.findViewById<View>(ShellR.id.browser_ask) == null)
                check(chrome.findViewById<View>(CoreR.id.b40_drive_band)?.isShown != true)
                assertEdge(page.parent as View, palette.actionBg.toInt(), palette.surfacePage.toInt(), dp(activity, 3))
                scheduler.advance(1)
                check(pill() === shown && shown.text.toString() == "✦ 22 min")
                scheduler.advance(22 * 60_000L)
                check(shown.text.toString() == "✦ Ending")
                check(shown.contentDescription == "Claude is driving, 0 minutes left. Take over or stop.")
                update(DriveMode.STOPPED)
                noPill()
                check(ask.parent === row && row.indexOfChild(ask) == row.indexOfChild(profile) + 1)
                start()
                val pauses = input.size
                shown.performClick()
                check(input.size == pauses && mode == DriveMode.DRIVING)
                check(chrome.findViewById<View>(CoreR.id.b47c_session_sheet) == null)
            }
            test.waitForIdleSync()
            tap(test, onUi(test) { center(pill()) })
            test.waitForIdleSync()
            onUi(test) {
                check(input.last() == PauseReason.TOUCH && mode == DriveMode.YOU_ARE_DRIVING)
                check(takeOvers == 0 && stops == 0)
                check(row("Take over").height >= dp(activity, 48) && row("Stop").height >= dp(activity, 48))
                check(row("Take over").performClick())
                check(takeOvers == 1 && stops == 0)
                noPill()
                start()
            }
            test.waitForIdleSync()
            tap(test, onUi(test) { center(pill()) })
            test.waitForIdleSync()
            onUi(test) {
                check(row("Stop").performClick())
                check(stops == 1 && mode == DriveMode.STOPPED)
                noPill()
                start()
                update(DriveMode.YOUR_TURN)
                noPill()
                check(chrome.findViewById<View>(CoreR.id.b40_drive_band)?.isShown == true)
                update(DriveMode.STOPPED)

                chrome.setWatchSessionPresentation(WatchSessionPresentation("Claude", scheduler.nowMillis() + 23 * 60_000L,
                    { watchTakeOvers++; chrome.setWatchSessionPresentation(null) },
                    { watchStops++; chrome.setWatchSessionPresentation(null) }))
                check(pill().text.toString() == "✦ Watching · 23 min")
                check(pill().contentDescription == "Claude is watching, 23 minutes left. Take over or stop.")
                check(pill().performClick())
                check(row("Take over").performClick() && watchTakeOvers == 1 && watchStops == 0)
                noPill()
                chrome.setWatchSessionPresentation(WatchSessionPresentation("Claude", scheduler.nowMillis() + 23 * 60_000L,
                    {}, { watchStops++; chrome.setWatchSessionPresentation(null) }))
                check(pill().performClick())
                check(row("Stop watching").performClick() && watchStops == 1)
                noPill()

                chrome.setSessionPillListener(null)
                start()
                noPill()
                check(chrome.findViewById<View>(CoreR.id.b40_drive_band)?.isShown == true)
                chrome.setSessionPillListener(toolbar::overrideAsk)
                check(pill().text.toString() == "✦ 23 min")
                chrome.setBrowserSurfaceOptions(options.copy(theme = BrowserSurfaceTheme.NIGHT, enabled = false))
                assertEdge(page.parent as View, LemmaTokens.v8WarmGraphite.actionBg.toInt(),
                    palette.surfacePage.toInt(), dp(activity, 3))
                update(DriveMode.STOPPED)
                noPill()

                chrome.setBrowserSurfaceOptions(options.copy(v12 = false))
                toolbar.place(false)
                start()
                noPill()
                check(chrome.findViewById<View>(CoreR.id.b40_drive_band)?.isShown == true)
                update(DriveMode.STOPPED)
                chrome.setWatchSessionPresentation(WatchSessionPresentation("Claude", scheduler.nowMillis() + 60_000L,
                    {}, { watchStops++ }))
                noPill()
                chrome.setWatchSessionPresentation(null)
                chrome.setBrowserSurfaceOptions(options)
                toolbar.place(true)
                checkStage2(activity, chrome, scheduler, options)
                chrome.showSetup(setupRequest()) { setupStarts++; false }
            }
            drawer(activity, test, chrome, ask)
            keyboard(activity, test, chrome)
            onUi(test) { check(setupStarts == 0); chrome.showSetup(setupRequest()) { setupStarts++; false } }
            test.waitForIdleSync()
            onUi(test) {
                check(chrome.findViewById<View>(CoreR.id.b47c_setup_cancel).performClick())
                check(chrome.findViewById<View>(CoreR.id.b47c_setup_sheet) == null && setupStarts == 0)
                check(chrome.findViewById<View>(ShellR.id.browser_ask) === ask)
                chrome.showSetup(setupRequest()) { setupStarts++; false }
            }
            test.waitForIdleSync()
            onUi(test) {
                check(chrome.findViewById<View>(CoreR.id.b47c_setup_close).performClick())
                check(chrome.findViewById<View>(CoreR.id.b47c_setup_sheet) == null && setupStarts == 0)
                start(15 * 60_000L)
                check(pill().text.toString() == "✦ 15 min")
                check(chrome.findViewById<View>(CoreR.id.b47c_setup_sheet) == null)
                check(chrome.findViewById<View>(CoreR.id.b47c_session_sheet) == null)
                update(DriveMode.STOPPED)
                start()
                check(pill().isShown)
                activity.setContentView(FrameLayout(activity))
                check(chrome.findViewById<View>(CoreR.id.b47c_session_pill) == null)
                check((page.parent as View).foreground == null)
                check(chrome.findViewById<View>(ShellR.id.browser_ask) === ask)
            }
        } finally {
            onUi(test) { activity.setContentView(FrameLayout(activity)) }
        }
    }

    /** Compare the actual native approval, handoff and receipt presentation with the flag off and on. */
    private fun checkStage2(activity: Activity, chrome: DriveChrome, scheduler: FixtureScheduler, options: BrowserSurfaceOptions) {
        val task = "Fixture task"
        val expiry = scheduler.nowMillis() + 60_000L
        for (theme in listOf(BrowserSurfaceTheme.DAY, BrowserSurfaceTheme.NIGHT)) {
            val themed = options.copy(theme = theme)
            for (v12 in listOf(false, true)) {
                chrome.setBrowserSurfaceOptions(themed.copy(v12 = v12))
                val approval = DriveApproval(47L, StepKind.NAVIGATE, null, "https://fixture.invalid", false,
                    scheduler.nowMillis(), expiry)
                chrome.update(DriveState(DriveMode.WAITING_FOR_YOU, approval = approval), "Claude", task, expiry)
                val sheet = checkNotNull(chrome.findViewById<View>(CoreR.id.b40_approval_sheet))
                val choices = sheet.descendants().filterIsInstance<Button>().map { it.text.toString() }.toList()
                check(choices.containsAll(listOf("Stop", "Block", "Allow once")))
                val title = sheet.descendants().filterIsInstance<TextView>().single { it.text.toString().startsWith("Open https://") }
                val sp = title.textSize / activity.resources.displayMetrics.scaledDensity
                check(kotlin.math.abs(sp - if (v12) LemmaTokens.Type.headline else 32f) < 1f)
                // native-drive-tasks: display the waiting task; no action runs just by drawing.
                var starts = 0
                var opens = 0
                val tasks = chrome.v12DriveTasksPage({ starts++ }, { opens++ })
                check((tasks != null) == v12)
                tasks?.let { list ->
                    val labels = list.descendants().filterIsInstance<TextView>().map { it.text.toString() }.toList()
                    check(labels.containsAll(listOf("Drive tasks", "Active", task, "Needs your approval", "https://fixture.invalid", "Waiting", "Past tasks")))
                    check(starts == 0 && opens == 0)
                    check(list.descendants().filterIsInstance<Button>().single { it.text.toString() == "Start a task" }.performClick())
                    check(starts == 1 && opens == 0)
                    chrome.setDriveTasksActions({ starts++ }, { opens++ })
                    check(chrome.openV12DriveTasks())
                    val mounted = checkNotNull(chrome.findViewById<View>(CoreR.id.b47c_detail_route))
                    check(mounted.descendants().filterIsInstance<TextView>().any { it.text == "Drive tasks" })
                    check(mounted.descendants().filterIsInstance<Button>().single { it.text == "Start a task" }.performClick())
                    check(starts == 2 && opens == 0)
                    check(chrome.dismissV12DriveDetail())
                    check(chrome.findViewById<View>(CoreR.id.b47c_detail_route) == null)
                }
                // native-drive-nursery: only the kit's activity card, never the merchant page.
                val log = DriveActivityLog(DriveAudit { })
                log.record(DriveAuditEvent(StepKind.TAB_OPEN, "fixture", "https://fixture.invalid", StepOutcome.APPLIED))
                chrome.setDriveActivityLog(log)
                chrome.update(DriveState(DriveMode.DRIVING), "Claude", task, expiry)
                val activityCard = checkNotNull(chrome.findViewById<View>(CoreR.id.b40_activity_card))
                check(activityCard.descendants().filterIsInstance<TextView>().any { it.text.toString() == "Opened 1 tab" })
                val radius = if (v12) LemmaTokens.Shape.radius4 else LemmaTokens.Shape.radius3
                check((activityCard.background as GradientDrawable).cornerRadius ==
                    (radius * activity.resources.displayMetrics.density).roundToInt().toFloat())
                // native-payment / native-payment-app: exercise only the kit's trusted handoff views.
                checkPaymentPresentation(chrome, task, expiry, v12)
                chrome.update(DriveState(DriveMode.YOUR_TURN,
                    handOff = DriveHandOff("Review your order", "You are in control", null)), "Claude", task, expiry)
                val reason = checkNotNull(chrome.findViewById<View>(CoreR.id.b40_your_turn_reason))
                check(reason.descendants().filterIsInstance<Button>().single().text.toString() == "Give back to Claude")
                check(reason.descendants().filterIsInstance<TextView>().any { it.text.toString() == "Your turn" } == v12)
                chrome.showBlocked()
                val blocked = chrome.descendants().filterIsInstance<TextView>().single { it.text.toString() == "Step blocked" }
                val palette = themed.palette(activity)
                check(blocked.currentTextColor == (if (v12) palette.statusDanger else palette.trustBlocked).toInt())
                chrome.update(DriveState(DriveMode.STOPPED), "Claude", task, 0)
                // native-drive-stopped: task and screened audit data; no new session effects.
                var tasksOpened = 0
                var returned = 0
                val stopped = chrome.v12StoppedDrivePage({ tasksOpened++ }, { returned++ })
                check((stopped != null) == v12)
                stopped?.let { detail ->
                    val labels = detail.descendants().filterIsInstance<TextView>().map { it.text.toString() }.toList()
                    check(labels.containsAll(listOf("Drive session stopped", "Stopped", task, "What Claude saw", "https://fixture.invalid")))
                    val actions = detail.descendants().filterIsInstance<Button>().toList()
                    check(actions.map { it.text.toString() } == listOf("View Drive tasks", "Return to page"))
                    check(tasksOpened == 0 && returned == 0)
                    check(actions[0].performClick() && actions[1].performClick())
                    check(tasksOpened == 1 && returned == 1)
                    // The running kit itself mounts the stopped route on the transition.
                    val mounted = checkNotNull(chrome.findViewById<View>(CoreR.id.b47c_detail_route))
                    check(mounted.descendants().filterIsInstance<TextView>().any { it.text == "Drive session stopped" })
                    val viewTasks = mounted.descendants().filterIsInstance<Button>().single { it.text == "View Drive tasks" }
                    check(viewTasks.performClick())
                    check(chrome.findViewById<View>(CoreR.id.b47c_detail_route)?.descendants()
                        ?.filterIsInstance<TextView>()?.any { it.text == "Drive tasks" } == true)
                    check(chrome.dismissV12DriveDetail())
                }
                chrome.setDriveActivityLog(null)
                chrome.setOrderConfirmation(DriveOrderConfirmation("Fixture merchant", listOf("Orchid"), "₹1,370"))
                val receipt = checkNotNull(chrome.findViewById<View>(CoreR.id.b40_order_confirmation))
                val open = receipt.descendants().filterIsInstance<Button>().single { it.text.toString() == "Open order" }
                check(open.layoutParams.width == if (v12) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT)
                chrome.setOrderConfirmation(null)
            }
        }
        chrome.setBrowserSurfaceOptions(options)
    }

    private fun checkPaymentPresentation(chrome: DriveChrome, task: String, expiry: Long, v12: Boolean) {
        // PaymentPrompt and its update overload are internal to the kit, just as BrowserToolbar is.
        // Use the actual native rendering path without widening the production authority.
        val promptType = Class.forName("org.lemma.browser.agent.payment.PaymentPrompt")
        val prompt = promptType.getConstructor(String::class.java, String::class.java, Boolean::class.javaPrimitiveType!!)
            .newInstance("https://fixture.invalid", "₹1,370", false)
        val update = DriveChrome::class.java.methods.single {
            it.name.startsWith("update") && it.parameterTypes.size == 6 && it.parameterTypes[4] == promptType
        }
        val noop: () -> Unit = {}
        update.invoke(chrome, DriveState(DriveMode.YOU_ARE_DRIVING), "Claude", task, expiry, prompt, noop)
        val sheet = checkNotNull(chrome.findViewById<View>(CoreR.id.b40_payment_sheet))
        val labels = sheet.descendants().filterIsInstance<TextView>().map { it.text.toString() }.toList()
        check(labels.containsAll(listOf("UPI payment", "Pay ₹1,370", "Open UPI app", "Give back", "Stop")))
        val checkout = sheet.findViewById<Button>(CoreR.id.b40_open_upi)
        check(checkout.isEnabled && checkout.performClick())
        check(chrome.findViewById<View>(CoreR.id.b40_payment_sheet) == null)
        val before = checkNotNull(chrome.findViewById<View>(CoreR.id.b40_drive_band))
        check(before.descendants().filterIsInstance<Button>().any { it.text.toString() == "Give back" })
        check(before.descendants().filterIsInstance<TextView>().any { it.text.toString() == "Tap the site's UPI option" })
        // Accepted external launch acknowledgement, not a payment result.
        check(checkNotNull(chrome.paymentAppLaunchAcknowledgement()).invoke())
        val after = checkNotNull(chrome.findViewById<View>(CoreR.id.b40_drive_band))
        check(after.descendants().filterIsInstance<Button>().map { it.text.toString() }.toList() == listOf("Done, I paid", "Stop"))
        val expected = if (v12) "Finish in your UPI app, then return" else "Tap the site's UPI option"
        check(after.descendants().filterIsInstance<TextView>().any { it.text.toString() == expected })
        check(chrome.paymentAppLaunchAcknowledgement()?.invoke() == false)
    }

    private fun setupRequest() = DriveSetupRequest("Claude", "fixture.invalid", "",
        listOf("Research", "Shopping", "Errands", "Custom").map { DriveSetupPreset(it, it, emptyList()) },
        "Research", minutes = 15)

    private fun drawer(activity: Activity, test: Instrumentation, chrome: DriveChrome, ask: View) {
        test.waitForIdleSync()
        onUi(test) {
            val panel = checkNotNull(chrome.findViewById<View>(CoreR.id.b47c_setup_sheet))
            val scroll = chrome.findViewById<ScrollView>(CoreR.id.b47c_setup_scroll)
            val close = chrome.findViewById<View>(CoreR.id.b47c_setup_close)
            val editor = scroll.descendants().filterIsInstance<EditText>().single()
            check(panel.isShown && scroll.height > 0 && close.height >= dp(activity, 48) && close.width >= dp(activity, 48))
            check(close.contentDescription == "Close Drive setup")
            check(editor.imeOptions and EditorInfo.IME_FLAG_NO_EXTRACT_UI != 0)
            check(editor.imeOptions and EditorInfo.IME_FLAG_NO_FULLSCREEN != 0)
            check(scroll.descendants().filterIsInstance<Switch>().single().contentDescription == "Allow browsing history search")
            for (label in listOf("Research", "Shopping", "Errands", "Custom", "15 min", "30 min", "60 min")) {
                val choice = scroll.descendants().filterIsInstance<Button>().single { it.text.toString() == label }
                check(choice.height >= dp(activity, 48))
            }
            val overlay = panel.parent as View
            if (activity.resources.configuration.smallestScreenWidthDp >= 600) {
                check(panel.width <= dp(activity, 560))
                check(kotlin.math.abs(panel.left - (overlay.width - panel.right)) <= 1)
                check(kotlin.math.abs(panel.top - (overlay.height - panel.bottom)) <= 1)
            } else check(panel.width == overlay.width && panel.bottom == overlay.height)
            check(chrome.findViewById<View>(ShellR.id.browser_ask) === ask && ask.isShown)
        }
    }

    /** Observe input only on our own fixture window. DriveChrome still receives the real events. */
    private class SetupHost(activity: Activity) : FrameLayout(activity) {
        var observeTap: ((MotionEvent) -> Unit)? = null
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            observeTap?.invoke(event)
            return super.dispatchTouchEvent(event)
        }
    }

    private fun keyboard(activity: Activity, test: Instrumentation, chrome: DriveChrome) {
        val host = onUi(test) { chrome.parent as SetupHost }
        // Target visibility and the drawer's final height can arrive before the IME finishes moving.
        val animations = mutableSetOf<Any>()
        try {
            if (Build.VERSION.SDK_INT >= 30) onUi(test) {
                host.setWindowInsetsAnimationCallback(object : WindowInsetsAnimation.Callback(
                    WindowInsetsAnimation.Callback.DISPATCH_MODE_CONTINUE_ON_SUBTREE,
                ) {
                    override fun onPrepare(animation: WindowInsetsAnimation) {
                        if (animation.typeMask and WindowInsets.Type.ime() != 0) animations.add(animation)
                    }
                    override fun onProgress(insets: WindowInsets, running: MutableList<WindowInsetsAnimation>) = insets
                    override fun onEnd(animation: WindowInsetsAnimation) { animations.remove(animation) }
                })
            }
            checkKeyboard(activity, test, chrome, host, animations)
        } finally {
            onUi(test) {
                host.observeTap = null
                if (Build.VERSION.SDK_INT >= 30) host.setWindowInsetsAnimationCallback(null)
            }
        }
    }

    private fun checkKeyboard(activity: Activity, test: Instrumentation, chrome: DriveChrome,
        host: SetupHost, animations: Set<Any>) {
        val draft = "Typed task survives the keyboard"
        test.waitForIdleSync()
        val editor = onUi(test) { chrome.descendants().filterIsInstance<EditText>().single() }
        val scroll = onUi(test) { chrome.findViewById<ScrollView>(CoreR.id.b47c_setup_scroll) }
        val fullHeight = onUi(test) { scroll.height }
        var last = "no UI sample"
        fun ready(visible: Boolean): Boolean {
            val same = chrome.findViewById<ScrollView>(CoreR.id.b47c_setup_scroll) === scroll &&
                scroll.descendants().filterIsInstance<EditText>().singleOrNull() === editor
            val ime = imeVisible(editor)
            val focused = editor.hasWindowFocus() && editor.hasFocus()
            last = "sameEditor=$same shown=${editor.isShown} focused=$focused ime=$ime " +
                "height=${scroll.height}/$fullHeight animations=${animations.size}"
            if (!same || !editor.isShown || animations.isNotEmpty()) return false
            return if (visible) ime && focused && scroll.height in 1 until fullHeight
            else !ime && scroll.height == fullHeight
        }
        fun showIme(dispatchBack: Boolean = false) {
            onUi(test) {
                check(editor.requestFocus())
                editor.setText(draft)
                activity.getSystemService(InputMethodManager::class.java).showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
            }
            val stage = if (dispatchBack) "setup IME reopened before BACK" else "setup IME visible"
            await(test, stage, { last }) {
                if (!ready(visible = true)) return@await false
                // A hide can still be settling on the next UI turn. Dispatch once in the same
                // turn that observed the reopened, focused editor above the real keyboard.
                if (dispatchBack) {
                    check(editor.dispatchKeyEventPreIme(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))) {
                        "Setup did not handle BACK down ($last)"
                    }
                    check(editor.dispatchKeyEventPreIme(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))) {
                        "Setup did not handle BACK up ($last)"
                    }
                }
                true
            }
        }
        fun retained(after: String) {
            await(test, "setup IME hidden after $after", { last }) { ready(visible = false) }
            onUi(test) { check(editor.isShown && editor.text.toString() == draft) }
        }
        showIme()
        await(test, "setup scroll viewport resizes above IME") {
            val visible = Rect()
            scroll.getWindowVisibleDisplayFrame(visible)
            val panel = chrome.findViewById<View>(CoreR.id.b47c_setup_sheet)
            val xy = IntArray(2).also(panel::getLocationOnScreen)
            scroll.height in 1 until fullHeight && xy[1] + panel.height <= visible.bottom + 1
        }
        onUi(test) {
            scroll.scrollTo(0, scroll.getChildAt(0).height)
            val start = chrome.findViewById<View>(CoreR.id.b47c_setup_start)
            val visible = Rect()
            check(imeVisible(editor) && scroll.scrollY > 0 && start.getGlobalVisibleRect(visible))
            check(visible.height() >= dp(activity, 48))
            scroll.scrollTo(0, 0)
        }
        onUi(test) {
            // Exercise the Activity's existing DriveChrome Back hook while the IME is visible.
            check(chrome.dismissSheet())
        }
        retained("activity Back")
        showIme(dispatchBack = true)
        retained("pre-IME Back")
        showIme()
        fun View.screenBounds(): Rect {
            val xy = IntArray(2).also(::getLocationOnScreen)
            return Rect(xy[0], xy[1], xy[0] + width, xy[1] + height)
        }
        // The non-interactive header above the scroll area is outside the editor on phone and tablet.
        // Use its measured screen position, away from system gestures and the Close button.
        val edges = mutableListOf<Int>()
        var trace = ""
        val outside = onUi(test) {
            val panel = chrome.findViewById<View>(CoreR.id.b47c_setup_sheet).screenBounds()
            val close = chrome.findViewById<View>(CoreR.id.b47c_setup_close).screenBounds()
            val x = panel.centerX()
            val y = (panel.top + scroll.screenBounds().top) / 2
            val visible = Rect().also(host::getWindowVisibleDisplayFrame)
            check(visible.contains(x, y) && panel.contains(x, y) && !close.contains(x, y) &&
                !editor.screenBounds().contains(x, y)) { "No visible outside tap target ($last)" }
            val start = SystemClock.elapsedRealtime()
            host.observeTap = { event ->
                val action = event.actionMasked
                if (action != MotionEvent.ACTION_MOVE) {
                    val outsideEditor = !editor.screenBounds().contains(event.rawX.toInt(), event.rawY.toInt())
                    val settled = ready(visible = true)
                    if (outsideEditor && settled) edges.add(action)
                    trace += " $action@${SystemClock.elapsedRealtime() - start}ms outside=$outsideEditor $last"
                }
            }
            x to y
        }
        tap(test, outside)
        onUi(test) {
            host.observeTap = null
            check(edges == listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                "Setup did not receive one outside DOWN and UP ($trace)"
            }
        }
        retained("outside tap ($trace)")
        rotation(activity, test, chrome, draft)
        onUi(test) {
            check(chrome.dismissSheet())
            check(!editor.isShown && chrome.descendants().none { it is EditText })
        }
    }

    private fun rotation(activity: Activity, test: Instrumentation, chrome: DriveChrome, draft: String) {
        val original = onUi(test) { activity.requestedOrientation }
        val initial = onUi(test) { activity.resources.configuration.orientation }
        val target = if (initial == Configuration.ORIENTATION_LANDSCAPE) Configuration.ORIENTATION_PORTRAIT
            else Configuration.ORIENTATION_LANDSCAPE
        val imm = activity.getSystemService(InputMethodManager::class.java)
        fun showCurrentEditor() {
            onUi(test) {
                val editor = chrome.descendants().filterIsInstance<EditText>().single()
                check(editor.requestFocus())
                imm.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
            }
            await(test, "rotation IME visible") {
                imeVisible(chrome.descendants().filterIsInstance<EditText>().single())
            }
        }
        fun orient(value: Int) {
            onUi(test) {
                activity.requestedOrientation = if (value == Configuration.ORIENTATION_LANDSCAPE)
                    ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            await(test, "setup rotation to $value") { activity.resources.configuration.orientation == value }
            test.waitForIdleSync()
            showCurrentEditor()
            onUi(test) {
                val editor = chrome.descendants().filterIsInstance<EditText>().single()
                check(editor.text.toString() == draft)
                check(!imm.isFullscreenMode)
                check(editor.imeOptions and EditorInfo.IME_FLAG_NO_EXTRACT_UI != 0)
                val scroll = chrome.findViewById<ScrollView>(CoreR.id.b47c_setup_scroll)
                check(scroll.height > 0)
                scroll.scrollTo(0, scroll.getChildAt(0).height)
                val bounds = Rect()
                check(chrome.findViewById<View>(CoreR.id.b47c_setup_start).getGlobalVisibleRect(bounds))
                check(bounds.height() >= dp(activity, 48))
                scroll.scrollTo(0, 0)
            }
        }
        try {
            showCurrentEditor()
            orient(target)
            orient(initial)
            onUi(test) { check(chrome.dismissSheet()) }
            await(test, "rotation IME hidden") {
                !imeVisible(chrome.descendants().filterIsInstance<EditText>().single())
            }
        } finally { onUi(test) { activity.requestedOrientation = original } }
    }

    private fun imeVisible(view: View): Boolean {
        val insets = view.rootWindowInsets ?: return false
        if (Build.VERSION.SDK_INT >= 30) return insets.isVisible(WindowInsets.Type.ime())
        val visible = Rect()
        view.getWindowVisibleDisplayFrame(visible)
        return view.rootView.height - visible.height() - insets.stableInsetTop - insets.stableInsetBottom >
            100 * view.resources.displayMetrics.density
    }

    private fun await(test: Instrumentation, description: String, detail: (() -> String)? = null, condition: () -> Boolean) {
        val start = SystemClock.elapsedRealtime()
        val deadline = start + 10_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            if (onUi(test, condition)) return
            SystemClock.sleep(50)
        }
        error(if (detail == null) description else "$description after ${SystemClock.elapsedRealtime() - start} ms (${detail()})")
    }

    private fun assertEdge(page: View, accent: Int, background: Int, stroke: Int) {
        check(page.foreground is GradientDrawable)
        val bitmap = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
        try {
            page.draw(Canvas(bitmap))
            val x = bitmap.width / 2
            val y = bitmap.height / 2
            for (i in 0 until stroke) {
                check(bitmap.getPixel(i, y) == accent && bitmap.getPixel(bitmap.width - 1 - i, y) == accent)
                check(bitmap.getPixel(x, i) == accent && bitmap.getPixel(x, bitmap.height - 1 - i) == accent)
            }
            check(bitmap.getPixel(stroke, y) == background && bitmap.getPixel(bitmap.width - 1 - stroke, y) == background)
            check(bitmap.getPixel(x, stroke) == background && bitmap.getPixel(x, bitmap.height - 1 - stroke) == background)
        } finally { bitmap.recycle() }
    }

    private fun center(view: View): Pair<Int, Int> {
        val position = IntArray(2).also(view::getLocationOnScreen)
        return position[0] + view.width / 2 to position[1] + view.height / 2
    }

    private fun tap(test: Instrumentation, position: Pair<Int, Int>) {
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, position.first.toFloat(), position.second.toFloat(), 0)
            try { test.sendPointerSync(event) } finally { event.recycle() }
        }
    }

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) for (index in 0 until childCount) yieldAll(getChildAt(index).descendants())
    }

    private fun dp(context: Context, value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
    private fun <T> onUi(test: Instrumentation, run: () -> T): T = B34CompanionFixture.onUi(test, run)

    // BrowserToolbar is internal to browser-shell. Exercise the real base hook without widening its production API.
    private class ToolbarAccess(activity: Activity) {
        private val type = Class.forName("org.lemma.browser.shell.chrome.BrowserToolbar")
        private val actionsType = Class.forName("org.lemma.browser.shell.chrome.BrowserToolbar\$Actions")
        private val noop: () -> Unit = {}
        private val history: (Boolean) -> Boolean = { false }
        private val menu: (View) -> Unit = {}
        private val swipe: (Int) -> Unit = {}
        private val actions = actionsType.constructors.single { it.parameterCount == 15 }.newInstance(
            noop, noop, noop, noop, noop, history, noop, noop, noop, noop, noop, menu, swipe, noop, noop)
        private val toolbar = type.getConstructor(Context::class.java, Boolean::class.javaPrimitiveType!!, actionsType)
            .newInstance(activity, false, actions)
        private val tabStrip = View(activity)
        val host = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(type.getMethod("getTop").invoke(toolbar) as View)
            addView(type.getMethod("getBottom").invoke(toolbar) as View)
        }
        init {
            val profile = object : ProfileSwitchHost {
                override fun currentProfile() = TabProfileKind.PERSONAL
                override fun hasPendingWork() = false
                override fun switchProfile() = Unit
            }
            val tab: () -> String? = { "tab-1" }
            type.getMethod("setProfileSwitch", ProfileSwitchHost::class.java, Function0::class.java)
                .invoke(toolbar, profile, tab)
            place(true)
            val stateType = Class.forName("org.lemma.browser.shell.chrome.ToolbarState")
            val state = stateType.constructors.single { it.parameterCount == 16 }.newInstance(
                "https://fixture.invalid", null, ShellR.string.browser_connection_secure, false, false, 1,
                false, false, true, true, true, true, false, 0, "Fixture", false)
            type.getMethod("render", stateType).invoke(toolbar, state)
        }

        fun place(v12: Boolean) {
            type.getMethod("place", AddressBarPosition::class.java, ToolbarShortcut::class.java,
                Boolean::class.javaPrimitiveType!!, View::class.java, Boolean::class.javaPrimitiveType!!)
                .invoke(toolbar, AddressBarPosition.TOP, ToolbarShortcut.FORWARD, false, tabStrip, v12)
        }

        fun overrideAsk(view: View?) { type.getMethod("setAskSlotOverride", View::class.java).invoke(toolbar, view) }
    }

    private class FixtureScheduler : DriveScheduler {
        private class Job(val deadline: Long, val action: () -> Unit)
        private var now = 0L
        private val pending = mutableListOf<Job>()
        override fun nowMillis() = now
        override fun dispatch(action: () -> Unit) = action()
        override fun after(delayMillis: Long, action: () -> Unit): AutoCloseable {
            val job = Job(now + delayMillis, action)
            pending.add(job)
            return AutoCloseable { pending.remove(job) }
        }

        fun advance(duration: Long) {
            val end = now + duration
            while (true) {
                val next = pending.minByOrNull { it.deadline } ?: break
                if (next.deadline > end) break
                pending.remove(next)
                now = next.deadline
                next.action()
            }
            now = end
        }
    }
}
