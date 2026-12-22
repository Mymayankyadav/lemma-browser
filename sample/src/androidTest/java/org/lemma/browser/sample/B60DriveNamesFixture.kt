// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.os.Bundle
import android.os.Parcel
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import java.net.URI
import java.util.concurrent.CompletableFuture
import org.lemma.browser.agent.AndroidDriveScheduler
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.DriveState
import org.lemma.browser.agent.DriveTab
import org.lemma.browser.agent.PauseReason
import org.lemma.browser.agent.tabs.DriveTabBinding
import org.lemma.browser.agent.tabs.DriveTabIdentity
import org.lemma.browser.agent.tabs.DriveTabProfile
import org.lemma.browser.agent.tabs.DriveTabTitles
import org.lemma.browser.approvals.DriveChrome
import org.lemma.browser.approvals.LemmaTokens
import org.lemma.browser.core.PrivateNames

/** Page names in Drive's tab group and activity list, on a real window and from real pages. */
class B60DriveNamesFixture : GuardedBrowserFixtureTest() {
    private class Titles(var now: Map<DriveTabBinding, String>) : DriveTabTitles {
        var changed: (() -> Unit)? = null
        override fun read() = now
        override fun watch(changed: (() -> Unit)?) { this.changed = changed }
    }

    fun testTheGroupNamesPrivatePagesOnlyInAProtectedUnlockedWindow() {
        val test = instrumentation
        val activity = b52DriveActivity()
        val tabs = listOf(DriveTabProfile.PERSONAL, DriveTabProfile.PRIVATE).mapIndexed { index, profile ->
            DriveTab("t${index + 1}", "", true, index == 1,
                DriveTabIdentity(DriveTabBinding("t${index + 1}", 1, profile), "root-$index", null), false)
        }
        val titles = Titles(mapOf(tabs[0].identity!!.binding to "Application form", tabs[1].identity!!.binding to "Program guide"))
        val chrome = test.onUi {
            DriveChrome(activity, LemmaTokens.warmPaper, AndroidDriveScheduler(), {}, {}, {}, { _, _ -> false },
                { CompletableFuture.completedFuture(null) }, { CompletableFuture.completedFuture(null) }).apply {
                setTaskGroup({ tabs }, { false }, { false }, { false })
                setTaskTabTitles(titles)
                activity.setContentView(this, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT))
                update(DriveState(DriveMode.YOU_ARE_DRIVING), "Claude", "Application", SystemClock.elapsedRealtime() + 600_000)
            }
        }
        try {
            check(!test.onUi { secure(activity) })
            test.onUi { chrome.showTaskGroup() }
            b50Await(test, "both names") {
                val labels = b50Labels(chrome)
                val named = labels.any { "Program guide" in it }
                check(!named || secure(activity)) { "a Private name stood in a window that can be captured" }
                labels.containsAll(listOf("Personal 1 · Application form · Ready",
                    "Private 2 · Program guide · Preview hidden · Selected · Ready", "Private 2 · Program guide · Selected · Ready"))
            }
            val saved = Bundle()
            test.onUi { test.callActivityOnSaveInstanceState(activity, saved) }
            check("Program guide" !in saved.text() && "Application form" !in saved.text())

            test.onUi {
                PrivateNames.report(true)
                check(!holds(chrome, "Program guide")) { "a lock takes the name in the same turn" }
                check("Personal 1 · Application form · Ready" in b50Labels(chrome))
                check(secure(activity)) { "the last frame may still show it" }
            }
            b50Await(test, "the protection to end after a frame without names") { !secure(activity) }
            test.onUi {
                titles.now = mapOf(tabs[1].identity!!.binding to "Fees")
                titles.changed?.invoke()
                check(!holds(chrome, "Fees")) { "a locked group learns no new name" }
                PrivateNames.report(false)
            }
            b50Await(test, "the name after the unlock") { holds(chrome, "Fees") }

            test.onUi {
                chrome.update(DriveState(DriveMode.STOPPED), "Claude", "Application", 0)
                check(!holds(chrome, "Fees")) { "Stop takes the names" }
            }
            b50Await(test, "the protection to end with the group") { !secure(activity) }
        } finally {
            test.onUi {
                PrivateNames.report(false)
                (chrome.parent as? ViewGroup)?.removeView(chrome)
            }
        }
        check(titles.changed == null) { "a removed screen no longer listens" }
    }

    fun testRealPagesNameTheirTabsAndDrivesListStaysWithoutTitles() {
        val test = instrumentation
        val activity = b52DriveActivity()
        val page = URI("http://127.0.0.1:8765/b48-react.html")
        B48HardSitesFixture.Seat(activity, test, page, setOf(8765), taskTabs = true).use { seat ->
            seat.start()
            fun titles() = test.onUi { seat.browser.ownerTitles.read() }.mapKeys { it.key.tabRef }
            b50Await(test, "the page's title") { seat.browser.ownerTitles.read().values.toList() == listOf(TITLE) }
            check(test.onUi { seat.browser.tabs().all { it.title.isEmpty() } && seat.runner.tabs().all { it.title.isEmpty() } })
            test.onUi {
                seat.runner.pause(PauseReason.TAKE_OVER)
                check(seat.browser.openOwnerPrivateTab(null))
            }
            check(titles() == mapOf("t1" to TITLE)) { "a tab without a page has no name" }
            test.onUi { check(seat.browser.closeOwnerTab("t1")) }
            check(titles().isEmpty()) { "a closed tab keeps no name" }
            test.onUi { seat.runner.stop() }
            check(titles().isEmpty())
        }
    }

    private fun secure(activity: Activity) = activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0

    private fun holds(view: View, title: String) = b50Views(view).any {
        it.contentDescription?.contains(title) == true || (it as? android.widget.TextView)?.text?.contains(title) == true
    }

    private fun Bundle.text(): String = Parcel.obtain().let { parcel ->
        try {
            parcel.writeBundle(this)
            parcel.marshall().let { String(it, Charsets.UTF_16LE) + String(it, Charsets.UTF_8) }
        } finally {
            parcel.recycle()
        }
    }

    private companion object {
        const val TITLE = "B48 React-style buttons"
    }
}
