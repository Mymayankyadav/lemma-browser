// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

/** B59: the drawn task cards on a device; the checks themselves need no browser, see [B59CardChecks]. */
class B59CardsFixture : GuardedBrowserFixtureTest() {
    fun testEveryCardShowsEveryFactAndControl() {
        instrumentation.runOnMainSync { B59CardChecks.run(instrumentation.targetContext) }
    }

    fun testParticipantsKeepEveryFactAndControl() {
        val activity = getActivity()
        instrumentation.runOnMainSync { B59CardChecks.participants(activity) }
    }
}
