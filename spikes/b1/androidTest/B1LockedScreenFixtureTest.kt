// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.test.ActivityInstrumentationTestCase2

/** Invoked explicitly by the device owner. The default fixture class never runs this window. */
@Suppress("DEPRECATION")
class B1LockedScreenFixtureTest : ActivityInstrumentationTestCase2<MainActivity>(MainActivity::class.java) {
    fun testB1LockedScreenFixture() {
        B1LifecycleFixture.run(activity, instrumentation, observeLockedScreen = true)
    }
}
