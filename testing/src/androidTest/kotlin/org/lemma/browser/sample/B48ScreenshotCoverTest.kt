// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.test.InstrumentationTestCase
import org.lemma.browser.core.B48ScreenshotCoverFixture

@Suppress("DEPRECATION")
class B48ScreenshotCoverTest : InstrumentationTestCase() {
    fun testEveryMaskRectangleIsSolidAndTheRestIsUntouched() {
        var result: Result<Unit>? = null
        instrumentation.runOnMainSync { result = runCatching { B48ScreenshotCoverFixture.verify() } }
        checkNotNull(result).getOrThrow()
    }
}
