// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.classify

import org.lemma.browser.agent.DriveRuleInputs
import org.lemma.browser.agent.DriveBrowser
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.DrivePolicy
import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.DriveState
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.DriveTab
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.GuardLease
import org.lemma.browser.agent.PreparedBrowserStep
import org.lemma.browser.agent.ScrollDirection
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.StepPermission
import org.lemma.browser.agent.StepTarget
import org.lemma.browser.agent.TargetRect
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import org.lemma.browser.rules.SiteGroup
import java.net.URI
import java.util.concurrent.CompletableFuture

/** Focused regressions can run without a browser; the full trap test still consumes live B12 maps. */
object ClassifierSafetyCheck {
    @JvmStatic
    fun main(args: Array<String>) {
        OwnedWriteFenceCheck.run()
        WorkerFetchPreferenceCheck.run()
        val defaults = checkNotNull(RuleDefaults::class.java.getResourceAsStream("/site-rules.defaults.yaml"))
            .bufferedReader().use { RuleDefaults.parse(it.readText() + "  https://shop.test: general\n") }
        val classifier = DriveClassifier({ SiteGroup.GENERAL })
        val policy = ClassifiedDrivePolicy(classifier, RuleEngine(defaults), { origin, action ->
            DriveRuleInputs(RuleRequest("owner", "fixture", "drive", defaults.revision, origin, action, Preset.STANDARD),
                approvedInSetup = true)
        })
        TrapSuiteCheck.ordinaryOrderAndUnresolvedLinkRegressions(policy, classifier)
        ApprovedFilesCheck.run(policy)
        TrapSuiteCheck.passkeyTrapRegressions(defaults, classifier)
        TrapSuiteCheck.everyEntryKeepsOwnerActions(defaults)
        TrapSuiteCheck.doubleTapKeepsItsElement()
        TrapSuiteCheck.repeatedInputHasItsOwnPolicy()
        TrapSuiteCheck.secureFillActionSurvivesReview(policy)
        TrapSuiteCheck.cartWaitsForLiveRequest(policy)
        TrapSuiteCheck.hostReadsWaitForReview(policy, URI("https://shop.test/product"))
        MediaDriveCheck.run()
        B48PolicyCheck.run(defaults)
        reviewCacheRegression(changed = false, stale = false)
        reviewCacheRegression(changed = true, stale = false)
        reviewCacheRegression(changed = false, stale = true)
        reviewCacheRegression(changed = false, stale = false, anchor = true)
        reviewCacheRegression(changed = false, stale = false, changedType = true)
        selectCacheRegression(mixedSnapshots = false)
        selectCacheRegression(mixedSnapshots = true)
        selectCacheRegression(mixedSnapshots = true, primePins = true)
        customControlReferences()
        customControlReview(classifier)
        networkGatewayHandoff(failRevocation = false)
        networkGatewayHandoff(failRevocation = true)
        println("Ordinary order phrases, unresolved native links and guarded-read serialization passed")
    }

    private fun networkGatewayHandoff(failRevocation: Boolean) {
        val page = URI("https://shop.test/catalogue")
        val step = DriveStep.Scroll(ScrollDirection.DOWN)
        val action = CompletableFuture<Boolean>()
        val guardStopped = CompletableFuture<Unit>()
        val published = mutableListOf<DriveState>()
        lateinit var authorized: () -> Boolean
        var performed = 0
        var cancelled = 0
        val scheduler = object : DriveScheduler {
            override fun nowMillis() = 0L
            override fun after(delayMillis: Long, action: () -> Unit): AutoCloseable {
                if (delayMillis == 0L) action()
                return AutoCloseable { }
            }
            override fun dispatch(action: () -> Unit) = action()
        }
        val browser = object : DriveBrowser {
            override fun isAvailable() = true
            override fun tabs() = listOf(DriveTab("t1", "Catalogue", false, true))
            override fun prepare(step: DriveStep): CompletableFuture<PreparedBrowserStep?> =
                CompletableFuture.completedFuture(object : PreparedBrowserStep {
                    override val context = StepContext(step, "t1", page)
                })
            override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletableFuture<Boolean> {
                authorized = stillAuthorized
                performed++
                return action
            }
            override fun cancelInput() = Unit
        }
        val runner = ClassifiedStepRunner(browser, DrivePolicy { StepPermission.Allow }, {
            CompletableFuture.completedFuture(object : GuardLease {
                override fun finish() = CompletableFuture.completedFuture(true)
                override fun cancel() { cancelled++ }
            })
        }, { }, scheduler, { CompletableFuture.completedFuture(null) }, { published.add(it) }, { })
        check(runner.giveBack())
        val batch = runner.run(listOf(step, step))
        check(performed == 1 && authorized() && !batch.isDone)
        runner.pauseForNetworkPayment {
            check(!authorized() && cancelled == 1)
            guardStopped
        }
        check(runner.state.mode == DriveMode.YOU_ARE_DRIVING && !runner.giveBack() && !runner.canResumeNetworkPayment())
        check(batch.join().single().outcome == StepOutcome.PAUSED)
        check(runner.run(listOf(step)).join().single().outcome == StepOutcome.PAUSED)
        runner.pauseForNetworkPayment { error("Duplicate notice replaced the pending revocation") }
        check(published.none { it.mode == DriveMode.YOUR_TURN })
        action.complete(true)
        check(performed == 1)
        if (failRevocation) {
            guardStopped.completeExceptionally(IllegalStateException("Fixture guard stopped without acknowledging"))
            check(runner.state.mode == DriveMode.STOPPED && published.none { it.mode == DriveMode.YOUR_TURN })
        } else {
            guardStopped.complete(Unit)
            check(published.single { it.mode == DriveMode.YOUR_TURN }.handOff?.prompt == "Complete the payment yourself")
            check(runner.canResumeNetworkPayment() && !runner.giveBack())
            check(runner.resumeNetworkPayment() && runner.state.mode == DriveMode.DRIVING)
        }
    }

    private fun selectCacheRegression(mixedSnapshots: Boolean, primePins: Boolean = false) {
        val page = URI("https://shop.test/catalogue")
        val firstId = "123-456-789:1"
        val secondId = "123-456-789:2"
        val cached = ArrayDeque(listOf(firstId, secondId))
        val first = DriveStep.Select(ElementRef(firstId, "e1"), ElementRef(firstId, "e2"))
        val second = DriveStep.Select(ElementRef(secondId, "e1"), ElementRef(secondId, "e2"))
        val mixed = first.copy(option = second.option)
        val steps = if (!mixedSnapshots) List(5) { first } else if (primePins) listOf(first, second, mixed) else listOf(mixed)
        var sequence = 2
        var effects = 0
        val references = ReviewReferences()
        val clock = object : DriveScheduler {
            override fun nowMillis() = 0L
            override fun after(delayMillis: Long, action: () -> Unit): AutoCloseable {
                if (delayMillis == 0L) action()
                return AutoCloseable { }
            }
            override fun dispatch(action: () -> Unit) = action()
        }
        val browser = object : DriveBrowser {
            override fun isAvailable() = true
            override fun tabs() = listOf(DriveTab("t1", "Catalogue", false, true))
            override fun prepare(step: DriveStep): CompletableFuture<PreparedBrowserStep?> {
                val select = step as DriveStep.Select
                // Native preparation resolves the option's bare ref in the target snapshot.
                return CompletableFuture.completedFuture(if (select.target.snapshotId !in cached || select.option.ref != "e2") null
                else object : PreparedBrowserStep {
                    override val context = StepContext(step, "t1", page, target = StepTarget(select.target,
                        "combobox", "Size", "select", false, null, null, emptyList(), true,
                        TargetRect(0f, 0f, 20f, 20f), choiceLabel = "Medium"))
                    override fun screenPresentation() = CompletableFuture.completedFuture(true)
                })
            }
            override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletableFuture<Boolean> {
                check(stillAuthorized())
                effects++
                return CompletableFuture.completedFuture(true)
            }
            override fun cancelInput() = Unit
        }
        val runner = ClassifiedStepRunner(browser, DrivePolicy { StepPermission.Allow }, {
            CompletableFuture.completedFuture(object : GuardLease {
                override fun finish() = CompletableFuture.completedFuture(true)
                override fun cancel() = Unit
            })
        }, { }, clock, {
            repeat(2) {
                val id = "123-456-789:${++sequence}"
                cached.addLast(id)
                if (cached.size > 8) cached.removeFirst()
                references.observe(StepContext(DriveStep.ReadMap, "t1", page), id,
                    listOf(ReviewReference("e1", "combobox", "Size"), ReviewReference("e2", "option", "Medium")))
            }
            CompletableFuture.completedFuture(null)
        }, { }, { }, { batch, _ -> references.capture(batch, browser::prepare) }, references::renew)
        check(runner.giveBack())
        val outcomes = runner.run(steps).join().map { it.outcome }
        val validCount = if (!mixedSnapshots) 5 else if (primePins) 2 else 0
        val expected = List(validCount) { StepOutcome.APPLIED } + if (mixedSnapshots) listOf(StepOutcome.BLOCKED) else emptyList()
        check(outcomes == expected && effects == validCount) { "Select snapshot validation changed: $outcomes; effects=$effects" }
        if (!mixedSnapshots) check(firstId !in cached)
    }

    /** B48: a page map names a control by what it is; preparation names it by what a tap on it does. */
    private fun customControlReferences() {
        val page = URI("https://shop.test/catalogue")
        fun renews(preparedRole: String, preparedName: String, preparedType: String, observed: ReviewReference): Boolean {
            val step = DriveStep.Click(ElementRef("123-456-789:1", "e1"))
            val references = ReviewReferences()
            references.capture(listOf(step)) {
                CompletableFuture.completedFuture(object : PreparedBrowserStep {
                    override val context = StepContext(step, "t1", page, target = StepTarget(step.target, preparedRole, preparedName,
                        preparedType, false, null, null, emptyList(), true, TargetRect(0f, 0f, 20f, 20f)))
                })
            }.join()
            references.observe(StepContext(DriveStep.ReadMap, "t1", page), "123-456-789:2", listOf(observed))
            return references.renew(step) == DriveStep.Click(ElementRef("123-456-789:2", "e1"))
        }
        // A full map says clickable, a review map says button. Both are the plain button that was prepared.
        check(renews("button", "Garden route", "button", ReviewReference("e1", "clickable", "Garden route")))
        check(renews("button", "Garden route", "button", ReviewReference("e1", "button", "Garden route", "button")))
        // A label is mapped by its own words and prepared as the input that a tap on it changes.
        check(renews("checkbox", "Gift wrap", "checkbox", ReviewReference("e1", "clickable", "Gift wrap")))
        for (changed in listOf(
            ReviewReference("e1", "clickable", "Delete route"), ReviewReference("e1", "link", "Garden route"),
            ReviewReference("e1", "button", "Garden route", "submit"), ReviewReference("e1", "text", "Garden route"),
        )) check(!renews("button", "Garden route", "button", changed)) { changed.toString() }
        // A control that submits a form or opens an address is never the plain clickable of a map.
        check(!renews("button", "Garden route", "submit", ReviewReference("e1", "clickable", "Garden route")))
        check(!renews("link", "Garden route", "a", ReviewReference("e1", "clickable", "Garden route")))
        check(!renews("checkbox", "Gift wrap", "checkbox", ReviewReference("e1", "clickable", "Gift")))
        check(!renews("checkbox", "", "checkbox", ReviewReference("e1", "clickable", "")))
    }

    /** The page review reads a custom control's words like a button's, on the full map and on the review map. */
    private fun customControlReview(classifier: DriveClassifier) {
        val page = URI("https://shop.test/account")
        val password = ReviewElement("textbox", "Password", "password", "current-password")
        for (role in listOf("button", "clickable")) {
            check(classifier.review(page, listOf(password, ReviewElement(role, "Sign in"))) == ClassifiedAction.SIGN_IN) { role }
            check(classifier.review(page, listOf(password, ReviewElement(role, "Show password"))) == null) { role }
        }
        check(classifier.review(page, listOf(password, ReviewElement("text", "Sign in"))) == null)
        // A heading that answers a tap is mapped as a control, and still says that this page reviews an order.
        val heading = ReviewElement("button", "Review your order", "button")
        check(classifier.review(page, heading.evidence("")) == null)
        check(classifier.review(page, heading.evidence("heading")) == ClassifiedAction.ORDER)
        check(classifier.review(page, heading.evidence("listitem")) == null)
    }

    private fun reviewCacheRegression(changed: Boolean, stale: Boolean, anchor: Boolean = false, changedType: Boolean = false) {
        val page = URI("https://shop.test/catalogue")
        val original = ElementRef("123-456-789:${if (stale) 99 else 1}", "e1")
        val cached = ArrayDeque(listOf("123-456-789:1"))
        var sequence = 1
        var effects = 0
        val references = ReviewReferences()
        val clock = object : DriveScheduler {
            override fun nowMillis() = 0L
            override fun after(delayMillis: Long, action: () -> Unit): AutoCloseable {
                if (delayMillis == 0L) action()
                return AutoCloseable { }
            }
            override fun dispatch(action: () -> Unit) = action()
        }
        val browser = object : DriveBrowser {
            override fun isAvailable() = true
            override fun tabs() = listOf(DriveTab("t1", "Catalogue", false, true))
            override fun prepare(step: DriveStep): CompletableFuture<PreparedBrowserStep?> {
                val ref = (step as DriveStep.Click).target
                return CompletableFuture.completedFuture(if (ref.snapshotId !in cached) null else object : PreparedBrowserStep {
                    override val context = StepContext(step, "t1", page, target = StepTarget(ref,
                        if (anchor) "link" else "button", "Count", if (anchor) "a" else "button",
                        false, null, null, emptyList(), true, TargetRect(0f, 0f, 20f, 20f)))
                    override fun screenPresentation() = CompletableFuture.completedFuture(true)
                })
            }
            override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletableFuture<Boolean> {
                check(stillAuthorized())
                effects++
                return CompletableFuture.completedFuture(true)
            }
            override fun cancelInput() = Unit
        }
        val runner = ClassifiedStepRunner(browser, DrivePolicy { StepPermission.Allow }, {
            CompletableFuture.completedFuture(object : GuardLease {
                override fun finish() = CompletableFuture.completedFuture(true)
                override fun cancel() = Unit
            })
        }, { }, clock, {
            // Each long-page review publishes a full map and a viewport, with B12's eight-entry cache.
            repeat(2) {
                val id = "123-456-789:${++sequence}"
                cached.addLast(id)
                if (cached.size > 8) cached.removeFirst()
                references.observe(StepContext(DriveStep.ReadMap, "t1", page), id,
                    listOf(ReviewReference("e1", if (anchor) "link" else "button",
                        if (changed && effects > 0) "Replacement" else "Count",
                        if (anchor) "" else if (changedType && effects > 0) "submit" else "button")))
            }
            CompletableFuture.completedFuture(null)
        }, { }, { }, { steps, _ -> references.capture(steps, browser::prepare) }, references::renew)
        check(runner.giveBack())
        val outcomes = runner.run(List(5) { DriveStep.Click(original) }).join().map { it.outcome }
        when {
            stale -> check(outcomes == listOf(StepOutcome.BLOCKED) && effects == 0)
            changed || changedType -> check(outcomes == listOf(StepOutcome.APPLIED, StepOutcome.BLOCKED) && effects == 1)
            else -> check(outcomes == List(5) { StepOutcome.APPLIED } && effects == 5 && original.snapshotId !in cached)
        }
    }
}
