// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.test.InstrumentationTestCase
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import org.lemma.browser.core.B40SurfaceScreenshotFixture
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.R as BrowserR
import org.lemma.browser.shell.companion.CompanionBrowser
import org.lemma.browser.shell.features.B40BrowserFixtureActivity
import org.lemma.browser.shell.features.B40MediaSurfaceFixture
import org.lemma.browser.shell.features.BrowserHandoffDevice
import org.lemma.browser.shell.features.SendToDevices
import org.lemma.browser.shell.memory.B40MemoryPersistenceFixture
import java.util.concurrent.CompletableFuture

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

    fun testMemoriesOpenFromTheNativeNewTab() = withBrowserFixture { activity ->
        val menu = activity.getString(BrowserR.string.page_menu)
        clickBrowserControl(menu)
        clickBrowserControl(activity.getString(BrowserR.string.new_tab), inPageMenu = true)
        await("New tab did not open the omnibox") {
            onMain { activity.findViewById<View>(BrowserR.id.omnibox_overlay)?.isShown == true }
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        await("Back did not reveal the native new tab") {
            onMain {
                activity.findViewById<View>(BrowserR.id.new_tab_layout)?.isShown == true &&
                    !activity.findViewById<View>(BrowserR.id.omnibox_overlay).isShown
            }
        }
        val home = onMain { activity.findViewById<View>(BrowserR.id.new_tab_layout) }
        val previousAccessibility = onMain { home.importantForAccessibility }

        clickBrowserControl(menu)
        clickBrowserControl(activity.getString(BrowserR.string.memory_browsing), inPageMenu = true)
        await("Memories did not cover the new tab inside the browser viewport") {
            onMain {
                home.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS &&
                    activity.findViewById<View>(BrowserR.id.browser_omnibox).isShown
            }
        }
        clickBrowserControl(activity.getString(BrowserR.string.memory_close))
        await("Closing Memories did not restore the new tab") {
            onMain { home.isShown && home.importantForAccessibility == previousAccessibility }
        }
    }

    fun testMemoryBackLeavesTheWebTabAtItsCurrentPage() = withBrowserFixture { activity ->
        val nextAddress = "http://127.0.0.1:8765/b9-links.html"
        val tabs = onMain {
            val browser = browser(activity)
            browser.openOmnibox()
            activity.findViewById<EditText>(BrowserR.id.browser_address).apply {
                setText(nextAddress)
                onEditorAction(EditorInfo.IME_ACTION_GO)
            }
            browser
        }
        await("The fixture tab did not load a second page and create a back entry") {
            onMain {
                tabs.selectedPersonalTab()?.address == nextAddress &&
                    activity.title.toString() == "Fixture downloads and app links" &&
                    activity.findViewById<View>(BrowserR.id.browser_back).isLongClickable
            }
        }
        val fixture = onMain { B40MediaSurfaceFixture.MemoriesPageCheck(activity) }
        val previousCallback = onMain { activity.window.callback }
        clickBrowserControl(activity.getString(BrowserR.string.page_menu))
        clickBrowserControl(activity.getString(BrowserR.string.memory_browsing), inPageMenu = true)
        onMain {
            fixture.captureMemories()
            // Dispatch through the real window to exercise the legacy Android key route on API 35.
            val callback = activity.window.callback
            check(callback.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
            check(callback.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)))
            fixture.verifyMemoriesDismissed()
            check(activity.window.callback === previousCallback)
            check(tabs.selectedPersonalTab()?.address == nextAddress)
            check(activity.findViewById<View>(BrowserR.id.browser_back).isLongClickable)
        }
    }

    fun testFullscreenRotationWithThePersonalBrowser() = withBrowserFixture { activity ->
        val fullscreen = onMain { B40MediaSurfaceFixture.FullscreenCheck(activity) }
        clickBrowserControl("Open fixture full screen", fullscreen = fullscreen)
        await("The visible Gecko page did not lay out its fullscreen controls") {
            onMain { fullscreen.controlsAreVisible() }
        }
        onMain { fullscreen.lockRotationAndExit() }
        await("Exiting fullscreen did not restore the browser orientation") {
            onMain { fullscreen.orientationWasRestored() }
        }
    }

    fun testPictureInPictureDismissesMemoriesBeforePinningThePage() = withBrowserFixture { activity ->
        clickBrowserControl("Play fixture audio")
        await("The fixture audio did not start") { onMain { activity.title.toString() == "Fixture audio playing" } }
        val fixture = onMain { B40MediaSurfaceFixture.MemoriesPageCheck(activity) }
        val menu = activity.getString(BrowserR.string.page_menu)
        clickBrowserControl(menu)
        clickBrowserControl(activity.getString(BrowserR.string.memory_browsing), inPageMenu = true)
        onMain { fixture.captureMemories() }
        clickBrowserControl(menu)
        clickBrowserControl(activity.getString(BrowserR.string.browser_picture_in_picture), inPageMenu = true)
        await("The fixture browser did not enter picture-in-picture") { onMain { activity.isInPictureInPictureMode } }
        onMain { fixture.verifyPinnedPage() }
        if (Build.VERSION.SDK_INT >= 33) verifyPictureInPicturePlayback(activity)
    }

    fun testSendUndoCancelsTheExistingHostCallbackBeforeDelivery() = withBrowserFixture { activity ->
        val deliveries = mutableListOf<Triple<String, String, Long>>()
        val cancelled = BrowserHandoffDevice("fixture-cancelled", "First fixture device")
        val destination = BrowserHandoffDevice("fixture-destination", "Second fixture device")
        val handoff = onMain {
            val tabs = browser(activity)
            SendToDevices(activity, tabs, sendToPhone = { device, address ->
                deliveries.add(Triple(device, address, SystemClock.uptimeMillis()))
                CompletableFuture.completedFuture(true)
            })
        }
        try {
            onMain { check(handoff.show(listOf(cancelled))) }
            clickBrowserControl(activity.getString(BrowserR.string.browser_send_tab))
            clickBrowserControl(activity.getString(BrowserR.string.browser_snackbar_undo))
            onMain { check(handoff.show(listOf(destination)) && deliveries.isEmpty()) }
            val beforeSend = SystemClock.uptimeMillis()
            clickBrowserControl(activity.getString(BrowserR.string.browser_send_tab))

            await("The selected device did not receive the original tab") { onMain { deliveries.isNotEmpty() } }
            onMain {
                val (device, address, deliveredAt) = deliveries.single()
                check(device == destination.id && address == "http://127.0.0.1:8765/b9-media.html")
                check(deliveredAt - beforeSend >= 5_000) { "The existing sender ran before the Undo deadline" }
            }
        } finally {
            onMain(handoff::close)
        }
    }

    private fun browser(activity: B40BrowserFixtureActivity): ManualTabView {
        val root = activity.findViewById<FrameLayout>(android.R.id.content).getChildAt(0)
        return if (root is CompanionBrowser) root.browser else root as ManualTabView
    }

    private fun withBrowserFixture(run: (B40BrowserFixtureActivity) -> Unit) {
        val runner = instrumentation
        val activity = runner.startActivitySync(
            Intent(runner.targetContext, B40BrowserFixtureActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as B40BrowserFixtureActivity
        try {
            await("The fixture browser did not load its media page") {
                onMain {
                    val browser = browser(activity)
                    // The restored tab can supply its title before Gecko commits the first history entry.
                    activity.hasWindowFocus() && activity.title.toString() == "Fixture browser media" &&
                        browser.selectedPersonalTab()?.address == "http://127.0.0.1:8765/b9-media.html" &&
                        activity.findViewById<View>(BrowserR.id.browser_load_progress).visibility != View.VISIBLE
                }
            }
            run(activity)
        } finally {
            // Android keeps a finished task in its list until a similar one replaces it, and never replaces a pinned one.
            runner.runOnMainSync { activity.finishAndRemoveTask() }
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

    private fun clickBrowserControl(label: String, inPageMenu: Boolean = false,
                                   fullscreen: B40MediaSurfaceFixture.FullscreenCheck? = null) {
        val runner = instrumentation
        val packageName = runner.targetContext.packageName
        await("Could not click the browser control '$label'") {
            if (inPageMenu && B30MenuFixture.exposePageMenuItem(runner, label) == null) return@await false
            if (fullscreen != null && Build.VERSION.SDK_INT >= 34) runner.uiAutomation.clearCache()
            val root = runner.uiAutomation.rootInActiveWindow ?: return@await false
            if (root.packageName?.toString() != packageName) return@await false
            val pageBounds = fullscreen?.let { check ->
                onMain { check.visiblePageBounds(root.windowId) } ?: return@await false
            }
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
                    if (control != null && pageBounds != null && control.isEnabled) {
                        val target = Rect().also(node::getBoundsInScreen)
                        if (node.isVisibleToUser && target.intersect(pageBounds)) {
                            val down = SystemClock.uptimeMillis()
                            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                                    target.exactCenterX(), target.exactCenterY(), 0)
                                try {
                                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                                    runner.sendPointerSync(event)
                                } finally {
                                    event.recycle()
                                }
                            }
                            return@await true
                        }
                    } else if (fullscreen == null && control?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) {
                        return@await true
                    }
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
