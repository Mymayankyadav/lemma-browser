// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import java.util.Arrays;
import java.util.Collections;
import java.util.function.BiConsumer;
import org.lemma.browser.shell.omnibox.BuiltInSuggestionsKt;

/** Device entry points for the native toolbar, omnibox, and new tab page. */
@SuppressWarnings("deprecation")
public final class B28FixtureTest extends GuardedBrowserFixtureTest {
    public void testBB54OpenSearchSuggestionsFillAfterFiltering() {
        String response = "[\"orchid\",[\" orchid garden \",\"orchid garden\",\"\","
                + "\"file:///orchids\",\"https://fixture:sample@orchids.invalid/\",17,null,"
                + "\"orchid care\",\"orchid seeds\",\"orchid soil\",\"orchid roots\",\"orchid flowers\",\"extra\"]]";
        assertEquals(Arrays.asList("orchid garden", "orchid care", "orchid seeds", "orchid soil", "orchid roots", "orchid flowers"),
                BuiltInSuggestionsKt.parseWebSuggestions(response, 6));
        assertEquals(Arrays.asList("orchid garden", "orchid care"), BuiltInSuggestionsKt.parseWebSuggestions(response, 2));
        assertEquals(Collections.emptyList(), BuiltInSuggestionsKt.parseWebSuggestions(response, 0));
        assertEquals(Collections.emptyList(), BuiltInSuggestionsKt.parseWebSuggestions(response, -1));
    }

    public void testBB54DuckDuckGoSuggestionsFillAfterFiltering() {
        String response = "[{\"phrase\":\" orchid garden \"},{\"phrase\":\"orchid garden\"},{\"phrase\":\" \"},"
                + "{\"phrase\":\"javascript:alert(1)\"},{\"phrase\":\"https://fixture:sample@orchids.invalid/\"},"
                + "{\"phrase\":17},{\"phrase\":null},{},{\"phrase\":\"orchid care\"},{\"phrase\":\"orchid seeds\"},"
                + "{\"phrase\":\"orchid soil\"},{\"phrase\":\"orchid roots\"},{\"phrase\":\"orchid flowers\"},{\"phrase\":\"extra\"}]";
        assertEquals(Arrays.asList("orchid garden", "orchid care", "orchid seeds", "orchid soil", "orchid roots", "orchid flowers"),
                BuiltInSuggestionsKt.parseWebSuggestions(response, 6));
        assertEquals(Arrays.asList("orchid garden", "orchid care"), BuiltInSuggestionsKt.parseWebSuggestions(response, 2));
        assertEquals(Collections.emptyList(), BuiltInSuggestionsKt.parseWebSuggestions("[{\"phrase\":\"\"},{\"phrase\":42}]", 6));
    }

    public void testBB54AllScopeEnterSwitchesToMatchingTab() throws Exception {
        withFreshTabs(B28ToolbarFixtures::exactAddressSwitch);
    }

    public void testBB54CurrentAddressStillNavigates() throws Exception {
        withFreshTabs(B28ToolbarFixtures::currentAddressNavigation);
    }

    public void testBB54HiddenToolbarDoesNotInterceptPageTaps() throws Exception {
        withFreshTabs(B28ToolbarFixtures::hiddenToolbarPageTap);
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
