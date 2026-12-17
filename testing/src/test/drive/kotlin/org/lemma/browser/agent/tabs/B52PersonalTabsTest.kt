// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.tabs

import org.lemma.browser.agent.BoundDriveStep
import org.lemma.browser.agent.DriveBrowser
import org.lemma.browser.agent.DriveRuleInputs
import org.lemma.browser.agent.DriveRulePolicy
import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.settle.PageSettle
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.GuardLease
import org.lemma.browser.agent.PreparedBrowserStep
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.StepRunner
import org.lemma.browser.agent.prepareOpenContext
import org.lemma.browser.agent.StepTarget
import org.lemma.browser.agent.TargetRect
import org.lemma.browser.agent.classify.ClassifiedDrivePolicy
import org.lemma.browser.agent.classify.DriveClassifier
import org.lemma.browser.agent.StepPermission
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import java.net.URI
import java.util.concurrent.CompletableFuture

/** B52: profile selection is a trusted owner operation, never a Drive step or an inherited grant. */
object B52PersonalTabsTest {
    @JvmStatic fun main(args: Array<String>) {
        ownerSwitchAndInheritance()
        preparedOpensReachBothTaskPolicies()
        siteGrantExpiresWithVersionAndClock()
        personalFrameScopeRequiresCurrentTopAndChildGrants()
        settlementDeadlineRejectsRetiredAuthority()
        policyRequiresLiveGrant()
        guardedSeatRequiresLiveGrantBeforeClassification()
        screenLockCompletionIsBoundAndSingleUse()
        println("B52 owner-only Personal tabs, inheritance and live read grants passed")
    }

    private fun ownerSwitchAndInheritance() {
        var privateCounter = 0
        val tabs = DriveTabs { "drive-${++privateCounter}" }
        val root = checkNotNull(tabs.open("t1", DriveOpenSource.STANDALONE, null, null))
        check(root.binding.profile == DriveTabProfile.PRIVATE)
        check(tabs.select("t1"))
        val before = checkNotNull(tabs.binding())
        // A site link cannot request a profile: its opener decides the profile and context.
        val privateChild = checkNotNull(tabs.open("t2", DriveOpenSource.LINK, "t1", before.tabVersion))
        check(privateChild.binding.profile == DriveTabProfile.PRIVATE && privateChild.contextId == root.contextId)
        val ownerChild = checkNotNull(tabs.openOwnerPersonal("owner", before))
        check(ownerChild.binding.profile == DriveTabProfile.PERSONAL && ownerChild.openerVersion == before.tabVersion)
        check(ownerChild.contextId == DriveTabRules.PERSONAL_CONTEXT && ownerChild.openerRef == "t1")
        check(tabs.binding() == before && tabs.identity("t1")?.contextId == root.contextId)
        check(tabs.openOwnerPersonal("duplicate", ownerChild.binding) == null)
        val switched = checkNotNull(tabs.switchOwner("t1", DriveTabProfile.PERSONAL))
        check(tabs.openOwnerPersonal("staleOwner", before) == null)
        check(switched.before.binding == before)
        check(switched.after.binding.profile == DriveTabProfile.PERSONAL)
        check(switched.after.binding.tabVersion > before.tabVersion)
        check(tabs.identity("t2")?.binding?.profile == DriveTabProfile.PRIVATE)
        check(tabs.binding() == switched.after.binding)
        check(tabs.open("stale", DriveOpenSource.LINK, "t1", before.tabVersion) == null)
        val child = checkNotNull(tabs.open("t3", DriveOpenSource.LINK, "t1", switched.after.binding.tabVersion))
        val popup = checkNotNull(tabs.open("t4", DriveOpenSource.POPUP, "t1", switched.after.binding.tabVersion))
        check(child.binding.profile == DriveTabProfile.PERSONAL && popup.binding.profile == DriveTabProfile.PERSONAL)
        check(child.contextId == DriveTabRules.PERSONAL_CONTEXT &&
            popup.contextId == DriveTabRules.PERSONAL_CONTEXT)
        // Ordinary DriveStep can only make standalone Private, or inherit a live opener.
        check(tabs.open("t5", DriveOpenSource.STANDALONE, null, null)?.binding?.profile == DriveTabProfile.PRIVATE)
        check(tabs.contexts().none { it == DriveTabRules.PERSONAL_CONTEXT })
        tabs.retire("t3")
        check(tabs.closed("t3") == null) // never wipe the real signed-in context
        val back = checkNotNull(tabs.switchOwner("t1", DriveTabProfile.PRIVATE))
        check(back.after.binding.profile == DriveTabProfile.PRIVATE && back.after.contextId != root.contextId)
        check(back.after.binding.tabVersion > switched.after.binding.tabVersion)
    }

    /** Use the same preparation as GeckoDriveBrowser, including its not-yet-created child ref. */
    private fun preparedOpensReachBothTaskPolicies() {
        val defaults = checkNotNull(RuleDefaults::class.java.getResourceAsStream("/site-rules.defaults.yaml"))
            .bufferedReader().use { RuleDefaults.parse(it.readText() + "  https://shop.test: general\n") }
        val site = checkNotNull(Origin.parse("https://shop.test"))
        val page = URI("https://shop.test/application")
        fun rules(origin: Origin, action: ActionClass) = if (origin == site) DriveRuleInputs(
            RuleRequest("owner", "fixture", "drive", defaults.revision, origin, action, Preset.STANDARD),
            approvedInSetup = true,
        ) else null
        for (classified in listOf(false, true)) {
            val tabs = DriveTabs()
            checkNotNull(tabs.open("t1", DriveOpenSource.STANDALONE, null, null))
            check(tabs.select("t1"))
            val grants = PersonalDriveTabs(tabs) { 0L }
            fun lookup(ref: String) = tabs.identity(ref)?.binding
            val engine = RuleEngine(defaults)
            val policy = if (classified) PersonalReadGate(::lookup, grants::permitsRead) { _, _ -> }
                .protect(ClassifiedDrivePolicy(DriveClassifier(), engine, ::rules))
            else DriveRulePolicy(engine, ::rules) { ActionClass.READ }
                .withPersonalReadGate(::lookup, grants::permitsRead)
            var child = "t2"
            var dispatched = 0
            val browser = object : DriveBrowser {
                override val requiresTabBinding = true
                override fun currentTabBinding() = tabs.binding()
                override fun isAvailable() = true
                override fun tabs() = emptyList<org.lemma.browser.agent.DriveTab>()
                override fun prepare(step: DriveStep): CompletableFuture<PreparedBrowserStep?> {
                    check(step is DriveStep.OpenTab && lookup(child) == null)
                    val source = lookup(step.openerRef ?: checkNotNull(tabs.selected))
                    return CompletableFuture.completedFuture(object : PreparedBrowserStep {
                        override val context = step.prepareOpenContext(child, page, source, true, true)
                    })
                }
                override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletableFuture<Boolean> {
                    val open = step.context.step as DriveStep.OpenTab
                    check(stillAuthorized() && step.context.tabId == child)
                    checkNotNull(tabs.open(child, open.sourceKind, open.openerRef, open.openerVersion))
                    check(stillAuthorized()) // Gecko polls policy until the child's load completes.
                    check(tabs.select(child))
                    dispatched++
                    return CompletableFuture.completedFuture(true)
                }
                override fun cancelInput() = Unit
            }
            val scheduler = object : DriveScheduler {
                override fun nowMillis() = 0L
                override fun after(delayMillis: Long, action: () -> Unit) = AutoCloseable {}
                override fun dispatch(action: () -> Unit) = action()
            }
            val runner = StepRunner(browser, policy, { context ->
                check(context.tabId == child && lookup(child) == null)
                CompletableFuture.completedFuture(object : GuardLease {
                    override fun finish() = CompletableFuture.completedFuture(true)
                    override fun cancel() = Unit
                })
            }, {}, scheduler, {}, {})
            check(runner.giveBack())
            fun open(step: DriveStep.OpenTab) = runner.runBound(listOf(BoundDriveStep(step,
                checkNotNull(tabs.binding())))).join().single().outcome
            val standalone = DriveStep.OpenTab(page)
            check(open(standalone) == StepOutcome.APPLIED)
            check(tabs.binding()?.profile == DriveTabProfile.PRIVATE && dispatched == 1)
            child = "t3"
            val prior = checkNotNull(tabs.binding())
            val stale = standalone.prepareOpenContext(child, page, prior, true, true)
            val source = checkNotNull(tabs.switchOwner("t2", DriveTabProfile.PERSONAL)).after.binding
            check(policy.evaluate(stale) == StepPermission.Block)
            check(policy.evaluate(stale.copy(openSource = null)) == StepPermission.Block)
            val link = DriveStep.OpenTab(page, DriveOpenSource.LINK, source.tabRef, source.tabVersion)
            check(open(link) == StepOutcome.BLOCKED)
            check(grants.allowAfterScreenLock(source, site, true))
            check(open(link.copy(openerVersion = prior.tabVersion)) == StepOutcome.BLOCKED)
            check(open(link.copy(uri = URI("https://other.test/"))) == StepOutcome.BLOCKED)
            check(open(link) == StepOutcome.APPLIED)
            val inherited = checkNotNull(tabs.binding())
            check(inherited.tabRef == child && inherited.profile == DriveTabProfile.PERSONAL && dispatched == 2)
            check(!grants.permitsRead(inherited, site))
        }
    }

    private fun siteGrantExpiresWithVersionAndClock() {
        var now = 1000L
        val tabs = DriveTabs { "private-context" }
        tabs.open("t1", DriveOpenSource.STANDALONE, null, null)
        tabs.select("t1")
        val site = checkNotNull(Origin.parse("https://shop.test"))
        val other = checkNotNull(Origin.parse("https://other.test"))
        val grants = PersonalDriveTabs(tabs) { now }
        val original = checkNotNull(tabs.binding())
        check(!grants.allowAfterScreenLock(original, site, verified = true))
        val personal = checkNotNull(tabs.switchOwner("t1", DriveTabProfile.PERSONAL)).after.binding
        check(!grants.allowAfterScreenLock(personal, site, verified = false))
        check(!grants.permitsRead(personal, site))
        check(grants.allowAfterScreenLock(personal, site, verified = true))
        check(grants.permitsRead(personal, site))
        check(!grants.permitsRead(personal, other))
        now += PersonalDriveTabs.READ_MILLIS
        check(!grants.permitsRead(personal, site))
        check(grants.allowAfterScreenLock(personal, site, verified = true))
        tabs.replace("t1")
        check(!grants.permitsRead(personal, site))
        val changed = checkNotNull(tabs.binding())
        check(changed.tabVersion != personal.tabVersion)
        check(grants.allowAfterScreenLock(changed, site, verified = true))
        grants.stop()
        check(!grants.permitsRead(changed, site))
        check(!grants.allowAfterScreenLock(changed, site, verified = true))
    }

    private fun personalFrameScopeRequiresCurrentTopAndChildGrants() {
        var now = 100L
        val tabs = DriveTabs { "private-context" }
        tabs.open("t1", DriveOpenSource.STANDALONE, null, null)
        tabs.select("t1")
        val binding = checkNotNull(tabs.switchOwner("t1", DriveTabProfile.PERSONAL)).after.binding
        val top = checkNotNull(Origin.parse("https://shop.test"))
        val child = checkNotNull(Origin.parse("https://forms.test:8443"))
        val grants = PersonalDriveTabs(tabs) { now }
        check(grants.scope(binding, top) == null)
        check(grants.allowAfterScreenLock(binding, child, verified = true))
        check(grants.scope(binding, top) == null)
        now += 100
        check(grants.allowAfterScreenLock(binding, top, verified = true))
        val both = checkNotNull(grants.scope(binding, top))
        check(both.origins == listOf(child.value, top.value) && both.top == top)
        val read = StepContext(DriveStep.ReadMap, binding.tabRef, URI("https://shop.test/"))
        val gate = PersonalReadGate({ tabs.identity(it)?.binding }, grants::permitsRead) { _, _ -> }
        check(gate.allows(read.copy(frameOrigin = child.value)))
        check(!gate.allows(read.copy(frameOrigin = "https://forms.test")))
        check(!gate.allows(read.copy(frameOrigin = "https://child.forms.test:8443")))
        now = 100 + PersonalDriveTabs.READ_MILLIS
        val onlyTop = checkNotNull(grants.scope(binding, top))
        check(both != onlyTop && both.expiresAt == now && onlyTop.origins == listOf(top.value))
        check(gate.allows(read) && !gate.allows(read.copy(frameOrigin = child.value)))
        grants.revokeTab(binding.tabRef)
        check(grants.scope(binding, top) == null)
        check(grants.allowAfterScreenLock(binding, top, verified = true))
        check(grants.scope(binding, top) != onlyTop)
        tabs.replace(binding.tabRef)
        check(grants.scope(binding, top) == null && grants.scope(checkNotNull(tabs.binding()), top) == null)
        grants.stop()
        check(grants.scope(binding, top) == null)
    }

    private fun settlementDeadlineRejectsRetiredAuthority() {
        var now = 0L
        val tabs = DriveTabs { "private-context" }
        tabs.open("t1", DriveOpenSource.STANDALONE, null, null)
        tabs.select("t1")
        val binding = checkNotNull(tabs.switchOwner("t1", DriveTabProfile.PERSONAL)).after.binding
        val top = checkNotNull(Origin.parse("https://shop.test"))
        val child = checkNotNull(Origin.parse("https://forms.test"))
        val grants = PersonalDriveTabs(tabs) { now }
        fun authority() = SettlementAuthority(true) { grants.scope(binding, top) }
        fun atDeadline(baseline: SettlementAuthority, sample: SettlementAuthority, allowed: Boolean = true, change: () -> Unit): Boolean {
            var pending: (() -> Unit)? = null
            val scheduler = object : DriveScheduler {
                override fun nowMillis() = now
                override fun dispatch(action: () -> Unit) = action()
                override fun after(delayMillis: Long, action: () -> Unit): AutoCloseable {
                    check(delayMillis == PageSettle.CAP_MS)
                    pending = action
                    return AutoCloseable { pending = null }
                }
            }
            var discarded = false
            var published = false
            val timeout = sample.deadline(scheduler, PageSettle.CAP_MS, baseline, { allowed }, { discarded = true }) { published = true }
            change()
            now += PageSettle.CAP_MS
            checkNotNull(pending).invoke()
            timeout.close()
            check(discarded != published)
            return published
        }
        val unrestricted = SettlementAuthority(false) { error("Private sampling requires no Personal grant") }
        check(atDeadline(unrestricted, unrestricted) {})
        check(!atDeadline(unrestricted, unrestricted, allowed = false) {})
        check(!atDeadline(authority(), authority()) {})
        check(grants.allowAfterScreenLock(binding, child, true))
        val expires = now + PersonalDriveTabs.READ_MILLIS
        now += 100
        check(grants.allowAfterScreenLock(binding, top, true))
        check(atDeadline(authority(), authority()) {})
        now = expires - PageSettle.CAP_MS
        check(!atDeadline(authority(), authority()) {})
        check(grants.permitsRead(binding, top) && !grants.permitsRead(binding, child))
        check(grants.allowAfterScreenLock(binding, top, true))
        check(grants.allowAfterScreenLock(binding, child, true))
        val old = authority()
        check(old.permits(old))
        check(!atDeadline(old, old) { check(grants.allowAfterScreenLock(binding, child, true)) })
        check(!authority().permits(old))
        check(!atDeadline(old, authority()) {}) // Old baseline, new sample.
        check(!atDeadline(unrestricted, authority()) { grants.revokeTab(binding.tabRef) })
        check(grants.allowAfterScreenLock(binding, top, true))
        now += PersonalDriveTabs.READ_MILLIS - PageSettle.CAP_MS
        check(!atDeadline(authority(), authority()) {})
        check(grants.scope(binding, top) == null)
        check(grants.allowAfterScreenLock(binding, top, true))
        check(!atDeadline(authority(), authority()) { grants.stop() })
    }

    private fun policyRequiresLiveGrant() {
        val defaults = checkNotNull(RuleDefaults::class.java.getResourceAsStream("/site-rules.defaults.yaml"))
            .bufferedReader().use { RuleDefaults.parse(it.readText() + "  https://shop.test: general\n") }
        val tabs = DriveTabs()
        tabs.open("t1", DriveOpenSource.STANDALONE, null, null)
        tabs.select("t1")
        val binding = checkNotNull(tabs.switchOwner("t1", DriveTabProfile.PERSONAL)).after.binding
        var now = 100L
        val grants = PersonalDriveTabs(tabs) { now }
        val requests = mutableListOf<Origin>()
        val policy = DriveRulePolicy(RuleEngine(defaults), { origin, action ->
            DriveRuleInputs(
                RuleRequest("owner", "fixture", "drive", defaults.revision, origin, action, Preset.STANDARD),
                approvedInSetup = true,
            )
        }) { _: org.lemma.browser.agent.StepTarget -> ActionClass.READ }
            .withPersonalReadGate(
                { ref -> tabs.identity(ref)?.binding }, grants::permitsRead,
                { _, site -> requests += site },
            )
        val site = checkNotNull(Origin.parse("https://shop.test"))
        val context = StepContext(DriveStep.ReadMap, "t1", URI("https://shop.test/application"))
        check(policy.evaluate(context) == StepPermission.Block)
        check(requests == listOf(site)) // host is asked; no implicit grant from switch
        check(grants.allowAfterScreenLock(binding, site, verified = true))
        check(policy.evaluate(context) != StepPermission.Block)
        val changed = checkNotNull(tabs.switchOwner("t1", DriveTabProfile.PRIVATE))
        check(changed.after.binding.profile == DriveTabProfile.PRIVATE)
        val personalAgain = checkNotNull(tabs.switchOwner("t1", DriveTabProfile.PERSONAL)).after.binding
        check(personalAgain != binding)
        check(policy.evaluate(context) == StepPermission.Block)
        check(!grants.permitsRead(personalAgain, site))
        now += PersonalDriveTabs.READ_MILLIS
    }

    private fun guardedSeatRequiresLiveGrantBeforeClassification() {
        val defaults = checkNotNull(RuleDefaults::class.java.getResourceAsStream("/site-rules.defaults.yaml"))
            .bufferedReader().use { RuleDefaults.parse(it.readText() + "  https://shop.test: general\n") }
        val tabs = DriveTabs()
        checkNotNull(tabs.open("t1", DriveOpenSource.STANDALONE, null, null))
        check(tabs.select("t1"))
        var now = 0L
        val grants = PersonalDriveTabs(tabs) { now }
        val requested = mutableListOf<Origin>()
        val classified = ClassifiedDrivePolicy(DriveClassifier(), RuleEngine(defaults), { origin, action ->
            DriveRuleInputs(
                RuleRequest("owner", "fixture", "drive", defaults.revision, origin, action, Preset.STANDARD),
                approvedInSetup = true,
            )
        })
        val gate = PersonalReadGate({ tabs.identity(it)?.binding }, grants::permitsRead) { _, site -> requested += site }
        val guarded = gate.protect(classified)
        val site = checkNotNull(Origin.parse("https://shop.test"))
        val read = StepContext(DriveStep.ReadMap, "t1", URI("https://shop.test/application"))
        check(guarded.evaluate(read) == StepPermission.Allow && requested.isEmpty())
        val binding = checkNotNull(tabs.switchOwner("t1", DriveTabProfile.PERSONAL)).after.binding
        check(guarded.evaluate(read) == StepPermission.Block && requested == listOf(site))
        check(guarded.evaluate(read.copy(step = DriveStep.MediaInfo)) == StepPermission.Block)
        check(guarded.evaluate(read.copy(tabId = "closed")) == StepPermission.Block)
        val ref = ElementRef("123-456-789:1", "e1")
        val upload = read.copy(step = DriveStep.Click(ref), target = StepTarget(
            ref, "button", "Upload file", "file", false, null, null, emptyList(), true, TargetRect(0f, 0f, 10f, 10f),
        ))
        check(guarded.evaluate(upload) == StepPermission.Block)
        check(grants.allowAfterScreenLock(binding, site, verified = true))
        check(guarded.evaluate(read) == StepPermission.Allow)
        check(guarded.evaluate(upload) == StepPermission.Block)
        check(guarded.evaluate(read.copy(page = URI("https://other.test"))) == StepPermission.Block)
        check(guarded.evaluate(read.copy(frameOrigin = "https://other.test")) == StepPermission.Block)
        check(guarded.evaluate(read.copy(frameOrigin = "bad origin")) == StepPermission.Block)
        now += PersonalDriveTabs.READ_MILLIS
        check(guarded.evaluate(read) == StepPermission.Block)
        check(grants.allowAfterScreenLock(binding, site, verified = true))
        grants.stop()
        check(guarded.evaluate(read) == StepPermission.Block)
    }

    private fun screenLockCompletionIsBoundAndSingleUse() {
        val tabs = DriveTabs()
        checkNotNull(tabs.open("t1", DriveOpenSource.STANDALONE, null, null))
        checkNotNull(tabs.open("t2", DriveOpenSource.STANDALONE, null, null))
        check(tabs.select("t1"))
        checkNotNull(tabs.switchOwner("t1", DriveTabProfile.PERSONAL))
        val site = checkNotNull(Origin.parse("https://shop.test"))
        var currentSite = site
        var stopped = false
        var now = 100L
        val grants = PersonalDriveTabs(tabs) { now }
        val tasks = ArrayDeque<() -> Unit>()
        val scheduler = object : DriveScheduler {
            override fun nowMillis() = now
            override fun after(delayMillis: Long, action: () -> Unit): AutoCloseable {
                tasks.addLast(action)
                return AutoCloseable { tasks.remove(action) }
            }
            override fun dispatch(action: () -> Unit) { tasks.addLast(action) }
        }
        var issued = 0
        fun challenge(): () -> Unit {
            val binding = checkNotNull(tabs.binding())
            var press: (() -> Unit)? = null
            var complete: (() -> Unit)? = null
            var paused = false
            requestPersonalRead(scheduler, site, verify = { origin, success ->
                check(paused && origin == site.value && complete == null)
                complete = success
            }, current = { !stopped && tabs.binding() == binding && currentSite == site },
                show = { origin, unlock -> check(origin == site.value); press = unlock },
                takeOver = { paused = true },
                grant = {
                    issued++
                    check(grants.allowAfterScreenLock(binding, site, verified = true))
                })
            check(press == null)
            tasks.removeFirst().invoke()
            repeat(2) { checkNotNull(press).invoke() }
            return checkNotNull(complete)
        }
        val valid = challenge()
        val first = checkNotNull(tabs.binding())
        check(!grants.permitsRead(first, site))
        valid()
        tasks.removeFirst().invoke()
        check(grants.permitsRead(first, site) && issued == 1)
        now += PersonalDriveTabs.READ_MILLIS
        valid()
        tasks.removeFirst().invoke()
        check(!grants.permitsRead(first, site) && issued == 1)

        val changed = challenge()
        currentSite = checkNotNull(Origin.parse("https://other.test"))
        changed()
        tasks.removeFirst().invoke()
        currentSite = site
        val switched = challenge()
        switched()
        check(tabs.select("t2") && tabs.select("t1"))
        tasks.removeFirst().invoke()
        val late = challenge()
        stopped = true
        grants.stop()
        late()
        tasks.removeFirst().invoke()
        check(issued == 1 && !grants.permitsRead(checkNotNull(tabs.binding()), site))
    }
}
