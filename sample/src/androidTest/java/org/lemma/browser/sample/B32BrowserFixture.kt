// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.app.Instrumentation
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Rect
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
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
import org.lemma.browser.shell.settings.PermissionState
import org.lemma.browser.shell.settings.PdfViewer
import org.mozilla.geckoview.ExperimentalGeckoViewApi
import org.mozilla.geckoview.GeckoPreferenceController
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.LemmaSessionRuntime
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
        B32SiteFixture().use { anotherPort ->
        // clearDataFromHost also removes quota data in another origin on the same host.
        navigate("${anotherPort.origin}/b32/storage/seed", "B32 storage seeded")
        navigate("${fixture.origin}/b32/storage/seed", "B32 storage seeded")
        navigate("${fixture.otherOrigin}/b32/storage/seed", "B32 storage seeded")
        navigate("${fixture.otherOrigin}/b32/seed", "B32 cookie seeded")
        navigate("${fixture.otherOrigin}/b32/read?other-before", "B32 cookie other-before present")
        navigate("${fixture.origin}/b32/seed", "B32 cookie seeded")
        navigate("${fixture.origin}/b32/read?before", "B32 cookie before present")

        click("Site information")
        requireCookieCount("1 cookie")
        click("Clear data for this site", scroll = true)
        requireNode(activity.getString(R.string.b32_siteinfo_clear_message, "localhost"))
        click("Cancel")
        dismissDialog()
        navigate("${anotherPort.origin}/b32/storage/read?cancelled", "B32 storage cancelled present")
        navigate("${fixture.origin}/b32/storage/read?cancelled", "B32 storage cancelled present")
        navigate("${fixture.origin}/b32/read?cancelled", "B32 cookie cancelled present")

        click("Site information")
        click("Clear data for this site", scroll = true)
        requireNode(activity.getString(R.string.b32_siteinfo_clear_message, "localhost"))
        click("Clear data")
        requireNode("Site data cleared", scroll = true)
        requireCookieCount("0 cookies")
        dismissDialog()
        navigate("${fixture.origin}/b32/read?after", "B32 cookie after absent")
        navigate("${fixture.origin}/b32/storage/read?after", "B32 storage after absent")
        navigate("${anotherPort.origin}/b32/storage/read?after", "B32 storage after absent")
        navigate("${fixture.otherOrigin}/b32/read?other-after", "B32 cookie other-after present")
        navigate("${fixture.otherOrigin}/b32/storage/read?other-after", "B32 storage other-after present")
        }
    }

    fun verifyClipboard() = B32SiteFixture().use { fixture ->
        val origin = checkNotNull(BrowserOrigin.parse(fixture.origin))
        val preferences = BrowserPreferences.from(activity)
        val key = BrowserPreferences.permissionExceptions(SitePermission.CLIPBOARD)
        val previous = preferences[key]
        val previousFlags = automation.serviceInfo.flags
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        try {
            for (state in listOf("Ask", "On")) {
                navigate("${fixture.origin}/b32/clipboard?${state.lowercase()}", "B32 clipboard fixture")
                click("Site information")
                click("Clipboard", scroll = true)
                click(state)
                dismissDialog()
                onMain { activity.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("B32 fixture", "B32 synthetic clipboard")) }
                click("Read fixture clipboard")
                // The pinned engine omits the request URI, so even On needs native owner Paste.
                click("Paste", allWindows = true)
                awaitTitle("B32 clipboard read")
            }
            navigate("${fixture.origin}/b32/clipboard-frame", "B32 clipboard frame fixture")
            click("Read fixture clipboard")
            click("Paste", allWindows = true)
            awaitTitle("B32 clipboard read")
            navigate("${fixture.origin}/b32/clipboard?navigation", "B32 clipboard fixture")
            click("Read fixture clipboard")
            requireNode("Paste", allWindows = true)
            navigate("${fixture.origin}/b32/camera?after-clipboard", "B32 camera fixture")
            assertTrue("A stale clipboard action survived navigation", appNodes(allWindows = true)
                .none { it.text?.toString().equals("Paste", ignoreCase = true) })
            navigate("${fixture.origin}/b32/clipboard?off", "B32 clipboard fixture")
            click("Site information")
            click("Clipboard", scroll = true)
            click("Off")
            dismissDialog()
            click("Read fixture clipboard")
            awaitTitle("B32 clipboard NotAllowedError")
        } finally {
            automation.serviceInfo = automation.serviceInfo.apply { flags = previousFlags }
            onMain {
                preferences.set(key, previous)
                activity.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("B32 fixture cleared", ""))
            }
        }
    }

    fun verifyResetPermissions() = B32SiteFixture().use { fixture ->
        val preferences = BrowserPreferences.from(activity)
        val origin = checkNotNull(BrowserOrigin.parse(fixture.origin))
        val javascript = BrowserPreferences.permissionExceptions(SitePermission.JAVASCRIPT)
        val storage = BrowserPreferences.permissionExceptions(SitePermission.STORAGE)
        val oldJavascript = preferences[javascript]
        val oldStorage = preferences[storage]
        try {
            onMain {
                preferences.update(javascript) { it.set(origin, PermissionState.OFF) }
                preferences.update(storage) { it.set(origin, PermissionState.OFF) }
            }
            navigate("${fixture.origin}/b32/script?disabled", "B32 script fixture")
            click("Site information")
            click("Reset permissions", scroll = true)
            requireNode("Permissions reset", scroll = true)
            assertEquals(null, preferences[javascript].entries[origin])
            assertEquals(null, preferences[storage].entries[origin])
            dismissDialog()
            navigate("${fixture.origin}/b32/script?reset", "B32 script ran")
        } finally {
            onMain { preferences.set(javascript, oldJavascript); preferences.set(storage, oldStorage) }
        }
    }

    fun verifyReadingLanguages() = B32SiteFixture().use { fixture ->
        val preferences = BrowserPreferences.from(activity)
        val key = BrowserPreferences.ReadingLanguages
        val previous = preferences[key]
        try {
            onMain { preferences.set(key, emptySet()) }
            openSettings()
            searchSettings("Languages you read")
            fun addHindi() {
                click("Languages you read")
                click("Add")
                requireNode("Save")
                await("The reading-language editor did not take focus", 8_000) {
                    onMain { activeWindow().descendants().filterIsInstance<EditText>().count() == 1 }
                }
                onMain { activeWindow().descendants().filterIsInstance<EditText>().single().setText("hi-IN") }
                click("Save")
                assertEquals(setOf("hi-IN"), preferences[key])
            }
            addHindi()
            click("Undo")
            assertTrue(preferences[key].isEmpty())
            addHindi()
            click("Back")
            navigate("${fixture.origin}/b32/languages", "B32 language fixture")
            assertTrue("The selected reading language did not reach Gecko HTTP requests: ${fixture.lastAcceptLanguage}",
                fixture.lastAcceptLanguage.lowercase().startsWith("hi"))
            openSettings()
            searchSettings("Languages you read")
            requireNode("Languages you read")
            assertEquals(setOf("hi-IN"), BrowserPreferences.from(activity)[key])
            click("Back")
        } finally {
            onMain { preferences.set(key, previous) }
        }
    }

    fun verifyCaptions() = B32SiteFixture().use { fixture ->
        val preferences = BrowserPreferences.from(activity)
        val key = BrowserPreferences.ShowCaptions
        val previous = preferences[key]
        try {
            onMain { preferences.set(key, false) }
            await("The caption extension did not initialize", 10_000) {
                val installed = CompletableFuture<Boolean>()
                onMain {
                    val session = checkNotNull(activity.window.decorView.descendants()
                        .filterIsInstance<GeckoView>().first().session)
                    checkNotNull(LemmaSessionRuntime.forSession(session)).webExtensionController.list()
                        .accept({ extensions -> installed.complete(extensions.orEmpty().any { it.id == "captions@lemma.invalid" }) },
                            { installed.completeExceptionally(checkNotNull(it)) })
                }
                installed.get(10, TimeUnit.SECONDS)
            }
            navigate("${fixture.origin}/b32/captions", "B32 caption fixture")
            click("Start caption fixture video")
            awaitTitle("B32 captions off")
            openSettings()
            searchSettings("captions")
            click("Show captions where available")
            assertControl("Show captions where available", "On", checkable = true)
            click("Back")
            awaitTitle("B32 captions showing")
            openSettings()
            searchSettings("captions")
            assertControl("Show captions where available", "On", checkable = true)
            click("Show captions where available")
            assertControl("Show captions where available", "Off", checkable = true)
            click("Back")
            awaitTitle("B32 captions off")
        } finally {
            onMain { preferences.set(key, previous) }
        }
    }

    fun verifyAndroidPdfViewer() = B32SiteFixture().use { fixture ->
        val preferences = BrowserPreferences.from(activity)
        val previousViewer = preferences[BrowserPreferences.OpenPdfsIn]
        val previousAsk = preferences[BrowserPreferences.AskWhereToSave]
        val previousLocation = preferences[BrowserPreferences.DownloadLocation]
        val opened = AtomicReference<Intent>()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_VIEW || intent.type != "application/pdf") return null
                opened.set(intent)
                return Instrumentation.ActivityResult(Activity.RESULT_OK, null)
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            onMain {
                // Reader is not registered in this host, so its saved default uses the Android fallback.
                preferences.set(BrowserPreferences.OpenPdfsIn, PdfViewer.LEMMA_READER)
                preferences.set(BrowserPreferences.AskWhereToSave, false)
                preferences.set(BrowserPreferences.DownloadLocation, BrowserPreferences.DownloadLocation.default)
            }
            openSettings()
            searchSettings("Open PDFs in")
            requireNode("Open PDFs in") { it.announcesState("Android viewer") }
            click("Back")
            await("The browser did not resume after PDF settings", 8_000) { onMain(activity::hasWindowFocus) }
            onMain {
                val address = activity.findViewById<EditText>(R.id.browser_address)
                address.setText("${fixture.origin}/b32/fixture.pdf")
                address.onEditorAction(EditorInfo.IME_ACTION_GO)
            }
            requireNode("Open PDF?")
            assertEquals(null, opened.get())
            click("Save and open")
            await("The Android PDF viewer did not receive a saved document", 15_000) { opened.get() != null }
            val intent = checkNotNull(opened.get())
            assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            val uri = checkNotNull(intent.data)
            assertEquals("content", uri.scheme)
            val prefix = activity.contentResolver.openInputStream(uri)!!.use { it.readNBytes(5).toString(Charsets.US_ASCII) }
            assertEquals("%PDF-", prefix)
        } finally {
            instrumentation.removeMonitor(monitor)
            opened.get()?.data?.let { activity.contentResolver.delete(it, null, null) }
            onMain {
                preferences.set(BrowserPreferences.OpenPdfsIn, previousViewer)
                preferences.set(BrowserPreferences.AskWhereToSave, previousAsk)
                preferences.set(BrowserPreferences.DownloadLocation, previousLocation)
            }
        }
    }

    fun verifyHttpsExceptions() = B32SiteFixture().use { first ->
        B32SiteFixture().use { second ->
            val a = checkNotNull(BrowserOrigin.parse(first.origin))
            val b = checkNotNull(BrowserOrigin.parse(second.origin))
            val preferences = BrowserPreferences.from(activity)
            val key = BrowserPreferences.HttpsOnlyExceptions
            val previous = preferences[key]
            fun engineOrigins(): Set<BrowserOrigin> {
                val completion = CompletableFuture<Set<BrowserOrigin>>()
                onMain {
                    val session = checkNotNull(activity.window.decorView.descendants()
                        .filterIsInstance<GeckoView>().first().session)
                    LemmaSessionRuntime.getHttpsOnlyExceptions(session).accept({ urls ->
                        completion.complete(urls.orEmpty().mapNotNull(BrowserOrigin::parse).toSet())
                    }, { completion.completeExceptionally(checkNotNull(it)) })
                }
                return completion.get(10, TimeUnit.SECONDS)
            }
            try {
                onMain { preferences.update(key) { it.add(a) } }
                await("First HTTP exception did not reach Gecko", 8_000) { a in engineOrigins() }
                onMain { preferences.update(key) { it.add(b) } }
                await("Second HTTP exception failed after Gecko serialized the first", 8_000) {
                    engineOrigins().containsAll(listOf(a, b))
                }
                val change = onMain { checkNotNull(preferences.update(key) { it.remove(a) }) }
                await("Removing an HTTP exception did not reach Gecko", 8_000) { engineOrigins().let { a !in it && b in it } }
                assertTrue(onMain { change.undo() })
                await("Undo did not restore the HTTP exception", 8_000) { engineOrigins().containsAll(listOf(a, b)) }
                navigate("${first.origin}/b32/read?exception", "B32 cookie exception absent")
                navigate("${second.origin}/b32/read?exception", "B32 cookie exception absent")
            } finally {
                onMain { preferences.set(key, previous) }
            }
        }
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
            searchSettings("Ask where to save")
            click("Ask where to save")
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

    private fun searchSettings(query: String) {
        onMain { activeWindow().descendants().filterIsInstance<BrowserSettingsView>().single().searchFor(query) }
        instrumentation.waitForIdleSync()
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
        // Await the sheet after a child chooser/confirmation closes; Back can race that window.
        click(activity.getString(R.string.b32_siteinfo_close), scroll = true)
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

    private fun click(label: String, scroll: Boolean = false, allWindows: Boolean = false) {
        requireNode(label, scroll, allWindows = allWindows) { labelled ->
            // Android's popup-menu title sits three layouts below its clickable ListMenuItemView.
            var candidate: AccessibilityNodeInfo? = labelled
            var activated = false
            repeat(4) {
                val node = candidate ?: return@repeat
                if (node.windowId != labelled.windowId || node.packageName != labelled.packageName) {
                    candidate = null
                    return@repeat
                }
                if (!activated && (node.isClickable || AccessibilityAction.ACTION_CLICK in node.actionList)) {
                    activated = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }
                candidate = if (activated) null else node.parent
            }
            activated
        }
        instrumentation.waitForIdleSync()
    }

    private fun requireCookieCount(count: String) {
        requireNode(count, scroll = true, matchesLabel = { it?.substringAfterLast(" · ") == count })
    }

    private fun requireNode(
        label: String,
        scroll: Boolean = false,
        allWindows: Boolean = false,
        matchesLabel: (String?) -> Boolean = { it.equals(label, ignoreCase = true) },
        accept: (AccessibilityNodeInfo) -> Boolean = { true },
    ): AccessibilityNodeInfo {
        var found: AccessibilityNodeInfo? = null
        var scrollAction = AccessibilityAction.ACTION_SCROLL_FORWARD
        await("No accessible control matching $label", 8_000) {
            val nodes = appNodes(allWindows)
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

    private fun appNodes(allWindows: Boolean): List<AccessibilityNodeInfo> {
        // Native Paste is a floating action-mode window; it need not become the active window.
        val roots = if (allWindows) automation.windows.mapNotNull { it.root }
            else listOfNotNull(automation.rootInActiveWindow)
        return roots.filter { it.packageName?.toString() == activity.packageName }.flatMap { it.visibleNodes() }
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
