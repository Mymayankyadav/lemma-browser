// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.content.Context
import org.lemma.browser.shell.omnibox.BrowserChromePreferences

/** B59: the drawn task cards on a device; the checks themselves need no browser, see [B59CardChecks]. */
class B59CardsFixture : GuardedBrowserFixtureTest() {
    private fun withLine(checks: () -> Unit) {
        val store = instrumentation.targetContext.getSharedPreferences(BrowserChromePreferences.FILE_NAME, Context.MODE_PRIVATE)
        val flags = listOf(BrowserChromePreferences.KEY_V12_LOOK, BrowserChromePreferences.KEY_LINE_LOOK)
        val before = flags.associateWith { if (store.contains(it)) store.getBoolean(it, false) else null }
        try {
            val edit = store.edit()
            flags.forEach { edit.putBoolean(it, true) }
            edit.apply()
            checks()
        } finally {
            val edit = store.edit()
            before.forEach { (key, value) -> if (value == null) edit.remove(key) else edit.putBoolean(key, value) }
            edit.apply()
        }
    }

    fun testEveryCardShowsEveryFactAndControl() {
        instrumentation.runOnMainSync { withLine { B59CardChecks.run(instrumentation.targetContext) } }
    }

    fun testParticipantsKeepEveryFactAndControl() {
        val activity = getActivity()
        instrumentation.runOnMainSync { withLine { B59CardChecks.participants(activity) } }
    }
}
