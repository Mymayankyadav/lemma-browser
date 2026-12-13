// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import android.app.Instrumentation;
import java.util.function.BiConsumer;

/**
 * B43 · device checks for the kit's v12 sheets, day and night: the address sheet (BB83), the error page (#82, #84),
 * the browser menu, find in page, Site information, the page tools' Zoom sheet and the new tab page.
 */
@SuppressWarnings("deprecation")
public final class B43FixtureTest extends GuardedBrowserFixtureTest {
    public void testB43AddressSheetDayNightAndLookChange() throws Exception {
        withFreshTabs(B43V12SheetFixtures::addressSheet);
    }

    public void testB43ErrorPageTitleAndButtons() throws Exception {
        withFreshTabs(B43V12SheetFixtures::errorPage);
    }

    public void testB43PageMenuSheet() throws Exception {
        withFreshTabs(B43V12SheetFixtures::pageMenu);
    }

    public void testB43FindInPageRow() throws Exception {
        withFreshTabs(B43V12SheetFixtures::findInPage);
    }

    public void testB43SiteInformationSheet() throws Exception {
        withFreshTabs(B43V12SheetFixtures::siteInformation);
    }

    public void testB43PageZoomSheet() throws Exception {
        withFreshTabs(B43V12SheetFixtures::pageZoom);
    }

    public void testB43NewTabPage() throws Exception {
        withFreshTabs(B43V12SheetFixtures::newTabPage);
    }

    public void testB46ATabSwitcherDayNight() throws Exception {
        withFreshTabs(B43V12SheetFixtures::tabSwitcher);
    }

    public void testB46AShortcutModeDayNight() throws Exception {
        withFreshTabs(B43V12SheetFixtures::shortcutMode);
    }

    public void testB43LibraryScreens() throws Exception {
        withFreshTabs(B43V12SheetFixtures::libraryScreens);
    }

    private void withFreshTabs(BiConsumer<MainActivity, Instrumentation> test) throws Exception {
        Instrumentation instrumentation = getInstrumentation();
        PersonalTabsFixture.withFreshTabs(instrumentation, this::getActivity,
                (activity, context, snapshot) -> test.accept(activity, instrumentation));
    }
}
