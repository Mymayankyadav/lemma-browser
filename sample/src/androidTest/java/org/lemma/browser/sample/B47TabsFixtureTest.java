// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

/** B47 F device coverage, with the look enabled before creating the browser. */
public final class B47TabsFixtureTest extends GuardedBrowserFixtureTest {
    public void testV12SearchSections() throws Exception {
        PersonalTabsFixture.withFreshV12Tabs(getInstrumentation(), this::getActivity,
                (activity, context, snapshot) -> B29TabFixtures.v12SearchSections(activity, getInstrumentation()));
    }

    public void testV12NewTabView() throws Exception {
        PersonalTabsFixture.withFreshV12Tabs(getInstrumentation(), this::getActivity,
                (activity, context, snapshot) -> B29TabFixtures.v12NewTabView(activity, getInstrumentation()));
    }

    public void testV12ThumbnailAfterAppReturn() throws Exception {
        PersonalTabsFixture.withFreshV12Tabs(getInstrumentation(), this::getActivity,
                (activity, context, snapshot) -> B29TabFixtures.v12ThumbnailAfterAppReturn(activity, getInstrumentation()));
    }

    public void testV12RecentlyClosedRestoresOriginalTab() throws Exception {
        PersonalTabsFixture.withFreshV12Tabs(getInstrumentation(), this::getActivity,
                (activity, context, snapshot) -> B33ClosedTabFixture.restoreFromV12Search(activity, getInstrumentation()));
    }
}
