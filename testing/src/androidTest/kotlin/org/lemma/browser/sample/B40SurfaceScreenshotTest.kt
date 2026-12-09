// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.test.InstrumentationTestCase
import org.lemma.browser.core.B40SurfaceScreenshotFixture
import org.lemma.browser.shell.features.B40MediaSurfaceFixture
import org.lemma.browser.shell.memory.B40MemoryPersistenceFixture

@Suppress("DEPRECATION")
class B40SurfaceScreenshotTest : InstrumentationTestCase() {
    fun testEditedMemoryDraftsSurviveDiskReloadAndWeeklyRefresh() =
        B40MemoryPersistenceFixture.verify(instrumentation.targetContext)

    fun testWarmPaperProductionSurfacesMatchGoldens() = checkTheme("day", false)

    fun testWarmGraphiteProductionSurfacesMatchGoldens() = checkTheme("night", true)

    fun testFullscreenUsesTheNativeV8ControlPositions() {
        var result: Result<Unit>? = null
        instrumentation.runOnMainSync {
            result = runCatching { B40MediaSurfaceFixture.verify(instrumentation.targetContext) }
        }
        checkNotNull(result).getOrThrow()
    }

    fun testMemoryPagesLeaveTheBrowserToolbarVisible() {
        var result: Result<Unit>? = null
        instrumentation.runOnMainSync {
            result = runCatching { B40MediaSurfaceFixture.verifyContentPage(instrumentation.targetContext) }
        }
        checkNotNull(result).getOrThrow()
    }

    fun testPictureInPictureDismissesMemoriesBeforePinningThePage() {
        val runner = instrumentation
        val activity = runner.startActivitySync(
            Intent(runner.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        try {
            awaitOnDevice { activity.hasWindowFocus() }
            var result: Result<Unit>? = null
            runner.runOnMainSync {
                result = runCatching { B40MediaSurfaceFixture.enterPictureInPictureFromMemories(activity) }
            }
            checkNotNull(result).getOrThrow()
            awaitOnDevice { activity.isInPictureInPictureMode }
        } finally {
            runner.runOnMainSync { activity.finish() }
            runner.waitForIdleSync()
        }
    }

    private fun awaitOnDevice(ready: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        do {
            var satisfied = false
            instrumentation.runOnMainSync { satisfied = ready() }
            if (satisfied) return
            SystemClock.sleep(50)
        } while (SystemClock.uptimeMillis() < deadline)
        error("The fixture Activity did not reach the expected window state")
    }

    private fun checkTheme(theme: String, dark: Boolean) {
        val runner = instrumentation
        fun golden(surface: String): Bitmap = runner.context.assets.open("b40-goldens/$surface-$theme.png").use {
            checkNotNull(BitmapFactory.decodeStream(it))
        }
        val band = golden("band")
        val approval = golden("approval")
        val payment = golden("payment")
        try {
            var result: Result<Unit>? = null
            runner.runOnMainSync {
                result = runCatching { B40SurfaceScreenshotFixture.verify(runner.targetContext, dark, band, approval, payment) }
            }
            checkNotNull(result).getOrThrow()
        } finally {
            band.recycle()
            approval.recycle()
            payment.recycle()
        }
    }
}
