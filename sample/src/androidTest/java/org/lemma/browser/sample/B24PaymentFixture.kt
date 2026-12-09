// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Matrix
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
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
import org.lemma.browser.guard.NetworkDecision
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension

internal object B24PaymentFixture {
    enum class GatewayEntry { OPEN_TAB, NAVIGATE, OWNER_TAP }

    private const val HOSTED_OPTION_Y = 115f

    @JvmStatic
    fun run(activity: MainActivity, instrumentation: Instrumentation) {
        val initial = URI("http://127.0.0.1:8765/b24-upi.html?show&launch&shadow")
        val statuses = LinkedBlockingQueue<PaymentStatus>()
        val launches = LinkedBlockingQueue<Intent>()
        val installed = CompletableFuture<WebExtension>()
        val runtime = instrumentation.onUi { DriveRuntimeFixture.runtime(activity) }
        instrumentation.onUi {
            PageMapper.install(runtime).accept({ installed.complete(checkNotNull(it)) },
                { installed.completeExceptionally(checkNotNull(it)) })
        }
        val extension = installed.get(90, TimeUnit.SECONDS)
        val monitor = instrumentation.monitorChoosers(launches)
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
                receiveDownload = { false }, onTabSession = { _, _ -> }, onStop = {},
                paymentHandover = PaymentHandover { statuses.add(it) },
            ).also { host ->
                activity.setContentView(host.view)
                host.showSetup(DriveSetupRequest("Claude", initial.host, "Checkout fixture",
                    listOf(DriveSetupPreset("fixture", "Fixture", emptyList())), "fixture")) { true }
            }
        }
        val hostPaused = AtomicBoolean()
        val observeChooser = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) hostPaused.set(true)
        }
        try {
            val paymentLabel = "Your turn: pay ₹2,349 on 127.0.0.1 in your UPI app"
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
                    seat.view.find { it is TextView && it.text == paymentLabel } != null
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

            val options = listOf(
                Triple("intent link", 75f, "demo@fixture.invalid"),
                Triple("UPI link", 145f, "demo@fixture.invalid"),
                Triple("scripted button", 215f, "scripted@fixture.invalid"),
                Triple("shadow link", 285f, "shadow@fixture.invalid"),
            )
            instrumentation.onUi { activity.lifecycle.addObserver(observeChooser) }
            for ((option, y, payee) in options) {
                tapCheckout(instrumentation, seat.view, y)
                val chooser = checkNotNull(launches.poll(8, TimeUnit.SECONDS)) {
                    "Owner tap on $option did not reach Android's chooser"
                }
                @Suppress("DEPRECATION")
                val target = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                check(target?.action == Intent.ACTION_VIEW && target.data?.scheme == "upi" && target.data?.host == "pay")
                check(target.data?.getQueryParameter("pa") == payee) { "Wrong chooser destination for $option" }
                check(target.categories == setOf(Intent.CATEGORY_BROWSABLE) && target.component == null &&
                    target.selector == null && target.`package` == null && target.extras == null)
            }
            check(statuses.isEmpty()) { "App launches aren't payment results" }
            instrumentation.onUi {
                checkNotNull(seat.view.find { it is TextView && it.text == paymentLabel })
                checkNotNull(seat.view.find { it is TextView && it.text == "Give back to Claude" }).performClick()
            }
            check(statuses.poll(5, TimeUnit.SECONDS)?.wireValue == "you finished")
            // Include any activity result queued by the last launch, even if Give back ran first.
            instrumentation.waitForIdleSync()
            check(!hostPaused.get()) { "An intercepted chooser paused the owner activity" }
            check(runCatching { instrumentation.onUi { seat.read() }.get(5, TimeUnit.SECONDS) }.isFailure)
            check(runCatching { instrumentation.onUi { seat.listTabs() }.get(5, TimeUnit.SECONDS) }.isFailure)

            val ownerWindow = {
                instrumentation.onUi { FixtureTest.driveWindowState(activity) + ", seatFocus=" + seat.view.hasWindowFocus() } +
                    ", " + FixtureTest.currentFixtureWindow(instrumentation)
            }
            until("the owner window is focused and Drive has resumed after handover", ownerWindow) {
                instrumentation.onUi {
                    seat.view.hasWindowFocus() && seat.view.find { it is TextView && it.text == "Claude is driving" } != null
                }
            }
            val direct = DriveStep.Navigate(URI("upi://pay?pa=demo%40fixture.invalid"))
            val outcome = instrumentation.onUi { seat.run(listOf(direct)) }.get(5, TimeUnit.SECONDS).single().outcome
            check(outcome == StepOutcome.YOUR_TURN) { "Direct handover returned $outcome" }
            check(statuses.poll(5, TimeUnit.SECONDS)?.wireValue == "your_turn_payment")
            check(launches.isEmpty())
            instrumentation.onUi {
                checkNotNull(seat.view.find { it.contentDescription == "Cancel payment handover and stop Drive" }).performClick()
            }
            check(statuses.poll(5, TimeUnit.SECONDS)?.wireValue == "you cancelled")
            tapCheckout(instrumentation, seat.view, 75f)
            check(statuses.isEmpty() && launches.poll(600, TimeUnit.MILLISECONDS) == null)
        } finally {
            instrumentation.onUi {
                activity.lifecycle.removeObserver(observeChooser)
                seat.close()
            }
            monitor.close()
        }
    }

    @JvmStatic
    fun runGateway(activity: MainActivity, instrumentation: Instrumentation, entry: GatewayEntry, allowHosted: Boolean) {
        val query = when (entry) {
            GatewayEntry.OPEN_TAB -> ""
            GatewayEntry.NAVIGATE -> "?no-checkout"
            GatewayEntry.OWNER_TAP -> "?owner"
        }
        val merchant = URI("http://127.0.0.1:8765/b24-redirect.html$query")
        val gateway = URI("http://localhost:8765/b24-hosted.html")
        val events = LinkedBlockingQueue<String>()
        val networkEvents = LinkedBlockingQueue<NetworkDecision>()
        val failAudit = AtomicBoolean(false)
        val launches = LinkedBlockingQueue<Intent>()
        val runtime = instrumentation.onUi { DriveRuntimeFixture.runtime(activity) }
        val installed = CompletableFuture<WebExtension>()
        instrumentation.onUi {
            PageMapper.install(runtime).accept({ installed.complete(checkNotNull(it)) },
                { installed.completeExceptionally(checkNotNull(it)) })
        }
        val extension = installed.get(90, TimeUnit.SECONDS)
        val opened = CompletableFuture<DriveRuntimeFixture.GatewayCheckout>()
        instrumentation.onUi {
            DriveRuntimeFixture.gatewayCheckout(activity, runtime, extension, merchant, allowHosted, {
                check(!failAudit.get()) { "Synthetic step audit failure" }
                events.add("audit")
            }, { networkEvents.add(it) }, PaymentHandover { events.add(it.wireValue) })
                .accept({ opened.complete(checkNotNull(it)) }, { opened.completeExceptionally(checkNotNull(it)) })
        }
        val checkout = opened.get(90, TimeUnit.SECONDS)
        val monitor = instrumentation.monitorChoosers(launches)
        try {
            val detail = { instrumentation.onUi(checkout::trace) + " audits=" + networkEvents.map { "${it.phase}/${it.reason}" } }
            until("the merchant checkout is ready", detail) { instrumentation.onUi(checkout::start) }
            val redirect = merchant.resolve("/b24/gateway-hop")
            val step = when (entry) {
                GatewayEntry.OPEN_TAB -> DriveStep.OpenTab(redirect)
                GatewayEntry.NAVIGATE -> DriveStep.Navigate(redirect)
                GatewayEntry.OWNER_TAP -> DriveStep.Navigate(gateway)
            }
            val result = instrumentation.onUi { checkout.run(step) }.get(18, TimeUnit.SECONDS)
            check(result.single().outcome != StepOutcome.APPLIED)
            check(events.poll(5, TimeUnit.SECONDS) == "audit")
            check(events.poll(5, TimeUnit.SECONDS) == "your_turn_payment")
            check(instrumentation.onUi(checkout::selectedTab) == "t1") { "Checkout did not return to the original tab. ${detail()}" }
            check(launches.isEmpty() && networkEvents.none { it.reason == "owner-payment-gateway" })

            if (entry != GatewayEntry.OWNER_TAP) instrumentation.onUi {
                checkNotNull(checkout.view.find { it.contentDescription == "Continue checkout" }).performClick()
            } else tapCheckout(instrumentation, checkout.view, 75f)
            if (!allowHosted) {
                until("the host refuses the hosted checkout", detail) {
                    instrumentation.onUi { checkout.gatewayRefusedByHost }
                }
                check(networkEvents.none { it.reason == "owner-payment-gateway" })
                check(events.isEmpty() && launches.isEmpty())
                return
            }
            val hostedLabel = "Your turn: pay ₹125.50 on localhost in your UPI app"
            until("the hosted payment band", detail) {
                instrumentation.onUi { checkout.view.find { it is TextView && it.text == hostedLabel } != null }
            }
            until("the hosted checkout and stylesheet audits", detail) {
                networkEvents.count { it.reason == "owner-payment-gateway" } >= 2
            }
            check(networkEvents.filter { it.reason == "owner-payment-gateway" }.all {
                it.initiator == null && it.destination == null && it.method == null
            })
            // The stylesheet moves the colored option to the tap point. Its request audit precedes paint.
            until("the hosted payment option is painted at the tap point", detail) {
                hostedOptionPainted(instrumentation, checkout.view)
            }
            check(launches.isEmpty())
            tapCheckout(instrumentation, checkout.view, HOSTED_OPTION_Y)
            val chooser = checkNotNull(launches.poll(8, TimeUnit.SECONDS)) {
                "Hosted checkout did not open the chooser. ${detail()}"
            }
            @Suppress("DEPRECATION")
            val target = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            check(target?.data?.scheme == "upi" && target.data?.getQueryParameter("pa") == "gateway@fixture.invalid")

            instrumentation.onUi {
                checkNotNull(checkout.view.find { it is TextView && it.text == "Give back to Claude" }).performClick()
            }
            check(events.poll(5, TimeUnit.SECONDS) == "you finished")
            failAudit.set(true)
            val refused = instrumentation.onUi { checkout.run(DriveStep.Navigate(gateway)) }
            check(runCatching { refused.get(5, TimeUnit.SECONDS) }.exceptionOrNull()?.cause?.message == "Synthetic step audit failure")
            check(events.poll(500, TimeUnit.MILLISECONDS) == null && launches.isEmpty())
        } finally {
            instrumentation.onUi(checkout::close)
            monitor.close()
        }
    }

    private fun Instrumentation.monitorChoosers(launches: LinkedBlockingQueue<Intent>): AutoCloseable {
        val observer = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action == Intent.ACTION_CHOOSER) launches.add(intent)
                return null
            }
        }
        addMonitor(observer)
        // Block after capturing the intent. Returning a synthetic result from the observer
        // would pause and resume the host even though startActivity didn't request a result.
        val blocker = addMonitor(IntentFilter(Intent.ACTION_CHOOSER), null, true)
        return AutoCloseable {
            removeMonitor(blocker)
            removeMonitor(observer)
        }
    }

    private fun hostedOptionPainted(instrumentation: Instrumentation, chrome: View): Boolean {
        val painted = instrumentation.onUi {
            val gecko = checkNotNull(findGeckoView(chrome))
            if (!gecko.isShown || !gecko.hasWindowFocus()) return@onUi null
            val (pixelX, pixelY) = gecko.checkoutPoint(HOSTED_OPTION_Y)
            val x = pixelX.toInt()
            val y = pixelY.toInt()
            CompletableFuture<Boolean>().also { result ->
                gecko.capturePixels().accept({ frame ->
                    val match = try {
                        frame != null && x in 0 until frame.width && y in 0 until frame.height &&
                            frame.getPixel(x, y) == Color.rgb(0, 85, 170)
                    } finally {
                        frame?.recycle()
                    }
                    result.complete(match)
                }, { result.complete(false) })
            }
        } ?: return false
        return try {
            painted.get(1, TimeUnit.SECONDS)
        } catch (_: TimeoutException) {
            false
        }
    }

    private fun tapCheckout(instrumentation: Instrumentation, chrome: View, y: Float) {
        val screen = instrumentation.onUi {
            val gecko = checkNotNull(findGeckoView(chrome))
            val point = gecko.checkoutPoint(y)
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

    private fun GeckoView.checkoutPoint(y: Float) = floatArrayOf(75f, y).also { point ->
        val matrix = Matrix()
        checkNotNull(session).getClientToSurfaceMatrix(matrix)
        matrix.mapPoints(point)
    }

    private fun until(label: String, detail: () -> String = { "" }, test: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (test()) return
            SystemClock.sleep(60)
        }
        error("Timed out waiting for $label ${detail()}".trimEnd())
    }

    private fun View.find(match: (View) -> Boolean): View? {
        if (match(this)) return this
        if (this is ViewGroup) for (index in 0 until childCount) {
            getChildAt(index).find(match)?.let { return it }
        }
        return null
    }
}
