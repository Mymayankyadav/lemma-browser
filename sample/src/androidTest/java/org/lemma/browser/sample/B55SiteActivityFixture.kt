// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import org.lemma.browser.shell.R
import org.lemma.browser.shell.activity.*

class B55SiteActivityFixture : B55SiteActivityContractTest()

/** The B49 loopback pages use a real Personal tab and real Gecko progress callbacks. */
internal object B55SiteActivitySurface {
    fun exercise(activity: MainActivity, test: Instrumentation, origin: String) {
        val signals = mutableListOf<SiteActivitySignal>()
        var enabled = false
        var revision: Long? = 9L
        val host = object : SiteActivityHost {
            override fun habitGoalsEnabled() = enabled
            override fun runtimeAvailable() = true
            override fun grantedRevision() = revision
            override fun onSignal(signal: SiteActivitySignal) { signals += signal }
        }
        val grant = SiteActivityGrant(9, listOf(SelectedSite(39, "127.0.0.1")))
        val binding = B34CompanionFixture.onUi(test) {
            check(activity.tray.bindSiteActivity(grant, host) == null)
            enabled = true
            checkNotNull(activity.tray.bindSiteActivity(grant, host))
        }
        try {
            val target = "$origin/read?synthetic=never-emit"
            B34CompanionFixture.onUi(test) {
                Bf1AskFixtures.edit(activity, target)
                activity.findViewById<EditText>(R.id.browser_address).onEditorAction(EditorInfo.IME_ACTION_GO)
            }
            b50Await(test, "one committed allowlisted site") {
                activity.tray.selectedPersonalTab()?.address == target &&
                    signals.filterIsInstance<SiteActivitySignal.Visit>().map { it.alias } == listOf(39L)
            }
            B49DeviceControls.click(test, "Seed this root")
            b50Await(test, "manual same-site navigation") {
                activity.tray.selectedPersonalTab()?.address == "$origin/seed"
            }
            B34CompanionFixture.onUi(test) {
                check(signals.filterIsInstance<SiteActivitySignal.Visit>().size == 1)
                check(signals.none { it.toString().contains("never-emit") || it.toString().contains("127.0.0.1") })
                revision = null
                val before = signals.toList()
                activity.tray.openTabSwitcher()
                check(signals == before)
                check(activity.tray.bindSiteActivity(grant, host) == null)
            }
        } finally {
            B34CompanionFixture.onUi(test) { binding.close() }
        }
    }
}
