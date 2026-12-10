// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.os.SystemClock
import android.view.ViewGroup
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.mini.MiniBrowserHost
import org.lemma.browser.shell.mini.MiniBrowserView
import org.lemma.browser.shell.mini.MiniState
import org.lemma.browser.shell.mini.MiniTabPresentation
import org.lemma.browser.shell.tabs.MiniPersonalTab
import org.lemma.browser.shell.tabs.MiniTabOpenResult
import org.mozilla.geckoview.GeckoSession

/** Lends the already loaded Personal tab to an attached mini window for a device fixture. */
internal class B39TransferredTab(
    activity: MainActivity,
    private val instrumentation: Instrumentation,
    expected: GeckoSession,
) : AutoCloseable {
    private val root = instrumentation.onUi { activity.findViewById<ViewGroup>(android.R.id.content) }
    private val shell = instrumentation.onUi { root.getChildAt(0) as ManualTabView }
    private val selection = instrumentation.onUi { checkNotNull(shell.selectedPersonalTab()) }
    private val tab = instrumentation.onUi {
        checkNotNull(shell.personalTabForMini(selection.id)).also { check(it.session === expected) }
    }
    val mini = instrumentation.onUi {
        MiniBrowserView(activity, object : MiniBrowserHost {
            override fun openInFull(tab: MiniPersonalTab<GeckoSession>) = Unit
            override fun openPrivateLink(address: String) = error("Unexpected Private link")
            override fun presentationFor(tab: MiniPersonalTab<GeckoSession>) = MiniTabPresentation(address = selection.address)
        })
    }

    init {
        try {
            instrumentation.onUi {
                activity.addContentView(mini, ViewGroup.LayoutParams(-1, -1))
                mini.bindTabSwitcher(shell)
                check(mini.openTab(tab, MiniState.FLOAT) == MiniTabOpenResult.Opened(tab, null))
            }
            val deadline = SystemClock.uptimeMillis() + 8_000
            while (!instrumentation.onUi {
                mini.controller.snapshot.pageVisible && mini.geckoView.session === expected && tab.fullView.session == null
            }) {
                check(SystemClock.uptimeMillis() < deadline) { "Mini did not take ownership of the visible document" }
                SystemClock.sleep(50)
            }
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    override fun close() = instrumentation.onUi {
        try {
            mini.show(MiniState.FULL)
            check(tab.fullView.session === tab.session && mini.geckoView.session == null) {
                "The full browser did not recover the original session"
            }
        } finally {
            try { mini.close() } finally { root.removeView(mini) }
        }
    }
}
