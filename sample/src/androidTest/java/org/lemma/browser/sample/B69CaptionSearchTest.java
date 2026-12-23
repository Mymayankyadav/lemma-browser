// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import org.lemma.browser.shell.omnibox.BrowserChromePreferences;

/** The same licensed video and WebVTT as the owner media controls. */
@SuppressWarnings("deprecation")
public final class B69CaptionSearchTest extends GuardedBrowserFixtureTest {
    public void testTheFilteredSentenceSeeksTheSelectedPlayerToItsSecond() throws Exception {
        var instrumentation = getInstrumentation();
        var preferences = new BrowserChromePreferences(instrumentation.getTargetContext());
        boolean beta = preferences.getV12Look();
        instrumentation.runOnMainSync(() -> preferences.setV12Look(true));
        boolean line = preferences.getLineLook();
        try {
            instrumentation.runOnMainSync(() -> preferences.setLineLook(true));
            PersonalTabsFixture.withFreshTabs(instrumentation, this::getActivity,
                    (activity, context, snapshot) -> B36MediaFixture.searchCaptions(activity, instrumentation));
        } finally {
            instrumentation.runOnMainSync(() -> {
                preferences.setLineLook(line);
                preferences.setV12Look(beta);
            });
        }
    }
}
