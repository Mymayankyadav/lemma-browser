// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.DriveState
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.approval.*
import org.lemma.browser.approvals.DriveChrome
import org.lemma.browser.approvals.LemmaTokens
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CompletableFuture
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
                    listOf("Items, Travel mug × 2\nNotebook", "Payment method, UPI", "Delivery, Home", "Total, ₹1,234.50"),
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
                val summary = ApprovalSummary("session-1", "step-1", "t1", origin,
                    ElementRef("123-456-789:1", "e1"), details,
                    requestCommitment = if (details is ApprovalDetails.AccountChange) {
                        ApprovalRequestCommitment.Binder().commit("setting=recovery&value=fixture".encodeToByteArray())
                    } else null)
                val prompt = offer(summary)
                val result = prompt.result.toCompletableFuture()
                if (details is ApprovalDetails.Order) scheduler.advance(120_500)
                chrome.update(waiting, "Claude", task, 1_800_000L, prompt)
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
            chrome.update(waiting, "Claude", task, 1_800_000L, longOrder)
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
            chrome.update(waiting, "Claude", task, 1_800_000L, pending)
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
            chrome.update(waiting, "Claude", task, 1_800_000L, pendingBack)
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
            chrome.update(waiting, "Claude", task, 1_800_000L, detaching)
            screenshotHas(chrome)
            scheduler.advance(400)
            chrome.buttonStartingWith("Fill with passkey").performClick()
            check(detaching.signing && !native.isDone)
            activity.setContentView(View(activity))
            check(detaching.result.toCompletableFuture().getNow(null) == PasskeyReply.Blocked)
            check(native.isCancelled)
        }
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
