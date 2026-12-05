// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import android.test.ActivityInstrumentationTestCase2;

/** Only run explicitly by the owner. The automated fixture suite selects FixtureTest. */
@SuppressWarnings("deprecation")
public final class B3OwnerTest extends ActivityInstrumentationTestCase2<MainActivity> {
    public B3OwnerTest() {
        super(MainActivity.class);
    }

    public void testOwnerMeasurement() {
        B3OwnerProbe.run(getActivity(), getInstrumentation());
    }
}
