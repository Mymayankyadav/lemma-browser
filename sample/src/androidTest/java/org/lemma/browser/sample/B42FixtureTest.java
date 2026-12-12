// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import android.app.Instrumentation;
import java.util.function.BiConsumer;

/** B42 · device checks for the v12 browser chrome. */
@SuppressWarnings("deprecation")
public final class B42FixtureTest extends GuardedBrowserFixtureTest {
    public void testB42V12ChromePhoneWideAndOff() throws Exception {
        withFreshTabs(B42V12ChromeFixtures::phoneAndWide);
    }

    private void withFreshTabs(BiConsumer<MainActivity, Instrumentation> test) throws Exception {
        Instrumentation instrumentation = getInstrumentation();
        PersonalTabsFixture.withFreshTabs(instrumentation, this::getActivity,
                (activity, context, snapshot) -> test.accept(activity, instrumentation));
    }
}
