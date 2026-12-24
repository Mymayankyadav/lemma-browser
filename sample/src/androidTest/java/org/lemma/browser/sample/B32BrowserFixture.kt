// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.app.Dialog
import android.app.Instrumentation
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.inputmethod.EditorInfo
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.TextView
import androidx.room.Room
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertTrue
import org.json.JSONObject
import org.lemma.browser.shell.R
import org.lemma.browser.shell.history.HistoryDatabase
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.history.SiteRequest
import org.lemma.browser.shell.siteinfo.B32PermissionFixture
import org.lemma.browser.shell.settings.AddressBarPosition
import org.lemma.browser.shell.settings.AutoplayMode
import org.lemma.browser.shell.settings.SecureDnsMode
import org.lemma.browser.shell.settings.BrowserOrigin
import org.lemma.browser.shell.settings.BrowserPreferences
import org.lemma.browser.shell.settings.BrowserSettingsView
import org.lemma.browser.shell.settings.Homepage
import org.lemma.browser.shell.settings.SitePermission
import org.lemma.browser.shell.settings.PermissionState
import org.lemma.browser.shell.settings.PdfViewer
import org.lemma.browser.shell.settings.SafeBrowsingMode
import org.lemma.browser.shell.settings.SafeBrowsingStatus
import org.lemma.browser.shell.settings.readSafeBrowsingStatus
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.ExperimentalGeckoViewApi
import org.mozilla.geckoview.GeckoPreferenceController
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession.PermissionDelegate
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.LemmaSessionRuntime
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

internal class B32BrowserFixture(private val activity: MainActivity, private val instrumentation: Instrumentation) {
    private val automation get() = instrumentation.uiAutomation

    fun verifyKeptOut() = B32SiteFixture().use { fixture ->
        val session = onMain {
            checkNotNull(activity.window.decorView.descendants().filterIsInstance<GeckoView>().single().session)
        }
        val key = BrowserPreferences.TrackingExceptions
        val preferences = BrowserPreferences.from(activity)
        val before = preferences[key]
        val site = checkNotNull(BrowserOrigin.parse(fixture.origin.replaceFirst("http:", "https:")))
        val other = checkNotNull(BrowserOrigin.parse("https://another.invalid"))
        val prepared = before.remove(site).add(other)
        try {
            onMain {
                preferences.set(key, prepared)
                session.loadUri("${fixture.origin}/b32/languages")
            }
            awaitTitle("B32 language fixture")
            onMain {
                val delegate = checkNotNull(session.contentBlockingDelegate)
                repeat(3) { index ->
                    val event = ContentBlocking.BlockEvent("https://metrics.invalid/$index",
                        ContentBlocking.AntiTracking.ANALYTIC, 0, 0, true)
                    delegate.onContentBlocked(session, event)
                }
            }
            // Gecko can report the title while the loading bar still has no site chip.
            await("The loaded page did not show the site chip", 8_000) {
                onMain {
                    val chip = activity.findViewById<View>(R.id.browser_site_chip) ?: return@onMain false
                    if (!chip.isShown || !chip.isEnabled) return@onMain false
                    check(chip.performClick())
                    true
                }
            }
            click("3 things kept out", scroll = true)
            requireNode("Three things stayed outside")
            requireNode("Trackers")
            click("Let everything in, only here", scroll = true)
            await("Only the selected site must be added", 8_000) {
                onMain { preferences[key].origins == prepared.add(site).origins }
            }
        } finally {
            onMain { preferences.set(key, before) }
        }
    }

    fun verifyDeferredPermissionActivity() {
        val database = Room.inMemoryDatabaseBuilder(activity, HistoryDatabase::class.java).build()
        try {
            val site = checkNotNull(BrowserOrigin.parse("https://camera.invalid"))
            database.history().writeRequest(SiteRequest(site.value, SitePermission.CAMERA.name,
                System.currentTimeMillis(), PermissionState.OFF.name, null, 0))
            val history = HistoryStore.fromDatabase(database)
            val body = onMain { B32PermissionFixture.detachedCamera(activity, history) }.get(8, TimeUnit.SECONDS)
            val dialog = onMain {
                check(!body.isAttachedToWindow)
                Dialog(activity).apply {
                    setContentView(body)
                    show()
                }
            }
            try {
                requireNode(activity.getString(R.string.line_site_lately))
                requireNode(activity.getString(R.string.line_site_and_permission, site.host,
                    activity.getString(R.string.b32_siteinfo_camera)))
            } finally {
                onMain { dialog.dismiss() }
            }
        } finally {
            database.close()
        }
    }

    @ExperimentalGeckoViewApi
    fun verifyTakeBack() = B32SiteFixture().use { fixture ->
        val site = checkNotNull(BrowserOrigin.parse(fixture.origin))
        val denied = checkNotNull(BrowserOrigin.parse("https://another.invalid"))
        val preferences = BrowserPreferences.from(activity)
        val key = BrowserPreferences.permissionExceptions(SitePermission.CAMERA)
        val defaults = SitePermission.entries.map { BrowserPreferences.permissionDefault(it) }.associateWith { preferences[it] }
        val exceptions = SitePermission.entries.map { BrowserPreferences.permissionExceptions(it) }.associateWith { preferences[it] }
        val autoplay = preferences[BrowserPreferences.Autoplay]
        try {
            geckoResult { GeckoPreferenceController.setGeckoPref(FAKE_MEDIA_DEVICES, true, GeckoPreferenceController.PREF_BRANCH_USER) }
            geckoResult { GeckoPreferenceController.setGeckoPref(FAKE_MEDIA_PERMISSION, true, GeckoPreferenceController.PREF_BRANCH_USER) }
            onMain {
                preferences.update(key) { it.set(site, PermissionState.ASK).set(denied, PermissionState.OFF) }
                checkNotNull(activity.window.decorView.descendants().filterIsInstance<GeckoView>().single().session)
                    .loadUri("${fixture.origin}/b32/camera?reset")
            }
            awaitTitle("B32 camera fixture")
            click("Request fixture camera")
            requireNode(activity.getString(R.string.line_camera_question))
            click(activity.getString(R.string.line_permission_once))
            awaitTitle("B32 camera granted")
            assertEquals(PermissionState.ASK, preferences[key].entries[site])
            val loads = fixture.captureLoads
            onMain {
                preferences.update(key) { it.set(site, PermissionState.ON) }
                activity.tray.showBrowserSettings()
            }
            val camera = activity.getString(R.string.b32_settings_permission_camera)
            searchSettings(camera)
            click(camera, scroll = true)
            requireNode(activity.getString(R.string.line_site_lately), scroll = true)
            requireNode(activity.getString(R.string.line_site_and_permission, site.host,
                activity.getString(R.string.b32_siteinfo_camera)), scroll = true)
            click(activity.getString(R.string.line_site_revoke_all), scroll = true)
            awaitTitle("B32 camera stopped with note intact")
            assertEquals(loads, fixture.captureLoads)
            await("No camera grant may survive while refusal remains", 8_000) {
                onMain { preferences[key].entries[site] == null && preferences[key].entries[denied] == PermissionState.OFF }
            }
        } finally {
            onMain {
                defaults.forEach { (setting, value) -> preferences.set(setting, value) }
                exceptions.forEach { (setting, value) -> preferences.set(setting, value) }
                preferences.set(BrowserPreferences.Autoplay, autoplay)
            }
            try {
                geckoResult { GeckoPreferenceController.clearGeckoUserPref(FAKE_MEDIA_PERMISSION) }
            } finally {
                geckoResult { GeckoPreferenceController.clearGeckoUserPref(FAKE_MEDIA_DEVICES) }
            }
        }
    }

    @ExperimentalGeckoViewApi
    fun verifyPageCameraLifetime() = B32SiteFixture().use { fixture ->
        B32SiteFixture().use { away ->
            val preferences = BrowserPreferences.from(activity)
            val key = BrowserPreferences.permissionExceptions(SitePermission.CAMERA)
            val previous = preferences[key]
            val site = checkNotNull(BrowserOrigin.parse(fixture.origin))
            val session = onMain { checkNotNull(activity.window.decorView.descendants().filterIsInstance<GeckoView>().single().session) }
            fun open(suffix: String) {
                onMain { session.loadUri("${fixture.origin}/b32/camera?$suffix") }
                awaitTitle("B32 camera fixture")
                click("Request fixture camera")
            }
            try {
                geckoResult { GeckoPreferenceController.setGeckoPref(FAKE_MEDIA_DEVICES, true, GeckoPreferenceController.PREF_BRANCH_USER) }
                geckoResult { GeckoPreferenceController.setGeckoPref(FAKE_MEDIA_PERMISSION, true, GeckoPreferenceController.PREF_BRANCH_USER) }
                onMain { preferences.update(key) { it.set(site, PermissionState.ASK) } }
                open("first")
                click("Yes, only now")
                awaitTitle("B32 camera granted")
                open("second")
                requireNode("May it use your camera?")
                click("While this page is open")
                awaitTitle("B32 camera granted")
                open("same-site")
                awaitTitle("B32 camera granted")
                assertEquals(PermissionState.ASK, preferences[key].entries[site])
                onMain { session.loadUri("${away.origin}/b32/languages") }
                awaitTitle("B32 language fixture")
                open("returned")
                requireNode("May it use your camera?")
                click("No, and don’t ask again")
                awaitTitle("B32 camera NotAllowedError")
                assertEquals(PermissionState.OFF, preferences[key].entries[site])
                open("still-denied")
                awaitTitle("B32 camera NotAllowedError")
            } finally {
                onMain { preferences.set(key, previous) }
                try { geckoResult { GeckoPreferenceController.clearGeckoUserPref(FAKE_MEDIA_PERMISSION) } }
                finally { geckoResult { GeckoPreferenceController.clearGeckoUserPref(FAKE_MEDIA_DEVICES) } }
            }
        }
    }

    fun verifyPageMessages() = B32SiteFixture().use { fixture ->
        val session = onMain { checkNotNull(activity.window.decorView.descendants().filterIsInstance<GeckoView>().single().session) }
        repeat(2) { load ->
            onMain { session.loadUri("${fixture.origin}/b32/messages?document$load") }
            awaitTitle("B32 messages")
            click("Open messages")
            requireNode("First message", matchesLabel = { it?.contains("First message") == true })
            assertTrue("The first message cannot be muted",
                appNodes(allWindows = false).none { it.text?.toString() == "No more of these" })
            click("OK")
            requireNode("Second message", matchesLabel = { it?.contains("Second message") == true })
            click("No more of these")
            awaitTitle("B32 three messages finished")
            assertTrue("A third message escaped suppression",
                appNodes(allWindows = false).none { it.text?.contains("Third message") == true })
        }
    }

    fun verifyWebsiteNotices() = B32SiteFixture().use { fixture ->
        B32SiteFixture().use { away ->
            if (Build.VERSION.SDK_INT >= 33) {
                automation.grantRuntimePermission(activity.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
            }
            val manager = activity.getSystemService(android.app.NotificationManager::class.java)
            val session = onMain { checkNotNull(activity.window.decorView.descendants().filterIsInstance<GeckoView>().single().session) }
            val key = BrowserPreferences.permissionExceptions(SitePermission.NOTIFICATIONS)
            val previous = BrowserPreferences.from(activity)[key]
            val site = checkNotNull(BrowserOrigin.parse(fixture.origin))
            fun posted() = manager.activeNotifications.singleOrNull {
                it.tag?.startsWith("lemma-site-notice:") == true && it.notification.channelId == "lemma_browser_websites" &&
                    it.notification.extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString() == site.host
            }
            try {
                onMain {
                    BrowserPreferences.from(activity).update(key) { it.remove(site) }
                    session.loadUri("${fixture.origin}/b32/notices")
                }
                awaitTitle("B32 notices")
                click("Send fixture notice")
                requireNode("May it send notices while it’s open?")
                click("While this page is open")
                await("A website notice must identify the requesting site", 8000) { posted() != null }
                checkNotNull(posted()).notification.contentIntent.send()
                awaitTitle("B32 notice clicked")
                click("Send fixture notice")
                await("This open page still has its grant", 8000) { posted() != null }
                onMain { session.loadUri("${away.origin}/b32/languages") }
                awaitTitle("B32 language fixture")
                await("No notice may outlive its origin", 8000) { posted() == null }
                assertTrue(BrowserPreferences.from(activity)[key].entries[site] != PermissionState.ON)
            } finally {
                onMain { BrowserPreferences.from(activity).set(key, previous) }
            }
        }
    }

    fun verifySettingsPreserveSiteZoom(percent: Int) = onMain {
        val session = checkNotNull(activity.window.decorView.descendants().filterIsInstance<GeckoView>().single().session)
        val settings = checkNotNull(LemmaSessionRuntime.forSession(session)).settings
        val expected = percent / 100f * activity.resources.configuration.fontScale
        assertEquals("The selected site's zoom must be active", expected, settings.fontSizeFactor, 0.001f)

        val preferences = BrowserPreferences.from(activity)
        val key = BrowserPreferences.BackgroundPlay
        val previous = preferences[key]
        try {
            // Each open tab applies this change synchronously to its session.
            preferences.set(key, !previous)
            assertEquals("A session policy update changed the selected site's zoom",
                expected, settings.fontSizeFactor, 0.001f)
        } finally {
            preferences.set(key, previous)
        }
    }

    @ExperimentalGeckoViewApi
    fun verifyCamera() = verifyCapture(SitePermission.CAMERA, "camera", "Camera")

    @ExperimentalGeckoViewApi
    fun verifyMicrophone() = verifyCapture(SitePermission.MICROPHONE, "microphone", "Microphone")

    @ExperimentalGeckoViewApi
    private fun verifyCapture(permission: SitePermission, route: String, label: String) = B32SiteFixture().use { fixture ->
        val origin = checkNotNull(BrowserOrigin.parse(fixture.origin))
        val preferences = BrowserPreferences.from(activity)
        val exceptions = BrowserPreferences.permissionExceptions(permission)
        val previous = preferences[exceptions]
        try {
            geckoResult { GeckoPreferenceController.setGeckoPref(FAKE_MEDIA_DEVICES, true, GeckoPreferenceController.PREF_BRANCH_USER) }
            // Gecko only reports fake camera/microphone devices as active recording
            // when they participate in its normal permission flow.
            geckoResult { GeckoPreferenceController.setGeckoPref(FAKE_MEDIA_PERMISSION, true, GeckoPreferenceController.PREF_BRANCH_USER) }
            navigate("${fixture.origin}/b32/$route?ask", "B32 $route fixture")
            openSiteInformation()
            assertControl(label, "Ask", checkable = true)
            dismissDialog()
            click("Request fixture $route")
            requireNode("Site permission")
            click("Allow")
            awaitTitle("B32 $route granted")
            val loads = fixture.captureLoads
            clickPageMenu("Site information")
            click(label)
            click("Off")
            assertControl(label, "Off", checkable = true)
            awaitTitle("B32 $route stopped with note intact")
            dismissDialog()
            click("Request fixture $route")
            awaitTitle("B32 $route NotAllowedError")
            assertEquals("Disabling capture must not reload and lose page state", loads, fixture.captureLoads)
            navigate("${fixture.origin}/b32/$route?off", "B32 $route fixture")
            openSiteInformation()
            assertControl(label, "Off", checkable = true)
            dismissDialog()
            click("Request fixture $route")
            awaitTitle("B32 $route NotAllowedError")
            requireNode("B32 $route request 1 NotAllowedError")
            val loadedBeforeTransfer = fixture.captureLoads
            val full = onMain {
                activity.window.decorView.descendants().filterIsInstance<GeckoView>().single()
            }
            val session = onMain { checkNotNull(full.session) }
            B39TransferredTab(activity, instrumentation, session).use {
                captureStep(fixture, it.mini.geckoView, "mini Off") {
                    clickCapture(fixture, it.mini.geckoView, route, 2)
                    requireCaptureDenial(fixture, route, 2)
                    assertDocumentChangeTypes(it.mini.geckoView)
                }
            }
            captureStep(fixture, full, "full Off after return") {
                clickCapture(fixture, full, route, 3)
                requireCaptureDenial(fixture, route, 3)
                assertDocumentChangeTypes(full)
            }

            onMain { preferences.update(exceptions) { it.set(origin, PermissionState.ASK) } }
            B39TransferredTab(activity, instrumentation, session).use {
                captureStep(fixture, it.mini.geckoView, "mini Ask") {
                    clickCapture(fixture, it.mini.geckoView, route, 4)
                    requireNode("Site permission")
                }
                // Returning the session must dismiss the pending Ask and reject this request.
            }
            captureStep(fixture, full, "full after pending mini Ask") {
                requireCaptureDenial(fixture, route, 4)
            }
            assertEquals("Capture checks must use the same live document across the transfer",
                loadedBeforeTransfer, fixture.captureLoads)
        } finally {
            onMain { preferences.set(exceptions, previous) }
            try {
                geckoResult { GeckoPreferenceController.clearGeckoUserPref(FAKE_MEDIA_PERMISSION) }
            } finally {
                geckoResult { GeckoPreferenceController.clearGeckoUserPref(FAKE_MEDIA_DEVICES) }
            }
        }
    }

    private fun captureStep(fixture: B32SiteFixture, view: GeckoView, stage: String, check: () -> Unit) {
        try {
            await("Capture document did not paint in $stage", 8_000) {
                B39MiniBrowserFixture.fixturePagePainted(instrumentation, view, Color.rgb(209, 234, 200))
            }
            check()
        } catch (failure: AssertionError) {
            val root = automation.rootInActiveWindow
            val labels = root?.visibleNodes().orEmpty()
                .flatMap { listOfNotNull(it.text?.toString(), it.contentDescription?.toString()) }
                .map { it.replace(Regex("\\s+"), " ").trim() }.filter { it.isNotEmpty() }.distinct()
            val receipts = fixture.captureEvents.filter { it["page"]?.endsWith("?off") == true }.asReversed()
            val surface = onMain {
                "session=${view.session != null}, focused=${view.isFocused}, windowFocus=${view.hasWindowFocus()}, " +
                    "bounds=${view.screenBounds()}, title=${activity.title}"
            }
            throw AssertionError("Capture receipts=$receipts | $stage: ${failure.message} | $surface | " +
                "active window=${root?.windowId}, package=${root?.packageName}, labels=$labels", failure)
        }
    }

    private fun requireCaptureDenial(fixture: B32SiteFixture, route: String, attempt: Int) {
        requireCaptureReceipt(fixture, route, attempt, "NotAllowedError")
        val label = "B32 $route request $attempt NotAllowedError"
        // A screen reader must see the new result through its ordinary cache after the DOM update.
        val status = requireNode(label, matchesLabel = { it == label })
        assertTrue("The owning view must still expose $label", status.refresh() && status.isVisibleToUser &&
            (status.text?.toString() == label || status.contentDescription?.toString() == label))
    }

    private fun assertDocumentChangeTypes(view: GeckoView) = onMain {
        val parent = view.parent as ViewGroup
        fun checkChangeType(reported: Int, expected: Int) {
            val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
            try {
                event.setSource(view, View.NO_ID)
                event.className = "android.webkit.WebView"
                event.contentChangeTypes = reported
                assertTrue(parent.onRequestSendAccessibilityEvent(view, event))
                assertEquals(expected, event.contentChangeTypes)
            } finally {
                event.recycle()
            }
        }
        checkChangeType(AccessibilityEvent.CONTENT_CHANGE_TYPE_UNDEFINED, AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE)
        checkChangeType(AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT, AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT)
    }

    private fun requireCaptureReceipt(fixture: B32SiteFixture, route: String, attempt: Int, outcome: String) {
        await("Missing $outcome receipt for $route request $attempt", 8_000) {
            fixture.captureEvents.any { event ->
                event["page"] == "${fixture.origin}/b32/$route?off" && event["attempt"] == attempt.toString() &&
                    event["outcome"] == outcome
            }
        }
    }

    private fun View.screenBounds(): Rect {
        val bounds = Rect()
        if (getGlobalVisibleRect(bounds)) {
            val location = IntArray(2)
            rootView.getLocationOnScreen(location)
            bounds.offset(location[0], location[1])
        }
        return bounds
    }

    private fun clickCapture(fixture: B32SiteFixture, view: GeckoView, route: String, attempt: Int) {
        val label = "Request fixture $route"
        fun currentButton() = requireNode(label) { node ->
            if (!node.refresh() || !node.isVisibleToUser || !node.isClickable ||
                (node.text?.toString() != label && node.contentDescription?.toString() != label)) return@requireNode false
            val bounds = Rect().also(node::getBoundsInScreen)
            onMain { view.screenBounds().contains(bounds.centerX(), bounds.centerY()) }
        }
        val target = currentButton()
        assertTrue(target.isAccessibilityFocused || target.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS))
        instrumentation.waitForIdleSync()
        // Focus can rebuild Gecko's virtual tree. Activate a current button once and require its DOM event.
        assertTrue(currentButton().performAction(AccessibilityNodeInfo.ACTION_CLICK))
        requireCaptureReceipt(fixture, route, attempt, "started")
    }

    fun verifyDetachedShellDoesNotApproveLocation() = B32SiteFixture().use { fixture ->
        val url = "${fixture.origin}/b32/languages"
        val origin = checkNotNull(BrowserOrigin.parse(url))
        val preferences = BrowserPreferences.from(activity)
        val key = BrowserPreferences.permissionExceptions(SitePermission.LOCATION)
        val previous = preferences[key]
        val shell = onMain { activity.tray }
        try {
            onMain { preferences.set(key, previous.set(origin, PermissionState.ON)) }
            navigate(url, "B32 language fixture")
            val session = onMain { checkNotNull(shell.descendants().filterIsInstance<GeckoView>().single().session) }
            val request = checkNotNull(ContentPermission.fromJson(JSONObject()
                .put("uri", url)
                .put("perm", "geolocation")
                .put("privateMode", false)
                .put("value", ContentPermission.VALUE_PROMPT)))
            fun decision() = checkNotNull(geckoResult {
                checkNotNull(session.permissionDelegate?.onContentPermissionRequest(session, request))
            })

            assertEquals(ContentPermission.VALUE_ALLOW, decision())
            onMain { activity.setContentView(View(activity)) }
            await("The replacement screen did not take over the live Activity", 8_000) {
                onMain { !shell.isAttachedToWindow && session.isOpen && activity.hasWindowFocus() }
            }
            assertEquals(ContentPermission.VALUE_PROMPT, decision())
        } finally {
            onMain {
                if (!shell.isAttachedToWindow) activity.setContentView(shell)
                preferences.set(key, previous)
            }
        }
    }

    fun verifyClearData() = B32SiteFixture().use { fixture ->
        B32SiteFixture().use { anotherPort ->
            val preferences = BrowserPreferences.from(activity)
            val key = BrowserPreferences.HttpsOnlyExceptions
            val previous = preferences[key]
            val child = checkNotNull(BrowserOrigin.parse(fixture.childOrigin))
            try {
                // Gecko resolves *.localhost locally; the exact child host still needs an HTTP exception.
                onMain { preferences.update(key) { it.add(child) } }
                await("The child HTTP fixture exception did not reach Gecko", 8_000) { child in engineHttpsOrigins() }
                for ((origin, stage) in listOf(anotherPort.origin to "port", fixture.origin to "target",
                    fixture.childOrigin to "child", fixture.otherOrigin to "other")) {
                    navigate("$origin/b32/storage/seed?$stage", "B32 storage $stage seeded")
                }
                for ((origin, stage) in listOf(fixture.otherOrigin to "other", fixture.childOrigin to "child", fixture.origin to "target")) {
                    navigate("$origin/b32/seed?$stage", "B32 cookie $stage seeded")
                    navigate("$origin/b32/read?$stage-before", "B32 cookie $stage-before present")
                }
                openSiteInformation()
                requireCookieCount("1 cookie")
                click("Clear data for this site", scroll = true)
                requireNode(activity.getString(R.string.b32_siteinfo_clear_message, "localhost")) {
                    it.text?.contains("Cookies stored by subdomains remain.") == true
                }
                click("Cancel")
                dismissDialog()
                for ((origin, stage) in listOf(anotherPort.origin to "port-cancelled", fixture.origin to "target-cancelled",
                    fixture.childOrigin to "child-cancelled")) {
                    navigate("$origin/b32/storage/read?$stage", "B32 storage $stage present")
                }
                navigate("${fixture.childOrigin}/b32/read?child-cancelled", "B32 cookie child-cancelled present")
                navigate("${fixture.origin}/b32/read?target-cancelled", "B32 cookie target-cancelled present")
                openSiteInformation()
                click("Clear data for this site", scroll = true)
                requireNode(activity.getString(R.string.b32_siteinfo_clear_message, "localhost"))
                click("Clear data")
                requireNode("Site data cleared", scroll = true)
                requireCookieCount("0 cookies")
                dismissDialog()
                navigate("${fixture.origin}/b32/read?target-after", "B32 cookie target-after absent")
                for ((origin, stage) in listOf(fixture.origin to "target-after", anotherPort.origin to "port-after",
                    fixture.childOrigin to "child-after")) {
                    navigate("$origin/b32/storage/read?$stage", "B32 storage $stage absent")
                }
                navigate("${fixture.childOrigin}/b32/read?child-after", "B32 cookie child-after present")
                navigate("${fixture.otherOrigin}/b32/read?other-after", "B32 cookie other-after present")
                navigate("${fixture.otherOrigin}/b32/storage/read?other-after", "B32 storage other-after present")
            } finally {
                onMain { preferences.set(key, previous) }
            }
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
                val stage = state.lowercase()
                navigate("${fixture.origin}/b32/clipboard?$stage", "B32 clipboard $stage ready")
                openSiteInformation()
                click("Clipboard", scroll = true)
                click(state)
                // The sheet saves the choice only after Gecko returns the site's stored permissions. Wait for the row
                // to show it, so the read below cannot reach the browser while the site is still on Ask.
                assertControl("Clipboard", state, checkable = true)
                dismissDialog()
                onMain { activity.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("B32 fixture", "B32 synthetic clipboard")) }
                click("Read fixture clipboard")
                if (state == "Ask") click("Paste", allWindows = true)
                awaitTitle("B32 clipboard $stage read")
                assertTrue("Clipboard On must complete without a Paste confirmation", appNodes(allWindows = true)
                    .none { it.text?.toString().equals("Paste", ignoreCase = true) })
            }
            navigate("${fixture.origin}/b32/clipboard-frame", "B32 clipboard frame fixture")
            click("Read fixture clipboard")
            click("Paste", allWindows = true)
            awaitTitle("B32 clipboard frame read")
            navigate("${fixture.origin}/b32/clipboard?navigation", "B32 clipboard navigation ready")
            onMain { preferences.update(key) { it.set(origin, PermissionState.ASK) } }
            onMain { activity.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("B32 fixture", "B32 synthetic clipboard")) }
            click("Read fixture clipboard")
            requireNode("Paste", allWindows = true)
            navigate("${fixture.origin}/b32/camera?after-clipboard", "B32 camera fixture")
            assertTrue("A stale clipboard action survived navigation", appNodes(allWindows = true)
                .none { it.text?.toString().equals("Paste", ignoreCase = true) })
            navigate("${fixture.origin}/b32/clipboard?off", "B32 clipboard off ready")
            openSiteInformation()
            click("Clipboard", scroll = true)
            click("Off")
            assertControl("Clipboard", "Off", checkable = true)
            dismissDialog()
            click("Read fixture clipboard")
            awaitTitle("B32 clipboard off NotAllowedError")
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
            openSiteInformation()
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

    fun verifyPageToolSettings() = B32SiteFixture().use { fixture ->
        navigate("${fixture.origin}/b32/languages", "B32 language fixture")
        openSettings()
        searchSettings("Reader view suggestion")
        assertControl("Reader view suggestion", checkable = true)
        searchSettings("QR code sharing")
        click("QR code sharing")
        requireNode("QR code for the page address")
        click("Close QR code")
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
                await("The reading-language editor did not take focus", 8_000) {
                    onMain {
                        val editor = activeWindow() ?: return@onMain false
                        val save = editor.findViewById<TextView>(android.R.id.button1)
                        if (save?.text?.toString() != activity.getString(R.string.b32_settings_save)) return@onMain false
                        val field = editor.descendants().filterIsInstance<EditText>().singleOrNull() ?: return@onMain false
                        field.setText("hi-IN")
                        true
                    }
                }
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
            enterAddress("${fixture.origin}/b32/fixture.pdf")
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
        // Execute the production Android ICU encoder, not the injected JVM test encoder.
        assertEquals("https://xn--strae-oqa.test", BrowserOrigin.parse("https://straße.test:443/page")?.value)
        assertTrue(BrowserOrigin.parse("https://straße.test") != BrowserOrigin.parse("https://strasse.test"))
        assertEquals(null, BrowserOrigin.parse("https://device.3rd-floor"))
        B32SiteFixture().use { second ->
            val a = checkNotNull(BrowserOrigin.parse(first.origin))
            val b = checkNotNull(BrowserOrigin.parse(second.origin))
            val preferences = BrowserPreferences.from(activity)
            val key = BrowserPreferences.HttpsOnlyExceptions
            val previous = preferences[key]
            try {
                onMain { preferences.update(key) { it.add(a) } }
                await("First HTTP exception did not reach Gecko", 8_000) { a in engineHttpsOrigins() }
                onMain { preferences.update(key) { it.add(b) } }
                await("Second HTTP exception failed after Gecko serialized the first", 8_000) {
                    engineHttpsOrigins().containsAll(listOf(a, b))
                }
                val change = onMain { checkNotNull(preferences.update(key) { it.remove(a) }) }
                await("Removing an HTTP exception did not reach Gecko", 8_000) { engineHttpsOrigins().let { a !in it && b in it } }
                assertTrue(onMain { change.undo() })
                await("Undo did not restore the HTTP exception", 8_000) { engineHttpsOrigins().containsAll(listOf(a, b)) }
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

    fun verifyAddressBarFromTabSwitcherSettings() {
        val preferences = BrowserPreferences.from(activity)
        val key = BrowserPreferences.AddressBar
        val previous = preferences[key]
        val shell = onMain { activity.tray }
        onMain { preferences.set(key, AddressBarPosition.BOTTOM) }
        try {
            assertPillPosition(AddressBarPosition.BOTTOM)
            onMain { shell.openTabSwitcher() }
            click(activity.getString(R.string.switcher_actions))
            click(activity.getString(R.string.switcher_settings))
            requireNode("Browser")
            searchSettings("Address bar")
            assertControl("Address bar", "Bottom")
            click("Address bar")
            click("Top")
            assertControl("Address bar", "Top")
            click("Undo")
            assertControl("Address bar", "Bottom")
            click("Address bar")
            click("Top")
            click("Back")
            onMain { assertTrue(shell.onBackPressed()) }
            assertPillPosition(AddressBarPosition.TOP)
        } finally {
            onMain { preferences.set(key, previous) }
        }
    }

    fun verifyHomepage() = B32SiteFixture().use { fixture ->
        val preferences = BrowserPreferences.from(activity)
        val key = BrowserPreferences.Homepage
        val previous = preferences[key]
        val url = checkNotNull(Homepage.Url.parse("${fixture.origin}/b32/languages"))
        try {
            onMain { preferences.set(key, url) }
            clickPageMenu(activity.getString(R.string.new_tab))
            awaitTitle("B32 language fixture")
        } finally {
            onMain { preferences.set(key, previous) }
        }
    }

    @ExperimentalGeckoViewApi
    fun verifyAutomaticDns() {
        val preferences = BrowserPreferences.from(activity)
        val key = BrowserPreferences.SecureDns
        val previous = preferences[key]
        val regionService = "browser.region.network.url"
        val mode = "network.trr.mode"
        val initialized = "doh-rollout.doneFirstRun"
        val region = "doh-rollout.home-region"
        fun engine(names: List<String>): List<GeckoPreferenceController.GeckoPreference<*>> {
            val result = CompletableFuture<List<GeckoPreferenceController.GeckoPreference<*>>>()
            onMain { GeckoPreferenceController.getGeckoPrefs(names).accept(
                { result.complete(checkNotNull(it)) }, { result.completeExceptionally(checkNotNull(it)) }) }
            return result.get(10, TimeUnit.SECONDS)
        }
        fun expectEngine(stage: String, automatic: Boolean) {
            var currentMode: Any? = null
            var controllerStarted = false
            var hasRegion = false
            try {
                await(stage, 15_000) {
                    val state = engine(listOf(mode, initialized, region)).associate { it.pref to it.value }
                    currentMode = state[mode]
                    controllerStarted = state[initialized] == true
                    hasRegion = !(state[region] as? String).isNullOrEmpty()
                    currentMode == (if (automatic) 0 else 5) && controllerStarted == automatic && (!automatic || hasRegion)
                }
            } catch (failure: AssertionError) {
                throw AssertionError("$stage (mode=$currentMode, controller=$controllerStarted, regionReady=$hasRegion)", failure)
            }
        }
        val previousRegionService = engine(listOf(regionService)).single().userValue as? String
        try {
            // The controller must initialize even if the emulator has no cached country and cannot look it up.
            geckoResult { GeckoPreferenceController.setGeckoPref(regionService, "", GeckoPreferenceController.PREF_BRANCH_USER) }
            onMain { preferences.set(key, SecureDnsMode.Off) }
            expectEngine("Secure DNS did not start Off", automatic = false)
            openSettings()
            searchSettings("Secure DNS")
            click("Secure DNS")
            click("Automatic")
            expectEngine("Automatic did not initialize Gecko's provider selection after Off startup", automatic = true)
            click("Secure DNS")
            click("Off")
            expectEngine("Off did not stop automatic provider selection", automatic = false)
            click("Undo")
            expectEngine("Undo did not restart Automatic Secure DNS", automatic = true)
            click("Back")
        } finally {
            onMain { preferences.set(key, previous) }
            geckoResult {
                if (previousRegionService == null) GeckoPreferenceController.clearGeckoUserPref(regionService)
                else GeckoPreferenceController.setGeckoPref(regionService, previousRegionService, GeckoPreferenceController.PREF_BRANCH_USER)
            }
        }
    }

    fun verifyAutoplayReload() = B32SiteFixture().use { fixture ->
        val preferences = BrowserPreferences.from(activity)
        val key = BrowserPreferences.Autoplay
        val previous = preferences[key]
        val siteKey = BrowserPreferences.permissionExceptions(SitePermission.AUTOPLAY)
        val oldExceptions = preferences[siteKey]
        val origin = checkNotNull(BrowserOrigin.parse(fixture.origin))
        try {
            onMain { preferences.set(key, AutoplayMode.ALLOW); preferences.update(siteKey) { it.remove(origin) } }
            val autoplayPage = "${fixture.origin}/b32/autoplay?settings"
            val playing = "B32 autoplay settings playing playing"
            val blocked = "B32 autoplay settings blocked blocked"
            navigate(autoplayPage, playing)
            val loads = fixture.autoplayLoads
            openSettings()
            searchSettings("Media Autoplay")
            click("Autoplay")
            click("Block all")
            requireNode("Apply autoplay and reload?")
            click("Cancel")
            assertEquals(AutoplayMode.ALLOW, preferences[key])
            assertEquals("Cancelling autoplay must preserve the loaded document", loads, fixture.autoplayLoads)
            click("Autoplay")
            click("Block all")
            click("Apply and reload")
            awaitTitle(blocked)
            assertTrue(fixture.autoplayLoads > loads)
            click("Undo")
            awaitTitle(playing)
            click("Back")
            await("Browser focus did not return after autoplay settings", 8_000) { onMain(activity::hasWindowFocus) }
            openSiteInformation()
            click("Autoplay", scroll = true)
            click("Off")
            click("Apply and reload")
            awaitTitle(blocked)
            assertControl("Autoplay", "Off", checkable = true, scroll = true)
            click("Undo")
            awaitTitle(playing)
            click("Autoplay", scroll = true)
            click("Ask")
            click("Apply and reload")
            // The retained Site information sheet owns focus while the fresh document asks.
            // The activity alone has no focus here; the browser must still show its owner prompt.
            requireNode("Allow")
            click("Allow")
            awaitTitle(playing)
            assertControl("Autoplay", "Ask", checkable = true, scroll = true)
            assertAutoplayEngineVerdict(origin, ContentPermission.VALUE_ALLOW)
            dismissDialog()
            navigate("${fixture.origin}/b32/autoplay?deny", "B32 autoplay deny blocked blocked")
            click("Deny")
            assertAutoplayEngineVerdict(origin, ContentPermission.VALUE_DENY)
            awaitTitle("B32 autoplay deny blocked blocked")
        } finally {
            onMain { preferences.set(siteKey, oldExceptions); preferences.set(key, previous) }
        }
    }

    fun verifyAutoplayFromNativeHome() = B32SiteFixture().use { fixture ->
        val preferences = BrowserPreferences.from(activity)
        val autoplay = BrowserPreferences.Autoplay
        val homepage = BrowserPreferences.Homepage
        val previousAutoplay = preferences[autoplay]
        val previousHomepage = preferences[homepage]
        try {
            onMain {
                preferences.set(autoplay, AutoplayMode.ALLOW)
                preferences.set(homepage, Homepage.LemmaNewTab)
            }
            navigate("${fixture.origin}/b32/autoplay?background", "B32 autoplay background playing playing")
            val loads = fixture.autoplayLoads
            clickPageMenu(activity.getString(R.string.new_tab))
            onMain {
                assertTrue(activity.tray.handleBack())
            }
            click("Menu")
            await("The new-tab menu did not open", 8_000) {
                onMain { activeWindow()?.findViewById<View>(R.id.browser_menu_sheet) != null }
            }
            onMain {
                val sheet = checkNotNull(activeWindow()?.findViewById<View>(R.id.browser_menu_sheet))
                assertTrue("Native New Tab has no site information",
                    sheet.descendants().none { it.contentDescription == "Site information" })
            }
            B30MenuFixture.clickPageMenuItem(instrumentation, "Settings")
            requireNode("Browser")
            searchSettings("Media Autoplay")
            click("Autoplay")
            click("Block all")
            requireNode("Apply autoplay and reload?")
            click("Cancel")
            assertEquals(AutoplayMode.ALLOW, preferences[autoplay])
            assertEquals("Cancelling must preserve the background document", loads, fixture.autoplayLoads)
            click("Back")
        } finally {
            onMain {
                preferences.set(autoplay, previousAutoplay)
                preferences.set(homepage, previousHomepage)
            }
        }
    }

    private fun assertAutoplayEngineVerdict(origin: BrowserOrigin, value: Int) {
        val permissionTypes = setOf(PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE, PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE)
        await("The engine did not record autoplay value $value for both permission types", 8_000) {
            val result = CompletableFuture<Set<Int>>()
            onMain {
                val session = checkNotNull(activity.window.decorView.descendants().filterIsInstance<GeckoView>().first().session)
                val runtime = checkNotNull(LemmaSessionRuntime.forSession(session))
                runtime.storageController.getPermissions(origin.value, session.settings.contextId, false).accept({ permissions ->
                    result.complete(permissions.orEmpty().filter { it.value == value }.mapTo(mutableSetOf()) { it.permission })
                }, { result.completeExceptionally(checkNotNull(it)) })
            }
            result.get(8, TimeUnit.SECONDS).containsAll(permissionTypes)
        }
    }

    fun verifySoundAsk() = B32SiteFixture().use { fixture ->
        val preferences = BrowserPreferences.from(activity)
        val key = BrowserPreferences.permissionExceptions(SitePermission.SOUND)
        val previous = preferences[key]
        try {
            navigate("${fixture.origin}/b32/sound", "B32 sound fixture")
            openSiteInformation()
            click("Sound", scroll = true)
            click("Ask")
            dismissDialog()
            await("Sound fixture did not regain focus", 8_000) { onMain(activity::hasWindowFocus) }
            // This ordinary 200ms audio has no Media Session API or metadata. Tab mute prevents
            // Gecko's media-control onPlay, but the trusted DOM event must still offer Ask.
            click("Play short fixture audio")
            requireNode("Allow")
            click("Allow")
            awaitTitle("B32 sound played")
        } finally {
            onMain { preferences.set(key, previous) }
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
        assertDialogLabelsFit("Browser settings") { root ->
            root.descendants().filterIsInstance<BrowserSettingsView>().firstOrNull { it.context === activity }
        }
        click("Back")

        openSiteInformation()
        assertControl("Camera", "Ask", checkable = true, scroll = true)
        assertControl("Clear data for this site", scroll = true)
        val siteTitle = activity.getString(R.string.b32_siteinfo_title)
        assertDialogLabelsFit(siteTitle) { root ->
            root.takeIf { it.descendants().filterIsInstance<TextView>().any { label ->
                label.context === activity && label.text == siteTitle &&
                    (Build.VERSION.SDK_INT < 28 || label.isAccessibilityHeading)
            } }
        }
        dismissDialog()
    }

    private fun activeWindow(): View? = if (Build.VERSION.SDK_INT >= 29) {
        WindowInspector.getGlobalWindowViews().lastOrNull { it.hasWindowFocus() }
    } else {
        activity.window.decorView
    }

    private fun assertDialogLabelsFit(name: String, content: (View) -> View?) {
        await("The $name dialog was not laid out", 8_000) {
            onMain {
                val windows = if (Build.VERSION.SDK_INT >= 29) WindowInspector.getGlobalWindowViews()
                    else listOf(activity.window.decorView)
                val panel = windows.asReversed().asSequence()
                    .filter { it.isAttachedToWindow && it.windowVisibility == View.VISIBLE }
                    .mapNotNull(content)
                    .firstOrNull { it.isShown && it.isLaidOut && !it.isLayoutRequested }
                    ?: return@onMain false
                assertLabelsFit(panel)
                true
            }
        }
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
                val pill = checkNotNull(activity.findViewById<View>(R.id.browser_omnibox_pill))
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

    fun verifySafeBrowsingProvider() {
        val deadline = SystemClock.elapsedRealtime() + 90_000
        val waiting = activity.getString(R.string.b32_settings_safe_browsing_waiting)
        do {
            when (val status = safeBrowsingStatus()) {
                is SafeBrowsingStatus.Available -> {
                    assertEquals(activity.getString(R.string.b32_settings_safe_browsing_google), status.provider)
                    return
                }
                is SafeBrowsingStatus.Unavailable -> if (status.reason != waiting) {
                    throw AssertionError("Expected installed Google v4 lists. Gecko reported '${status.reason}'.")
                }
            }
            SystemClock.sleep(2_000)
        } while (SystemClock.elapsedRealtime() < deadline)
        throw AssertionError("Expected installed Google v4 lists. Gecko reported '$waiting'.")
    }

    private fun safeBrowsingStatus(): SafeBrowsingStatus {
        val result = CompletableFuture<SafeBrowsingStatus>()
        onMain {
            val session = activity.window.decorView.descendants().filterIsInstance<GeckoView>()
                .firstOrNull { it.isShown }?.session
            readSafeBrowsingStatus(activity, session) { result.complete(it) }
        }
        return result.get(7, TimeUnit.SECONDS)
    }

    fun verifySafeBrowsingSettings() {
        val preferences = BrowserPreferences.from(activity)
        val key = BrowserPreferences.SafeBrowsing
        val previous = preferences[key]
        onMain { preferences.set(key, SafeBrowsingMode.STANDARD) }
        try {
            openSettings()
            searchSettings("Safe Browsing")
            await("Safe Browsing settings did not match Gecko's provider status", 25_000) {
                val row = appNodes(allWindows = false).firstOrNull { it.text?.toString() == "Safe Browsing" &&
                    it.className?.toString()?.endsWith("EditText") != true } ?: return@await false
                when (val engine = safeBrowsingStatus()) {
                    is SafeBrowsingStatus.Available -> row.isClickable && row.announcesState(activity.getString(
                        R.string.b32_settings_summary_pair, activity.getString(R.string.b32_settings_standard), engine.provider,
                    ))
                    is SafeBrowsingStatus.Unavailable -> !row.isClickable && row.announcesState(activity.getString(
                        R.string.b32_settings_summary_pair, activity.getString(R.string.b32_settings_off), engine.reason,
                    ))
                }
            }
            click("Back")
        } finally {
            onMain { preferences.set(key, previous) }
        }
    }

    private fun clickPageMenu(item: String) {
        click("Menu")
        B30MenuFixture.clickPageMenuItem(instrumentation, item)
    }

    private fun openSettings() {
        clickPageMenu("Settings")
        requireNode("Browser")
    }

    private fun openSiteInformation() {
        val label = activity.getString(R.string.browser_site_info)
        click(label, matchesLabel = { it?.startsWith("$label,") == true })
    }

    private fun searchSettings(query: String) {
        await("Browser settings did not take focus", 8_000) {
            onMain {
                val settings = activeWindow()?.descendants()?.filterIsInstance<BrowserSettingsView>()?.singleOrNull()
                    ?: return@onMain false
                settings.searchFor(query)
                true
            }
        }
        instrumentation.waitForIdleSync()
    }

    private fun navigate(url: String, title: String) {
        enterAddress(url)
        awaitTitle(title)
    }

    private fun enterAddress(url: String) {
        onMain {
            activity.tray.openOmnibox()
            val address = activity.findViewById<EditText>(R.id.browser_address)
            address.setText(url)
            address.onEditorAction(EditorInfo.IME_ACTION_GO)
        }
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
            bounds.height() >= minimum && bounds.width() >= minimum && it.isEnabled && it.isClickable &&
                (!checkable || it.isCheckable) && (state == null || it.announcesState(state))
        }
        assertTrue("$label has no accessibility click action", AccessibilityAction.ACTION_CLICK in node.actionList)
    }

    private fun AccessibilityNodeInfo.announcesState(state: String): Boolean = if (Build.VERSION.SDK_INT >= 30) {
        stateDescription?.toString() == state
    } else {
        contentDescription?.endsWith(state) == true
    }

    private fun click(label: String, scroll: Boolean = false, allWindows: Boolean = false,
                      matchesLabel: (String?) -> Boolean = { it.equals(label, ignoreCase = true) }) {
        requireNode(label, scroll, allWindows, matchesLabel) { labelled ->
            // A settings search query can equal the row title; activate the row, not its search field.
            if (labelled.className?.toString()?.endsWith("EditText") == true) return@requireNode false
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

    private fun engineHttpsOrigins(): Set<BrowserOrigin> {
        val completion = CompletableFuture<Set<BrowserOrigin>>()
        onMain {
            val session = checkNotNull(activity.window.decorView.descendants().filterIsInstance<GeckoView>().first().session)
            LemmaSessionRuntime.getHttpsOnlyExceptions(session).accept({ urls ->
                completion.complete(urls.orEmpty().mapNotNull(BrowserOrigin::parse).toSet())
            }, { completion.completeExceptionally(checkNotNull(it)) })
        }
        return completion.get(10, TimeUnit.SECONDS)
    }

    private fun <T> geckoResult(call: () -> GeckoResult<T>): T? {
        val completion = CompletableFuture<T?>()
        onMain { call().accept({ completion.complete(it) }, { completion.completeExceptionally(checkNotNull(it)) }) }
        return completion.get(10, TimeUnit.SECONDS)
    }

    private fun <T> onMain(action: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        return checkNotNull(result).getOrThrow()
    }

    companion object {
        private const val FAKE_MEDIA_DEVICES = "media.navigator.streams.fake"
        private const val FAKE_MEDIA_PERMISSION = "media.navigator.permission.fake"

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
