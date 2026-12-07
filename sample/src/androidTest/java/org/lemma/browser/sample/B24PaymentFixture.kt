// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Matrix
import android.os.SystemClock
import android.os.ParcelFileDescriptor
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.DriveRulePolicy
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.GuardLease
import org.lemma.browser.agent.PageMapper
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.payment.PaymentHandover
import org.lemma.browser.agent.payment.PaymentStatus
import org.lemma.browser.approvals.DriveSetupPreset
import org.lemma.browser.approvals.DriveSetupRequest
import org.lemma.browser.approvals.GeckoDriveSeat
import org.lemma.browser.approvals.LemmaTokens
import org.lemma.browser.core.DriveRuntimeFixture
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension

internal object B24PaymentFixture {
    @JvmStatic
    fun run(activity: MainActivity, instrumentation: Instrumentation) {
        val initial = URI("http://127.0.0.1:8765/b24-upi.html?show&launch&shadow&trace")
        val statuses = LinkedBlockingQueue<PaymentStatus>()
        val launches = LinkedBlockingQueue<Intent>()
        val pageGesture = AtomicReference("")
        val installed = CompletableFuture<WebExtension>()
        val runtime = instrumentation.onUi { DriveRuntimeFixture.runtime(activity) }
        instrumentation.onUi {
            PageMapper.install(runtime).accept({ installed.complete(checkNotNull(it)) },
                { installed.completeExceptionally(checkNotNull(it)) })
        }
        val extension = installed.get(90, TimeUnit.SECONDS)
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_CHOOSER) return null
                launches.add(intent)
                // Observe the real framework launch without picking an app or making a payment.
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        instrumentation.addMonitor(monitor)
        val seat = instrumentation.onUi {
            GeckoDriveSeat(activity, runtime, extension, initial, LemmaTokens.warmPaper,
                policy = DriveRulePolicy(RuleEngine(RuleDefaults.bundled()), inputs = { _, _ -> null }) { null },
                guard = {
                    CompletableFuture.completedFuture(object : GuardLease {
                        override fun finish() = CompletableFuture.completedFuture(true)
                        override fun cancel() = Unit
                    })
                },
                audit = {},
                allowsUri = { it.scheme == "http" && it.host == initial.host && it.port == initial.port },
                receiveDownload = { false }, onTabSession = { _, session ->
                    val content = checkNotNull(session.contentDelegate)
                    session.contentDelegate = object : org.mozilla.geckoview.GeckoSession.ContentDelegate by content {
                        override fun onTitleChange(session: org.mozilla.geckoview.GeckoSession, title: String?) {
                            if (title?.startsWith("B24 trace:") == true) pageGesture.set(title)
                            content.onTitleChange(session, title)
                        }
                    }
                }, onStop = {},
                paymentHandover = PaymentHandover { statuses.add(it) },
            ).also { host ->
                activity.setContentView(host.view)
                host.showSetup(DriveSetupRequest("Claude", initial.host, "Checkout fixture",
                    listOf(DriveSetupPreset("fixture", "Fixture", emptyList())), "fixture")) { true }
            }
        }
        try {
            until("Drive becomes available") {
                instrumentation.onUi {
                    if (seat.view.find { it.contentDescription == "Start Claude's drive session" } != null) {
                        seat.view.find { it.contentDescription == "Start Claude's drive session" }?.performClick()
                    }
                    seat.view.find { it is TextView && (it.text == "Claude is driving" || it.text.startsWith("Your turn: pay")) } != null
                }
            }
            check(statuses.poll(5, TimeUnit.SECONDS)?.wireValue == "your_turn_payment")
            until("the native payment band shows the amount") {
                instrumentation.onUi {
                    seat.view.find { it is TextView && it.text == "Your turn: pay ₹2,349 on 127.0.0.1 in your UPI app" } != null
                }
            }
            val click = DriveStep.Click(ElementRef("12345:1", "e1"))
            check(instrumentation.onUi { seat.run(listOf(click)) }.get(5, TimeUnit.SECONDS)
                .single().outcome == StepOutcome.YOUR_TURN)
            check(launches.poll(400, TimeUnit.MILLISECONDS) == null)
            val blockedRead = runCatching { instrumentation.onUi { seat.read() }.get(5, TimeUnit.SECONDS) }
            check(blockedRead.exceptionOrNull()?.cause?.message == "your_turn_payment")
            val blockedTabs = runCatching { instrumentation.onUi { seat.listTabs() }.get(5, TimeUnit.SECONDS) }
            check(blockedTabs.exceptionOrNull()?.cause?.message == "your_turn_payment")

            for ((option, y) in listOf("intent link" to 75f, "UPI link" to 145f, "scripted button" to 215f, "shadow link" to 285f)) {
                tapCheckout(instrumentation, seat.view, y)
                val chooser = checkNotNull(launches.poll(8, TimeUnit.SECONDS)) {
                    "Owner tap on $option did not reach Android's chooser. ${pageGesture.get()} ${gestureTrace(instrumentation)}"
                }
                @Suppress("DEPRECATION")
                val target = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                check(target?.action == Intent.ACTION_VIEW && target.data?.scheme == "upi" && target.data?.host == "pay")
                check(target.categories == setOf(Intent.CATEGORY_BROWSABLE) && target.component == null &&
                    target.selector == null && target.`package` == null && target.extras == null)
            }
            check(statuses.isEmpty()) { "App launches aren't payment results" }
            instrumentation.onUi {
                checkNotNull(seat.view.find { it is TextView && it.text == "Give back to Claude" }).performClick()
            }
            check(statuses.poll(5, TimeUnit.SECONDS)?.wireValue == "you finished")
            check(runCatching { instrumentation.onUi { seat.read() }.get(5, TimeUnit.SECONDS) }.isFailure)
            check(runCatching { instrumentation.onUi { seat.listTabs() }.get(5, TimeUnit.SECONDS) }.isFailure)

            val direct = DriveStep.Navigate(URI("upi://pay?pa=demo%40fixture.invalid"))
            check(instrumentation.onUi { seat.run(listOf(direct)) }.get(5, TimeUnit.SECONDS)
                .single().outcome == StepOutcome.YOUR_TURN)
            check(statuses.poll(5, TimeUnit.SECONDS)?.wireValue == "your_turn_payment")
            check(launches.isEmpty())
            instrumentation.onUi {
                checkNotNull(seat.view.find { it.contentDescription == "Cancel payment handover and stop Drive" }).performClick()
            }
            check(statuses.poll(5, TimeUnit.SECONDS)?.wireValue == "you cancelled")
            tapCheckout(instrumentation, seat.view, 75f)
            check(statuses.isEmpty() && launches.poll(600, TimeUnit.MILLISECONDS) == null)
        } finally {
            instrumentation.onUi(seat::close)
            instrumentation.removeMonitor(monitor)
        }
    }

    private fun gestureTrace(instrumentation: Instrumentation): String = runCatching {
        val output = instrumentation.uiAutomation.executeShellCommand("logcat -d -s LemmaB24Gesture:D")
        ParcelFileDescriptor.AutoCloseInputStream(output).bufferedReader().useLines { lines ->
            lines.mapNotNull { it.substringAfter("LemmaB24Gesture: ", "").takeIf(String::isNotEmpty) }
                .toList().takeLast(12).joinToString(" | ")
        }
    }.getOrDefault("Gesture trace unavailable")

    private fun tapCheckout(instrumentation: Instrumentation, chrome: View, y: Float) {
        val screen = instrumentation.onUi {
            val gecko = checkNotNull(chrome.find { it is GeckoView }) as GeckoView
            val point = floatArrayOf(75f, y)
            val matrix = Matrix()
            checkNotNull(gecko.session).getClientToSurfaceMatrix(matrix)
            matrix.mapPoints(point)
            val position = IntArray(2).also(gecko::getLocationOnScreen)
            point[0] += position[0]
            point[1] += position[1]
            point
        }
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, screen[0], screen[1], 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try {
                instrumentation.sendPointerSync(event)
            } finally {
                event.recycle()
            }
        }
    }

    private fun until(label: String, test: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (test()) return
            SystemClock.sleep(60)
        }
        error("Timed out waiting for $label")
    }

    private fun View.find(match: (View) -> Boolean): View? {
        if (match(this)) return this
        if (this is ViewGroup) for (index in 0 until childCount) {
            getChildAt(index).find(match)?.let { return it }
        }
        return null
    }
}
