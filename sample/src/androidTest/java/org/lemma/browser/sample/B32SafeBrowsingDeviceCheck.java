// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import android.app.Instrumentation;
import android.test.ActivityInstrumentationTestCase2;

/** Opt-in device qualification. Reads the results of Gecko's normal provider updates. */
@SuppressWarnings("deprecation")
public final class B32SafeBrowsingDeviceCheck extends ActivityInstrumentationTestCase2<MainActivity> {
    public B32SafeBrowsingDeviceCheck() {
        super(MainActivity.class);
    }

    public void testB32SafeBrowsingListsFromConfiguredProvider() throws Exception {
        Instrumentation instrumentation = getInstrumentation();
        PersonalTabsFixture.withFreshTabs(instrumentation, this::getActivity,
                (activity, context, snapshot) -> new B32BrowserFixture(activity, instrumentation).verifySafeBrowsingProvider());
    }

    public void testB32SafeBrowsingSettingsReportsProviderState() throws Exception {
        Instrumentation instrumentation = getInstrumentation();
        PersonalTabsFixture.withFreshTabs(instrumentation, this::getActivity,
                (activity, context, snapshot) -> new B32BrowserFixture(activity, instrumentation).verifySafeBrowsingSettings());
    }
}
