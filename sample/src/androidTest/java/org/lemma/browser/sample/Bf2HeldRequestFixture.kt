// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.ImageView
import org.lemma.browser.agent.*
import org.lemma.browser.approvals.DriveChrome
import org.lemma.browser.approvals.LemmaTokens
import org.lemma.browser.core.DriveRuntimeFixture
import org.mozilla.geckoview.WebExtension
import java.net.HttpURLConnection
import java.net.URI
import java.util.IdentityHashMap
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Drives the native sheet and measures exactly what reached the owned Gecko request's server. */
internal object Bf2HeldRequestFixture {
    @JvmStatic
    fun run(activity: MainActivity, instrumentation: Instrumentation) {
        val runtime = instrumentation.onUi { DriveRuntimeFixture.runtime(activity) }
        val installed = CompletableFuture<WebExtension>()
        instrumentation.onUi {
            PageMapper.install(runtime).accept({ installed.complete(checkNotNull(it)) },
                { installed.completeExceptionally(checkNotNull(it)) })
        }
        val extension = installed.get(90, TimeUnit.SECONDS)
        // Separate numeric runs so the fixture ID itself never resembles a card number.
        val run = UUID.randomUUID().toString().replace('-', 'a')
        val root = URI("http://127.0.0.1:8765")
        val input = root.resolve("/bf2-approval.html?run=$run")
        lateinit var browser: GeckoDriveBrowser
        lateinit var lifetime: DriveLifecycle
        lateinit var runner: StepRunner
        lateinit var chrome: DriveChrome
        val clock = ApprovalClock()
        val audit = arrayListOf<DriveAuditEvent>()
        val states = arrayListOf<DriveState>()
        val redirectChecks = linkedSetOf<String>()
        val armedReads = arrayListOf<String>()
        val checkedReads = arrayListOf<String>()
        val checkedWrites = arrayListOf<String>()
        val proofs = DriveRuntimeFixture.ProofTrace()
        // Key by this exact click, even if a later step reuses the same label or element ref.
        val heldWrites = IdentityHashMap<DriveStep, HeldWrite>()
        instrumentation.onUi {
            val gecko = DriveGeckoView(activity)
            lifetime = DriveLifecycle(activity, gecko) { runner.pause(it) }
            browser = GeckoDriveBrowser(gecko, runtime, extension, lifetime::isAvailable, { url ->
                url.scheme == root.scheme && url.host == root.host && url.port == root.port
            }, { false }, onTabSession = { _, session -> proofs.attach(session, extension) })
            val observedBrowser = object : DriveBrowser by browser {
                override fun settle(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletableFuture<StepSettlement> {
                    val proof = heldWrites[step.context.step]
                    val started = SystemClock.uptimeMillis()
                    return browser.settle(step, stillAuthorized).also { pending ->
                        if (proof != null) {
                            check(proof.settlement == null) { "Duplicate held-write settlement" }
                            proof.started = started
                            proof.settlement = pending
                        }
                    }
                }
            }
            runner = StepRunner(observedBrowser, { context ->
                val operation = when (context.target?.name) {
                    "Send approved fixture" -> "allow"
                    "Send approved string fixture" -> "allow-string"
                    "Send blocked fixture" -> "block"
                    "Send expired fixture" -> "expire"
                    "Send delayed write" -> "delayed-write"
                    "Send interrupted write" -> "interrupted-write"
                    "Send private fixture" -> "known-credential"
                    "Send newly private caption" -> "late-preview"
                    else -> null
                }
                when (val action = context.step) {
                    is DriveStep.Click -> StepPermission.Ask(awaitRequest = context.target?.role != "link",
                        expectedWrite = operation?.let { RequestEndpoint("POST", root.resolve("/bf2-approval/$it?run=$run")) })
                    is DriveStep.Navigate -> {
                        redirectChecks.add(action.uri.path)
                        if (action.uri.path == "/bf2-approval/confirmation" || action.uri == input) StepPermission.Allow else StepPermission.Block
                    }
                    else -> StepPermission.Allow
                }
            }, { context ->
                val path = (context.step as? DriveStep.Navigate)?.uri?.path
                val name = context.target?.name
                if (path != null) armedReads.add(path)
                CompletableFuture.completedFuture(object : GuardLease {
                    override fun finish(): CompletableFuture<Boolean> {
                        if (path != null) checkedReads.add(path)
                        if (name != null) checkedWrites.add(name)
                        heldWrites[context.step]?.checked?.complete(Unit)
                        return CompletableFuture.completedFuture(true)
                    }
                    override fun cancel() = Unit
                })
            }, { audit.add(it) }, clock, onState = {
                states.add(it)
                chrome.update(it, "Claude", "Verify held requests", clock.nowMillis() + 600_000)
            })
            chrome = DriveChrome(activity, LemmaTokens.warmPaper, clock, { runner.pause(PauseReason.TAKE_OVER) },
                { runner.giveBack() }, { runner.stop() }, { id, choice -> runner.decide(id, choice) },
                browser::crop, browser::locate, runner::pause, browser::locateForDisplay, { browser.refreshApproval(runner, it) })
            chrome.setBrowserView(gecko)
            activity.setContentView(chrome)
            browser.openOwnerPage(input)
        }
        try {
            await("the Gecko submission fixture") {
                runCatching { instrumentation.onUi { browser.read() }.get(4, TimeUnit.SECONDS).data.optString("title") }
                    .getOrNull() == "Held request fixture"
            }
            check(instrumentation.onUi(runner::giveBack))
            var selectedControl = ""
            fun click(label: String, vararg queued: DriveStep, held: HeldWrite? = null): CompletableFuture<List<StepResult>> {
                selectedControl = label
                // Give the native chrome time to lay out after the preceding sheet closes.
                val frame = CompletableFuture<Unit>()
                instrumentation.onUi {
                    chrome.postOnAnimation { chrome.postOnAnimation { frame.complete(Unit) } }
                }
                frame.get(5, TimeUnit.SECONDS)
                val data = instrumentation.onUi { browser.read(PageRead(PageScope.PAGE)) }.get(8, TimeUnit.SECONDS).data
                val entries = data.getJSONArray("elements")
                val ref = (0 until entries.length()).map(entries::getJSONObject)
                    .first { it.optString("name") == label }.getString("ref")
                val step = DriveStep.Click(ElementRef(data.getString("id"), ref))
                return instrumentation.onUi {
                    if (held != null) {
                        held.auditsBefore = audit.size
                        heldWrites[step] = held
                    }
                    runner.run(listOf(step, *queued))
                }
            }
            fun checkHeldSettlement(held: HeldWrite, receipt: CompletableFuture<List<StepResult>>) {
                // The original write must pass its guard promptly while the response is still held.
                held.checked.get(5, TimeUnit.SECONDS)
                val pending = instrumentation.onUi {
                    val observation = checkNotNull(held.settlement) { "The held click did not start settlement" }
                    check(!observation.isDone && !receipt.isDone && audit.size == held.auditsBefore) {
                        "The held click must still be settling with no receipt or audit"
                    }
                    observation
                }
                // Observe the same Gecko future returned to StepRunner. Never release the server latch here.
                // A second eight-second timer would race the main-thread deadline callback.
                await("the held click's bounded page settlement") { pending.isDone || receipt.isDone }
                check(pending.isDone) { "The receipt completed before the held click's page settlement" }
                val observed = pending.join()
                check(!observed.settled && SystemClock.uptimeMillis() - held.started >= 8_000L) {
                    "An open response must remain unsettled through the B48 cap"
                }
            }
            fun approval(result: CompletableFuture<List<StepResult>>): DriveApproval {
                await("a sheet for $selectedControl") {
                    check(!result.isDone) { "$selectedControl ended before approval: ${result.join()}" }
                    instrumentation.onUi { runner.state.mode == DriveMode.WAITING_FOR_YOU }
                }
                return instrumentation.onUi { checkNotNull(runner.state.approval) }
            }
            fun fixtureRequest(operation: String, method: String = "GET"): String {
                val connection = root.resolve("/bf2-approval/$operation?run=$run").toURL().openConnection() as HttpURLConnection
                connection.requestMethod = method
                connection.connectTimeout = 5_000
                connection.readTimeout = 5_000
                return try { connection.inputStream.bufferedReader().use { it.readText() } } finally { connection.disconnect() }
            }
            fun observe() = fixtureRequest("observed")
            fun pageShows(text: String): Boolean = runCatching {
                instrumentation.onUi { browser.read() }.get(4, TimeUnit.SECONDS).data.toString().contains(text)
            }.getOrDefault(false)
            fun press(label: String) {
                instrumentation.onUi { clock.advance(StepRunner.APPROVAL_TAP_GUARD_MS) }
                await("enabled $label button") {
                    instrumentation.onUi {
                        val views = arrayListOf<View>()
                        chrome.findViewsWithText(views, label, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                        val button = views.filterIsInstance<Button>().singleOrNull()
                        button?.isEnabled == true && button.performClick()
                    }
                }
            }
            fun fieldDescription(value: String) = instrumentation.onUi {
                val views = arrayListOf<View>()
                chrome.findViewsWithText(views, value, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                views.any { it.contentDescription == value }
            }
            fun hasCrop(label: String) = instrumentation.onUi {
                val views = arrayListOf<View>()
                chrome.findViewsWithText(views, "Preview of $label", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                views.filterIsInstance<ImageView>().singleOrNull()?.let { it.isShown && it.drawable != null } == true
            }

            check(fixtureRequest("hold-confirmation", "POST") == "holding")
            val confirmation = HeldWrite()
            val allowed = click("Send approved fixture", held = confirmation)
            val allowedRequest = approval(allowed)
            check(allowedRequest.target?.fields == listOf(
                PreviewField("run", run, false), PreviewField("item", "\"lab book\"", false, PreviewValueType.JSON_STRING),
                PreviewField("quantity", "2", false, PreviewValueType.JSON_NUMBER),
            ))
            await("the first verified crop and fields on the real approval sheet") {
                hasCrop("Send approved fixture") && fieldDescription("quantity, 2, JSON number")
            }
            for (palette in listOf(LemmaTokens.warmGraphite, LemmaTokens.warmPaper)) {
                instrumentation.onUi { chrome.setPalette(palette) }
                await("the freshly screened approval after changing the palette") { hasCrop("Send approved fixture") }
                check(instrumentation.onUi { runner.state.approval === allowedRequest })
                check(fieldDescription("quantity, 2, JSON number") && observe().isEmpty())
            }
            check(observe().isEmpty())
            val numberSent = """allow {"item":"lab book","quantity":2}""" + "\nconfirmation"
            try {
                press("Allow this step once")
                await("the separately allowed confirmation with its body held") { observe() == numberSent }
                checkHeldSettlement(confirmation, allowed)
                check(allowed.get(5, TimeUnit.SECONDS).single().outcome == StepOutcome.APPLIED)
                check(!allowed.join().single().settled)
                check(audit.single().outcome == StepOutcome.APPLIED)
                check(instrumentation.onUi {
                    armedReads == listOf("/bf2-approval/confirmation") && checkedReads.isEmpty()
                })
            } finally {
                check(fixtureRequest("release-confirmation", "POST") == "released")
            }
            await("the confirmation response after release") { pageShows("Confirmation finished") }
            await("the confirmation's own guard post-check") {
                instrumentation.onUi { checkedReads == listOf("/bf2-approval/confirmation") }
            }

            val stringWrite = click("Send approved string fixture")
            check(approval(stringWrite).target?.fields?.contains(
                PreviewField("quantity", "\"2\"", false, PreviewValueType.JSON_STRING)) == true)
            await("the string field and its verified crop") {
                hasCrop("Send approved string fixture") && fieldDescription("quantity, \"2\", JSON string")
            }
            check(observe() == numberSent)
            press("Allow this step once")
            check(stringWrite.get(20, TimeUnit.SECONDS).single().outcome == StepOutcome.APPLIED)
            val sent = numberSent + "\n" + """allow-string {"item":"lab book","quantity":"2"}"""
            await("a separate policy decision for the refused confirmation") {
                instrumentation.onUi { redirectChecks == setOf("/bf2-approval/confirmation", "/bf2-approval/blocked-confirmation") }
            }
            check(instrumentation.onUi { armedReads == listOf("/bf2-approval/confirmation") })
            check(observe() == sent)

            val blocked = click("Send blocked fixture")
            check(approval(blocked).target?.fields?.contains(
                PreviewField("quantity", "3", false, PreviewValueType.JSON_NUMBER)) == true)
            check(observe() == sent)
            press("Block this step")
            check(blocked.get(10, TimeUnit.SECONDS).single().outcome == StepOutcome.BLOCKED)
            check(observe() == sent)

            val expired = click("Send expired fixture")
            val pending = approval(expired)
            check(pending.displayAddress == root.resolve("/bf2-approval/expire").toString() && observe() == sent)
            instrumentation.onUi { clock.advance(StepRunner.APPROVAL_TIMEOUT_MS) }
            check(expired.get(10, TimeUnit.SECONDS).single().outcome == StepOutcome.BLOCKED)
            check(observe() == sent)

            var writesObserved = sent
            for ((label, operation, command, reply, marker) in listOf(
                WriteResponse("Send delayed write", "delayed-write", "release-delayed-write", "released", "Delayed write response finished"),
                WriteResponse("Send interrupted write", "interrupted-write", "interrupt-write", "interrupted", "Write response interrupted"),
            )) {
                val held = HeldWrite()
                val write = click(label, held = held)
                check(approval(write).displayAddress == root.resolve("/bf2-approval/$operation").toString())
                check(observe() == writesObserved)
                check(instrumentation.onUi { label !in checkedWrites })
                writesObserved += "\n$operation " + """{"item":"lab book","quantity":3}"""
                try {
                    press("Allow this step once")
                    checkHeldSettlement(held, write)
                    check(write.get(5, TimeUnit.SECONDS).single().outcome == StepOutcome.APPLIED)
                    check(!write.join().single().settled)
                    check(observe() == writesObserved && !pageShows(marker))
                    check(instrumentation.onUi {
                        checkedWrites.count { it == label } == 1 && audit.last().outcome == StepOutcome.APPLIED
                    })
                } finally {
                    check(fixtureRequest(command, "POST") == reply)
                }
                await(marker) { pageShows(marker) }
            }

            val privateLink = click("Open private fixture link")
            val linkPreview = approval(privateLink)
            check(linkPreview.displayAddress == null && linkPreview.target?.destination == null)
            check(instrumentation.onUi {
                val labels = arrayListOf<View>()
                chrome.findViewsWithText(labels, "Address hidden", View.FIND_VIEWS_WITH_TEXT)
                labels.isNotEmpty()
            })
            press("Block this step")
            check(privateLink.get(10, TimeUnit.SECONDS).single().outcome == StepOutcome.BLOCKED)
            check(observe() == writesObserved)

            for (maskedName in listOf("note", "••••")) {
                val privateWrite = click("Send private fixture")
                check(privateWrite.get(10, TimeUnit.SECONDS).single().outcome == StepOutcome.YOUR_TURN)
                check(instrumentation.onUi {
                    val state = runner.state
                    state.approval == null && state.handOff?.target?.fields == listOf(
                        PreviewField("run", run, false), PreviewField(maskedName, "••••", true, PreviewValueType.JSON_STRING),
                    ) && "Send private fixture" !in checkedWrites
                })
                check(observe() == writesObserved)
                check(instrumentation.onUi(runner::giveBack))
            }

            val statesBeforePrivateCaption = instrumentation.onUi { states.size }
            val privateCaption = click("Send newly private caption")
            check(privateCaption.get(10, TimeUnit.SECONDS).single().outcome == StepOutcome.BLOCKED)
            check(observe() == writesObserved)
            check(instrumentation.onUi {
                states.drop(statesBeforePrivateCaption).none { it.approval != null } &&
                    runner.state.activeTarget == null && "Send newly private caption" !in checkedWrites
            })

            val search = click("Search with computed fields")
            check(approval(search).target?.fields?.contains(PreviewField("sort", "price", false)) == true)
            check(observe() == writesObserved)
            press("Allow this step once")
            check(search.get(20, TimeUnit.SECONDS).single().outcome == StepOutcome.APPLIED)
            check(observe() == "$writesObserved\nform &query=fiction&sort=price")
            await("the approved form result") { pageShows("Approved fixture result") }

            val returned = instrumentation.onUi { runner.run(listOf(DriveStep.Navigate(input))) }
            check(returned.get(10, TimeUnit.SECONDS).single().outcome == StepOutcome.APPLIED)
            await("the restored approval fixture") { pageShows("Held request fixture") }
            val beforeStop = observe()
            val armedBeforeStop = instrumentation.onUi { armedReads.toList() }
            instrumentation.onUi { clock.freeze() }
            val queued = DriveStep.Navigate(root.resolve("/bf2-approval/confirmation?run=$run"))
            val stopped = click("Send blocked fixture", queued)
            val stopApproval = approval(stopped)
            check(stopApproval.target?.fields?.contains(PreviewField("quantity", "3", false, PreviewValueType.JSON_NUMBER)) == true)
            check(observe() == beforeStop)
            await("the immediate approval Stop control") {
                instrumentation.onUi { Bf2ApprovalFixture.approvalStop(chrome).createAccessibilityNodeInfo().isVisibleToUser }
            }
            instrumentation.onUi {
                check(clock.nowMillis() == stopApproval.shownAt)
                check(!runner.decide(stopApproval.id, ApprovalChoice.BLOCK))
                val stop = Bf2ApprovalFixture.approvalStop(chrome)
                check(stop.isEnabled && stop.createAccessibilityNodeInfo().isVisibleToUser)
                touchStop(chrome, stop) { check(runner.state.mode == DriveMode.STOPPED) }
                check(runner.state.approval == null && !runner.giveBack())
                clock.advance(StepRunner.APPROVAL_TIMEOUT_MS)
                check(!runner.decide(stopApproval.id, ApprovalChoice.ALLOW_ONCE))
            }
            check(stopped.get(5, TimeUnit.SECONDS) == listOf(StepResult(StepKind.CLICK, StepOutcome.BLOCKED)))
            check(observe() == beforeStop)
            check(instrumentation.onUi { armedReads == armedBeforeStop && runner.state.mode == DriveMode.STOPPED })
            check(audit.map(DriveAuditEvent::outcome) == listOf(
                StepOutcome.APPLIED, StepOutcome.APPLIED, StepOutcome.BLOCKED, StepOutcome.BLOCKED,
                StepOutcome.APPLIED, StepOutcome.APPLIED, StepOutcome.BLOCKED, StepOutcome.YOUR_TURN,
                StepOutcome.YOUR_TURN, StepOutcome.BLOCKED, StepOutcome.APPLIED, StepOutcome.APPLIED, StepOutcome.BLOCKED,
            ))

            val lateAudit = mutableListOf<DriveAuditEvent>()
            val postCheckStarted = CompletableFuture<Unit>()
            val postCheck = CompletableFuture<Boolean>()
            val canceledGuard = CompletableFuture<Unit>()
            val lateWrite = "Send write with deferred receipt"
            instrumentation.onUi {
                runner = StepRunner(browser, { context ->
                    if (context.target?.name == lateWrite) StepPermission.Ask(awaitRequest = true,
                        expectedWrite = RequestEndpoint("POST", root.resolve("/bf2-approval/late-receipt?run=$run")))
                    else StepPermission.Block
                }, {
                    CompletableFuture.completedFuture(object : GuardLease {
                        override fun finish(): CompletableFuture<Boolean> {
                            postCheckStarted.complete(Unit)
                            return postCheck
                        }
                        override fun cancel() { canceledGuard.complete(Unit) }
                    })
                }, lateAudit::add, clock, onState = {
                    chrome.update(it, "Claude", "Verify a deferred receipt", clock.nowMillis() + 600_000)
                })
                check(runner.giveBack())
            }
            val deferred = click(lateWrite, queued)
            val deferredApproval = approval(deferred)
            await("the first verified crop before deferring its receipt") { hasCrop(lateWrite) }
            val geckoReceived = CompletableFuture.supplyAsync { fixtureRequest("wait-late-receipt") }
            instrumentation.onUi {
                clock.advance(StepRunner.APPROVAL_TAP_GUARD_MS)
                check(runner.decide(deferredApproval.id, ApprovalChoice.ALLOW_ONCE))
                // The fixture sends its marker only after Gecko sees the exact 201. Keep the UI
                // thread here so the native port cannot deliver that receipt before Stop.
                check(geckoReceived.get(4, TimeUnit.SECONDS) == "observed")
                check(!postCheckStarted.isDone && !deferred.isDone)
                runner.stop()
                check(runner.state.mode == DriveMode.STOPPED && !runner.giveBack())
                check(lateAudit.isEmpty() && !deferred.isDone)
            }
            check(deferred.get(5, TimeUnit.SECONDS) == listOf(StepResult(StepKind.CLICK, StepOutcome.APPLIED)))
            postCheckStarted.get(5, TimeUnit.SECONDS)
            check(instrumentation.onUi { lateAudit.map(DriveAuditEvent::outcome) == listOf(StepOutcome.APPLIED) })
            postCheck.completeExceptionally(IllegalStateException("Fixture refused the deferred guard check"))
            canceledGuard.get(5, TimeUnit.SECONDS)
            check(instrumentation.onUi { runner.state.mode == DriveMode.STOPPED && !runner.giveBack() })
            check(observe() == "$beforeStop\n" + """late-receipt {"item":"lab book","quantity":3}""")
        } catch (failure: Exception) {
            val detail = instrumentation.onUi {
                "${runner.state.mode}/${runner.state.pauseReason}, ${FixtureTest.driveWindowState(activity)}, " +
                    "lifecycleAvailable=${lifetime.isAvailable()}, browserAvailable=${browser.isAvailable()}, $proofs"
            } + ", " + FixtureTest.currentFixtureWindow(instrumentation)
            val window = runCatching { FixtureTest.fixtureWindowState(activity, instrumentation) }.getOrDefault("window unavailable")
            val source = failure.stackTrace.firstOrNull {
                it.fileName == "Bf2HeldRequestFixture.kt" && it.lineNumber > 0
            }?.let { "Bf2HeldRequestFixture.kt:${it.lineNumber}" } ?: "fixture line unavailable"
            throw AssertionError(
                "Held request fixture ($detail, $window): ${failure.javaClass.simpleName} at $source: ${failure.message}",
                failure,
            )
        } finally {
            instrumentation.onUi {
                runner.stop()
                lifetime.close()
                browser.close()
            }
        }
    }

    private class HeldWrite {
        val checked = CompletableFuture<Unit>()
        var auditsBefore = 0
        var started = 0L
        var settlement: CompletableFuture<StepSettlement>? = null
    }

    private data class WriteResponse(
        val label: String,
        val operation: String,
        val command: String,
        val reply: String,
        val marker: String,
    )

    private fun touchStop(chrome: DriveChrome, button: View, stopped: () -> Unit) {
        val chromeLocation = IntArray(2).also(chrome::getLocationOnScreen)
        val buttonLocation = IntArray(2).also(button::getLocationOnScreen)
        val x = buttonLocation[0] - chromeLocation[0] + button.width / 2f
        val y = buttonLocation[1] - chromeLocation[1] + button.height / 2f
        val now = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL)) {
            val event = MotionEvent.obtain(now, now, action, x, y, 0)
            try {
                chrome.dispatchTouchEvent(event)
                if (action == MotionEvent.ACTION_DOWN) stopped()
            } finally {
                event.recycle()
            }
        }
    }

    private class ApprovalClock : DriveScheduler {
        private val scheduler = AndroidDriveScheduler()
        private var offset = 0L
        private var frozenAt: Long? = null
        private var expiry: (() -> Unit)? = null
        override fun nowMillis() = (frozenAt ?: scheduler.nowMillis()) + offset
        override fun dispatch(action: () -> Unit) = scheduler.dispatch(action)
        override fun after(delayMillis: Long, action: () -> Unit): AutoCloseable {
            if (delayMillis != StepRunner.APPROVAL_TIMEOUT_MS) return scheduler.after(delayMillis, action)
            expiry = action
            return AutoCloseable { if (expiry === action) expiry = null }
        }
        fun advance(millis: Long) {
            offset += millis
            if (millis >= StepRunner.APPROVAL_TIMEOUT_MS) expiry?.invoke()
        }
        fun freeze() { frozenAt = scheduler.nowMillis() }
    }

    private fun await(description: String, ready: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 30_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            if (ready()) return
            SystemClock.sleep(50)
        }
        error("Timed out waiting for $description")
    }
}
