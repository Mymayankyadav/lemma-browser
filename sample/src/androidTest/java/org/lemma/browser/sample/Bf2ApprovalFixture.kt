// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Insets
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import org.lemma.browser.agent.*
import org.lemma.browser.approvals.*
import java.net.URI
import java.util.concurrent.CompletableFuture
import kotlin.math.roundToInt

internal object Bf2ApprovalFixture {
    @JvmStatic
    fun screenshot(activity: MainActivity, instrumentation: Instrumentation, dark: Boolean) {
        val palette = if (dark) LemmaTokens.warmGraphite else LemmaTokens.warmPaper
        instrumentation.onUi {
            val clock = Clock()
            val decisions = mutableListOf<ApprovalChoice>()
            var stops = 0
            var resumed = 0
            var ownerKeys = 0
            var keyboardVisible = false
            var targetBounds = RectF(70f, 95f, 260f, 150f)
            var captionPublic = true
            var freshApproval = CompletableFuture.completedFuture<ApprovalPreview?>(null)
            var previewRequests = 0
            fun previewBitmap() = Bitmap.createBitmap(128, 48, Bitmap.Config.ARGB_8888).apply {
                eraseColor(palette.statusSuccess.toInt())
            }
            val chrome = DriveChrome(activity, palette, clock, {}, { resumed++ }, { stops++ }, { id, choice ->
                check(id == 17L)
                decisions.add(choice)
                true
            }, { target ->
                check(target.name == "Add to cart")
                previewRequests++
                CompletableFuture.completedFuture(previewBitmap())
            }, { CompletableFuture.completedFuture(targetBounds) }, ownerInput = {
                if (it == PauseReason.KEY) ownerKeys++
            }, locateForDisplay = {
                CompletableFuture.completedFuture(targetBounds.takeIf { captionPublic })
            }, refreshApproval = { freshApproval })
            val page = object : View(activity) {
                override fun onKeyPreIme(keyCode: Int, event: KeyEvent): Boolean {
                    ownerKeys++
                    return super.onKeyPreIme(keyCode, event)
                }
                override fun getRootWindowInsets(): WindowInsets? = if (Build.VERSION.SDK_INT >= 30) {
                    WindowInsets.Builder().setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, if (keyboardVisible) 240 else 0))
                        .setVisible(WindowInsets.Type.ime(), keyboardVisible).build()
                } else super.getRootWindowInsets()
            }.apply {
                setBackgroundColor(palette.surfacePage.toInt())
                isFocusableInTouchMode = true
            }
            chrome.setBrowserView(page)
            val toolbar = Button(activity).apply {
                text = "Fixture toolbar"
                isFocusableInTouchMode = true
            }
            chrome.setToolbar(toolbar)
            activity.setContentView(chrome)
            val sessionEnd = 1_800_000L
            val task = "Compare fixture catalogue entries"
            val ref = ElementRef("123-456-789:1", "e1")
            val origin = URI("https://general.fixture.invalid")
            val destination = URI("https://destination.fixture.invalid:8443/cart")
            val target = StepTarget(ref, "button", "Add to cart", "submit", false, destination, "post",
                listOf(PreviewField("quantity", "2", false), PreviewField("session", "••••", true)),
                true, TargetRect(70f, 95f, 260f, 150f), requestMethod = "POST")
            val approval = DriveApproval(17, StepKind.CLICK, target.copy(destination = null), destination.toString(),
                allowForSession = true, shownAt = 0, expiresAt = 120_000, sessionOrigins = listOf(origin.toString()))

            chrome.update(DriveState(DriveMode.DRIVING, activeTarget = target), "Claude", task, sessionEnd)
            screenshotHas(chrome, palette.trustAiSubtle, palette.trustAi)
            check(chrome.accessible("Active drive target, Add to cart") != null)
            val drivingPageHeight = page.height
            check(chrome.text("Claude is driving") != null)
            check(chrome.control("Take over browsing").createAccessibilityNodeInfo().isClickable)
            check(chrome.control("Stop Claude's drive session").createAccessibilityNodeInfo().isClickable)
            val badge = chrome.tabBadge(DriveTab("t2", "Fixture tab", openedByChat = true, selected = false))
            chrome.setTabTray(LinearLayout(activity).apply { addView(badge) })
            screenshotHas(chrome, palette.trustAiSubtle, palette.trustAi)
            check((badge as TextView).text.toString() == "C")
            check(badge.createAccessibilityNodeInfo().contentDescription?.toString() == "Claude’s tab")
            check(chrome.tabBadge(DriveTab("t1", "Owner tab", false, false)).visibility == View.GONE)
            check(chrome.accessible("Drive session, Claude is driving") != null)
            chrome.setTabTray(null)

            val publicScreenshot = screenshotHas(chrome, palette.trustAiSubtle, palette.trustAi)
            captionPublic = false
            chrome.update(DriveState(DriveMode.DRIVING, activeTarget = target), "Claude", task, sessionEnd)
            val redactedScreenshot = screenshotHas(chrome, palette.trustAiSubtle, palette.trustAi)
            check(chrome.accessible("Active drive target, Add to cart") == null)
            check(redactedScreenshot.count { it == palette.trustAi.toInt() } <
                publicScreenshot.count { it == palette.trustAi.toInt() })
            captionPublic = true

            freshApproval = CompletableFuture()
            check(page.requestFocus())
            chrome.update(DriveState(DriveMode.WAITING_FOR_YOU, approval = approval), "Claude", task, sessionEnd)
            screenshotHas(chrome, palette.surfaceOverlay, palette.statusDangerMenu)
            check(chrome.text("Checking the preview") != null && chrome.text("Tap Add to cart") == null)
            check(chrome.text(destination.toString()) == null && chrome.accessible("quantity, 2") == null)
            check(chrome.accessible("Preview of Add to cart") == null && chrome.accessible("Allow this step once") == null)
            check(approvalStop(chrome).createAccessibilityNodeInfo().isVisibleToUser && previewRequests == 0)
            val preImeDown = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB)
            val preImeHandled = chrome.dispatchKeyEventPreIme(preImeDown)
            if (!preImeHandled) chrome.dispatchKeyEvent(preImeDown)
            check(preImeHandled && ownerKeys == 0 && approvalStop(chrome).hasFocus())
            check(chrome.dispatchKeyEventPreIme(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_TAB)))
            check(toolbar.requestFocus())
            check(chrome.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB)))
            check(chrome.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_TAB)))
            check(ownerKeys == 0 && approvalStop(chrome).hasFocus())
            clock.advance(173)
            freshApproval.complete(ApprovalPreview(previewBitmap()))
            screenshotHas(chrome, palette.surfaceOverlay, palette.statusSuccess, palette.actionBg, palette.statusDangerMenu)
            check(page.height == drivingPageHeight) { "The approval moved the Gecko viewport" }
            check(chrome.text("Waiting for you") != null)
            val block = chrome.control("Block this step")
            val allow = chrome.control("Allow this step once")
            val allowSite = chrome.control("Allow on this site for this session, $origin")
            check(allowSite.paintFlags and Paint.UNDERLINE_TEXT_FLAG != 0)
            check((allowSite.background as RippleDrawable).numberOfLayers == 0)
            check(allowSite.minimumHeight >= (chrome.resources.displayMetrics.density * 48).roundToInt())
            check(chrome.accessible("quantity, 2") != null)
            check(chrome.accessible("session, sensitive value masked") != null)
            check(chrome.accessible("Preview of Add to cart") != null)
            check(chrome.text("Tap Add to cart") != null)
            check(chrome.text(destination.toString()) != null && chrome.text(origin.toString()) != null)
            check(chrome.accessible("Approval time left, 2 minutes 0 seconds") != null)
            check(!block.createAccessibilityNodeInfo().isEnabled)
            check(!allow.createAccessibilityNodeInfo().isEnabled && !allowSite.isEnabled)
            val stop = approvalStop(chrome)
            val stopNode = stop.createAccessibilityNodeInfo()
            check(stopNode.isVisibleToUser && stopNode.isEnabled && stopNode.isClickable)
            check(stopNode.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })
            check(stop.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
            check(stops == 1 && decisions.isEmpty())
            allow.performClick()
            block.performClick()
            clock.advance(226)
            check(decisions.isEmpty() && !allow.isEnabled && !block.isEnabled)
            clock.advance(1)
            check(allow.isEnabled && block.isEnabled && allowSite.isEnabled)
            check(stop.requestFocus())
            val readyPreIme = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB)
            if (!chrome.dispatchKeyEventPreIme(readyPreIme)) chrome.dispatchKeyEvent(readyPreIme)
            check(chrome.findFocus() !== stop && chrome.findFocus() in listOf(block, allow, allowSite) && ownerKeys == 0)
            check(chrome.dispatchKeyEventPreIme(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_TAB)))
            check(stop.requestFocus())
            val visited = mutableListOf<View>()
            repeat(4) {
                check(chrome.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB)))
                visited.add(checkNotNull(chrome.findFocus()))
            }
            check(visited.toSet() == setOf(stop, block, allow, allowSite) && visited.last() === stop)
            val forward = visited.toList()
            visited.clear()
            repeat(4) {
                check(chrome.dispatchKeyEvent(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB, 0,
                    KeyEvent.META_SHIFT_ON)))
                visited.add(checkNotNull(chrome.findFocus()))
            }
            check(visited.toSet() == setOf(stop, block, allow, allowSite) && visited.last() === stop && ownerKeys == 0)
            check(visited == forward.dropLast(1).reversed() + stop)
            allow.performClick()
            block.performClick()
            check(decisions == listOf(ApprovalChoice.ALLOW_ONCE, ApprovalChoice.BLOCK))

            val alternate = if (dark) LemmaTokens.warmPaper else LemmaTokens.warmGraphite
            freshApproval = CompletableFuture()
            chrome.setPalette(alternate)
            screenshotHas(chrome, alternate.surfaceOverlay, alternate.statusDangerMenu)
            check(chrome.text("Checking the preview") != null && chrome.text("Tap Add to cart") == null)
            check(chrome.accessible("quantity, 2") == null && chrome.accessible("Preview of Add to cart") == null)
            check(previewRequests == 0 && approvalStop(chrome).createAccessibilityNodeInfo().isVisibleToUser)
            allow.performClick()
            block.performClick()
            allowSite.performClick()
            check(decisions == listOf(ApprovalChoice.ALLOW_ONCE, ApprovalChoice.BLOCK))
            freshApproval.complete(ApprovalPreview(previewBitmap()))
            screenshotHas(chrome, alternate.surfaceOverlay, palette.statusSuccess, alternate.actionBg)
            check(chrome.accessible("quantity, 2") != null && chrome.control("Allow this step once").isEnabled)
            check(previewRequests == 0)

            val superseded = CompletableFuture<ApprovalPreview?>()
            freshApproval = superseded
            chrome.setPalette(palette)
            freshApproval = CompletableFuture()
            chrome.setPalette(palette)
            val obsoleteBitmap = previewBitmap()
            superseded.complete(ApprovalPreview(obsoleteBitmap))
            check(obsoleteBitmap.isRecycled && chrome.accessible("quantity, 2") == null)
            freshApproval.complete(ApprovalPreview(null))
            val invalid = screenshotHas(chrome, palette.surfaceOverlay, palette.statusDangerMenu)
            check(invalid.none { it == palette.statusSuccess.toInt() })
            check(chrome.text("Tap Add to cart") == null && chrome.text(destination.toString()) == null)
            check(chrome.accessible("quantity, 2") == null && chrome.accessible("Preview of Add to cart") == null)
            check(chrome.accessible("Allow this step once") == null && previewRequests == 0)
            check(approvalStop(chrome).createAccessibilityNodeInfo().isVisibleToUser)

            val compactApproval = approval.copy(
                target = checkNotNull(approval.target).copy(fields = List(30) { PreviewField("Item ${it + 1}", "Fixture", false) }),
                shownAt = clock.nowMillis(), expiresAt = clock.nowMillis() + StepRunner.APPROVAL_TIMEOUT_MS,
            )
            freshApproval = CompletableFuture()
            chrome.update(DriveState(DriveMode.WAITING_FOR_YOU, approval = compactApproval), "Claude", task, sessionEnd)
            screenshotHas(chrome, palette.surfaceOverlay, palette.statusDangerMenu)
            check(clock.nowMillis() == compactApproval.shownAt && chrome.accessible("Allow this step once") == null)
            check(approvalStop(chrome).performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
            check(stops == 2 && decisions == listOf(ApprovalChoice.ALLOW_ONCE, ApprovalChoice.BLOCK) && !freshApproval.isDone)
            freshApproval.complete(ApprovalPreview(previewBitmap()))
            screenshotHas(chrome, palette.surfaceOverlay, palette.statusDangerMenu, widthDp = 320, heightDp = 420)
            val compactStop = approvalStop(chrome)
            val stopPosition = IntArray(2).also(compactStop::getLocationOnScreen)
            val scroll = chrome.descendants().filterIsInstance<ScrollView>().single()
            scroll.scrollTo(0, 10_000)
            check(scroll.scrollY > 0)
            check(IntArray(2).also(compactStop::getLocationOnScreen).contentEquals(stopPosition))
            check(compactStop.createAccessibilityNodeInfo().isVisibleToUser && compactStop.isEnabled)

            chrome.update(DriveState(DriveMode.YOUR_TURN,
                handOff = DriveHandOff("Place the order yourself", "Orders come back to you.", target)),
                "Claude", task, sessionEnd)
            screenshotHas(chrome, palette.trustYoursSubtle, palette.trustYours)
            check(chrome.text("Your turn: place the order yourself") != null)
            check(chrome.control("Give back to Claude").createAccessibilityNodeInfo().isClickable)
            val card = chrome.findViewById<View>(org.lemma.browser.core.R.id.b40_your_turn_reason)
            check((card.background as GradientDrawable).cornerRadius > 0)
            val cardBitmap = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888)
            try {
                card.draw(Canvas(cardBitmap))
                val pixels = IntArray(card.width * card.height)
                cardBitmap.getPixels(pixels, 0, card.width, 0, 0, card.width, card.height)
                check(pixels.count { it == palette.trustYours.toInt() } >= 12)
            } finally { cardBitmap.recycle() }
            if (Build.VERSION.SDK_INT >= 30) {
                keyboardVisible = true
                clock.advance(100)
                val giveBack = chrome.control("Give back to Claude")
                check(!giveBack.isEnabled)
                giveBack.performClick()
                check(resumed == 0)
                keyboardVisible = false
                clock.advance(100)
                check(giveBack.isEnabled)
                giveBack.performClick()
                check(resumed == 1)
            }

            targetBounds = RectF(0f, 0f, page.width.toFloat(), page.height.toFloat())
            chrome.update(DriveState(DriveMode.YOUR_TURN,
                handOff = DriveHandOff("Place the order yourself", "Orders come back to you.", target)),
                "Claude", task, sessionEnd)
            screenshotHas(chrome, palette.trustYoursSubtle, palette.trustYours)
            check((chrome.text("Your turn: place the order yourself")?.height ?: 0) > 0)
            check(chrome.control("Give back to Claude").height > 0)
            check(page.height == drivingPageHeight)

            chrome.update(DriveState(DriveMode.YOU_ARE_DRIVING, pauseReason = PauseReason.TOUCH), "Claude", task, sessionEnd)
            check(chrome.text("You are driving") != null)
            chrome.showBlocked()
            screenshotHas(chrome, palette.trustYoursSubtle, palette.trustBlockedSubtle)
            check(chrome.text("Step blocked")?.accessibilityLiveRegion == View.ACCESSIBILITY_LIVE_REGION_POLITE)
            clock.advance(3_000)
            check(chrome.text("Step blocked") == null)

            chrome.update(DriveState(DriveMode.STOPPED), "Claude", task, 0L)
            var selected: DriveSetupSelection? = null
            val setup = DriveSetupRequest("Claude", "claude.ai", task, listOf(
                DriveSetupPreset("research", "Research", listOf(DriveSetupRule(SetupRuleColor.ALLOW, "Read pages"))),
                DriveSetupPreset("shopping", "Shopping", listOf(DriveSetupRule(SetupRuleColor.ASK, "Submit forms"))),
            ), "research")
            chrome.showSetup(setup) {
                selected = it
                true
            }
            screenshotHas(chrome, palette.surfaceOverlay, palette.actionBg, palette.selectionSubtle)
            check(chrome.text("Let Claude drive") != null)
            chrome.control("Shopping preset").performClick()
            chrome.control("60 minutes").performClick()
            check(chrome.text("Submit forms") != null)
            val editor = chrome.descendants().filterIsInstance<EditText>().single()
            check(editor.text.toString() == task && editor.isEnabled)
            editor.setText("Only compare prices")
            val history = chrome.descendants().filterIsInstance<Switch>().single()
            check(!history.isChecked)
            history.performClick()
            check(history.isChecked)

            chrome.setPalette(alternate)
            screenshotHas(chrome, alternate.surfaceOverlay, alternate.actionBg, alternate.selectionSubtle)
            check(chrome.descendants().filterIsInstance<EditText>().single().text.toString() == "Only compare prices")
            check(chrome.control("Shopping preset").isSelected && chrome.control("60 minutes").isSelected)
            check(chrome.descendants().filterIsInstance<Switch>().single().isChecked && chrome.text("Submit forms") != null)
            if (Build.VERSION.SDK_INT >= 30) keyboardVisible = true
            chrome.control("Start Claude's drive session").performClick()
            if (Build.VERSION.SDK_INT >= 30) {
                check(selected == null) { "Setup cannot start while the browser keyboard is still visible" }
                keyboardVisible = false
                clock.advance(40)
            }
            check(selected == DriveSetupSelection("shopping", 60, true, "Only compare prices"))

            chrome.showSetup(setup.copy(task = "Review another catalogue")) { error("This setup is only inspected") }
            check(chrome.descendants().filterIsInstance<EditText>().single().text.toString() == "Review another catalogue")
            check(chrome.control("Research preset").isSelected && chrome.control("30 minutes").isSelected)
            check(!chrome.descendants().filterIsInstance<Switch>().single().isChecked && chrome.dismissSheet())

            firstHeldApprovalRefusal(activity, palette)
            activity.setContentView(View(activity))
        }
    }

    private fun firstHeldApprovalRefusal(activity: MainActivity, palette: LemmaColors) {
        val clock = Clock()
        val deferred = CompletableFuture<Boolean>()
        val audit = mutableListOf<DriveAuditEvent>()
        val applied = mutableListOf<StepKind>()
        val page = URI("https://catalogue.fixture.invalid")
        val endpoint = page.resolve("/fixture-order")
        val ref = ElementRef("123-456-789:1", "e1")
        val target = StepTarget(ref, "button", "Send catalogue excerpt", "submit", false, endpoint, "post",
            emptyList(), true, TargetRect(70f, 95f, 260f, 150f), displaySourceOrigin = page.toString())
        lateinit var lease: RequestApprovalLease
        lateinit var chrome: DriveChrome
        val browser = object : DriveBrowser {
            override fun isAvailable() = true
            override fun tabs() = listOf(DriveTab("t1", "", false, true))
            override fun prepare(step: DriveStep) = CompletableFuture.completedFuture<PreparedBrowserStep?>(
                object : PreparedBrowserStep { override val context = StepContext(step, "t1", page, endpoint, target) },
            )
            override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean) =
                CompletableFuture.completedFuture(stillAuthorized().also { if (it) applied.add(step.context.step.kind) })
            override fun cancelInput() = Unit
        }
        val runner = StepRunner(browser, { StepPermission.Ask() }, { context ->
            val network = object : GuardLease {
                override fun finish() = CompletableFuture.completedFuture(true)
                override fun cancel() = Unit
            }
            CompletableFuture.completedFuture(RequestApprovalLease(context, network, previewScreen = { deferred }).also { lease = it })
        }, audit::add, clock, onState = { chrome.update(it, "Claude", "", 600_000L) }, onBlocked = { chrome.showBlocked() })
        chrome = DriveChrome(activity, palette, clock, { runner.pause(PauseReason.TAKE_OVER) }, { runner.giveBack() },
            { runner.stop() }, runner::decide, { error("The held crop needs a typed approval proof") },
            { CompletableFuture.completedFuture(null) }, refreshApproval = { approval ->
                runner.refreshApproval(approval).thenApply<ApprovalPreview?> { safe ->
                    check(!safe)
                    null
                }
            })
        chrome.setBrowserView(View(activity).apply { setBackgroundColor(palette.surfacePage.toInt()) })
        activity.setContentView(chrome)
        check(runner.giveBack())
        val result = runner.run(listOf(DriveStep.Click(ref), DriveStep.Reload))
        val cropProof = "123-456-789"
        check(lease.bindPreviewCrop(cropProof))
        val held = lease.hold("t1", "POST", endpoint, listOf(RequestField("note", "Fixture excerpt")),
            displayAddress = endpoint, sourceVisible = true, cropProof = cropProof).toCompletableFuture()
        val offered = checkNotNull(runner.state.approval)
        val offeredTarget = checkNotNull(offered.target)
        check(offeredTarget.requestMethod == "POST" && offeredTarget.fields.single().value == "Fixture excerpt")
        check(offered.displayAddress == endpoint.toString())
        val screenshot = screenshotHas(chrome, palette.surfaceOverlay, palette.statusDangerMenu)
        check(screenshot.none { it == palette.statusSuccess.toInt() })
        check(chrome.text("Checking the preview") != null && chrome.text("Tap Send catalogue excerpt") == null)
        check(chrome.text(endpoint.toString()) == null && chrome.accessible("note, Fixture excerpt") == null)
        check(chrome.accessible("Preview of Send catalogue excerpt") == null && chrome.accessible("Allow this step once") == null)
        check(chrome.accessible("Block this step") == null)
        check(approvalStop(chrome).createAccessibilityNodeInfo().isVisibleToUser)
        check(!result.isDone && !held.isDone)

        deferred.complete(false)
        check(runner.state.mode == DriveMode.DRIVING && runner.state.approval == null)
        check(chrome.text("Checking the preview") == null && chrome.text("Tap Send catalogue excerpt") == null)
        check(chrome.text("Step blocked") != null)
        check(chrome.accessible("note, Fixture excerpt") == null && !held.getNow(true))
        check(result.getNow(emptyList()) == listOf(StepResult(StepKind.CLICK, StepOutcome.BLOCKED)))
        check(audit.single().outcome == StepOutcome.BLOCKED && applied == listOf(StepKind.CLICK))
    }

    private fun screenshotHas(root: View, vararg colors: Long, widthDp: Int = 390, heightDp: Int = 844): IntArray {
        val density = root.resources.displayMetrics.density
        // Accessibility clips to the attached window even when drawing to a larger bitmap.
        val windowContent = root.parent as View
        val width = minOf((widthDp * density).roundToInt(), windowContent.width)
        val height = minOf((heightDp * density).roundToInt(), windowContent.height)
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, width, height)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            root.draw(Canvas(bitmap))
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            for (color in colors) check(pixels.count { it == color.toInt() } >= 12) {
                "Screenshot missing LemmaTokens color ${color.toString(16)}"
            }
            return pixels
        } finally {
            bitmap.recycle()
        }
    }

    private fun View.descendants(): Sequence<View> = sequence {
        if (visibility != View.VISIBLE) return@sequence
        yield(this@descendants)
        if (this@descendants is ViewGroup) {
            for (index in 0 until childCount) yieldAll(getChildAt(index).descendants())
        }
    }

    private fun View.text(value: String): TextView? =
        descendants().filterIsInstance<TextView>().firstOrNull { it.text.toString() == value }

    private fun View.control(label: String): Button =
        descendants().filterIsInstance<Button>().first { it.contentDescription?.toString() == label }

    internal fun approvalStop(chrome: DriveChrome): Button = chrome.descendants().filterIsInstance<Button>().single { button ->
        button.contentDescription == "Stop Claude's drive session" && button.isImportantForAccessibility &&
            generateSequence<View>(button) { it.parent as? View }.none {
                it.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
    }

    private fun View.accessible(label: String): View? =
        descendants().firstOrNull { it.createAccessibilityNodeInfo().contentDescription?.toString() == label }

    private class Clock : DriveScheduler {
        private data class Task(val at: Long, val action: () -> Unit)
        private val tasks = mutableListOf<Task>()
        private var now = 0L
        override fun nowMillis() = now
        override fun dispatch(action: () -> Unit) = action()
        override fun after(delayMillis: Long, action: () -> Unit): AutoCloseable {
            val task = Task(now + delayMillis, action)
            tasks.add(task)
            return AutoCloseable { tasks.remove(task) }
        }
        fun advance(millis: Long) {
            val end = now + millis
            while (true) {
                val task = tasks.filter { it.at <= end }.minByOrNull { it.at } ?: break
                tasks.remove(task)
                now = task.at
                task.action()
            }
            now = end
        }
    }
}
