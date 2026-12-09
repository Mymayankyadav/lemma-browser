// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.test.ActivityInstrumentationTestCase2;
import java.util.function.BiConsumer;

/** Device entry points for the native toolbar, omnibox, and new tab page. */
@SuppressWarnings("deprecation")
public final class B28FixtureTest extends ActivityInstrumentationTestCase2<MainActivity> {
    public B28FixtureTest() {
        super(MainActivity.class);
    }

    public void testB28OmniboxKeyboardTopBottomAndLabels() throws Exception {
        withFreshTabs(B28ToolbarFixtures::overlay);
    }

    public void testB28NativeNewTabTilesAndContinue() throws Exception {
        withFreshTabs(B28ToolbarFixtures::newTab);
    }

    public void testB28TitleOnlyTabAndSensitiveClipboard() throws Exception {
        withFreshTabs(B28ToolbarFixtures::titleOnlyTabAndClipboard);
    }

    public void testB28HistoryAndSystemBack() throws Exception {
        Instrumentation instrumentation = getInstrumentation();
        Context context = instrumentation.getTargetContext();
        PersonalTabsFixture.reset(context);
        Intent intent = new Intent(context, B28BackHostActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        B28BackHostActivity activity = (B28BackHostActivity) instrumentation.startActivitySync(intent);
        try {
            B28ToolbarFixtures.navigation(activity, instrumentation, () -> {
                assertTrue("Could not open the fixture book",
                        PersonalTabsFixture.findControl(instrumentation, "Read the sample book record", true, 15_000, null));
                instrumentation.waitForIdleSync();
            });
        } finally {
            instrumentation.runOnMainSync(activity::finish);
            instrumentation.waitForIdleSync();
            PersonalTabsFixture.reset(context);
        }
    }

    public void testB28SwipeSwitchScrollHideAndReload() throws Exception {
        withFreshTabs(B28ToolbarFixtures::gestures);
    }

    public void testB28OfflineDnsAndCertificatePages() throws Exception {
        withFreshTabs(B28ToolbarFixtures::errors);
    }

    public void testB28SlowPageStop() throws Exception {
        withFreshTabs(B28ToolbarFixtures::slowPage);
    }

    public void testB28LargeTextLabelsAndTargets() throws Exception {
        withFreshTabs(B28ToolbarFixtures::largeText);
    }

    private void withFreshTabs(BiConsumer<MainActivity, Instrumentation> test) throws Exception {
        Instrumentation instrumentation = getInstrumentation();
        PersonalTabsFixture.withFreshTabs(instrumentation, this::getActivity,
                (activity, context, snapshot) -> test.accept(activity, instrumentation));
    }
}
