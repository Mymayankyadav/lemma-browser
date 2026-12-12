// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import android.app.Instrumentation;
import java.util.function.BiConsumer;

/** B43 · device checks for the kit's v12 sheets: the address sheet (BB83) and the error page (#82, #84), day and night. */
@SuppressWarnings("deprecation")
public final class B43FixtureTest extends GuardedBrowserFixtureTest {
    public void testB43AddressSheetDayNightAndLookChange() throws Exception {
        withFreshTabs(B43V12SheetFixtures::addressSheet);
    }

    public void testB43ErrorPageTitleAndButtons() throws Exception {
        withFreshTabs(B43V12SheetFixtures::errorPage);
    }

    private void withFreshTabs(BiConsumer<MainActivity, Instrumentation> test) throws Exception {
        Instrumentation instrumentation = getInstrumentation();
        PersonalTabsFixture.withFreshTabs(instrumentation, this::getActivity,
                (activity, context, snapshot) -> test.accept(activity, instrumentation));
    }
}
