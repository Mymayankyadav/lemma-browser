// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.SystemClock
import android.test.InstrumentationTestCase
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import org.lemma.browser.core.B40SurfaceScreenshotFixture
import org.lemma.browser.shell.R as BrowserR
import org.lemma.browser.shell.features.B40BrowserFixtureActivity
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
            Intent(runner.targetContext, B40BrowserFixtureActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as B40BrowserFixtureActivity
        try {
            await("The fixture browser did not load its media page") {
                onMain { activity.hasWindowFocus() && activity.title.toString() == "Fixture browser media" }
            }
            val previousOrientation = onMain { activity.requestedOrientation }
            clickBrowserControl("Open fixture full screen")
            await("The visible Gecko page did not get B40 fullscreen controls") {
                onMain { activity.findViewById<View>(BrowserR.id.browser_fullscreen_rotate_lock)?.isShown == true }
            }
            clickBrowserControl(activity.getString(BrowserR.string.browser_lock_rotation))
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_LOCKED, onMain { activity.requestedOrientation })
            clickBrowserControl(activity.getString(BrowserR.string.browser_exit_fullscreen))
            await("Exiting fullscreen did not restore the browser orientation") {
                onMain {
                    activity.findViewById<View>(BrowserR.id.browser_fullscreen_rotate_lock) == null &&
                        activity.requestedOrientation == previousOrientation
                }
            }

            clickBrowserControl("Play fixture audio")
            await("The fixture audio did not start") { onMain { activity.title.toString() == "Fixture audio playing" } }
            val fixture = onMain { B40MediaSurfaceFixture.MemoriesPipCheck(activity) }
            val menu = activity.getString(BrowserR.string.page_menu)
            clickBrowserControl(menu)
            clickBrowserControl(activity.getString(BrowserR.string.memory_browsing))
            onMain { fixture.captureMemories() }
            clickBrowserControl(menu)
            clickBrowserControl(activity.getString(BrowserR.string.browser_picture_in_picture))
            await("The fixture browser did not enter picture-in-picture") { onMain { activity.isInPictureInPictureMode } }
            onMain { fixture.verifyPinnedPage() }
            if (Build.VERSION.SDK_INT >= 33) verifyPictureInPicturePlayback(activity)
        } finally {
            runner.runOnMainSync { activity.finish() }
            runner.waitForIdleSync()
        }
    }

    private fun verifyPictureInPicturePlayback(activity: B40BrowserFixtureActivity) {
        val back = activity.getString(BrowserR.string.browser_pip_back_to_tab)
        val pause = activity.getString(BrowserR.string.browser_pause)
        val play = activity.getString(BrowserR.string.browser_play)
        fun labels() = activity.pictureInPictureActions.map { it.title.toString() }
        await("PiP did not offer pause for the playing Gecko tab") {
            onMain { labels() == listOf(pause, back) }
        }
        onMain { activity.pictureInPictureActions.first().actionIntent.send() }
        await("PiP did not offer play after pausing the pinned tab") {
            onMain { labels() == listOf(play, back) }
        }
        onMain { activity.pictureInPictureActions.first().actionIntent.send() }
        await("PiP did not offer pause after resuming the pinned tab") {
            onMain { labels() == listOf(pause, back) }
        }
    }

    private fun clickBrowserControl(label: String) {
        val runner = instrumentation
        val packageName = runner.targetContext.packageName
        await("Could not click the browser control '$label'") {
            val root = runner.uiAutomation.rootInActiveWindow ?: return@await false
            if (root.packageName?.toString() != packageName) return@await false
            val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
            // Traverse Gecko's virtual accessibility children as well as the native browser menu.
            repeat(192) {
                val node = queue.removeFirstOrNull() ?: return@await false
                if (node.text?.toString() == label || node.contentDescription?.toString() == label) {
                    val control = generateSequence(node) { it.parent }.take(4)
                        .takeWhile { it.isVisibleToUser && it.packageName?.toString() == packageName }
                        .firstOrNull {
                            it.isClickable || AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK in it.actionList
                        }
                    if (control?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return@await true
                }
                repeat(minOf(node.childCount, 192 - queue.size)) { index ->
                    node.getChild(index)?.let(queue::addLast)
                }
            }
            false
        }
        runner.waitForIdleSync()
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }

    private fun await(message: String, ready: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        do {
            if (ready()) return
            SystemClock.sleep(50)
        } while (SystemClock.uptimeMillis() < deadline)
        error(message)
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
