// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Dialog
import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import org.lemma.browser.agent.AndroidDriveScheduler
import org.lemma.browser.agent.ApprovalRequest
import org.lemma.browser.agent.DriveApprovalMetadata
import org.lemma.browser.agent.DriveAuditEvent
import org.lemma.browser.agent.DriveBrowser
import org.lemma.browser.agent.DriveGeckoView
import org.lemma.browser.agent.DriveLifecycle
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.DriveRuleInputs
import org.lemma.browser.agent.DriveRulePolicy
import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.DriveState
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.DriveTab
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.GuardLease
import org.lemma.browser.agent.PauseReason
import org.lemma.browser.agent.PreparedBrowserStep
import org.lemma.browser.agent.PreviewValueType
import org.lemma.browser.agent.RequestField
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.StepPermission
import org.lemma.browser.agent.StepRunner
import org.lemma.browser.agent.StepTarget
import org.lemma.browser.agent.TargetRect
import org.lemma.browser.agent.approval.*
import org.lemma.browser.approvals.DriveChrome
import org.lemma.browser.approvals.LemmaTokens
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import java.net.URI
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

internal object B25ApprovalFixture {
    @JvmStatic
    fun screenshots(activity: MainActivity, instrumentation: Instrumentation, dark: Boolean) {
        instrumentation.runOnMainSync {
            val palette = if (dark) LemmaTokens.warmGraphite else LemmaTokens.warmPaper
            val scheduler = FixtureScheduler()
            val wall = 1796490000000L
            val frames = mutableListOf<ApprovalFrame>()
            val authority = ApprovalAuthority({ frame ->
                frames.add(frame)
                CompletableFuture.completedFuture(null)
            }, { null }, clock = Clock.fixed(Instant.ofEpochMilli(wall), ZoneOffset.UTC))
            val defaults = RuleDefaults.bundled()
            val engine = RuleEngine(defaults, passkeyEnabled = true)
            val origin = checkNotNull(Origin.parse("https://general.fixture.invalid"))
            fun requirement(summary: ApprovalSummary) = engine.evaluateStep(
                RuleRequest("fixture-owner", "fixture-phone", summary.sessionId, defaults.revision, origin,
                    summary.details.action, Preset.STANDARD), summary.bytes(),
            ).passkey
            fun offer(summary: ApprovalSummary, proofAuthority: ApprovalAuthority = authority) =
                checkNotNull(PasskeyPrompt.open(summary, requirement(summary), proofAuthority, scheduler))
            var stops = 0
            val chrome = DriveChrome(activity, palette, scheduler, {}, {}, { stops++ }, { _, _ -> false },
                { CompletableFuture.completedFuture(null) }, { CompletableFuture.completedFuture(null) })
            chrome.setBrowserView(View(activity).apply {
                setBackgroundColor(palette.surfacePage.toInt())
                contentDescription = "Fixture browser page"
            })
            activity.setContentView(chrome)
            val variants = listOf(
                ApprovalDetails.Order(listOf("Travel mug × 2", "Notebook"), "₹1,234.50", "UPI", "Home") to
                    listOf("Request destination, https://transaction.fixture.invalid", "Items, Travel mug × 2\nNotebook",
                        "Payment method, UPI", "Delivery, Home", "Total, ₹1,234.50"),
                ApprovalDetails.Send(listOf("to@fixture.invalid"), listOf("cc@fixture.invalid"), listOf("bcc@fixture.invalid"),
                    "Fixture mail", "First line\nSecond line\nThird line\nOutside the preview") to
                    listOf("To, to@fixture.invalid", "Cc, cc@fixture.invalid", "Bcc, bcc@fixture.invalid", "Subject, Fixture mail",
                        "Message preview, First line\nSecond line\nThird line"),
                ApprovalDetails.Delete(listOf("Fixture draft")) to listOf("Delete, Fixture draft"),
                ApprovalDetails.AccountCreate("fixture-user") to listOf("New account, fixture-user"),
                ApprovalDetails.AccountChange.masked("Recovery address") to
                    listOf("Setting, Recovery address", "New value, sensitive value masked"),
                ApprovalDetails.Code("VM-FIXTURE", wall - 480_000) to
                    listOf("SMS sender, VM-FIXTURE", "One-time code, sensitive value masked", "Code expires in, 2 minutes 0 seconds"),
                ApprovalDetails.Password to listOf("Saved password, sensitive value masked"),
            )
            val task = "Complete the fixture task"
            val waiting = DriveState(DriveMode.WAITING_FOR_YOU)
            for ((details, expectedLabels) in variants) {
                val plainSummary = ApprovalSummary("session-1", "step-1", "t1", origin,
                    ElementRef("123-456-789:1", "e1"), details,
                    requestCommitment = if (details is ApprovalDetails.AccountChange) {
                        ApprovalRequestCommitment.Binder().commit("setting=recovery&value=fixture".encodeToByteArray())
                    } else null)
                val summary = if (details is ApprovalDetails.Order) {
                    val policy = DriveRulePolicy(engine, { site, action ->
                        DriveRuleInputs(RuleRequest("fixture-owner", "fixture-phone", "session-1", defaults.revision,
                            site, action, Preset.STANDARD))
                    }, approvalMetadata = {
                        DriveApprovalMetadata(details, ApprovalRequest("POST", URI("https://transaction.fixture.invalid/order"),
                            listOf(RequestField("item", "\"fixture\"", PreviewValueType.JSON_STRING))))
                    }, passkeyEnabled = true) { details.action }
                    val target = StepTarget(plainSummary.element, "button", "Place order", "button", false, null, null,
                        emptyList(), true, TargetRect(0f, 0f, 10f, 10f),
                        displayAddress = URI("https://transaction.fixture.invalid/order"), displaySourceOrigin = origin.value)
                    val context = StepContext(DriveStep.Click(target.ref), "t1", URI(origin.value + "/cart"),
                        destination = target.displayAddress, target = target,
                        approvalStepId = "step-1", approvalRequestBinder = ApprovalRequestCommitment.Binder())
                    (policy.evaluate(context) as StepPermission.Passkey).summary
                } else plainSummary
                val prompt = offer(summary)
                val result = prompt.result.toCompletableFuture()
                if (details is ApprovalDetails.Order) scheduler.advance(120_500)
                chrome.update(waiting.copy(passkeyApproval = prompt), "Claude", task, 1_800_000L)
                val fill = details is ApprovalDetails.Code || details is ApprovalDetails.Password
                val approvalLabel = if (fill) "Fill with passkey" else "Approve with passkey"
                val approve = chrome.buttonStartingWith(approvalLabel)
                val manual = chrome.buttonStartingWith(if (fill) "I'll type it, your turn" else "I'll do it myself, your turn")
                val block = chrome.buttonStartingWith(if (fill) "Not my request, block this step" else "Don't, block this step")
                check(!approve.isEnabled && !manual.isEnabled && !block.isEnabled)
                val before = frames.size
                approve.performClick()
                if (details is ApprovalDetails.Order) {
                    scheduler.advance(450)
                    check(!approve.isEnabled && !result.isDone)
                }
                screenshotHas(chrome)
                scheduler.advance(399)
                check(!approve.isEnabled && frames.size == before)
                scheduler.advance(1)
                check(approve.isEnabled && manual.isEnabled && block.isEnabled)
                screenshotHas(chrome, palette.surfaceOverlay, palette.surfaceRaised, palette.actionBg)
                check(approve.width > 0 && approve.height >= (48 * chrome.resources.displayMetrics.density).roundToInt())
                check(approve.createAccessibilityNodeInfo().isClickable && approve.isEnabled)
                check(approve.contentDescription.contains("general.fixture.invalid"))
                check(chrome.descendants().filterIsInstance<TextView>().any { it.text.toString() == task })
                val labels = chrome.descendants().mapNotNull { view ->
                    view.createAccessibilityNodeInfo()?.contentDescription?.toString()
                }.toSet()
                check(labels.containsAll(expectedLabels)) { "${details.action.wireName} missing ${expectedLabels - labels}" }
                if (details !is ApprovalDetails.Order) check(labels.none { it.startsWith("Request destination,") })
                check(labels.none { it.contains("Outside the preview") || it.contains("••••") })
                check(labels.contains("Approval time left, 2 minutes 0 seconds"))
                val page = chrome.descendants().first { it.contentDescription == "Fixture browser page" }
                var ancestor = page.parent
                while (ancestor is View && ancestor.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS) {
                    ancestor = ancestor.parent
                }
                check(ancestor is View) { "TalkBack can reach the page under the approval sheet" }
                if (details is ApprovalDetails.Order) {
                    approve.performClick()
                    check(frames.last().summary.digest == summary.digest && frames.size == before + 1)
                    check(result.getNow(null) == PasskeyReply.Blocked)
                } else {
                    manual.performClick()
                    check(result.getNow(null) == PasskeyReply.YourTurn && frames.size == before)
                }
            }
            val longOrder = offer(ApprovalSummary("session-1", "long-order", "t1", origin,
                ElementRef("123-456-789:1", "e1"),
                ApprovalDetails.Order(List(40) { "Fixture item ${it + 1}" }, "₹1,234.50", "UPI", "Home")))
            chrome.update(waiting.copy(passkeyApproval = longOrder), "Claude", task, 1_800_000L)
            screenshotHas(chrome, widthDp = 320, heightDp = 420)
            val stop = Bf2ApprovalFixture.approvalStop(chrome)
            val position = IntArray(2).also(stop::getLocationOnScreen)
            val scroll = chrome.descendants().filterIsInstance<ScrollView>().single()
            scroll.scrollTo(0, scroll.getChildAt(0).height)
            check(scroll.scrollY > 0)
            check(IntArray(2).also(stop::getLocationOnScreen).contentEquals(position))
            check(stop.createAccessibilityNodeInfo().isVisibleToUser && stop.isEnabled)
            check(!chrome.buttonStartingWith("Approve with passkey").isEnabled)
            check(stop.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null) && stops == 1)

            val pending = offer(ApprovalSummary("session-1", "step-2", "t1", origin,
                ElementRef("123-456-789:1", "e2"), ApprovalDetails.Password))
            chrome.update(waiting.copy(passkeyApproval = pending), "Claude", task, 1_800_000L)
            screenshotHas(chrome)
            scheduler.advance(400)
            val stale = chrome.buttonStartingWith("Fill with passkey")
            check(stale.isEnabled)
            val before = frames.size
            val remaining = pending.approvalTimeLeftMs()
            chrome.setPalette(palette)
            stale.performClick()
            check(frames.size == before && !pending.result.toCompletableFuture().isDone)
            screenshotHas(chrome)
            check(pending.approvalTimeLeftMs() == remaining && chrome.buttonStartingWith("Fill with passkey").isEnabled)

            val key = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
            val signedAuthority = ApprovalAuthority({ frame ->
                val signature = Signature.getInstance("SHA256withECDSA").run {
                    initSign(key.private)
                    update(frame.bytes())
                    ApprovalSignature(sign())
                }
                CompletableFuture.completedFuture(signature)
            }, { key.public })
            val pendingBack = offer(pending.summary, signedAuthority)
            chrome.update(waiting.copy(passkeyApproval = pendingBack), "Claude", task, 1_800_000L)
            check(pending.result.toCompletableFuture().getNow(null) == PasskeyReply.Blocked)
            check(chrome.dismissSheet() && !pendingBack.result.toCompletableFuture().isDone)
            screenshotHas(chrome)
            scheduler.advance(400)
            chrome.buttonStartingWith("Fill with passkey").performClick()
            val signed = pendingBack.result.toCompletableFuture().getNow(null) as PasskeyReply.Signed
            check(P256ApprovalVerifier.verify(signed.approval.frame, signed.approval.signature, key.public))
            check(chrome.dismissSheet())
            check(!signedAuthority.verifyAndConsume(signed.approval, pendingBack.summary) { requirement(pendingBack.summary) })

            val native = CompletableFuture<ApprovalSignature?>()
            val detaching = offer(pending.summary, ApprovalAuthority({ native }, { key.public }))
            chrome.update(waiting.copy(passkeyApproval = detaching), "Claude", task, 1_800_000L)
            screenshotHas(chrome)
            scheduler.advance(400)
            chrome.buttonStartingWith("Fill with passkey").performClick()
            check(detaching.signing && !native.isDone)
            activity.setContentView(View(activity))
            check(detaching.result.toCompletableFuture().getNow(null) == PasskeyReply.Blocked)
            check(native.isCancelled)
        }
    }

    @JvmStatic
    fun runtimeFocusAndHandoff(activity: MainActivity, instrumentation: Instrumentation) {
        lateinit var chrome: DriveChrome
        lateinit var runner: StepRunner
        lateinit var lifecycle: DriveLifecycle
        val scheduler = AndroidDriveScheduler()
        val defaults = RuleDefaults.bundled()
        val engine = RuleEngine(defaults, passkeyEnabled = true)
        val origin = checkNotNull(Origin.parse("https://general.fixture.invalid"))
        val page = URI(origin.value)
        val ref = ElementRef("123-456-789:1", "e1")
        val step = DriveStep.Click(ref)
        val details = ApprovalDetails.Delete(listOf("Fixture draft"))
        val target = StepTarget(ref, "button", "Delete fixture draft", "button", false, null, null,
            emptyList(), true, TargetRect(24f, 40f, 180f, 90f), displaySourceOrigin = origin.value)
        val key = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val requests = mutableListOf<NativeAttempt>()
        val audit = mutableListOf<DriveAuditEvent>()
        var dispatches = 0
        var nextGuard: CompletableFuture<GuardLease?>? = null
        var delayedGuardStarts = 0
        val authority = ApprovalAuthority({ frame ->
            val attempt = NativeAttempt(frame, focusDialog(activity))
            requests.add(attempt)
            attempt.reply.whenComplete { _, _ ->
                if (attempt.reply.isCancelled) attempt.dialog.dismiss()
            }
            attempt.reply
        }, { key.public })
        instrumentation.awaitUi("focused fixture activity", activity::hasWindowFocus)
        instrumentation.onUi {
            val gecko = DriveGeckoView(activity)
            lifecycle = DriveLifecycle(activity, gecko, { runner.state.passkeyApproval }, { runner.onBrowserAvailable() }) {
                runner.pause(it)
            }
            val browser = object : DriveBrowser {
                override fun isAvailable() = lifecycle.isAvailable()
                override fun tabs() = listOf(DriveTab("t1", "", false, true))
                override fun cancelInput() = Unit
                override fun prepare(step: DriveStep) = CompletableFuture.completedFuture<PreparedBrowserStep?>(
                    object : PreparedBrowserStep {
                        override val context = StepContext(step, "t1", page, target = target)
                        override fun screenPresentation() = CompletableFuture.completedFuture(true)
                        override fun screenAuditOrigin() = CompletableFuture.completedFuture<String?>(origin.value)
                    },
                )
                override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletableFuture<Boolean> {
                    check(isAvailable() && stillAuthorized()) { "Passed the native effect boundary without authority" }
                    dispatches++
                    return CompletableFuture.completedFuture(true)
                }
            }
            val finish = scheduler.nowMillis() + 600_000
            runner = StepRunner(browser, { context ->
                val summary = ApprovalSummary("session-1", checkNotNull(context.approvalStepId), context.tabId,
                    origin, checkNotNull(context.target).ref, details)
                val requirement = engine.evaluateStep(RuleRequest("fixture-owner", "fixture-phone", summary.sessionId,
                    defaults.revision, origin, details.action, Preset.STANDARD), summary.bytes()).passkey
                StepPermission.Passkey(summary, checkNotNull(requirement))
            }, {
                val delayed = nextGuard
                if (delayed != null) {
                    nextGuard = null
                    delayedGuardStarts++
                    delayed
                } else CompletableFuture.completedFuture<GuardLease?>(object : GuardLease {
                    override fun finish() = CompletableFuture.completedFuture(true)
                    override fun cancel() = Unit
                })
            }, { audit.add(it) }, scheduler, onState = { chrome.update(it, "Claude", "Clean up a fixture draft", finish) },
                approvalAuthority = authority)
            chrome = DriveChrome(activity, LemmaTokens.warmPaper, scheduler, { runner.pause(PauseReason.TAKE_OVER) },
                { runner.giveBack() }, { runner.stop() }, runner::decide, { CompletableFuture.completedFuture(null) },
                { CompletableFuture.completedFuture(RectF(24f, 40f, 180f, 90f)) }, runner::pause)
            chrome.setBrowserView(gecko)
            activity.setContentView(chrome)
        }
        fun startDrive() {
            instrumentation.awaitUi("foreground browser", lifecycle::isAvailable)
            check(instrumentation.onUi(runner::giveBack))
        }
        fun review() = instrumentation.onUi { runner.run(listOf(step)) }.also {
            instrumentation.awaitUi("presented passkey review") {
                runner.state.passkeyApproval != null && chrome.buttonStartingWith("Approve with passkey").isEnabled
            }
        }
        fun signInDialog(): NativeAttempt {
            val attempt = instrumentation.onUi {
                val count = requests.size
                check(chrome.buttonStartingWith("Approve with passkey").performClick())
                check(requests.size == count + 1)
                requests.last()
            }
            instrumentation.awaitUi("native signing window focus") {
                attempt.dialog.window?.decorView?.hasWindowFocus() == true && !lifecycle.isAvailable()
            }
            return attempt
        }
        fun assertPaused(reason: PauseReason) = instrumentation.onUi {
            check(runner.state.mode == DriveMode.YOU_ARE_DRIVING && runner.state.pauseReason == reason)
        }
        try {
            startDrive()
            val manual = review()
            instrumentation.onUi { check(chrome.buttonStartingWith("I'll do it myself, your turn").performClick()) }
            check(manual.get(10, TimeUnit.SECONDS).single().outcome == StepOutcome.YOUR_TURN)
            instrumentation.onUi {
                check(runner.state.mode == DriveMode.YOUR_TURN && requests.isEmpty() && dispatches == 0)
                check(chrome.buttonStartingWith("Give back to Claude").performClick())
                check(runner.state.mode == DriveMode.DRIVING)
            }

            val approved = review()
            val signed = signInDialog()
            instrumentation.onUi {
                check(runner.state.mode == DriveMode.WAITING_FOR_YOU)
                check(signed.reply.complete(sign(signed.frame, key)))
                check(dispatches == 0 && !approved.isDone)
                signed.dialog.dismiss()
            }
            check(approved.get(10, TimeUnit.SECONDS).single().outcome == StepOutcome.APPLIED)
            instrumentation.onUi {
                check(dispatches == 1 && audit.last().approval?.frameSha256 == signed.frame.digest)
            }

            val guardReply = CompletableFuture<GuardLease?>()
            instrumentation.onUi { nextGuard = guardReply }
            val resumedThenInterrupted = review()
            val firstWindow = signInDialog()
            instrumentation.onUi {
                check(firstWindow.reply.complete(sign(firstWindow.frame, key)))
                firstWindow.dialog.dismiss()
            }
            instrumentation.awaitUi("signed attempt preparing its guard in the foreground") {
                delayedGuardStarts == 1 && lifecycle.isAvailable() && runner.state.passkeyApproval?.signing == false
            }
            val secondWindow = instrumentation.onUi { focusDialog(activity) }
            try {
                instrumentation.awaitUi("ordinary second window focus") { secondWindow.window?.decorView?.hasWindowFocus() == true }
                check(resumedThenInterrupted.get(10, TimeUnit.SECONDS).single().outcome == StepOutcome.BLOCKED)
                assertPaused(PauseReason.LEFT)
                instrumentation.onUi(secondWindow::dismiss)
                instrumentation.awaitUi("focus returned before late guard completion", lifecycle::isAvailable)
                instrumentation.onUi {
                    var cancelled = false
                    check(guardReply.complete(object : GuardLease {
                        override fun finish() = CompletableFuture.completedFuture(true)
                        override fun cancel() { cancelled = true }
                    }))
                    check(cancelled && dispatches == 1 && audit.last().approval == null)
                }
            } finally {
                instrumentation.onUi(secondWindow::dismiss)
            }

            startDrive()
            val resultAfterWindow = review()
            val workerSigning = signInDialog()
            instrumentation.onUi(workerSigning.dialog::dismiss)
            instrumentation.awaitUi("signer window returned before worker reply", lifecycle::isAvailable)
            val beforeReplyWindow = instrumentation.onUi { focusDialog(activity) }
            try {
                check(resultAfterWindow.get(10, TimeUnit.SECONDS).single().outcome == StepOutcome.BLOCKED)
                assertPaused(PauseReason.LEFT)
                instrumentation.onUi {
                    check(workerSigning.reply.isCancelled && dispatches == 1)
                    check(!workerSigning.reply.complete(sign(workerSigning.frame, key)))
                }
            } finally {
                instrumentation.onUi(beforeReplyWindow::dismiss)
            }

            startDrive()
            val ordinaryFocusLoss = review()
            val unrelated = instrumentation.onUi { focusDialog(activity) }
            try {
                check(ordinaryFocusLoss.get(10, TimeUnit.SECONDS).single().outcome == StepOutcome.BLOCKED)
                assertPaused(PauseReason.LEFT)
            } finally {
                instrumentation.onUi(unrelated::dismiss)
            }

            startDrive()
            val backgrounded = review()
            val pending = signInDialog()
            instrumentation.onUi { lifecycle.onActivityPaused(activity) }
            check(backgrounded.get(10, TimeUnit.SECONDS).single().outcome == StepOutcome.BLOCKED)
            assertPaused(PauseReason.LEFT)
            instrumentation.onUi {
                check(pending.reply.isCancelled && dispatches == 1)
                check(!pending.reply.complete(sign(pending.frame, key)))
                lifecycle.onActivityResumed(activity)
            }

            startDrive()
            val detached = review()
            val detachedAttempt = signInDialog()
            instrumentation.onUi { activity.setContentView(View(activity)) }
            check(detached.get(10, TimeUnit.SECONDS).single().outcome == StepOutcome.BLOCKED)
            instrumentation.onUi {
                check(detachedAttempt.reply.isCancelled && dispatches == 1)
                activity.setContentView(chrome)
            }

            startDrive()
            val stopped = review()
            val stoppedAttempt = signInDialog()
            instrumentation.onUi {
                check(stoppedAttempt.reply.complete(sign(stoppedAttempt.frame, key)))
                check(!stopped.isDone)
                runner.stop()
                stoppedAttempt.dialog.dismiss()
            }
            check(stopped.get(10, TimeUnit.SECONDS).single().outcome == StepOutcome.BLOCKED)
            instrumentation.awaitUi("focus restored after Stop", lifecycle::isAvailable)
            instrumentation.onUi { check(runner.state.mode == DriveMode.STOPPED && dispatches == 1) }
        } finally {
            instrumentation.onUi {
                runner.stop()
                lifecycle.close()
                requests.forEach { it.dialog.dismiss() }
                activity.setContentView(View(activity))
            }
        }
    }

    private class NativeAttempt(val frame: ApprovalFrame, val dialog: Dialog) {
        val reply = CompletableFuture<ApprovalSignature?>()
    }

    private fun focusDialog(activity: MainActivity) = Dialog(activity).apply {
        setContentView(TextView(activity).apply { text = "Fixture dialog" })
        setCancelable(false)
        show()
    }

    private fun sign(frame: ApprovalFrame, key: KeyPair) = Signature.getInstance("SHA256withECDSA").run {
        initSign(key.private)
        update(frame.bytes())
        ApprovalSignature(sign())
    }

    private fun Instrumentation.awaitUi(description: String, ready: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (onUi(ready)) return
            SystemClock.sleep(20)
        }
        error("Timed out waiting for $description")
    }

    private fun screenshotHas(root: View, vararg colors: Long, widthDp: Int = 390, heightDp: Int = 844) {
        val density = root.resources.displayMetrics.density
        val width = (widthDp * density).roundToInt()
        val height = (heightDp * density).roundToInt()
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, width, height)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            root.draw(Canvas(bitmap))
            if (colors.isEmpty()) return
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            for (color in colors) check(pixels.count { it == color.toInt() } >= 12) { "Missing theme color ${color.toString(16)}" }
        } finally {
            bitmap.recycle()
        }
    }

    private fun View.buttonStartingWith(label: String): Button =
        descendants().filterIsInstance<Button>().first { it.contentDescription?.startsWith(label) == true }

    private fun View.descendants(): Sequence<View> = sequence {
        if (visibility != View.VISIBLE) return@sequence
        yield(this@descendants)
        if (this@descendants is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).descendants())
    }

    private class FixtureScheduler : DriveScheduler {
        private class Task(val at: Long, val action: () -> Unit)
        private var time = 0L
        private val tasks = mutableListOf<Task>()
        override fun nowMillis() = time
        override fun dispatch(action: () -> Unit) = action()
        override fun after(delayMillis: Long, action: () -> Unit): AutoCloseable {
            val task = Task(time + delayMillis, action)
            tasks.add(task)
            return AutoCloseable { tasks.remove(task) }
        }
        fun advance(millis: Long) {
            val end = time + millis
            while (true) {
                val next = tasks.filter { it.at <= end }.minByOrNull { it.at } ?: break
                tasks.remove(next)
                time = next.at
                next.action()
            }
            time = end
        }
    }
}
