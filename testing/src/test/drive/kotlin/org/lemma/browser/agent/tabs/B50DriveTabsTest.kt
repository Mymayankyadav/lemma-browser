// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.tabs

import org.lemma.browser.agent.*
import org.lemma.browser.agent.classify.ClassifiedAction
import org.lemma.browser.agent.classify.ClassifiedStepRunner
import org.lemma.browser.agent.classify.IncompleteReview
import org.lemma.browser.agent.classify.ReviewPage
import org.lemma.browser.agent.classify.ReviewReferences
import org.lemma.browser.approvals.TaskTabState
import org.lemma.browser.approvals.currentTaskTabState
import java.io.File
import java.lang.reflect.Modifier
import java.net.URI
import java.util.concurrent.CompletableFuture

object B50DriveTabsTest {
    @JvmStatic fun main(args: Array<String>) {
        fixture()
        registry()
        signingState()
        lateClick()
        lateOpenRefusal()
        childLoadKeepsCommandBound()
        classifiedBeforeInput()
        classifiedReferenceBindings()
        org.lemma.browser.agent.classify.B52KitSeatCheck.run()
        org.lemma.browser.agent.classify.B53ObservationCheck.run()
        println("B50 shared profile rules, contexts and stale action passed")
    }
    private fun field(json: String, key: String): String? {
        val match = Regex(""""$key"\s*:\s*(?:"([^"]*)"|(null|-?\d+))""").find(json)
            ?: error("Missing $key")
        return match.groups[1]?.value ?: match.groups[2]?.value?.takeUnless { it == "null" }
    }
    private fun kind(value: String) = DriveTabProfile.entries.single { it.wireName == value }
    private fun fixture() {
        val file = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
            .map { File(it, "tests/profiles/tab_open_examples.json") }.firstOrNull { it.isFile }
            ?: error("Shared profile fixture missing")
        val cases = file.readLines().filter { it.trimStart().startsWith("{\"name\"") }
        check(cases.size >= 14)
        cases.forEach { case ->
            val name = field(case, "name")
            val tabs = Regex(""""tabs":\[(.*?)]""").find(case)!!.groupValues[1]
            val live = Regex("""\{[^{}]*}""").findAll(tabs).map { entry ->
                val json = entry.value
                val ref = field(json, "ref")!!
                val profile = kind(field(json, "kind")!!)
                DriveTabIdentity(DriveTabBinding(ref, field(json, "version")!!.toLong(), profile),
                    if (profile == DriveTabProfile.PERSONAL) "personal" else "private-$ref")
            }.toList()
            val source = field(case, "source_kind")?.let { wire -> DriveOpenSource.entries.single { it.wireName == wire } }
            val override = if (source == null) kind(field(case, "override_kind")!!) else null
            val result = DriveTabRules.resolve(source, field(case, "opener_ref"), field(case, "opener_version")?.toLong(),
                live, "new-private", override)
            val expected = Regex(""""expect":(\{[^{}]*})""").find(case)!!.groupValues[1]
            if (expected.contains("\"reject\"")) check(result == DriveTabRules.Resolution.Reject(field(expected, "reject")!!)) { "$name: $result" }
            else {
                val expectedKind = kind(field(expected, "kind")!!)
                val opener = live.singleOrNull { it.binding.tabRef == field(case, "opener_ref") }
                val context = when {
                    expectedKind == DriveTabProfile.PERSONAL -> "personal"
                    opener?.binding?.profile == DriveTabProfile.PRIVATE -> opener.contextId
                    else -> "new-private"
                }
                check(result == DriveTabRules.Resolution.Open(expectedKind, context, opener?.binding?.tabRef)) { "$name: $result" }
            }
        }
    }

    private fun registry() {
        var sequence = 0
        val tabs = DriveTabs { "lemma-drive-${++sequence}" }
        val a = checkNotNull(tabs.open("t1", DriveOpenSource.STANDALONE, null, null))
        check(tabs.select("t1"))
        val old = checkNotNull(tabs.binding())
        val child = checkNotNull(tabs.open("t2", DriveOpenSource.LINK, "t1", old.tabVersion))
        check(a.contextId == child.contextId)
        val b = checkNotNull(tabs.open("t3", DriveOpenSource.STANDALONE, null, null))
        check(a.contextId != b.contextId)
        check(tabs.select("t3") && !tabs.permits(old))
        val selected = checkNotNull(tabs.binding())
        val opener = checkNotNull(tabs.identity("t1")).binding
        val contexts = tabs.contexts()
        for (source in listOf(DriveOpenSource.LINK, DriveOpenSource.POPUP)) {
            check(tabs.openRefusal(source, "missing", opener.tabVersion) == "missing_opener")
            check(tabs.openRefusal(source, opener.tabRef, old.tabVersion) == "stale_opener")
            check(tabs.openRefusal(source, opener.tabRef, opener.tabVersion) == null)
        }
        check(tabs.openRefusal(DriveOpenSource.STANDALONE, opener.tabRef, null) == "invalid_opener")
        check(tabs.openRefusal(DriveOpenSource.STANDALONE, null, null) == null)
        check(sequence == 2 && tabs.contexts() == contexts && tabs.binding() == selected)
        check(tabs.open("t4", DriveOpenSource.POPUP, "t1", old.tabVersion) == null)
        check(tabs.select("t1") && !tabs.permits(old))
        val current = checkNotNull(tabs.binding())
        tabs.replace("t1")
        check(!tabs.permits(current))
        tabs.retire("t1")
        check(tabs.closed("t1") == null)
        tabs.retire("t2")
        check(tabs.closed("t2") == a.contextId)
        tabs.retire("t3")
        check(tabs.closed("t3") == b.contextId && tabs.contexts().isEmpty())
    }

    private fun signingState() {
        val first = DriveTabBinding("t1", 3, DriveTabProfile.PRIVATE)
        val second = DriveTabBinding("t2", 4, DriveTabProfile.PERSONAL)
        val one = DriveTab("t1", "Private title", false, true, DriveTabIdentity(first, "private-context"))
        val two = DriveTab("t2", "Other title", true, false, DriveTabIdentity(second, "personal"))
        var current: DriveTabBinding? = first
        var tabs = listOf(one, two)
        val browser = object : DriveBrowser {
            override val requiresTabBinding = true
            override fun currentTabBinding() = current
            override fun isAvailable() = true
            override fun tabs() = tabs
            override fun prepare(step: DriveStep) = error("Metadata must not read the page")
            override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean) =
                error("Metadata must not dispatch a command")
            override fun cancelInput() = Unit
        }
        fun state(
            seat: DriveBrowser? = browser, closed: Boolean = false, active: Boolean = true,
            mode: DriveMode = DriveMode.DRIVING, page: String? = "https://MiXeD.Example:443/private?q=secret#part",
            ref: String = "t1",
        ) = currentTaskTabState(seat, closed, active, mode) {
            // Include malformed hosts that the actual mapper refuses before it can build a display origin.
            page?.let { StepContext(DriveStep.ReadMap, ref, URI(it), displaySourceOrigin = null) }
        }
        check(state(seat = null) == null && state(closed = true) == null && state(active = false) == null)
        check(state(mode = DriveMode.STOPPED) == null)
        for (mode in listOf(DriveMode.YOUR_TURN, DriveMode.YOU_ARE_DRIVING)) {
            check(state(mode = mode, active = false) == null)
            check(state(mode = mode)?.current == first)
        }
        check(state(page = null) == null && state(ref = "t2") == null)
        current = null
        check(state() == null)
        current = first
        for (page in listOf("http://a.example", "HTTPS://a.example", "https://user@a.example",
                "https:///missing", "https://localhost", "https://127.0.0.1", "https://a.example:0", "https://a.example:65536")) {
            check(state(page = page) == null)
        }
        // Same canonical values as the signing device's SessionPage.origin.
        val signed = checkNotNull(state())
        check(signed.origin == "https://mixed.example" && signed.current == first)
        check(state(mode = DriveMode.WAITING_FOR_YOU, page = "https://DOcs.Example:8443/a")?.origin ==
            "https://docs.example:8443")
        check(state(page = "https://other.mixed.example/")?.origin == "https://other.mixed.example")
        check(signed.live == listOf(first, second))
        check(runCatching { (signed.live as MutableList).clear() }.exceptionOrNull() is UnsupportedOperationException)
        val fields = TaskTabState::class.java.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }
        check(fields.map { it.name }.toSet() == setOf("current", "origin", "live"))
        check(fields.all { Modifier.isFinal(it.modifiers) })
        for (invalid in listOf(one.copy(loading = true), one.copy(selected = false), one.copy(identity = null),
                one.copy(identity = DriveTabIdentity(first.copy(tabVersion = 4), "replacement")))) {
            tabs = listOf(invalid, two)
            check(state() == null)
        }
        tabs = listOf(one, two.copy(selected = true))
        check(state() == null)
        tabs = listOf(two.copy(selected = true))
        current = second
        check(state(ref = "t2")?.live == listOf(second))
        check(signed.current == first && signed.live == listOf(first, second))
    }

    private fun classifiedReferenceBindings() {
        val original = DriveTabBinding("t1", 4L, DriveTabProfile.PRIVATE)
        val click = DriveStep.Click(ElementRef("12345:1", "e1"))
        val next = DriveStep.Click(ElementRef("12345:1", "e2"))
        val read = StepContext(DriveStep.ReadMap, "t1", URI("https://fixture.invalid"))
        val scheduler = object : DriveScheduler {
            override fun nowMillis() = 0L
            override fun after(delayMillis: Long, action: () -> Unit): AutoCloseable {
                if (delayMillis == 0L) action()
                return AutoCloseable {}
            }
            override fun dispatch(action: () -> Unit) = action()
        }
        fun checkBatch(
            second: DriveTabBinding = original, first: DriveStep = click,
            interrupt: String? = null, applyPrefix: Boolean = false,
        ) {
            var selected = original
            var readable = true
            val prepared = mutableListOf<DriveStep>()
            val effects = mutableListOf<DriveStep>()
            val delayed = CompletableFuture<PreparedBrowserStep?>()
            val review = CompletableFuture<ReviewPage?>()
            val browser = object : DriveBrowser {
                override val requiresTabBinding = true
                override fun currentTabBinding() = selected
                override fun isAvailable() = true
                override fun tabs() = listOf(DriveTab(selected.tabRef, "Fixture", false, true))
                override fun prepare(step: DriveStep): CompletableFuture<PreparedBrowserStep?> {
                    prepared += step
                    if (step === click && !delayed.isDone) return delayed
                    return CompletableFuture.completedFuture(object : PreparedBrowserStep {
                        override val context = StepContext(step, "t1", read.page, target = StepTarget(
                            (step as DriveStep.Click).target, "button", "Count", "button", false, null, null,
                            emptyList(), true, TargetRect(0f, 0f, 20f, 20f)))
                        override fun screenPresentation() = CompletableFuture.completedFuture(true)
                    })
                }
                override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletableFuture<Boolean> {
                    check(applyPrefix && stillAuthorized())
                    effects += step.context.step
                    return CompletableFuture.completedFuture(true)
                }
                override fun cancelInput() = Unit
            }
            val refs = ReviewReferences()
            val runner = ClassifiedStepRunner(browser, {
                if (readable) StepPermission.Allow else StepPermission.Block
            }, {
                CompletableFuture.completedFuture(object : GuardLease {
                    override fun finish() = CompletableFuture.completedFuture(true)
                    override fun cancel() = Unit
                })
            }, {}, scheduler, { review }, {}, {}, { steps, canRead ->
                refs.capture(steps) { step ->
                    if (canRead(read)) browser.prepare(step) else CompletableFuture.completedFuture(null)
                }
            }, refs::renew)
            check(runner.giveBack())
            val result = runner.runBound(listOf(BoundDriveStep(first, original), BoundDriveStep(next, second),
                BoundDriveStep(click, original)))
            when (interrupt) {
                "replace" -> selected = original.copy(tabVersion = 5)
                "policy" -> readable = false
                "pause" -> runner.pause(PauseReason.TAKE_OVER)
                "stop" -> runner.stop()
                "payment" -> runner.pauseForNetworkPayment { CompletableFuture.completedFuture(Unit) }
                "cancel" -> check(result.cancel(false))
            }
            delayed.complete(null)
            val expected = buildList {
                if (first === click) add(click)
                if (second == original && interrupt == null) addAll(listOf(next, click))
            }
            check(prepared == expected && effects.isEmpty()) { "Unexpected reference preflight: $prepared, expected $expected" }
            if (applyPrefix) {
                review.complete(null)
                val outcomes = result.join()
                check(outcomes.map { it.outcome } == listOf(StepOutcome.APPLIED, StepOutcome.BLOCKED))
                check(outcomes.last().code == "stale_tab" && effects == listOf(click))
            }
            if (interrupt == "replace") check(result.join().single().code == "stale_tab")
            if (interrupt == "cancel") check(result.isCancelled && runner.canRead(read))
            runner.stop()
        }
        checkBatch()
        for (stale in listOf(original.copy(tabRef = "t2"), original.copy(tabVersion = 3),
                original.copy(profile = DriveTabProfile.PERSONAL))) {
            checkBatch(stale, applyPrefix = true)
            checkBatch(stale, first = DriveStep.Wait(150))
        }
        for (change in listOf("replace", "policy", "pause", "stop", "payment", "cancel")) {
            checkBatch(interrupt = change)
        }
    }

    private fun classifiedBeforeInput() {
        for (profile in DriveTabProfile.entries) {
            val original = DriveTabBinding("t1", 4L, profile)
            var selected = original
            val browser = object : DriveBrowser {
                override val requiresTabBinding = true
                override fun currentTabBinding() = selected
                override fun isAvailable() = true
                override fun tabs() = listOf(DriveTab(selected.tabRef, "Fixture", false, true))
                override fun prepare(step: DriveStep) = error("Pre-step review reached preparation")
                override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean) =
                    error("Pre-step review delivered input")
                override fun cancelInput() = Unit
            }
            val scheduler = object : DriveScheduler {
                override fun nowMillis() = 0L
                override fun after(delayMillis: Long, action: () -> Unit) = AutoCloseable {}
                override fun dispatch(action: () -> Unit) = action()
            }
            // A human check can complete after the selected tab has changed. Keep both the
            // classified reason and the page that was reviewed, without dispatching the click.
            run {
                val review = CompletableFuture<ReviewPage?>()
                val runner = ClassifiedStepRunner(browser, { error("Human check reached input policy") },
                    { error("Human check armed a guard") }, {}, scheduler, { review }, {}, {})
                check(runner.giveBack())
                val click = DriveStep.Click(ElementRef("12345:1", "e1"))
                val pending = runner.runBound(listOf(BoundDriveStep(click, original)))
                check(!pending.isDone)
                selected = DriveTabBinding("t2", 1L, DriveTabProfile.entries.single { it != profile })
                review.complete(ReviewPage(URI("https://fixture.invalid"), ClassifiedAction.HUMAN_CHECK))
                val result = pending.join().single()
                check(result.outcome == StepOutcome.YOUR_TURN && result.code == "human_check")
                check(result.page == original && !result.settled && result.changed == StepChanges())
                selected = original
            }
            for (outcome in listOf(StepOutcome.YOUR_TURN, StepOutcome.BLOCKED, StepOutcome.PAUSED)) {
                val review = CompletableFuture<ReviewPage?>()
                var inspections = 0
                val runner = ClassifiedStepRunner(browser, { error("Pre-step review evaluated input") },
                    { error("Pre-step review armed a guard") }, {}, scheduler, { inspections++; review }, {}, {})
                check(runner.giveBack())
                val click = DriveStep.Click(ElementRef("12345:1", "e1"))
                val pending = runner.runBound(listOf(BoundDriveStep(click, original)))
                check(inspections == 1 && !pending.isDone)
                when (outcome) {
                    StepOutcome.YOUR_TURN -> review.complete(ReviewPage(URI("https://fixture.invalid"), ClassifiedAction.PAYMENT))
                    StepOutcome.BLOCKED -> review.completeExceptionally(IncompleteReview())
                    else -> {
                        // The interrupted review still belongs to the page it checked.
                        selected = DriveTabBinding("t2", 1L, DriveTabProfile.entries.single { it != profile })
                        runner.pause(PauseReason.TAKE_OVER)
                    }
                }
                val result = pending.join().single()
                check(result.outcome == outcome && result.page == original) { "Missing reviewed page: $result" }
                check(!result.settled && result.changed == StepChanges())
            }
        }
    }

    private fun lateOpenRefusal() {
        // The seat's own policy checks the opener again, so it refuses before the browser is asked to open.
        for (gated in listOf(false, true)) for (code in listOf("missing_opener", "stale_opener")) {
            val registry = DriveTabs()
            val parent = checkNotNull(registry.open("t1", DriveOpenSource.STANDALONE, null, null))
            checkNotNull(registry.open("t2", DriveOpenSource.STANDALONE, null, null))
            check(registry.select("t2"))
            val selected = checkNotNull(registry.binding())
            val initial = registry.contexts()
            val uri = URI("https://fixture.invalid")
            val link = DriveStep.OpenTab(uri, DriveOpenSource.LINK, "t1", parent.binding.tabVersion)
            val guard = CompletableFuture<GuardLease>()
            var checked = false
            val browser = object : DriveBrowser {
                private var refusal: String? = null
                override val requiresTabBinding = true
                override fun currentTabBinding() = registry.binding()
                override fun isAvailable() = true
                override fun tabs() = listOf("t1", "t2").mapNotNull { ref ->
                    registry.identity(ref)?.let { DriveTab(ref, "", false, ref == selected.tabRef, it) }
                }
                override fun prepare(step: DriveStep): CompletableFuture<PreparedBrowserStep?> {
                    check(step === link && registry.openRefusal(link.sourceKind, link.openerRef, link.openerVersion) == null)
                    return CompletableFuture.completedFuture(object : PreparedBrowserStep {
                        override val context = link.prepareOpenContext("t3", uri, parent.binding, true, true)
                    })
                }
                override fun openRefusal(step: DriveStep.OpenTab) =
                    registry.openRefusal(step.sourceKind, step.openerRef, step.openerVersion)
                override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletableFuture<Boolean> {
                    check(!gated && stillAuthorized() && step.context.step === link)
                    refusal = registry.openRefusal(link.sourceKind, link.openerRef, link.openerVersion)
                    return CompletableFuture.completedFuture(refusal == null)
                }
                override fun takeRefusal() = refusal.also { refusal = null }
                override fun cancelInput() = Unit
            }
            val scheduler = object : DriveScheduler {
                override fun nowMillis() = 0L
                override fun after(delayMillis: Long, action: () -> Unit) = AutoCloseable {}
                override fun dispatch(action: () -> Unit) = action()
            }
            val allow = DrivePolicy { StepPermission.Allow }
            val policy = if (gated) PersonalReadGate({ registry.identity(it)?.binding }, { _, _ -> true }) { _, _ -> }
                .protect(allow) else allow
            val runner = StepRunner(browser, policy, { guard }, {}, scheduler, {}, {})
            check(runner.giveBack())
            val pending = runner.runBound(listOf(BoundDriveStep(link, selected)))
            check(!pending.isDone)
            if (code == "missing_opener") registry.retire("t1") else registry.replace("t1")
            guard.complete(object : GuardLease {
                override fun finish() = CompletableFuture.completedFuture(true).also { checked = true }
                override fun cancel() = Unit
            })
            val result = pending.join().single()
            check(checked != gated && result.code == code && result.outcome != StepOutcome.APPLIED && result.page == selected)
            check(!gated || result.outcome == StepOutcome.BLOCKED)
            check(browser.takeRefusal() == null && registry.contexts() == initial && registry.identity("t3") == null)
        }
    }

    /** The bound command remains on t2 until its child is ready. A late result cannot undo an interruption. */
    private fun childLoadKeepsCommandBound() {
        for (event in listOf("loaded", "owner", "replace", "stop")) {
            val registry = DriveTabs()
            val opener = checkNotNull(registry.open("t1", DriveOpenSource.STANDALONE, null, null))
            checkNotNull(registry.open("t2", DriveOpenSource.STANDALONE, null, null))
            check(registry.select("t2"))
            val command = checkNotNull(registry.binding())
            val uri = URI("https://fixture.invalid")
            val link = DriveStep.OpenTab(uri, DriveOpenSource.LINK, "t1", opener.binding.tabVersion)
            val loading = CompletableFuture<Boolean>()
            lateinit var authorized: () -> Boolean
            lateinit var boundary: (Boolean) -> Unit
            var cancelled = false
            var checked = false
            val browser = object : DriveBrowser {
                override val requiresTabBinding = true
                override fun currentTabBinding() = registry.binding()
                override fun observeTabBoundary(observer: (Boolean) -> Unit) { boundary = observer }
                override fun isAvailable() = true
                override fun tabs() = listOf("t1", "t2", "t3").mapNotNull { ref ->
                    registry.identity(ref)?.let { DriveTab(ref, "", false, ref == registry.selected, it) }
                }
                override fun prepare(step: DriveStep) = CompletableFuture.completedFuture<PreparedBrowserStep?>(
                    object : PreparedBrowserStep { override val context = StepContext(step, "t3", uri, uri) })
                override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletableFuture<Boolean> {
                    check(step.context.step === link && stillAuthorized())
                    authorized = stillAuthorized
                    val child = checkNotNull(registry.open("t3", link.sourceKind, link.openerRef, link.openerVersion))
                    check(child.contextId == opener.contextId && child.contextId != registry.identity("t2")?.contextId)
                    return loading
                }
                override fun cancelInput() { registry.retire("t3") }
            }
            val scheduler = object : DriveScheduler {
                override fun nowMillis() = 0L
                override fun after(delayMillis: Long, action: () -> Unit) = AutoCloseable {}
                override fun dispatch(action: () -> Unit) = action()
            }
            val lease = object : GuardLease {
                override fun finish() = CompletableFuture.completedFuture(true).also { checked = true }
                override fun cancel() { cancelled = true }
            }
            val runner = StepRunner(browser, { StepPermission.Allow }, { CompletableFuture.completedFuture(lease) }, {}, scheduler)
            check(runner.giveBack())
            val result = runner.runBound(listOf(BoundDriveStep(link, command)))
            registry.replace("t3") // Initial about:blank.
            check(authorized() && registry.permits(command) && !result.isDone)
            registry.replace("t3") // Requested page.
            check(authorized() && registry.permits(command) && !result.isDone)
            when (event) {
                "loaded" -> { check(registry.select("t3")); boundary(false) }
                "owner" -> { runner.pause(PauseReason.TAKE_OVER); check(registry.select("t1")); boundary(true) }
                "replace" -> { registry.replace("t2"); boundary(true) }
                "stop" -> runner.stop()
            }
            if (event != "loaded") check(result.isDone && !authorized() && cancelled && !checked)
            loading.complete(true)
            val outcome = result.join().single()
            if (event == "loaded") {
                check(outcome.outcome == StepOutcome.APPLIED && outcome.page == registry.binding() && checked && !cancelled)
                check(outcome.page?.tabRef == "t3" && !registry.permits(command))
            } else {
                if (event == "replace") check(outcome.outcome == StepOutcome.BLOCKED && outcome.code == "stale_tab")
                else check(outcome.outcome == StepOutcome.PAUSED)
                check(registry.identity("t3") == null && !checked)
                if (event == "owner") check(registry.selected == "t1")
                if (event == "stop") check(runner.state.mode == DriveMode.STOPPED)
            }
        }
    }

    private fun lateClick() {
        val registry = DriveTabs()
        registry.open("t1", DriveOpenSource.STANDALONE, null, null)
        registry.select("t1")
        val old = checkNotNull(registry.binding())
        val prepare = CompletableFuture<PreparedBrowserStep?>()
        var evaluated = 0
        var performed = 0
        var cancelled = 0
        var boundary: (Boolean) -> Unit = {}
        val browser = object : DriveBrowser {
            override val requiresTabBinding = true
            override fun currentTabBinding() = registry.binding()
            override fun observeTabBoundary(observer: (Boolean) -> Unit) { boundary = observer }
            override fun isAvailable() = true
            override fun tabs() = emptyList<DriveTab>()
            override fun prepare(step: DriveStep) = prepare
            override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletableFuture<Boolean> {
                performed++
                return CompletableFuture.completedFuture(true)
            }
            override fun cancelInput() { cancelled++ }
        }
        val scheduler = object : DriveScheduler {
            override fun nowMillis() = 0L
            override fun after(delayMillis: Long, action: () -> Unit): AutoCloseable = AutoCloseable {}
            override fun dispatch(action: () -> Unit) = action()
        }
        val runner = StepRunner(browser, { evaluated++; StepPermission.Allow }, { error("Stale action reached guard") },
            {}, scheduler, {}, {})
        check(runner.giveBack())
        check(runCatching { ElementRef("map1", "e1") }.exceptionOrNull() is IllegalArgumentException)
        val click = DriveStep.Click(ElementRef("12345:1", "e1"))
        var reading = true
        var submissions = 0
        val reads = DriveReadGate(scheduler) { reading }
        fun submit() = reads.command {
            submissions++
            runner.runBound(listOf(BoundDriveStep(click, old)))
        }
        check(submit().isCompletedExceptionally && submissions == 0)
        reading = false
        val acknowledgement = CompletableFuture<Unit>()
        reads.publishing(acknowledgement)
        check(submit().isCompletedExceptionally && submissions == 0)
        acknowledgement.complete(Unit)
        val pending = submit()
        check(submissions == 1 && !pending.isDone)
        registry.open("t2", DriveOpenSource.STANDALONE, null, null)
        registry.select("t2")
        boundary(true)
        prepare.complete(object : PreparedBrowserStep {
            override val context = StepContext(click, "t1", URI("https://fixture.invalid"))
        })
        check(pending.join().single().code == "stale_tab")
        check(evaluated == 0 && performed == 0 && cancelled > 0)
        check(runner.giveBack())
        val withdrawn = CompletableFuture<Unit>()
        reads.publishing(withdrawn)
        check(submit().isCompletedExceptionally && submissions == 1)
        check(withdrawn.cancel(false))
        check(submit().join().single().code == "stale_tab" && submissions == 2)
        check(runner.runBound(listOf(BoundDriveStep(click, old))).join().single().code == "stale_tab")
        check(evaluated == 0 && performed == 0)
    }
}
