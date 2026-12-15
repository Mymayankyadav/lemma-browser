// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.tabs

import org.lemma.browser.agent.DriveRuleInputs
import org.lemma.browser.agent.DriveRulePolicy
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepPermission
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import java.net.URI

/** B52: profile selection is a trusted owner operation, never a Drive step or an inherited grant. */
object B52PersonalTabsTest {
    @JvmStatic fun main(args: Array<String>) {
        ownerSwitchAndInheritance()
        siteGrantExpiresWithVersionAndClock()
        policyRequiresLiveGrant()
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
        val switched = checkNotNull(tabs.switchOwner("t1", DriveTabProfile.PERSONAL))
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
}
