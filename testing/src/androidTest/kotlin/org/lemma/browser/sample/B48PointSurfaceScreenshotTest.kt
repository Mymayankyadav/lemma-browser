// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.test.InstrumentationTestCase
import org.lemma.browser.core.B48PointSurfaceScreenshotFixture

@Suppress("DEPRECATION")
class B48PointSurfaceScreenshotTest : InstrumentationTestCase() {
    fun testPointSurfacesDay() = verify(false)
    fun testPointSurfacesNight() = verify(true)

    private fun verify(dark: Boolean) {
        var result: Result<Unit>? = null
        instrumentation.runOnMainSync {
            result = runCatching { B48PointSurfaceScreenshotFixture.verify(instrumentation.targetContext, dark) }
        }
        checkNotNull(result).getOrThrow()
    }
}
