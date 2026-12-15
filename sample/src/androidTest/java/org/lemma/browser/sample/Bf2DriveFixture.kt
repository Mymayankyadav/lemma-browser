// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import org.json.JSONObject
import org.lemma.browser.agent.*
import org.lemma.browser.approvals.DriveChrome
import org.lemma.browser.approvals.LemmaTokens
import org.lemma.browser.core.DriveRuntimeFixture
import org.lemma.browser.shell.PrivateTabsActivity
import org.mozilla.geckoview.WebExtension
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

internal object Bf2DriveFixture {
    private const val ROOT = "http://127.0.0.1:8765"
    private val inputPage = URI("$ROOT/bf2-input.html")
    private val nextPage = URI("$ROOT/book.html")

    @JvmStatic
    fun run(activity: MainActivity, instrumentation: Instrumentation) {
        val installed = CompletableFuture<WebExtension>()
        val runtime = instrumentation.onUi { DriveRuntimeFixture.runtime(activity) }
        instrumentation.onUi {
            PageMapper.install(runtime).accept({ extension -> installed.complete(checkNotNull(extension)) },
                { error -> installed.completeExceptionally(checkNotNull(error)) })
        }
        val extension = installed.get(90, TimeUnit.SECONDS)
        lateinit var view: DriveGeckoView
        lateinit var browser: GeckoDriveBrowser
        lateinit var runner: StepRunner
        lateinit var lifecycle: DriveLifecycle
        lateinit var chrome: DriveChrome
        lateinit var toolbar: Button
        var afterNextApplied: (() -> Unit)? = null
        val scheduler = AndroidDriveScheduler()
        val palette = LemmaTokens.warmPaper
        val downloaded = CompletableFuture<String>()
        val audit = mutableListOf<DriveAuditEvent>()
        val typeApprovals = mutableListOf<String?>()
        val sourcePostCheckStarted = CompletableFuture<Unit>()
        val sourcePostCheck = CompletableFuture<Boolean>()
        val proofs = DriveRuntimeFixture.ProofTrace()
        val pointerMutation = UUID.randomUUID()
        val initialPage = URI("$inputPage?pointer-mutation=$pointerMutation")
        var lastOutcomes = emptyList<StepOutcome>()
        instrumentation.onUi {
            view = DriveGeckoView(activity)
            lifecycle = DriveLifecycle(activity, view) { runner.pause(it) }
            browser = GeckoDriveBrowser(view, runtime, extension, lifecycle::isAvailable, { uri ->
                uri.scheme == "http" && uri.host == "127.0.0.1" && uri.port == 8765
            }, { response ->
                val body = response.body ?: return@GeckoDriveBrowser false
                Thread {
                    runCatching { body.bufferedReader().use { it.readText() } }
                        .onSuccess(downloaded::complete).onFailure(downloaded::completeExceptionally)
                }.start()
                true
            }, onTabSession = { _, session -> proofs.attach(session, extension) })
            runner = StepRunner(browser, { context ->
                when {
                    context.target?.name == "Complete fixture handoff" ->
                        StepPermission.YourTurn("Complete the fixture", "The owner finishes this step.")
                    context.page.rawQuery == "known-text" && context.step is DriveStep.Type -> StepPermission.Ask()
                    else -> StepPermission.Allow
                }
            }, { context ->
                check(context.page.host == "127.0.0.1" && context.destination?.host in setOf(null, "127.0.0.1"))
                CompletableFuture.completedFuture(object : GuardLease {
                    override fun finish(): CompletableFuture<Boolean> {
                        if (context.target?.name != "Hide source during post-check") return CompletableFuture.completedFuture(true)
                        sourcePostCheckStarted.complete(Unit)
                        return sourcePostCheck
                    }
                    override fun cancel() = Unit
                })
            }, {
                audit.add(it)
                if (it.outcome == StepOutcome.APPLIED) {
                    afterNextApplied?.let { action ->
                        afterNextApplied = null
                        scheduler.after(0, action)
                    }
                }
            }, scheduler, onState = {
                it.approval?.takeIf { approval -> approval.kind == StepKind.TYPE }?.let { approval ->
                    typeApprovals.add(approval.textToEnter)
                }
                chrome.update(it, "Claude", "Catalogue fixture", SystemClock.elapsedRealtime() + 600_000)
            })
            chrome = DriveChrome(activity, palette, scheduler, { runner.pause(PauseReason.TAKE_OVER) },
                { runner.giveBack() }, { PrivateTabsActivity.stopDrive(activity) { runner.stop() } }, { id, choice -> runner.decide(id, choice) },
                browser::crop, browser::locate, runner::pause, browser::locateForDisplay, { browser.refreshApproval(runner, it) })
            toolbar = Button(activity).apply {
                text = "Fixture toolbar"
                isFocusableInTouchMode = true
                setOnClickListener {}
            }
            chrome.setBrowserView(view)
            chrome.setToolbar(toolbar)
            activity.setContentView(chrome)
            browser.openOwnerPage(initialPage)
        }
        try {
            await("drive fixture page") {
                runCatching { instrumentation.onUi { browser.read() }.get(4, TimeUnit.SECONDS) }
                    .getOrNull()?.data?.optString("title") == "Drive input fixture"
            }
            check(instrumentation.onUi(runner::giveBack))
            instrumentation.waitForIdleSync()
            fun perform(vararg steps: DriveStep): List<StepOutcome> =
                instrumentation.onUi { runner.run(steps.toList()) }.get(35, TimeUnit.SECONDS).map { it.outcome }
                    .also { lastOutcomes = it }

            fun applied(step: DriveStep) {
                val result = perform(step)
                check(result.single() == StepOutcome.APPLIED) { "${step.kind}: $result" }
            }

            fun snapshot(): JSONObject {
                var map: JSONObject? = null
                await("an active mapped document") {
                    map = runCatching { instrumentation.onUi { browser.read(PageRead(PageScope.PAGE)) }
                        .get(4, TimeUnit.SECONDS).data }.getOrNull()
                    map != null
                }
                return checkNotNull(map)
            }

            fun target(page: JSONObject, name: String, text: Boolean = false): JSONObject {
                val elements = page.getJSONArray("elements")
                return (0 until elements.length()).map(elements::getJSONObject).firstOrNull {
                    it.optString("name") == name && (it.optString("role") == "text") == text
                } ?: error("Missing ${if (text) "text" else "control"} '$name' in the fixture map")
            }

            fun ref(page: JSONObject, name: String) = ElementRef(page.getString("id"), target(page, name).getString("ref"))

            fun auditFixtureRequest(run: UUID, operation: String, method: String = "GET"): String {
                val connection = URI("$ROOT/bf2-approval/$operation?run=$run").toURL().openConnection() as HttpURLConnection
                connection.requestMethod = method
                connection.connectTimeout = 5_000
                connection.readTimeout = 5_000
                return try {
                    connection.inputStream.bufferedReader().use { it.readText() }
                } finally {
                    connection.disconnect()
                }
            }

            val first = snapshot()
            val redacted = instrumentation.onUi {
                browser.read(PageRead(PageScope.VIEWPORT, screenshot = true))
            }.get(10, TimeUnit.SECONDS)
            checkNotNull(redacted.screenshot).let {
                check(it.width <= 256 && it.height <= 256)
                try {
                    val pixels = IntArray(it.width * it.height)
                    it.getPixels(pixels, 0, it.width, 0, 0, it.width, it.height)
                    check(pixels.any { pixel -> Color.green(pixel) > 120 && Color.red(pixel) < 45 && Color.blue(pixel) < 75 })
                    check(pixels.none { pixel -> Color.red(pixel) > 170 && Color.blue(pixel) > 170 && Color.green(pixel) < 60 })
                    check(pixels.contains(Color.rgb(108, 108, 108)))
                } finally {
                    it.recycle()
                }
            }
            check(!first.toString().contains("OnlyFixtureKnows"))
            // Exceed pinned Gecko's 500 ms context-menu delay without blocking the Android/APZ loop.
            instrumentation.onUi { proofs.delayNextHit(700L) }
            applied(DriveStep.Click(ref(first, "Activate result")))
            check(instrumentation.onUi { proofs.delayedHits } == 1)
            check(target(snapshot(), "Observed 1/0/0/0/0 ·", text = true).getString("role") == "text")
            instrumentation.onUi { proofs.delayNextPressed(700L) }
            applied(DriveStep.Click(ref(snapshot(), "Activate result")))
            check(instrumentation.onUi { proofs.delayedPresses } == 0) {
                "The trusted tap waited for a post-DOWN extension reply"
            }
            check(target(snapshot(), "Observed 2/0/0/0/0 ·", text = true).getString("role") == "text")
            applied(DriveStep.Click(ref(snapshot(), "Activate framed control")))
            check(target(snapshot(), "Frame clicks 1", text = true).getString("role") == "text")
            check(perform(DriveStep.Click(ref(snapshot(), "Move after pointer down"))) == listOf(StepOutcome.FAILED))
            check(target(snapshot(), "Retarget hits 0", text = true).getString("role") == "text")
            check(perform(DriveStep.Click(ref(snapshot(), "Change label on press"))) == listOf(StepOutcome.FAILED))
            val afterMetadataChange = snapshot()
            check(target(afterMetadataChange, "Changed fixed control").getString("role") == "button")
            check(target(afterMetadataChange, "Metadata changed at fixed bounds · 0 wrong releases", text = true)
                .getString("role") == "text")
            check(auditFixtureRequest(pointerMutation, "observed").isEmpty())
            applied(DriveStep.Type(ref(snapshot(), "Shelf"), "Science"))
            check(perform(DriveStep.Type(ref(snapshot(), "Switch focused editor"), "Decline")) == listOf(StepOutcome.FAILED))
            check(target(snapshot(), "Edit declined by page", text = true).getString("role") == "text")
            check(target(snapshot(), "Original editor · original value · 0 inputs", text = true).getString("role") == "text")
            // The page transfers focus inside Gecko’s trusted beforeinput, after the editor proof.
            check(perform(DriveStep.Type(ref(snapshot(), "Switch focused editor"), "Science")) == listOf(StepOutcome.FAILED))
            val afterFocusChange = snapshot()
            check(target(afterFocusChange, "Original editor · original value · 0 inputs", text = true).getString("role") == "text")
            check(target(afterFocusChange, "Replacement editor · 0 characters · 0 inputs", text = true).getString("role") == "text")
            check(target(afterFocusChange, "Replacement editor").optString("value").isEmpty())
            check(perform(DriveStep.Type(ref(snapshot(), "Switch focused editor"), "Reclassify")) == listOf(StepOutcome.YOUR_TURN))
            check(target(snapshot(), "Editor classification changed", text = true).getString("role") == "text")
            check(instrumentation.onUi(runner::giveBack))

            val choiceMap = snapshot()
            val choice = target(choiceMap, "Section").getJSONArray("options").getJSONObject(1)
            applied(DriveStep.Select(ref(choiceMap, "Section"), ElementRef(choiceMap.getString("id"), choice.getString("ref"))))
            val editionMap = snapshot()
            val editions = target(editionMap, "Edition").getJSONArray("options")
            check(editions.getJSONObject(0).getString("name") == editions.getJSONObject(1).getString("name"))
            applied(DriveStep.Select(ref(editionMap, "Edition"), ElementRef(editionMap.getString("id"),
                editions.getJSONObject(1).getString("ref"))))
            check(target(snapshot(), "Edition digital", text = true).getString("role") == "text")
            applied(DriveStep.Check(ref(snapshot(), "Mark fixture")))
            applied(DriveStep.Download(ref(snapshot(), "Download fixture")))
            check(downloaded.get(10, TimeUnit.SECONDS) == "lemma-drive-fixture\n")
            applied(DriveStep.Scroll(ScrollDirection.DOWN))
            check(target(snapshot(), "Observed 2/1/1/1/1 · Science", text = true).getString("role") == "text")
            applied(DriveStep.Scroll(ScrollDirection.UP))
            check(perform(DriveStep.Type(ref(snapshot(), "Sensitive field"), "Refused")) == listOf(StepOutcome.YOUR_TURN))
            check(instrumentation.onUi { runner.state.mode } == DriveMode.YOUR_TURN)
            check(instrumentation.onUi(runner::giveBack))

            val beforeHandOff = instrumentation.onUi { view.height }
            check(perform(DriveStep.Click(ref(snapshot(), "Complete fixture handoff"))) == listOf(StepOutcome.YOUR_TURN))
            val handoff = instrumentation.onUi { checkNotNull(runner.state.handOff?.target) }
            await("a painted near-bottom Gecko handoff outline") {
                val bounds = instrumentation.onUi { browser.locate(handoff) }.get(4, TimeUnit.SECONDS)
                bounds != null && instrumentation.onUi {
                    view.height == beforeHandOff && bounds.centerY() > view.height * 0.8f &&
                        outlineRendered(chrome, view, bounds, palette.trustYours.toInt())
                }
            }
            check(instrumentation.onUi(runner::giveBack))

            applied(DriveStep.Navigate(URI("$initialPage#details")))
            applied(DriveStep.Back)
            applied(DriveStep.Forward)
            val beforeLeaving = ref(snapshot(), "Activate result")
            applied(DriveStep.Navigate(nextPage))
            val nextTitle = snapshot().getString("title")
            applied(DriveStep.Back)
            check(snapshot().getString("title") == "Drive input fixture")
            check(perform(DriveStep.Click(beforeLeaving)) == listOf(StepOutcome.BLOCKED))
            applied(DriveStep.Forward)
            check(snapshot().getString("title") == nextTitle)
            applied(DriveStep.Reload)
            applied(DriveStep.OpenTab(URI("$inputPage?shadow-editors")))
            // The page stops beforeinput and switches between two controls inside one open shadow root.
            check(perform(DriveStep.Type(ref(snapshot(), "Switch focused editor"), "Science")) == listOf(StepOutcome.FAILED))
            val afterShadowFocus = snapshot()
            check(target(afterShadowFocus, "Original editor · original value · 0 inputs", text = true).getString("role") == "text")
            check(target(afterShadowFocus, "Replacement editor · 0 characters · 0 inputs", text = true).getString("role") == "text")
            check(perform(DriveStep.Type(ref(snapshot(), "Switch focused editor"), "Change input kind")) == listOf(StepOutcome.YOUR_TURN))
            val afterShadowReclassification = snapshot()
            check(target(afterShadowReclassification, "Stopped propagation after changing editor classification", text = true).getString("role") == "text")
            check(target(afterShadowReclassification, "Original editor · original value · 0 inputs", text = true).getString("role") == "text")
            check(target(afterShadowReclassification, "Replacement editor · 0 characters · 0 inputs", text = true).getString("role") == "text")
            check(instrumentation.onUi(runner::giveBack))
            applied(DriveStep.Type(ref(snapshot(), "Replacement editor"), "Shelf A"))
            check(target(snapshot(), "Replacement editor · 7 characters · 1 inputs", text = true).getString("role") == "text")
            val tabs = instrumentation.onUi(runner::tabs)
            val owner = tabs.single { !it.openedByChat }
            val chat = tabs.single { it.openedByChat }
            check(chat.selected)
            applied(DriveStep.SwitchTab(owner.id))
            applied(DriveStep.CloseTab(chat.id))
            check(instrumentation.onUi(runner::tabs).single().id == owner.id)

            applied(DriveStep.Navigate(URI("$inputPage?shadow-controls")))
            applied(DriveStep.Check(ref(snapshot(), "Mark fixture")))
            check(audit.last() == DriveAuditEvent(StepKind.CHECK, owner.id, ROOT, StepOutcome.APPLIED))
            val shadowChoices = snapshot()
            val green = target(shadowChoices, "Section").getJSONArray("options").getJSONObject(1)
            check(green.getString("name") == "Green")
            applied(DriveStep.Select(ref(shadowChoices, "Section"), ElementRef(shadowChoices.getString("id"), green.getString("ref"))))
            check(audit.last() == DriveAuditEvent(StepKind.SELECT, owner.id, ROOT, StepOutcome.APPLIED))
            check(target(snapshot(), "Shadow changes 1/1 · checked · Green", text = true).getString("role") == "text")

            applied(DriveStep.Navigate(URI("$inputPage?origin-editor")))
            val duringType = ref(snapshot(), "Switch focused editor")
            check(perform(DriveStep.Type(duringType, "Change input kind")) == listOf(StepOutcome.YOUR_TURN))
            check(audit.last() == DriveAuditEvent(StepKind.TYPE, owner.id, null, StepOutcome.YOUR_TURN))
            check(target(snapshot(), "Original editor · original value · 0 inputs", text = true).getString("role") == "text")
            check(target(snapshot(), "Replacement editor · 0 characters · 0 inputs", text = true).getString("role") == "text")
            check(instrumentation.onUi(runner::giveBack))

            for (editor in listOf("input", "textarea")) {
                applied(DriveStep.Navigate(URI("$inputPage?nested-reopen=$editor")))
                val outcome = perform(DriveStep.Type(ref(snapshot(), "Nested reset editor"), "Synthetic"))
                check(outcome == listOf(StepOutcome.YOUR_TURN)) { "$editor nested reset: $outcome" }
                var report = emptySet<String>()
                await("the $editor nested reset report") {
                    val reset = snapshot()
                    check(reset.optString("title") == "Drive editor reset") { "$editor reset did not run" }
                    val classified = target(reset, "Sensitive field")
                    check(classified.getString("autocomplete") == "one-time-code" && classified.getString("value") == "••••")
                    val elements = reset.getJSONArray("elements")
                    report = (0 until elements.length()).map(elements::getJSONObject)
                        .filter { it.optString("role") == "text" }
                        .map { it.getString("name") }.filter { it.startsWith("Nested reset ") }.toSet()
                    report.isNotEmpty()
                }
                check(report == setOf(
                    "Nested reset 2 · editable OTP",
                    "Nested reset value preserved · 0 inputs",
                    "Nested reset selection preserved",
                    "Nested reset replacement · 0 characters · 0 inputs",
                )) { "$editor nested reset report: $report" }
                check(instrumentation.onUi(runner::giveBack))
            }

            val pointerReset = UUID.randomUUID()
            applied(DriveStep.Navigate(URI("$inputPage?pointer-reset=$pointerReset")))
            check(perform(DriveStep.Click(ref(snapshot(), "Reset page on press"))) == listOf(StepOutcome.FAILED))
            val reopened = snapshot()
            check(reopened.getString("title") == "Drive pointer reset")
            check(target(reopened, "Document reopened during press · 0 wrong releases", text = true)
                .getString("role") == "text")
            check(auditFixtureRequest(pointerReset, "observed").isEmpty())

            applied(DriveStep.Navigate(URI("$ROOT/bf2-origin.html")))
            fun auditedRead(): JSONObject = instrumentation.onUi {
                DriveRuntimeFixture.auditedRead(browser) { audit.add(it) }
            }.get(10, TimeUnit.SECONDS).data
            fun listedTitle() = instrumentation.onUi {
                DriveRuntimeFixture.auditedTabs(browser, runner) { audit.add(it) }
            }.get(10, TimeUnit.SECONDS).single().title
            await("a readable untitled tab") { runCatching { listedTitle() }.getOrNull() == "127.0.0.1" }
            val publicHost = auditedRead()
            check(publicHost.getString("title").isEmpty() && publicHost.isNull("url"))
            check(listedTitle() == "127.0.0.1")
            check(audit.last() == DriveAuditEvent(StepKind.READ_MAP, owner.id, ROOT, StepOutcome.APPLIED))
            applied(DriveStep.Click(ref(publicHost, "Hide fixture host")))
            check(audit.last() == DriveAuditEvent(StepKind.CLICK, owner.id, null, StepOutcome.APPLIED))
            check(listedTitle().isEmpty())
            val privateHost = auditedRead()
            check(privateHost.isNull("url") && !privateHost.getBoolean("originVisible"))
            check(listedTitle().isEmpty())
            check(audit.last() == DriveAuditEvent(StepKind.READ_MAP, owner.id, null, StepOutcome.APPLIED))
            applied(DriveStep.Navigate(nextPage))
            check(audit.last() == DriveAuditEvent(StepKind.NAVIGATE, owner.id, null, StepOutcome.APPLIED))
            await("the active tab's guarded title") { runCatching { listedTitle() }.getOrNull() == nextTitle }
            instrumentation.onUi { runner.pause(PauseReason.TAKE_OVER) }
            check(runCatching { listedTitle() }.isFailure)
            check(instrumentation.onUi(runner::giveBack))

            val auditRun = UUID.randomUUID()
            check(auditFixtureRequest(auditRun, "hold-confirmation", "POST") == "holding")
            applied(DriveStep.Navigate(URI("$inputPage?audit-post-check=$auditRun")))
            applied(DriveStep.Click(ref(snapshot(), "Activate result")))
            check(audit.last() == DriveAuditEvent(StepKind.CLICK, owner.id, ROOT, StepOutcome.APPLIED))
            val hideSource = ref(snapshot(), "Hide source during post-check")
            val priorAuditCount = instrumentation.onUi { audit.size }
            val hideResult = instrumentation.onUi { runner.run(listOf(DriveStep.Click(hideSource))) }
            sourcePostCheckStarted.get(7, TimeUnit.SECONDS)
            check(auditFixtureRequest(auditRun, "release-confirmation", "POST") == "released")
            await("the page's silent source update") {
                auditFixtureRequest(auditRun, "observed").lineSequence().any { it == "blocked-confirmation" }
            }
            check(instrumentation.onUi { audit.size == priorAuditCount && !hideResult.isDone })
            sourcePostCheck.complete(true)
            check(hideResult.get(5, TimeUnit.SECONDS).single().outcome == StepOutcome.APPLIED)
            check(audit.last() == DriveAuditEvent(StepKind.CLICK, owner.id, null, StepOutcome.APPLIED))

            for (readCase in listOf("stable-map", "changed-map", "stable-tabs", "changed-tabs")) {
                val run = UUID.randomUUID()
                val changed = readCase.startsWith("changed-")
                check(auditFixtureRequest(run, "hold-confirmation", "POST") == "holding")
                applied(DriveStep.Navigate(URI("$inputPage?read-post-check=$run&read-case=$readCase")))
                val auditsBeforeRead = instrumentation.onUi { audit.size }
                val checkingRead = CompletableFuture<Unit>()
                val checked = CompletableFuture<Boolean>()
                val canceled = CompletableFuture<Unit>()
                val readGuard = DriveGuard { context ->
                    check(context.step.kind == StepKind.READ_MAP)
                    CompletableFuture.completedFuture(object : GuardLease {
                        override fun finish(): CompletableFuture<Boolean> {
                            checkingRead.complete(Unit)
                            return checked
                        }
                        override fun cancel() { canceled.complete(Unit) }
                    })
                }
                fun finishReadPostCheck(result: CompletableFuture<*>) {
                    check(auditFixtureRequest(run, "release-confirmation", "POST") == "released")
                    await("the $readCase page's confirmation") {
                        auditFixtureRequest(run, "observed").lineSequence().any { it == "blocked-confirmation" }
                    }
                    check(instrumentation.onUi { audit.size == auditsBeforeRead && !result.isDone })
                    checked.complete(true)
                }
                fun checkBlocked(result: CompletableFuture<*>) {
                    val failure = runCatching { result.get(5, TimeUnit.SECONDS) }.exceptionOrNull()
                    check(failure is ExecutionException && failure.cause?.message == "Page map was blocked") { readCase }
                }
                if (readCase.endsWith("-tabs")) {
                    val tabsResult = instrumentation.onUi {
                        DriveRuntimeFixture.auditedTabs(browser, runner, readGuard) { audit.add(it) }
                    }
                    checkingRead.get(7, TimeUnit.SECONDS)
                    finishReadPostCheck(tabsResult)
                    if (changed) checkBlocked(tabsResult)
                    else check(tabsResult.get(5, TimeUnit.SECONDS).single().title == "127.0.0.1")
                } else {
                    val captured = CompletableFuture<Bitmap?>()
                    val mapResult = instrumentation.onUi {
                        DriveRuntimeFixture.auditedRead(browser, PageRead(PageScope.PAGE, screenshot = true), readGuard,
                            { captured.complete(it) }) { audit.add(it) }
                    }
                    checkingRead.get(7, TimeUnit.SECONDS)
                    val bitmap = checkNotNull(captured.get(1, TimeUnit.SECONDS))
                    check(!bitmap.isRecycled)
                    finishReadPostCheck(mapResult)
                    if (changed) {
                        checkBlocked(mapResult)
                        check(bitmap.isRecycled)
                    } else {
                        val stable = mapResult.get(5, TimeUnit.SECONDS)
                        check(stable.screenshot === bitmap && !bitmap.isRecycled)
                        bitmap.recycle()
                        check(stable.data.getString("title") == "Fixture catalogue detail")
                        target(stable.data, "Fixture catalogue detail", text = true)
                    }
                }
                val expected = if (changed) DriveAuditEvent(StepKind.READ_MAP, owner.id, null, StepOutcome.BLOCKED)
                    else DriveAuditEvent(StepKind.READ_MAP, owner.id, ROOT, StepOutcome.APPLIED)
                check(instrumentation.onUi { audit.size == auditsBeforeRead + 1 && audit.last() == expected }) { readCase }
                check(canceled.isDone == changed) { readCase }
            }

            applied(DriveStep.Navigate(URI("$inputPage?known-text")))
            val beforeTypeApprovals = instrumentation.onUi { typeApprovals.size }
            val knownShelf = ref(snapshot(), "Shelf")
            val knownText = instrumentation.onUi { runner.run(listOf(DriveStep.Type(knownShelf, "FixtureKnownText"))) }
            await("the known text handoff or approval") {
                knownText.isDone || instrumentation.onUi { runner.state.approval != null }
            }
            check(knownText.isDone) { "Known text was offered in an approval" }
            check(knownText.get(1, TimeUnit.SECONDS).single().outcome == StepOutcome.YOUR_TURN)
            check(instrumentation.onUi { typeApprovals.size == beforeTypeApprovals && runner.state.approval == null })
            val afterRefusal = snapshot()
            check(!target(afterRefusal, "Shelf").getJSONObject("states").getBoolean("filled"))
            target(afterRefusal, "Known text editor · 0 inputs", text = true)
            check(instrumentation.onUi(runner::giveBack))

            val ordinaryShelf = ref(snapshot(), "Shelf")
            val ordinaryText = instrumentation.onUi { runner.run(listOf(DriveStep.Type(ordinaryShelf, "Garden books"))) }
            await("an ordinary text approval") {
                ordinaryText.isDone || instrumentation.onUi { runner.state.approval != null }
            }
            val approval = instrumentation.onUi { checkNotNull(runner.state.approval) }
            check(approval.textToEnter == "Garden books")
            val approved = CompletableFuture<Boolean>()
            instrumentation.onUi {
                scheduler.after(StepRunner.APPROVAL_TAP_GUARD_MS) {
                    approved.complete(runner.decide(approval.id, ApprovalChoice.ALLOW_ONCE))
                }
            }
            check(approved.get(5, TimeUnit.SECONDS))
            check(ordinaryText.get(10, TimeUnit.SECONDS).single().outcome == StepOutcome.APPLIED)
            val afterOrdinaryText = snapshot()
            check(target(afterOrdinaryText, "Shelf").getJSONObject("states").getBoolean("filled"))
            target(afterOrdinaryText, "Known text editor · 1 inputs · ordinary text present", text = true)
            check(instrumentation.onUi { typeApprovals.drop(beforeTypeApprovals) == listOf("Garden books") })

            for (action in listOf("failed", "navigate", "download")) {
                applied(DriveStep.Navigate(URI("$ROOT/bf2-origin.html")))
                val source = snapshot()
                check(source.getBoolean("originVisible"))
                val label = when (action) {
                    "failed" -> "Fail with private source"
                    "navigate" -> "Navigate with private source"
                    else -> "Download with private source"
                }
                val step = if (action == "download") DriveStep.Download(ref(source, label)) else DriveStep.Click(ref(source, label))
                val outcome = if (action == "failed") StepOutcome.FAILED else StepOutcome.APPLIED
                check(perform(step) == listOf(outcome))
                check(audit.last() == DriveAuditEvent(step.kind, owner.id, null, outcome))
                if (action == "navigate") check(snapshot().getString("title") == nextTitle)
            }

            // The same View.dispatch path used by a real pointer pauses an unfinished batch.
            val pending = instrumentation.onUi {
                val future = runner.run(listOf(DriveStep.Reload, DriveStep.Back))
                val time = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL)) {
                    val event = MotionEvent.obtain(time, time, action, 2f, 2f, 0)
                    try { view.dispatchTouchEvent(event) } finally { event.recycle() }
                }
                future
            }
            check(pending.get(5, TimeUnit.SECONDS).map { it.outcome } == listOf(StepOutcome.PAUSED))
            check(instrumentation.onUi { runner.state.pauseReason } == PauseReason.TOUCH)
            check(audit.none { it.kind == StepKind.BACK && it.outcome == StepOutcome.PAUSED })

            check(instrumentation.onUi(runner::giveBack))
            val toolbarPause = instrumentation.onUi {
                afterNextApplied = {
                    val chromeOrigin = IntArray(2)
                    val toolbarOrigin = IntArray(2)
                    chrome.getLocationOnScreen(chromeOrigin)
                    toolbar.getLocationOnScreen(toolbarOrigin)
                    val x = toolbarOrigin[0] - chromeOrigin[0] + toolbar.width / 2f
                    val y = toolbarOrigin[1] - chromeOrigin[1] + toolbar.height / 2f
                    val time = SystemClock.uptimeMillis()
                    for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                        val event = MotionEvent.obtain(time, time, action, x, y, 0)
                        try { chrome.dispatchTouchEvent(event) } finally { event.recycle() }
                    }
                }
                runner.run(listOf(DriveStep.Reload, DriveStep.Back))
            }
            check(toolbarPause.get(20, TimeUnit.SECONDS).map { it.outcome } == listOf(StepOutcome.APPLIED, StepOutcome.PAUSED))
            check(instrumentation.onUi { runner.state.pauseReason } == PauseReason.TOUCH)

            check(instrumentation.onUi(runner::giveBack))
            val toolbarKey = instrumentation.onUi {
                check(toolbar.requestFocus())
                afterNextApplied = {
                    chrome.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
                    chrome.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER))
                }
                runner.run(listOf(DriveStep.Reload, DriveStep.Back))
            }
            check(toolbarKey.get(20, TimeUnit.SECONDS).map { it.outcome } == listOf(StepOutcome.APPLIED, StepOutcome.PAUSED))
            check(instrumentation.onUi { runner.state.pauseReason } == PauseReason.KEY)

            check(instrumentation.onUi(runner::giveBack))
            val bandPause = instrumentation.onUi {
                afterNextApplied = {
                    val views = arrayListOf<View>()
                    chrome.findViewsWithText(views, "Claude is driving", View.FIND_VIEWS_WITH_TEXT)
                    dispatchBandTouch(chrome, views.single())
                }
                runner.run(listOf(DriveStep.Reload, DriveStep.Back))
            }
            check(bandPause.get(20, TimeUnit.SECONDS).map { it.outcome } == listOf(StepOutcome.APPLIED, StepOutcome.PAUSED))
            check(instrumentation.onUi { runner.state.pauseReason } == PauseReason.TOUCH)

            check(instrumentation.onUi(runner::giveBack))
            val interruptedOpen = instrumentation.onUi { runner.run(listOf(DriveStep.OpenTab(URI("$ROOT/bf2-hold.html")))) }
            await("a pending navigation in a newly opened tab") { instrumentation.onUi { runner.tabs().size == 2 } }
            instrumentation.onUi { runner.pause(PauseReason.TOUCH) }
            check(interruptedOpen.get(5, TimeUnit.SECONDS).single().outcome == StepOutcome.PAUSED)
            check(instrumentation.onUi { runner.tabs().single().id == owner.id && runner.tabs().single().selected })
            // The slow fixture deliberately retains its server connection until the response would have been sent.
            SystemClock.sleep(2_750)

            val beforeStop = snapshot().getString("title")
            val stoppedLoad = instrumentation.onUi {
                check(runner.giveBack())
                val future = runner.run(listOf(DriveStep.Navigate(URI("$ROOT/bf2-hold.html"))))
                scheduler.after(250) {
                    val views = arrayListOf<View>()
                    chrome.findViewsWithText(views, "Stop Claude's drive session", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                    dispatchBandTouch(chrome, views.single())
                }
                future
            }
            check(stoppedLoad.get(5, TimeUnit.SECONDS).single().outcome == StepOutcome.PAUSED)
            check(instrumentation.onUi { runner.state.mode } == DriveMode.STOPPED)
            SystemClock.sleep(2_750)
            check(snapshot().getString("title") == beforeStop)
        } catch (failure: Exception) {
            val detail = instrumentation.onUi {
                val mapper = view.session?.webExtensionController?.getMessageDelegate(extension, "lemma.page_map") as? PageMapper
                "${runner.state.mode}/${runner.state.pauseReason}, ${FixtureTest.driveWindowState(activity)}, " +
                    "lifecycleAvailable=${lifecycle.isAvailable()}, browserAvailable=${browser.isAvailable()}, " +
                    "mapperReady=${mapper?.isReady}, $proofs"
            } + ", " + FixtureTest.currentFixtureWindow(instrumentation)
            val location = failure.stackTrace.firstOrNull { it.fileName == "Bf2DriveFixture.kt" }
            val window = runCatching { FixtureTest.fixtureWindowState(activity, instrumentation) }.getOrDefault("window unavailable")
            throw AssertionError("Driving fixture at ${location?.lineNumber} after $lastOutcomes ($detail, $window): ${failure.message}", failure)
        } finally {
            instrumentation.onUi {
                runner.stop()
                lifecycle.close()
                browser.close()
            }
        }
    }

    private fun dispatchBandTouch(chrome: DriveChrome, target: View) {
        val chromeOrigin = IntArray(2).also(chrome::getLocationOnScreen)
        val targetOrigin = IntArray(2).also(target::getLocationOnScreen)
        val x = targetOrigin[0] - chromeOrigin[0] + target.width / 2f
        val y = targetOrigin[1] - chromeOrigin[1] + target.height / 2f
        val time = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL)) {
            val event = MotionEvent.obtain(time, time, action, x, y, 0)
            try { chrome.dispatchTouchEvent(event) } finally { event.recycle() }
        }
    }

    private fun outlineRendered(chrome: DriveChrome, page: DriveGeckoView, target: RectF, color: Int): Boolean {
        val root = IntArray(2)
        val origin = IntArray(2)
        chrome.getLocationOnScreen(root)
        page.getLocationOnScreen(origin)
        val x = (target.left + origin[0] - root[0]).toInt()
        val y = (target.centerY() + origin[1] - root[1]).toInt()
        if (x !in 2 until chrome.width - 2 || y !in 0 until chrome.height) return false
        val bitmap = Bitmap.createBitmap(chrome.width, chrome.height, Bitmap.Config.ARGB_8888)
        return try {
            chrome.draw(Canvas(bitmap))
            (x - 2..x + 2).any { bitmap.getPixel(it, y) == color }
        } finally {
            bitmap.recycle()
        }
    }

    private fun await(description: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 90_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(100)
        }
        error("Timed out waiting for $description")
    }
}
