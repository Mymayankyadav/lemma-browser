// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.os.Bundle
import android.test.InstrumentationTestRunner
import android.view.WindowManager

@Suppress("DEPRECATION")
class SampleFixtureRunner : InstrumentationTestRunner() {
    override fun callActivityOnCreate(activity: Activity, icicle: Bundle?) {
        super.callActivityOnCreate(activity, icicle)
        // The suite uses synthetic input, which does not keep Android's display awake.
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
}
