// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.Manifest.permission.POST_NOTIFICATIONS
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.Notification
import android.app.NotificationManager
import android.app.Instrumentation
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.view.View
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import org.lemma.browser.agent.AndroidDriveScheduler
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.DriveState
import org.lemma.browser.approvals.DriveChrome
import org.lemma.browser.approvals.LemmaTokens
import java.util.concurrent.CompletableFuture
import org.lemma.browser.shell.R
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Locale
import kotlin.concurrent.thread
import junit.framework.Assert.assertTrue
import junit.framework.Assert.assertFalse
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertNull
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.PrivateTabsActivity
import org.lemma.browser.shell.profiles.TabProfile
import org.lemma.browser.shell.profiles.TabProfileKind

/** Uses the actual dedicated Private process and Gecko storage, not a fake context. */
@Suppress("DEPRECATION")
class B49ProfilesFixture : GuardedBrowserFixtureTest() {
    fun testManualSiteActivityOnlyForTheOptedInOwner() {
        PersonalTabsFixture.withFreshB49Tabs(instrumentation, this::getActivity) { activity, _, _ ->
            RootPage().use { page -> B55SiteActivitySurface.exercise(activity, instrumentation, page.address) }
        }
    }

    fun testTemporaryRootDoesNotSurvivePrivateProcessDeath() {
        val test = instrumentation
        PersonalTabsFixture.withFreshB49Tabs(test, this::getActivity) { activity, context, _ ->
            val manager = context.getSystemService(ActivityManager::class.java)
            fun pid(): Int? = manager.runningAppProcesses?.singleOrNull {
                it.processName == context.packageName + ":lemma_private" && it.uid == Process.myUid()
            }?.pid
            RootPage().use { page ->
                fun open(path: String) {
                    test.runOnMainSync { PrivateTabsActivity.open(activity, page.address + path) }
                    visible(test, "Private, switch to Personal")
                }
                try {
                    open("/seed")
                    visible(test, "B49 seeded")
                    click(test, "Read this root")
                    visible(test, "B49 cookie=yes storage=yes")
                    val before = checkNotNull(pid())
                    assertTrue(before != Process.myPid())
                    val profile = File(context.noBackupFilesDir, "lemma-b6-foreground-private")
                    assertTrue(profile.isDirectory)
                    val leftover = File(profile, "b49-old-process-fixture")
                    leftover.writeText("synthetic previous process data")
                    // Leave the task without closing it: the session must survive until the kill.
                    test.uiAutomation.executeShellCommand("am task focus " + activity.taskId).use { descriptor ->
                        android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
                    }
                    PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "return to Personal before killing Private")
                    assertTrue("The old Private process still exists", pid() == before)
                    val killedAt = System.currentTimeMillis()
                    Process.killProcess(before)
                    await("Old Private process exited", { exitSeen(manager, context.packageName, before, killedAt) }) {
                        // Android 15 can drop the PID from runningAppProcesses while the old
                        // process record can still cancel a pending same-name activity start.
                        pid() != before && (Build.VERSION.SDK_INT < Build.VERSION_CODES.R ||
                            manager.getHistoricalProcessExitReasons(context.packageName, before, 1).any { exit ->
                                exit.pid == before && exit.realUid == Process.myUid() &&
                                    exit.processName == context.packageName + ":lemma_private" &&
                                    exit.timestamp >= killedAt && exit.reason == ApplicationExitInfo.REASON_SIGNALED &&
                                    exit.status == Process.SIGNAL_KILL
                            })
                    }
                    open("/read")
                    visible(test, "B49 cookie=no storage=no")
                    assertTrue("A fresh process owns the new tab", checkNotNull(pid()) != before)
                    assertFalse("Startup removed the previous profile's on-disk leftover", leftover.exists())
                } finally {
                    test.runOnMainSync { PrivateTabsActivity.stop(context) }
                    PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "finish the Private fixture")
                }
            }
        }
    }

    fun testStandalonePrivateRootsDoNotShareStateAndStopEndsTheTray() {
        val test = instrumentation
        PersonalTabsFixture.withFreshB49Tabs(test, this::getActivity) { activity, context, _ ->
            RootPage().use { page ->
                fun open(path: String) {
                    test.runOnMainSync { PrivateTabsActivity.open(activity, page.address + path) }
                    visible(test, "Private, switch to Personal")
                }
                try {
                    open("/seed")
                    visible(test, "B49 seeded")
                    click(test, "Read this root")
                    visible(test, "B49 cookie=yes storage=yes")
                    test.uiAutomation.executeShellCommand("am task focus " + activity.taskId).use { descriptor ->
                        android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
                    }
                    PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "return to Personal")
                    open("/read")
                    visible(test, "B49 cookie=no storage=no")
                    test.runOnMainSync { PrivateTabsActivity.stop(context) }
                    PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "close every Private tab through Stop")
                    open("/read")
                    visible(test, "B49 cookie=no storage=no")
                    B49DeviceControls.clickId(test, activity, R.id.browser_tabs)
                    B49DeviceControls.clickId(test, activity, R.id.tab_switcher_overflow)
                    click(test, "Close all tabs")
                    PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "close Private through the switcher")
                    open("/read")
                    visible(test, "B49 cookie=no storage=no")
                } finally {
                    test.runOnMainSync { PrivateTabsActivity.stop(context) }
                    PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "finish the Private fixture")
                }
            }
        }
    }

    fun testFlagOffPrivateTabsShareStateAndCloseAllPreservesLiveUndo() {
        val test = instrumentation
        PersonalTabsFixture.withFreshProfileRouting(test, this::getActivity, false) { activity, context, _ ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                test.uiAutomation.grantRuntimePermission(context.packageName, POST_NOTIFICATIONS)
            }
            val manager = context.getSystemService(NotificationManager::class.java)
            assertTrue("An opt-out host could post notifications", manager.areNotificationsEnabled())
            fun assertNoStopNotification() {
                assertFalse("The Private Stop notification requires opt-in",
                    manager.activeNotifications.any { it.tag == "lemma-private-tabs" })
            }
            fun closeAll() {
                B49DeviceControls.clickId(test, activity, R.id.browser_tabs)
                B49DeviceControls.clickId(test, activity, R.id.tab_switcher_overflow)
                click(test, "Close all tabs")
            }
            RootPage().use { page ->
                try {
                    test.runOnMainSync { PrivateTabsActivity.open(activity, page.address + "/seed") }
                    visible(test, "B49 seeded")
                    assertNoStopNotification()
                    focusPersonal(test, activity)
                    // A second standalone launch must share the first tab's temporary Strict profile.
                    test.runOnMainSync { PrivateTabsActivity.open(activity, page.address + "/shared") }
                    visible(test, "B49 cookie=yes storage=yes")
                    assertNoStopNotification()
                    click(test, "Mark this page")
                    visible(test, "B49 live document")
                    closeAll()
                    B49DeviceControls.clickId(test, activity, R.id.tab_switcher_undo)
                    B49DeviceControls.clickId(test, activity, R.id.tab_switcher_tab) { it.isSelected }
                    // A reload or URL-only restore loses this in-memory edit.
                    visible(test, "B49 live document")
                    B49DeviceControls.clickId(test, activity, R.id.browser_tabs)
                    B49DeviceControls.clickId(test, activity, R.id.tab_switcher_tab) { !it.isSelected }
                    visible(test, "B49 seeded")
                    click(test, "Read this root")
                    visible(test, "B49 cookie=yes storage=yes")
                    assertNoStopNotification()
                    closeAll()
                    visible(test, "Undo")
                    PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus,
                        "end the legacy Private tray only after Undo expires")
                    test.runOnMainSync { PrivateTabsActivity.open(activity, page.address + "/read") }
                    visible(test, "B49 cookie=no storage=no")
                    assertNoStopNotification()
                } finally {
                    test.runOnMainSync { PrivateTabsActivity.stop(context) }
                    PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "finish the Private fixture")
                }
            }
        }
    }

    fun testPersonalPlusOpensPrivateAndInheritsLinkRoot() {
        val test = instrumentation
        PersonalTabsFixture.withFreshB49Tabs(test, this::getActivity) { activity, context, _ ->
            RootPage().use { page ->
                try {
                    test.runOnMainSync { assertTrue(activity.tray.openPersonalAddress(page.address + "/seed")) }
                    visible(test, "B49 seeded")
                    click(test, "Read this root")
                    visible(test, "B49 cookie=yes storage=yes")
                    test.runOnMainSync { activity.tray.openTabSwitcher() }
                    test.runOnMainSync {
                        assertTrue(activity.findViewById<View>(R.id.tab_switcher_add).performClick())
                    }
                    PersonalTabsFixture.awaitWindow(activity, { !activity.hasWindowFocus() },
                        "Personal + hands focus to Private")
                    B49DeviceControls.navigate(test, activity, page.address + "/read", editorAlreadyOpen = true)
                    visible(test, "Private, switch to Personal")
                    visible(test, "B49 cookie=no storage=no")
                    click(test, "Seed this root")
                    visible(test, "B49 seeded")
                    visible(test, "Private, switch to Personal")
                    B49DeviceControls.longPress(test, "Read this root")
                    visible(test, "Open in new tab, Private")
                    click(test, "Open in new tab, Private")
                    B49DeviceControls.clickId(test, activity, R.id.browser_tabs)
                    // The newly opened background tab is not the seeded, selected opener.
                    B49DeviceControls.clickId(test, activity, R.id.tab_switcher_tab) { !it.isSelected }
                    visible(test, "B49 cookie=yes storage=yes")
                    B49DeviceControls.clickId(test, activity, R.id.browser_tabs)
                    B49DeviceControls.clickId(test, activity, R.id.tab_switcher_overflow)
                    click(test, "Close all tabs")
                    PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "close the opener and child")
                    test.runOnMainSync { PrivateTabsActivity.open(activity, page.address + "/read") }
                    visible(test, "B49 cookie=no storage=no")
                } finally {
                    test.runOnMainSync { PrivateTabsActivity.stop(context) }
                    PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "finish the Private fixture")
                }
            }
        }
    }

    fun testClosingTheLastPrivateTabClearsItsRoot() {
        val test = instrumentation
        PersonalTabsFixture.withFreshB49Tabs(test, this::getActivity) { activity, context, _ ->
            RootPage().use { page ->
                try {
                    test.runOnMainSync { PrivateTabsActivity.open(activity, page.address + "/seed") }
                    visible(test, "B49 seeded")
                    click(test, "Read this root")
                    visible(test, "B49 cookie=yes storage=yes")
                    B49DeviceControls.clickId(test, activity, R.id.browser_tabs)
                    // Close the individual card, not Close all or the Stop receiver.
                    B49DeviceControls.clickId(test, activity, R.id.tab_switcher_close_tab)
                    PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus,
                        "closing the last Private tab ends the tray after Undo expires")
                    test.runOnMainSync { PrivateTabsActivity.open(activity, page.address + "/read") }
                    visible(test, "B49 cookie=no storage=no")
                } finally {
                    test.runOnMainSync { PrivateTabsActivity.stop(context) }
                    PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "finish the Private fixture")
                }
            }
        }
    }

    fun testNewTabsOpenBehindAnEditedPopup() {
        val test = instrumentation
        PersonalTabsFixture.withFreshB49Tabs(test, this::getActivity) { activity, _, _ ->
            RootPage().use { page ->
                test.runOnMainSync { assertTrue(activity.tray.openPersonalAddress(page.address + "/read")) }
                visible(test, "B49 cookie=no storage=no")
                for (openedByOwner in listOf(false, true)) {
                    click(test, "Open B49 popup")
                    visible(test, "B49 popup loaded")
                    assertTrue(PersonalTabsFixture.findMatchingControl(test, 15_000, EditText::class.java) { node ->
                        node.isEditable && listOf(node.hintText, node.text, node.contentDescription)
                            .any { it?.toString() == "Popup draft" } &&
                            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                                putString(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Keep popup draft")
                            })
                    })
                    visible(test, "B49 trusted popup edit")
                    test.runOnMainSync {
                        val tray = activity.tray
                        if (openedByOwner) tray.javaClass.declaredMethods
                            .single { it.name.startsWith("openNewTab") && it.parameterCount == 3 }
                            .apply { isAccessible = true }.invoke(tray, page.address + "/read", false, false)
                        else assertTrue(tray.openPersonalAddress(page.address + "/read"))
                    }
                    visible(test, activity.getString(R.string.popup_kept))
                    visible(test, "B49 trusted popup edit")
                    click(test, "Close pop-up")
                    visible(test, "B49 cookie=no storage=no")
                }
            }
        }
    }

    fun testFlagOffPopupKeepsTheOriginalCloseControlWithoutAnOriginBanner() {
        val test = instrumentation
        PersonalTabsFixture.withFreshProfileRouting(test, this::getActivity, false) { activity, _, _ ->
            RootPage().use { page ->
                test.runOnMainSync { assertTrue(activity.tray.openPersonalAddress(page.address + "/read")) }
                visible(test, "B49 cookie=no storage=no")
                click(test, "Open B49 popup")
                visible(test, "B49 popup loaded")
                visible(test, "Close pop-up")
                test.runOnMainSync {
                    val tray = activity.tray
                    val banner = tray.javaClass.getDeclaredField("popupOrigin")
                        .apply { isAccessible = true }.get(tray) as View
                    assertEquals("An opt-out host must never show the B49 banner", View.GONE, banner.visibility)
                }
                click(test, "Close pop-up")
                visible(test, "B49 cookie=no storage=no")
            }
        }
    }

    fun testPrivateTrayRecreationPreservesDistinctSwitchedTabsAndAdmitsCurrentPopup() {
        val test = instrumentation
        PersonalTabsFixture.withFreshB49Tabs(test, this::getActivity) { activity, context, _ ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                test.uiAutomation.grantRuntimePermission(context.packageName, POST_NOTIFICATIONS)
            }
            val manager = context.getSystemService(NotificationManager::class.java)
            fun trayVisible() = manager.activeNotifications.any { it.tag == "lemma-private-tabs" }
            RootPage().use { page ->
                try {
                    val switched = mutableListOf<TabProfile>()
                    repeat(2) {
                        // The only Private tab is switched away, finishing this tray. Leave
                        // both replacements open in Personal when the next tray starts.
                        test.runOnMainSync { PrivateTabsActivity.open(activity, page.address + "/read") }
                        visible(test, "Private, switch to Personal")
                        visible(test, "B49 cookie=no storage=no")
                        await("The new Private tray is live") { trayVisible() }
                        click(test, "Private, switch to Personal")
                        PersonalTabsFixture.awaitWindow(activity, {
                            activity.hasWindowFocus() && activity.findViewById<View>(R.id.new_tab_search)?.isShown == true
                        }, "admit the replacement as a blank Personal tab")
                        await("Switching the sole Private tab retires this tray") { !trayVisible() }
                        test.runOnMainSync {
                            val tray = activity.tray
                            val selected = checkNotNull(tray.javaClass.getDeclaredField("attached")
                                .apply { isAccessible = true }.get(tray))
                            val profile = selected.javaClass.getDeclaredField("profile")
                                .apply { isAccessible = true }.get(selected) as TabProfile
                            assertEquals(TabProfileKind.PERSONAL, profile.kind)
                            assertEquals(2, profile.version)
                            assertNull(profile.openerRef)
                            switched.add(profile)
                        }
                        B49DeviceControls.navigate(test, activity, page.address + "/read")
                        visible(test, "B49 cookie=no storage=no")
                    }
                    assertEquals("Two standalone switches require two refs", 2, switched.map { it.ref }.distinct().size)
                    test.runOnMainSync {
                        val tray = activity.tray
                        val live = tray.javaClass.getDeclaredField("tabProfiles").apply { isAccessible = true }
                            .get(tray) as Map<*, *>
                        for (profile in switched) assertTrue("Switched tab must stay live", profile in live.values)
                    }
                    click(test, "Open B49 popup")
                    visible(test, "B49 popup loaded")
                    val number = switched.last().ref.removePrefix("tab-")
                    lateinit var originBanner: View
                    test.runOnMainSync {
                        val tray = activity.tray
                        originBanner = tray.javaClass.getDeclaredField("popupOrigin")
                            .apply { isAccessible = true }.get(tray) as View
                        assertTrue("The live popup owns a return action", originBanner.hasOnClickListeners())
                    }
                    click(test, activity.getString(R.string.b49_popup_origin, number, number))
                    visible(test, "B49 cookie=no storage=no")
                    test.runOnMainSync {
                        assertFalse("The dismissed popup lost its return action", originBanner.hasOnClickListeners())
                    }
                    // The opening gesture leaves the banner available. A later tap in the
                    // popup navigates that document and removes the banner, keeping the popup.
                    fun followPopupLink(open: String, loaded: String, link: String, destination: String) {
                        click(test, open)
                        visible(test, loaded)
                        visible(test, activity.getString(R.string.b49_popup_origin, number, number))
                        click(test, link)
                        visible(test, destination)
                        visible(test, "Close pop-up")
                        test.runOnMainSync {
                            val tray = activity.tray
                            val banner = tray.javaClass.getDeclaredField("popupOrigin")
                                .apply { isAccessible = true }.get(tray) as View
                            assertEquals("Navigation in the popup ends the opener banner", View.GONE, banner.visibility)
                            assertFalse("The hidden banner released its popup action", banner.hasOnClickListeners())
                        }
                        click(test, "Close pop-up")
                        visible(test, "B49 cookie=no storage=no")
                    }
                    followPopupLink("Open B49 popup", "B49 popup loaded", "Read this root", "B49 cookie=no storage=no")
                    followPopupLink("Open blank B49 popup", "B49 blank popup", "Follow the blank link", "B49 followed blank link")
                } finally {
                    test.runOnMainSync { PrivateTabsActivity.stop(context) }
                    PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "finish the Private fixture")
                }
            }
        }
    }

    fun testLivePopupAdmissionRejectsStaleOpenerVersion() {
        val test = instrumentation
        lateinit var trayUnderTest: ManualTabView
        fun binding(owner: Any, name: String): Any? =
            owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)
        PersonalTabsFixture.withFreshB49Tabs(test, this::getActivity) { activity, _, _ ->
            RootPage().use { page ->
                test.runOnMainSync { assertTrue(activity.tray.openPersonalAddress(page.address + "/read")) }
                visible(test, "B49 cookie=no storage=no")
                test.runOnMainSync {
                    val tray = activity.tray
                    assertTrue(activity.hasWindowFocus())
                    val selected = checkNotNull(tray.selectedPersonalTab())
                    // Deliver a deliberately delayed request to the real native admission
                    // path. Reflection keeps the synthetic stale request out of public APIs.
                    val opener = checkNotNull(tray.javaClass.getDeclaredField("attached")
                        .apply { isAccessible = true }.get(tray))
                    trayUnderTest = tray
                    assertTrue("The switch is bound to the live page", binding(tray, "boundProfileSwitch") === opener)
                    assertTrue("The toolbar has a switch", tray.findViewById<View>(R.id.b49_profile_switch) != null)
                    val profile = opener.javaClass.getDeclaredField("profile")
                        .apply { isAccessible = true }.get(opener) as TabProfile
                    val admit = tray.javaClass.getDeclaredMethod("openPopup", opener.javaClass,
                        Int::class.javaPrimitiveType!!, String::class.java, Function1::class.java)
                        .apply { isAccessible = true }
                    var factoryCalls = 0
                    val factory: (Any) -> Nothing = {
                        factoryCalls++
                        // Stop before creating another Gecko session: the assertion is
                        // whether admission reached the session factory at all.
                        throw IllegalStateException("B49 admission probe")
                    }
                    assertNull(admit.invoke(tray, opener, profile.version + 1, page.address + "/read", factory))
                    assertEquals("Stale opener must not reach session creation", 0, factoryCalls)
                    assertEquals(selected, tray.selectedPersonalTab())
                    // Positive control: the identical live opener and current version
                    // must reach the factory, rather than an unrelated guard denying both.
                    assertNull(admit.invoke(tray, opener, profile.version, page.address + "/read", factory))
                    assertEquals("Current opener reaches session creation", 1, factoryCalls)
                    assertEquals(selected, tray.selectedPersonalTab())
                }
            }
        }
        // Keep only the tray in test scope so these checks do not depend on GC scheduling.
        test.runOnMainSync {
            assertNull("Teardown released the last page binding", binding(trayUnderTest, "boundProfileSwitch"))
            val toolbar = checkNotNull(binding(trayUnderTest, "toolbar"))
            assertNull("Teardown released the switch host", binding(toolbar, "profileSwitch"))
            assertNull("Teardown removed the button", trayUnderTest.findViewById<View>(R.id.b49_profile_switch))
        }
    }

    fun testPrivateNotificationActionClosesBackgroundTabs() {
        val test = instrumentation
        PersonalTabsFixture.withFreshB49Tabs(test, this::getActivity) { activity, context, _ ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                test.uiAutomation.grantRuntimePermission(context.packageName, POST_NOTIFICATIONS)
            }
            val manager = context.getSystemService(NotificationManager::class.java)
            fun notification() = manager.activeNotifications.singleOrNull { it.tag == "lemma-private-tabs" }?.notification
            RootPage().use { page ->
                try {
                    test.runOnMainSync { PrivateTabsActivity.open(activity, page.address + "/seed") }
                    visible(test, "B49 seeded")
                    click(test, "Read this root")
                    visible(test, "B49 cookie=yes storage=yes")
                    await("Private notification exists") { notification() != null }
                    val notice = checkNotNull(notification())
                    assertEquals(Notification.VISIBILITY_SECRET, notice.visibility)
                    assertEquals("Private tabs", notice.extras.getString(Notification.EXTRA_TITLE))
                    assertNull(notice.extras.getCharSequence(Notification.EXTRA_TEXT))
                    val action = notice.actions.single()
                    assertEquals("Close private tabs", action.title.toString())
                    focusPersonal(test, activity)
                    // Invoke the actual immutable notification action, not the helper API.
                    action.actionIntent.send()
                    await("Stop removes its notification") { notification() == null }
                    test.runOnMainSync { PrivateTabsActivity.open(activity, page.address + "/read") }
                    visible(test, "B49 cookie=no storage=no")
                } finally {
                    test.runOnMainSync { PrivateTabsActivity.stop(context) }
                    PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "finish the Private fixture")
                }
            }
        }
    }

    fun testDriveOwnerStopClosesBackgroundPrivateTabs() {
        val test = instrumentation
        PersonalTabsFixture.withFreshB49Tabs(test, this::getActivity) { activity, context, _ ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                test.uiAutomation.grantRuntimePermission(context.packageName, POST_NOTIFICATIONS)
            }
            RootPage().use { page ->
                var stopped = false
                lateinit var chrome: DriveChrome
                try {
                    test.runOnMainSync { PrivateTabsActivity.open(activity, page.address + "/seed") }
                    visible(test, "B49 seeded")
                    click(test, "Read this root")
                    visible(test, "B49 cookie=yes storage=yes")
                    val manager = context.getSystemService(NotificationManager::class.java)
                    await("Private notification exists before Drive Stop") {
                        manager.activeNotifications.any { it.tag == "lemma-private-tabs" }
                    }
                    focusPersonal(test, activity)
                    test.runOnMainSync {
                        val scheduler = AndroidDriveScheduler()
                        chrome = DriveChrome(activity, LemmaTokens.warmPaper, scheduler, {}, {},
                            { PrivateTabsActivity.stopDrive(activity) {
                                stopped = true
                                chrome.update(DriveState(DriveMode.STOPPED), "Claude", "Fixture", 0L)
                            } }, { _, _ -> false }, { CompletableFuture.completedFuture(null) },
                            { CompletableFuture.completedFuture(null) })
                        chrome.setBrowserView(View(activity))
                        activity.setContentView(chrome)
                        chrome.update(DriveState(DriveMode.DRIVING), "Claude", "Fixture", SystemClock.elapsedRealtime() + 60_000)
                    }
                    test.waitForIdleSync()
                    test.runOnMainSync {
                        val matches = arrayListOf<View>()
                        chrome.findViewsWithText(matches, "Stop Claude's drive session", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                        val target = matches.single()
                        val origin = IntArray(2).also(chrome::getLocationOnScreen)
                        val position = IntArray(2).also(target::getLocationOnScreen)
                        val time = SystemClock.uptimeMillis()
                        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL)) {
                            val event = MotionEvent.obtain(time, time, action,
                                position[0] - origin[0] + target.width / 2f,
                                position[1] - origin[1] + target.height / 2f, 0)
                            try { chrome.dispatchTouchEvent(event) } finally { event.recycle() }
                        }
                        assertTrue("The actual Drive Stop control stops the Drive owner", stopped)
                    }
                    // The original tray must finish before another Private launch is admitted.
                    await("Drive Stop removes Private notification") {
                        manager.activeNotifications.none { it.tag == "lemma-private-tabs" }
                    }
                    test.runOnMainSync { PrivateTabsActivity.open(activity, page.address + "/read") }
                    visible(test, "B49 cookie=no storage=no")
                } finally {
                    test.runOnMainSync { PrivateTabsActivity.stop(context) }
                    PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "finish the Private fixture")
                    test.runOnMainSync { activity.setContentView(activity.companion) }
                }
            }
        }
    }

    fun testPersonalThenPrivateMediaAcrossStop() = playAcrossStop(privateFirst = false)

    fun testPrivateThenPersonalMediaAcrossStop() = playAcrossStop(privateFirst = true)

    private fun playAcrossStop(privateFirst: Boolean) {
        val test = instrumentation
        PersonalTabsFixture.withFreshB49Tabs(test, this::getActivity) { initial, context, _ ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                test.uiAutomation.grantRuntimePermission(context.packageName, POST_NOTIFICATIONS)
            }
            val notices = context.getSystemService(NotificationManager::class.java)
            fun trayOpen() = notices.activeNotifications.any { it.tag == "lemma-private-tabs" }
            val task = initial.taskId
            var host = initial
            val monitor = test.addMonitor(MainActivity::class.java.name, null, false)
            fun awaitPersonal() {
                PersonalTabsFixture.awaitWindow(initial, {
                    val resumed = monitor.lastActivity as? MainActivity
                    if (host.isDestroyed && resumed != null && !resumed.isDestroyed && !resumed.isFinishing &&
                        resumed.taskId == task) {
                        host = resumed
                        setActivity(resumed)
                    }
                    !host.isDestroyed && host.hasWindowFocus()
                }, "return to the live Personal window")
            }

            RootPage().use { page ->
                fun playPair(stage: String) {
                    for (privatePage in listOf(privateFirst, !privateFirst)) {
                        val profile = if (privatePage) "private" else "personal"
                        val marker = "$profile-$stage"
                        val url = page.address + "/media-" + marker
                        test.runOnMainSync {
                            if (privatePage) PrivateTabsActivity.open(host, url)
                            else assertTrue(host.tray.openPersonalAddress(url))
                        }
                        visible(test, if (privatePage) "Private, switch to Personal" else "Personal, switch to Private")
                        click(test, "Play $marker")
                        visible(test, "Played $marker")
                        if (privatePage) {
                            // Leave the Private tray alive while Personal decodes its own fresh stream.
                            test.uiAutomation.executeShellCommand("am task focus $task").use { descriptor ->
                                android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
                            }
                            awaitPersonal()
                        }
                    }
                    await("Both media owners are live") { trayOpen() }
                }

                try {
                    playPair("before")
                    // A second Strict page in the same process owns neither tray. Its live Gecko
                    // session must still be able to navigate and read its own cookie after Stop.
                    test.runOnMainSync {
                        host.startActivity(Intent().setClassName(context.packageName,
                            "org.lemma.browser.core.PrivateBrowserFixtureActivity"))
                    }
                    try {
                        visible(test, "B6:none")
                        click(test, "Seed private cookie")
                        visible(test, "B6:seeded-private")
                        test.runOnMainSync { PrivateTabsActivity.stop(context) }
                        await("Stop retires the Private tray") { !trayOpen() }
                        click(test, "Read private cookie")
                        visible(test, "B6:private")
                    } finally {
                        click(test, "Close private fixture")
                    }
                    awaitPersonal()
                    playPair("after")
                } finally {
                    try {
                        test.runOnMainSync { PrivateTabsActivity.stop(context) }
                        await("Final Stop retires the Private tray") { !trayOpen() }
                        awaitPersonal()
                    } finally {
                        test.removeMonitor(monitor)
                    }
                }
            }
        }
    }

    private fun focusPersonal(test: Instrumentation, activity: MainActivity) {
        test.uiAutomation.executeShellCommand("am task focus " + activity.taskId).use { descriptor ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
        }
        PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "return to Personal")
    }

    private fun visible(test: Instrumentation, label: String) =
        assertTrue("Missing visible " + label, PersonalTabsFixture.findControl(test, label, false, 15_000, null))

    private fun click(test: Instrumentation, label: String) =
        assertTrue("Could not click " + label, PersonalTabsFixture.findControl(test, label, true, 15_000, null))

    /** [seen] is read only after [condition] has failed for good, and adds to the message. */
    private fun await(message: String, seen: (() -> String)? = null, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (!condition() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50)
        val met = condition()
        assertTrue(if (met || seen == null) message else message + ". " + seen(), met)
    }

    /** What Android says about the killed process, for a failure's text only. docs/current/B64.md explains each answer. */
    private fun exitSeen(manager: ActivityManager, packageName: String, old: Int, killedAt: Long): String {
        // Each part is read on its own, so that one that cannot be read hides neither the others nor the failure.
        fun read(part: () -> String) = runCatching(part).getOrElse { "unreadable (" + it + ")" }
        val records = read {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) "not kept before Android 11"
            else manager.getHistoricalProcessExitReasons(packageName, old, 0).joinToString("; ") { exit ->
                "reason=" + exit.reason + " status=" + exit.status + " time=kill" +
                    String.format(Locale.ROOT, "%+d", exit.timestamp - killedAt) + "ms process=" + exit.processName +
                    " uid matches=" + (exit.realUid == Process.myUid())
            }.ifEmpty { "none" }
        }
        val named = read {
            manager.runningAppProcesses.orEmpty().filter { it.processName == packageName + ":lemma_private" }
                .joinToString { it.pid.toString() }.ifEmpty { "none" }
        }
        val kernel = read {
            try {
                Os.kill(old, 0)
                "yes"
            } catch (error: ErrnoException) {
                if (error.errno == OsConstants.ESRCH) "no" else throw error
            }
        }
        return "Exit records of pid " + old + ": " + records + ". Private pid in runningAppProcesses now: " + named +
            ". Kernel still has pid " + old + ": " + kernel
    }

    internal class RootPage : AutoCloseable {
        private val listener = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        private val site = B49RootSite(listener.localPort)
        private val storageKey = site.storageKey
        val address = site.address
        private val worker = thread(name = "B49 root fixture", isDaemon = true) {
            while (!listener.isClosed) {
                try {
                    listener.accept().use { socket ->
                        socket.soTimeout = 2_000
                        val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                        val path = site.route(reader.readLine()?.split(' ')?.getOrNull(1))
                        while (reader.readLine()?.isNotEmpty() == true) Unit
                        if (path == null) {
                            socket.getOutputStream().write(
                                "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                            return@use
                        }
                        val script = if (path == "/popup") """
                            label.textContent = 'B49 popup loaded';
                            const draft = document.createElement('input');
                            draft.setAttribute('aria-label', 'Popup draft');
                            draft.addEventListener('input', event => {
                              if (event.isTrusted && draft.value === 'Keep popup draft') label.textContent = 'B49 trusted popup edit';
                            });
                            document.body.append(draft);
                        """ else if (path == "/from-blank") """
                            label.textContent = 'B49 followed blank link';
                        """ else if (path == "/seed") """
                            document.cookie = '${site.seedCookie}';
                            localStorage.setItem('$storageKey', 'seed');
                            label.textContent = 'B49 seeded';
                        """ else """
                            const cookie = document.cookie.split('; ').includes('$storageKey=seed') ? 'yes' : 'no';
                            const storage = localStorage.getItem('$storageKey') === 'seed' ? 'yes' : 'no';
                            label.textContent = 'B49 cookie=' + cookie + ' storage=' + storage;
                        """
                        val marker = if (path == "/shared") """
                            <button type="button" onclick="document.getElementById('label').textContent='B49 live document'">Mark this page</button>
                        """ else ""
                        val body = if (path.matches(Regex("/media-(private|personal)-(before|after)"))) {
                            mediaPage(path.removePrefix("/media-"))
                        } else """
                            <!doctype html><meta name="viewport" content="width=device-width">
                            <title>B49 root</title><h1 id="label">Reading storage</h1>
                            <a href="$address/read">Read this root</a>
                            <p><a href="$address/seed">Seed this root</a></p>
                            <p><button type="button" onclick="window.open('$address/popup','','popup,width=420,height=560')">Open B49 popup</button></p>
                            $marker
                            <p><button type="button" onclick="openBlankPopup()">Open blank B49 popup</button></p>
                            <script>
                              function openBlankPopup() {
                                // The native link policy admits about:blank explicitly. Gecko replaces
                                // the provisional document when the real blank page loads.
                                const child = window.open('about:blank', '', 'popup,width=420,height=560');
                                function populate() {
                                  if (child.location.href !== 'about:blank') return;
                                  child.document.body.innerHTML = '<h1>B49 blank popup</h1>' +
                                    '<a href="$address/from-blank">Follow the blank link</a>';
                                }
                                if (child.document.readyState === 'complete') populate();
                                else child.addEventListener('load', populate, { once: true });
                              }
                              const label = document.getElementById('label');
                              $script
                            </script>
                        """.trimIndent().toByteArray(Charsets.UTF_8)
                        socket.getOutputStream().apply {
                            write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                                "Cache-Control: no-store\r\nContent-Length: " + body.size + "\r\nConnection: close\r\n\r\n")
                                .toByteArray(Charsets.US_ASCII))
                            write(body)
                            flush()
                        }
                    }
                } catch (_: IOException) {
                    // A speculative connection may close before sending headers.
                }
            }
        }

        private fun mediaPage(marker: String) = """
            <!doctype html><meta name="viewport" content="width=device-width">
            <button id="play">Play $marker</button>
            <audio id="tone" preload="none" src="http://127.0.0.1:8765/b9/tone.wav"></audio>
            <script>
              const play = document.getElementById('play');
              const tone = document.getElementById('tone');
              play.onclick = () => tone.play();
              tone.ontimeupdate = () => {
                if (!tone.paused && tone.currentTime > 0 && tone.played.length > 0) {
                  tone.pause();
                  play.textContent = 'Played $marker';
                }
              };
            </script>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        override fun close() {
            listener.close()
            worker.join(3_000)
            check(!worker.isAlive)
        }
    }
}
