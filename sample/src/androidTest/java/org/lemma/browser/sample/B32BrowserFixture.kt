// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.inputmethod.EditorInfo
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.TextView
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.R
import org.lemma.browser.shell.settings.AddressBarPosition
import org.lemma.browser.shell.settings.BrowserOrigin
import org.lemma.browser.shell.settings.BrowserPreferences
import org.lemma.browser.shell.settings.BrowserSettingsView
import org.lemma.browser.shell.settings.SitePermission
import org.mozilla.geckoview.ExperimentalGeckoViewApi
import org.mozilla.geckoview.GeckoPreferenceController
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoView
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

internal class B32BrowserFixture(private val activity: MainActivity, private val instrumentation: Instrumentation) {
    private val automation get() = instrumentation.uiAutomation

    @ExperimentalGeckoViewApi
    fun verifyCamera() = B32SiteFixture().use { fixture ->
        val origin = checkNotNull(BrowserOrigin.parse(fixture.origin))
        val preferences = BrowserPreferences.from(activity)
        val cameraExceptions = BrowserPreferences.permissionExceptions(SitePermission.CAMERA)
        // Gecko still calls the site's permission delegate with synthetic devices, without OS camera access.
        geckoResult { GeckoPreferenceController.setGeckoPref(FAKE_CAMERA, true, GeckoPreferenceController.PREF_BRANCH_USER) }
        try {
            navigate("${fixture.origin}/b32/camera?ask", "B32 camera fixture")
            click("Site information")
            assertControl("Camera", "Ask", checkable = true)
            dismissDialog()

            click("Request fixture camera")
            requireNode("Site permission")
            click("Allow")
            awaitTitle("B32 camera granted")

            click("Site information")
            click("Camera")
            click("Off")
            assertControl("Camera", "Off", checkable = true)
            dismissDialog()
            navigate("${fixture.origin}/b32/camera?off", "B32 camera fixture")

            click("Site information")
            assertControl("Camera", "Off", checkable = true)
            dismissDialog()
            click("Request fixture camera")
            awaitTitle("B32 camera NotAllowedError")
        } finally {
            onMain { preferences.update(cameraExceptions) { it.remove(origin) } }
            geckoResult { GeckoPreferenceController.clearGeckoUserPref(FAKE_CAMERA) }
        }
    }

    fun verifyClearData() = B32SiteFixture().use { fixture ->
        navigate("${fixture.otherOrigin}/b32/seed", "B32 cookie seeded")
        navigate("${fixture.otherOrigin}/b32/read?other-before", "B32 cookie other-before present")
        navigate("${fixture.origin}/b32/seed", "B32 cookie seeded")
        navigate("${fixture.origin}/b32/read?before", "B32 cookie before present")

        click("Site information")
        requireCookieCount("1 cookie")
        click("Clear data for this site", scroll = true)
        click("Cancel")
        dismissDialog()
        navigate("${fixture.origin}/b32/read?cancelled", "B32 cookie cancelled present")

        click("Site information")
        click("Clear data for this site", scroll = true)
        click("Clear data")
        requireNode("Site data cleared", scroll = true)
        requireCookieCount("0 cookies")
        dismissDialog()
        navigate("${fixture.origin}/b32/read?after", "B32 cookie after absent")
        navigate("${fixture.otherOrigin}/b32/read?other-after", "B32 cookie other-after present")
    }

    fun verifyAddressBar() {
        val preferences = BrowserPreferences.from(activity)
        val previous = preferences[BrowserPreferences.AddressBar]
        onMain { preferences.set(BrowserPreferences.AddressBar, AddressBarPosition.BOTTOM) }
        try {
            assertPillPosition(AddressBarPosition.BOTTOM)
            openSettings()
            assertControl("Address bar", "Bottom")
            click("Address bar")
            click("Top")
            assertControl("Address bar", "Top")
            assertEquals(AddressBarPosition.TOP, preferences[BrowserPreferences.AddressBar])
            click("Back")
            assertPillPosition(AddressBarPosition.TOP)
        } finally {
            onMain { preferences.set(BrowserPreferences.AddressBar, previous) }
        }
    }

    fun verifyDownloadPicker() {
        val preferences = BrowserPreferences.from(activity)
        val key = BrowserPreferences.AskWhereToSave
        val previous = preferences[key]
        val opened = AtomicReference<Intent>()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_CREATE_DOCUMENT) return null
                opened.set(intent)
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        instrumentation.addMonitor(monitor)
        onMain { preferences.set(key, false) }
        try {
            openSettings()
            click("Ask where to save", scroll = true)
            assertControl("Ask where to save", "On", checkable = true)
            click("Back")
            navigate(CATALOGUE + "b9-links.html", "Fixture downloads and app links")
            await("Browser window did not resume before the download", 8_000) { onMain(activity::hasWindowFocus) }
            click("Download fixture text")
            requireNode("Download file?")
            assertEquals(null, opened.get())
            click("Save")
            await("Ask where to save did not launch Android Create document", 8_000) { opened.get() != null }
            val intent = opened.get()
            assertEquals("application/octet-stream", intent.type)
            assertTrue(intent.getStringExtra(Intent.EXTRA_TITLE).orEmpty().startsWith("lemma-fixture"))
        } finally {
            instrumentation.removeMonitor(monitor)
            onMain { preferences.set(key, previous) }
        }
    }

    fun verifyLargeText() {
        assertEquals(2f, activity.resources.configuration.fontScale)
        openSettings()
        assertControl("Address bar", when (BrowserPreferences.from(activity)[BrowserPreferences.AddressBar]) {
            AddressBarPosition.TOP -> "Top"
            AddressBarPosition.BOTTOM -> "Bottom"
        }, scroll = true)
        onMain {
            val settings = checkNotNull(activeWindow().descendants().filterIsInstance<BrowserSettingsView>().firstOrNull())
            assertLabelsFit(settings)
        }
        click("Back")

        click("Site information")
        assertControl("Camera", "Ask", checkable = true, scroll = true)
        assertControl("Clear data for this site", scroll = true)
        onMain { assertLabelsFit(activeWindow()) }
        dismissDialog()
    }

    private fun activeWindow(): View = if (Build.VERSION.SDK_INT >= 29) {
        WindowInspector.getGlobalWindowViews().last { it.hasWindowFocus() }
    } else {
        activity.window.decorView
    }

    private fun assertLabelsFit(root: View) {
        val labels = root.descendants().filterIsInstance<TextView>()
            .filter { it.isShown && it !is EditText && it.text.isNotBlank() }.toList()
        assertTrue("The scaled screen did not render its labels", labels.size > 10)
        labels.forEach(::assertTextFits)
    }

    private fun assertTextFits(view: TextView) {
        val layout = checkNotNull(view.layout) { "Missing layout for ${view.text}" }
        val lastLine = layout.lineCount - 1
        assertTrue("Text is clipped at 200% font size: ${view.text}", lastLine >= 0 &&
            layout.getLineEnd(lastLine) == layout.text.length &&
            layout.height <= view.height - view.compoundPaddingTop - view.compoundPaddingBottom &&
            (0..lastLine).all { layout.getEllipsisCount(it) == 0 })
    }

    private fun assertPillPosition(position: AddressBarPosition) {
        await("The address pill did not move to $position", 8_000) {
            onMain {
                val pill = checkNotNull(activity.findViewById<View>(R.id.browser_address_pill))
                val page = activity.window.decorView.descendants().filterIsInstance<GeckoView>().firstOrNull()
                    ?: return@onMain false
                val pillBounds = Rect()
                val pageBounds = Rect()
                pill.getGlobalVisibleRect(pillBounds) && page.getGlobalVisibleRect(pageBounds) &&
                    when (position) {
                        AddressBarPosition.TOP -> pillBounds.bottom <= pageBounds.top
                        AddressBarPosition.BOTTOM -> pageBounds.bottom <= pillBounds.top
                    }
            }
        }
    }

    private fun openSettings() {
        click("Menu")
        click("Browser settings", scroll = true)
        requireNode("Browser")
    }

    private fun navigate(url: String, title: String) {
        onMain {
            val address = activity.findViewById<EditText>(R.id.browser_address)
            address.setText(url)
            address.onEditorAction(EditorInfo.IME_ACTION_GO)
        }
        awaitTitle(title)
    }

    private fun awaitTitle(title: String) {
        var actual = ""
        try {
            await("Gecko did not report $title", 30_000) {
                actual = onMain { activity.title.toString() }
                actual == title
            }
        } catch (_: AssertionError) {
            assertEquals(title, actual)
        }
    }

    private fun dismissDialog() {
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        await("The browser did not resume after closing its dialog", 8_000) { onMain(activity::hasWindowFocus) }
    }

    private fun assertControl(label: String, state: String? = null, checkable: Boolean = false, scroll: Boolean = false) {
        val minimum = (48f * activity.resources.displayMetrics.density).roundToInt()
        val node = requireNode(label, scroll = scroll) {
            val bounds = Rect().also(it::getBoundsInScreen)
            bounds.height() >= minimum && bounds.width() >= minimum && it.isClickable &&
                (!checkable || it.isCheckable) && (state == null || it.announcesState(state))
        }
        assertTrue("$label has no accessibility click action", AccessibilityAction.ACTION_CLICK in node.actionList)
    }

    private fun AccessibilityNodeInfo.announcesState(state: String): Boolean = if (Build.VERSION.SDK_INT >= 30) {
        stateDescription?.toString() == state
    } else {
        contentDescription?.endsWith(state) == true
    }

    private fun click(label: String, scroll: Boolean = false) {
        requireNode(label, scroll) { it.performAction(AccessibilityNodeInfo.ACTION_CLICK) ||
            (it.parent?.isClickable == true && it.parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) }
        instrumentation.waitForIdleSync()
    }

    private fun requireCookieCount(count: String) {
        requireNode(count, scroll = true, matchesLabel = { it?.substringAfterLast(" · ") == count })
    }

    private fun requireNode(
        label: String,
        scroll: Boolean = false,
        matchesLabel: (String?) -> Boolean = { it.equals(label, ignoreCase = true) },
        accept: (AccessibilityNodeInfo) -> Boolean = { true },
    ): AccessibilityNodeInfo {
        var found: AccessibilityNodeInfo? = null
        var scrollAction = AccessibilityAction.ACTION_SCROLL_FORWARD
        await("No accessible control matching $label", 8_000) {
            val root = automation.rootInActiveWindow
            val nodes = root?.takeIf { it.packageName?.toString() == activity.packageName }?.visibleNodes().orEmpty()
            found = nodes.firstOrNull {
                (matchesLabel(it.text?.toString()) || matchesLabel(it.contentDescription?.toString())) && accept(it)
            }
            if (found == null && scroll) {
                val scroller = nodes.firstOrNull { scrollAction in it.actionList }
                if (scroller?.performAction(scrollAction.id) != true) {
                    scrollAction = if (scrollAction == AccessibilityAction.ACTION_SCROLL_FORWARD) {
                        AccessibilityAction.ACTION_SCROLL_BACKWARD
                    } else AccessibilityAction.ACTION_SCROLL_FORWARD
                }
            }
            found != null
        }
        return checkNotNull(found)
    }

    private fun AccessibilityNodeInfo.visibleNodes(): List<AccessibilityNodeInfo> = buildList {
        val pending = ArrayDeque<AccessibilityNodeInfo>()
        pending.add(this@visibleNodes)
        repeat(256) {
            val node = pending.removeFirstOrNull() ?: return@buildList
            if (node.isVisibleToUser) add(node)
            for (i in 0 until node.childCount) node.getChild(i)?.let(pending::addLast)
        }
    }

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) {
            for (i in 0 until childCount) yieldAll(getChildAt(i).descendants())
        }
    }

    private fun geckoResult(call: () -> GeckoResult<Void>) {
        val completion = CompletableFuture<Void>()
        onMain { call().accept({ completion.complete(null) }, { completion.completeExceptionally(checkNotNull(it)) }) }
        completion.get(10, TimeUnit.SECONDS)
    }

    private fun <T> onMain(action: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        return checkNotNull(result).getOrThrow()
    }

    companion object {
        private const val FAKE_CAMERA = "media.navigator.streams.fake"

        @JvmStatic
        fun useLargeText(instrumentation: Instrumentation): AutoCloseable {
            fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(
                instrumentation.uiAutomation.executeShellCommand(command),
            ).bufferedReader().use { it.readText().trim() }
            fun setScale(scale: Float?) {
                val command = if (scale == null) "settings delete system font_scale" else "settings put system font_scale $scale"
                shell(command)
                await("Android did not apply font scale ${scale ?: 1f}", 8_000) {
                    instrumentation.targetContext.resources.configuration.fontScale == (scale ?: 1f)
                }
            }
            val previous = shell("settings get system font_scale").let { if (it == "null") null else it.toFloat() }
            try {
                setScale(2f)
            } catch (failure: Throwable) {
                runCatching { setScale(previous) }.exceptionOrNull()?.let(failure::addSuppressed)
                throw failure
            }
            return AutoCloseable { setScale(previous) }
        }

        private fun await(message: String, timeoutMs: Long, condition: () -> Boolean) {
            val deadline = SystemClock.elapsedRealtime() + timeoutMs
            do {
                if (condition()) return
                SystemClock.sleep(100)
            } while (SystemClock.elapsedRealtime() < deadline)
            throw AssertionError(message)
        }
    }
}
