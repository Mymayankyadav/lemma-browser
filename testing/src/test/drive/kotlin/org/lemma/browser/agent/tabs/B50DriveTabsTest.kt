// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.tabs

import org.lemma.browser.agent.*
import org.lemma.browser.agent.classify.ClassifiedAction
import org.lemma.browser.agent.classify.ClassifiedStepRunner
import org.lemma.browser.agent.classify.IncompleteReview
import org.lemma.browser.agent.classify.ReviewPage
import java.io.File
import java.net.URI
import java.util.concurrent.CompletableFuture

object B50DriveTabsTest {
    @JvmStatic fun main(args: Array<String>) {
        fixture()
        registry()
        lateClick()
        classifiedBeforeInput()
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
