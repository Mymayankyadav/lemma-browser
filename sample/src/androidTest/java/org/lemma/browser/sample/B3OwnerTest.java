// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import android.app.Instrumentation;
import android.test.ActivityInstrumentationTestCase2;
import android.view.ViewGroup;
import org.lemma.browser.shell.companion.CompanionBrowser;

/** Only run explicitly by the owner. The automated fixture suite selects FixtureTest. */
@SuppressWarnings("deprecation")
public final class B3OwnerTest extends ActivityInstrumentationTestCase2<MainActivity> {
    public B3OwnerTest() {
        super(MainActivity.class);
    }

    public void testOwnerMeasurement() {
        MainActivity activity = getActivity();
        mountProbeShell(activity, getInstrumentation());
        B3OwnerProbe.run(activity, getInstrumentation());
    }

    static void mountProbeShell(MainActivity activity, Instrumentation instrumentation) {
        // The probe replaces GeckoView and adds its measurement footer directly to the browser.
        instrumentation.runOnMainSync(() -> {
            ViewGroup content = activity.findViewById(android.R.id.content);
            CompanionBrowser companion = (CompanionBrowser) content.getChildAt(0);
            var browser = companion.getBrowser();
            companion.removeView(browser);
            activity.setContentView(browser);
        });
    }
}
