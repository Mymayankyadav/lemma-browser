// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.ActivityManager
import android.app.Instrumentation
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.util.AtomicFile
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.EditText
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import junit.framework.Assert.assertFalse
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.B51AdmissionPeer
import org.lemma.browser.shell.PrivateCompanionEvent
import org.lemma.browser.shell.PrivateCompanionEventKind
import org.lemma.browser.shell.PrivateCompanionService
import org.lemma.browser.shell.PrivateCompanionTab
import org.lemma.browser.shell.PrivateTabsActivity
import org.lemma.browser.shell.R
import org.lemma.browser.shell.TabPreferences
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.ask.AskChatTransport
import org.lemma.browser.shell.ask.AskOwnerMessage
import org.lemma.browser.shell.ask.AskSayAnswer
import org.lemma.browser.shell.companion.PrivateCompanionLiveSession
import org.lemma.browser.shell.companion.PrivateCompanionRelay

/** Real UI and cross-process binder; the external endpoint alone is a synthetic live relay. */
@Suppress("DEPRECATION")
class B51PrivateCleanupFixture : GuardedBrowserFixtureTest() {
    private class Relay : PrivateCompanionRelay {
        val opened = AtomicInteger()
        val lastTab = AtomicReference<PrivateCompanionTab>()
        val active = AtomicInteger()
        val closed = AtomicInteger()
        val sent = AtomicReference<PrivateCompanionEvent?>()
        val setupRequests = AtomicInteger()
        val chatRequests = AtomicInteger()
        @Volatile var allowSetup = false
        @Volatile var replyText = "B51 live reply"
        override fun open(tab: PrivateCompanionTab, receive: (String) -> Unit): PrivateCompanionLiveSession {
            lastTab.set(tab)
            opened.incrementAndGet()
            active.incrementAndGet()
            return object : PrivateCompanionLiveSession {
                private var open = true
                override val canStartTask: Boolean get() = allowSetup
                override fun send(event: PrivateCompanionEvent): Boolean {
                    if (!open || !event.transient) return false
                    if (event.kind == PrivateCompanionEventKind.NEW_TASK) {
                        if (!canStartTask || event.text != "New task" || event.origin != null || event.context != null) return false
                        setupRequests.incrementAndGet()
                        return true
                    }
                    chatRequests.incrementAndGet()
                    sent.set(event)
                    receive(replyText)
                    return true
                }
                override fun close() {
                    if (!open) return
                    open = false
                    sent.set(null)
                    active.decrementAndGet()
                    closed.incrementAndGet()
                }
            }
        }
    }

    fun testRootRequiresTheCurrentVisiblePrivateLifetime() = fixture { test, activity, context, relay, _ ->
        // Switch an actual Personal tab to Private. Its stable ref now has a
        // newer version, so an older positive version is a valid wire value.
        test.runOnMainSync { assertTrue(activity.findViewById<View>(R.id.b49_profile_switch).performClick()) }
        visible(test, "Private, switch to Personal")
        await("the newly switched tab opens its live relay") { relay.active.get() == 1 }
        val tab = checkNotNull(relay.lastTab.get())
        assertTrue("a switch advances the profile version", tab.version > 1)
        val issued = issuedToken(tab)
        val old = tab.copy(version = tab.version - 1)
        val pid = checkNotNull(privatePid(context))
        refusedOpens(context, relay, pid, issued, tab, old, tab.copy(version = tab.version + 1))
        val previous = ask(test, activity, relay)
        val closes = relay.closed.get()
        click(test, "Stop")
        await("Stop retired the populated endpoint") { relay.active.get() == 0 && relay.closed.get() > closes }
        refusedOpens(context, relay, pid, issued, old, tab)
        emptyThread(test, activity, previous)
        assertTrue("a new lifetime may reopen the same version", relay.lastTab.get() == tab && relay.active.get() == 1)
        assertTrue("reopening mints a different token", issuedToken(tab) !== issued)

        val task = context.getSystemService(ActivityManager::class.java).appTasks.single {
            it.taskInfo.baseActivity?.className == PrivateTabsActivity::class.java.name
        }
        shell(test, "am task focus " + activity.taskId)
        PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "pause Private")
        await("the paused tab has no live endpoint") { relay.active.get() == 0 }
        refusedOpens(context, relay, pid, issued, tab)
        shell(test, "am task focus " + task.taskInfo.taskId)
        visible(test, "Private, switch to Personal")
        await("a visible resume creates a fresh lifetime") { relay.active.get() == 1 && relay.lastTab.get() == tab }
        task.finishAndRemoveTask()
        PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "close the Private task")
        await("the closed tab has no endpoint") { relay.active.get() == 0 }
        refusedOpens(context, relay, pid, issued, tab, old)
    }

    fun testNewTaskFromPrivateHomeSendsOnlySetupAndClearsTheDraft() = fixture { test, activity, context, relay, _ ->
        relay.allowSetup = true
        test.runOnMainSync { activity.tray.openTabSwitcher() }
        test.runOnMainSync { assertTrue(activity.findViewById<View>(R.id.tab_switcher_add).performClick()) }
        B49DeviceControls.clickId(test, activity, R.id.omnibox_close)
        visible(test, "Private, switch to Personal")
        B49DeviceControls.clickId(test, activity, R.id.browser_ask)
        visible(test, "Private · Not saved in Lemma")
        val draft = "B51-draft-" + UUID.randomUUID()
        assertTrue("set unsent private draft", PersonalTabsFixture.findControl(test, "Message Claude", 15_000, EditText::class.java) { node ->
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, draft)
            })
        })
        val closes = relay.closed.get()
        click(test, "New task")
        await("a single setup request closes the previous thread") {
            relay.setupRequests.get() == 1 && relay.closed.get() > closes && relay.active.get() == 1
        }
        assertTrue("setup never sent a chat message", relay.chatRequests.get() == 0 && relay.sent.get() == null)
        emptyThread(test, activity, draft)
        assertTrue(relay.setupRequests.get() == 1)
        assertAbsent(test, context, draft, checkNotNull(privatePid(context)))
    }

    fun testCloseAndStopClearPrivateThread() = fixture { test, activity, context, relay, open ->
        open()
        val question = ask(test, activity, relay)
        val pid = checkNotNull(privatePid(context))
        val panelCloses = relay.closed.get()
        click(test, "Close Companion")
        await("closing Companion revokes its prior thread") {
            relay.closed.get() > panelCloses && relay.sent.get() == null
        }
        await("the visible Private tab obtains a fresh empty relay") { relay.active.get() == 1 }
        val closes = relay.closed.get()
        B49DeviceControls.clickId(test, activity, R.id.browser_tabs)
        B49DeviceControls.clickId(test, activity, R.id.tab_switcher_overflow)
        click(test, "Close all tabs")
        PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "close private tabs")
        await("closing tabs retires the live relay") { relay.closed.get() > closes && relay.active.get() == 0 }
        assertAbsent(test, context, question, pid)
        open()
        emptyThread(test, activity, question)
        val second = askInPanel(test, relay)
        val stopCloses = relay.closed.get()
        click(test, "Stop")
        await("Stop retires the live relay") { relay.closed.get() > stopCloses && relay.active.get() == 0 }
        assertAbsent(test, context, second, checkNotNull(privatePid(context)))
        emptyThread(test, activity, second)
    }

    fun testPageAndSelectionAreTransientOwnerActions() = fixture { test, activity, context, relay, open ->
        withObservedPersonalSinks(test, activity, context) { personalUnchanged ->
            relay.allowSetup = true
            open()
            val messageQuestion = ask(test, activity, relay)
            personalUnchanged()
            assertFalse("web pages never offer task setup", PersonalTabsFixture.findControl(test, "New task", false, 500, null))
            assertTrue("redacted page capture becomes available", PersonalTabsFixture.findControl(test,
                "Ask about this page", 15_000, null) { it.isEnabled })
            val firstCloses = relay.closed.get()
            click(test, "Close Companion")
            await("page context starts with a new thread after panel close") {
                relay.closed.get() > firstCloses && relay.active.get() == 1
            }
            B49DeviceControls.clickId(test, activity, R.id.browser_menu)
            click(test, "Ask about this page")
            visible(test, "Page attached")
            val pageQuestion = askInPanel(test, relay, PrivateCompanionEventKind.ASK_PAGE)
            assertTrue("visible page text sent", relay.sent.get()?.context?.contains("B49 cookie=no storage=no") == true)
            personalUnchanged()
            val pageCloses = relay.closed.get()
            click(test, "Close Companion")
            await("page context is erased before the next selection") {
                relay.closed.get() > pageCloses && relay.sent.get() == null && relay.active.get() == 1
            }
            B49DeviceControls.longPress(test, "B49 cookie=no storage=no")
            clickSelectionAsk(test, context)
            visible(test, "Selection attached")
            val selectionQuestion = askInPanel(test, relay, PrivateCompanionEventKind.SELECTION)
            personalUnchanged()
            val pid = checkNotNull(privatePid(context))
            click(test, "Stop")
            await("Stop clears context and messages") { relay.active.get() == 0 && relay.sent.get() == null }
            assertAbsent(test, context, messageQuestion, pid)
            assertAbsent(test, context, pageQuestion, pid)
            assertAbsent(test, context, selectionQuestion, pid)
            personalUnchanged()
        }
    }

    fun testLinePrivateLinkOffersOnlyTransientActionsAndLeavesEveryRoomTableAlone() {
        val test = instrumentation
        PersonalTabsFixture.withFreshB49Tabs(test, this::getActivity) { activity, context, _ ->
            val look = BrowserChromePreferences(activity)
            val line = look.lineLook
            val tabs = TabPreferences(context)
            val groups = tabs.tabGroupsEnabled
            val relay = Relay()
            try {
                test.runOnMainSync {
                    look.lineLook = true
                    tabs.tabGroupsEnabled = true
                }
                PrivateCompanionService.installRelay(context, relay).use {
                    B49ProfilesFixture.RootPage().use { page ->
                        PersonalReturn(test, activity, context).use {
                            test.runOnMainSync { PrivateTabsActivity.open(activity, page.address + "/popup") }
                            visible(test, "B49 popup loaded")
                            await("The Private page has a live relay") { relay.active.get() == 1 }
                            val room = B69RoomSnapshot(test, context)
                            val newPage = context.getString(R.string.line_new_page)
                            val askLink = context.getString(R.string.line_ask_link)
                            val openHere = context.getString(R.string.line_open_here)
                            val group = "Open in new tab in group"
                            val copyText = "Copy link text"
                            val copy = context.getString(R.string.line_context_copy)
                            val share = context.getString(R.string.line_share)
                            val rows = listOf(newPage, openHere, askLink, group, copyText, copy, share)
                            val writes = listOf(R.string.line_as_personal, R.string.line_read_later, R.string.line_save)
                            var source = "B49 popup loaded"
                            fun choose(label: String) {
                                B49DeviceControls.longPress(test, "Read this root")
                                visible(test, newPage)
                                for (row in rows) visible(test, row)
                                for (id in writes) {
                                    assertFalse("Private link offered " + context.getString(id),
                                        PersonalTabsFixture.findControl(test, context.getString(id), false, 100, null))
                                }
                                click(test, label)
                                await("Private link popup was dismissed for $label") {
                                    !PersonalTabsFixture.findControl(test, newPage, false, 100, null)
                                }
                            }
                            // Ask before navigation. The different source and destination expose an accidental page leak.
                            choose(askLink)
                            visible(test, relay.replyText)
                            val event = checkNotNull(relay.sent.get())
                            assertTrue("Only the link words and destination left the Private page",
                                event.transient && event.kind == PrivateCompanionEventKind.MESSAGE &&
                                    event.origin == null && event.context == null &&
                                    event.text == "Read this root\n${page.address}/read" && relay.chatRequests.get() == 1)
                            room.unchanged(askLink)
                            click(test, "Close Companion")
                            await("Closing the reply clears the transient event") {
                                relay.active.get() == 1 && relay.sent.get() == null
                            }
                            for (label in listOf(copyText, copy, newPage, group, openHere)) {
                                choose(label)
                                if (label == group) click(test, context.getString(R.string.switcher_create_group))
                                if (label == openHere) source = "B49 cookie=no storage=no"
                                visible(test, source)
                                room.unchanged(label)
                            }
                            choose(share)
                            // Inspect the system chooser. Never select an external recipient.
                            await("Share opened a system surface") {
                                test.uiAutomation.rootInActiveWindow?.packageName?.toString()?.let {
                                    it != context.packageName
                                } == true
                            }
                            room.unchanged(share)
                            assertTrue("Dismiss the chooser", test.uiAutomation.performGlobalAction(
                                android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK))
                        }
                    }
                }
            } finally {
                test.runOnMainSync {
                    tabs.tabGroupsEnabled = groups
                    look.lineLook = line
                }
            }
        }
    }

    fun testClosingPrivateTaskClearsItsPopulatedThread() = fixture { test, activity, context, relay, open ->
        relay.replyText = "B51-answer-" + UUID.randomUUID()
        open()
        val question = ask(test, activity, relay)
        val answer = relay.replyText
        val pid = checkNotNull(privatePid(context))
        val manager = context.getSystemService(ActivityManager::class.java)
        val task = manager.appTasks.single {
            it.taskInfo.baseActivity?.className == PrivateTabsActivity::class.java.name
        }
        val taskId = task.taskInfo.taskId
        assertTrue("close the Private task, not the Personal host", taskId != activity.taskId)
        assertTrue("the thread is populated when Android closes its tabs",
            relay.active.get() == 1 && relay.sent.get()?.text == question)
        visible(test, question)
        visible(test, answer)
        val closes = relay.closed.get()
        // Finish the actual foreground tab host. No panel Close, Stop, switcher,
        // background action or synthetic lease reset precedes this lifecycle event.
        task.finishAndRemoveTask()
        PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "return after closing the Private task")
        await("Android removed the Private task and retired its live thread") {
            manager.appTasks.none { it.taskInfo.taskId == taskId } &&
                relay.closed.get() > closes && relay.active.get() == 0 && relay.sent.get() == null
        }
        assertAbsent(test, context, question, pid)
        assertAbsent(test, context, answer, pid)
        open()
        emptyThread(test, activity, question, answer)
    }

    fun testPrivateProcessDeathClearsPrivateThread() = fixture { test, activity, context, relay, open ->
        open()
        val question = ask(test, activity, relay)
        val retired = checkNotNull(relay.lastTab.get())
        val issued = issuedToken(retired)
        val pid = checkNotNull(privatePid(context))
        assertTrue(pid != Process.myPid())
        val closes = relay.closed.get()
        Process.killProcess(pid)
        await("private process dies and its live binder closes") {
            privatePid(context) != pid && relay.closed.get() > closes && relay.active.get() == 0
        }
        assertAbsent(test, context, question, pid)
        PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "return after private process death")
        open()
        emptyThread(test, activity, question)
        val replacement = checkNotNull(privatePid(context))
        assertTrue("new process", replacement != pid)
        assertFalse("process death invalidated the issued token", issued.isBinderAlive)
        val fresh = issuedToken(checkNotNull(relay.lastTab.get()))
        assertTrue("the replacement process has a different token", fresh !== issued)
        refusedOpens(context, relay, replacement, fresh, retired)
    }

    // BB113: GeckoView 145 runs one app-wide GPU service. Its child serves only the runtime that started it and
    // answers any other runtime "busy", logging "different GeckoRuntime owner", and the asking runtime retries
    // without a pause. Start Private fresh beside a Personal runtime that already runs the GPU process: neither
    // runtime may be refused an app-wide service. The CI flood began about five seconds after Private started,
    // so the check watches the log for ten seconds after the Private page is shown.
    fun testPrivateBesidePersonalLeavesTheGpuServiceToPersonal() = fixture { test, _, context, _, open ->
        privatePid(context)?.let { stale ->
            Process.killProcess(stale)
            await("an earlier Private process ends before the check") { privatePid(context) != stale }
        }
        await("the Personal runtime runs the app's GPU process") { appProcess(context, ":gpu") != null }
        val since = System.currentTimeMillis()
        open()
        val pid = checkNotNull(privatePid(context)) { "Private did not start its own process" }
        SystemClock.sleep(10_000)
        assertTrue("Private kept its process for the whole check", privatePid(context) == pid)
        val refusals = shell(test, "logcat -d -v epoch -T " + logcatTime(since) + " -s ServiceChildProcess:W")
            .lineSequence().count { it.contains("This process belongs to a different GeckoRuntime owner") }
        assertTrue("A runtime was refused an app-wide Gecko service $refusals times", refusals == 0)
    }

    fun testLockClearsPrivateThread() = fixture { test, activity, context, relay, open ->
        val prefs = TabPreferences(context)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        // This is the dedicated clean CI emulator, never a user's handset.
        assertFalse("Fixture requires the clean emulator without a credential", keyguard.isDeviceSecure)
        val pin = "853194"
        try {
            shell(test, "locksettings set-pin " + pin)
            await("test credential installed") { keyguard.isDeviceSecure }
            assertTrue(prefs.setLockPrivateTabs(true))
            open()
            val question = ask(test, activity, relay)
            val pid = checkNotNull(privatePid(context))
            val closes = relay.closed.get()
            val locked = checkNotNull(relay.lastTab.get())
            val issued = issuedToken(locked)
            val manager = context.getSystemService(ActivityManager::class.java)
            val privateTask = manager.appTasks.single {
                it.taskInfo.baseActivity?.className == PrivateTabsActivity::class.java.name
            }.taskInfo.taskId
            shell(test, "am task focus " + activity.taskId)
            PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "leave private to lock it")
            await("lock clears the live binder") { relay.closed.get() > closes && relay.active.get() == 0 }
            shell(test, "am task focus " + privateTask)
            visible(test, context.getString(R.string.private_tab_lock_title))
            refusedOpens(context, relay, pid, issued, locked)
            assertFalse(PersonalTabsFixture.findControl(test, question, false, 500, null))
            assertAbsent(test, context, question, pid)
            // Unlock the actual platform credential prompt, then re-open a tab. No fake lock bypass.
            click(test, context.getString(R.string.private_tab_lock_unlock))
            awaitFixturePinPrompt(test)
            shell(test, "input text " + pin)
            shell(test, "input keyevent 66")
            await("private tab is truly foreground and unlocked after platform credential") {
                test.uiAutomation.rootInActiveWindow?.packageName?.toString() == context.packageName &&
                    PersonalTabsFixture.findControl(test, "Private, switch to Personal", false, 100, null) &&
                    !PersonalTabsFixture.findControl(test, context.getString(R.string.private_tab_lock_title), false, 100, null)
            }
            B49DeviceControls.clickId(test, activity, R.id.browser_ask)
            visible(test, "Private · Not saved in Lemma")
            assertFalse(PersonalTabsFixture.findControl(test, question, false, 500, null))
            assertTrue(relay.sent.get() == null)
            assertTrue("unlock permits the same version in a new lifetime",
                relay.active.get() == 1 && relay.lastTab.get() == locked)
            assertTrue("unlock rotates the token", issuedToken(locked) !== issued)
            refusedOpens(context, relay, pid, issued, locked)
        } finally {
            prefs.setLockPrivateTabs(false)
            shell(test, "locksettings clear --old " + pin)
        }
    }

    // Read only the opaque client handle from this fixture's genuine active
    // endpoint. No production test hook, grant creation or message inspection.
    private fun issuedToken(tab: PrivateCompanionTab): IBinder {
        val type = PrivateCompanionService::class.java
        val service = checkNotNull(type.getDeclaredField("instance").apply { isAccessible = true }.get(null))
        val sessions = type.getDeclaredField("sessions").apply { isAccessible = true }.get(service) as Map<*, *>
        return synchronized(sessions) {
            val endpoint = checkNotNull(sessions[tab.ref])
            endpoint.javaClass.getDeclaredField("client").apply { isAccessible = true }.get(endpoint) as IBinder
        }
    }

    /** Perform OPEN from the same UID and dedicated PID through a second
     * client. Refusals must precede any call to the accepting host relay. */
    private fun refusedOpens(context: Context, relay: Relay, pid: Int, issued: IBinder,
                             vararg tabs: PrivateCompanionTab) {
        val opened = relay.opened.get()
        val closed = relay.closed.get()
        val active = relay.active.get()
        val peer = AtomicReference<IBinder>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) { peer.set(service) }
            override fun onServiceDisconnected(name: ComponentName) { peer.set(null) }
        }
        val intent = Intent(context, B51AdmissionPeer::class.java)
        assertTrue("bind independent client", context.bindService(intent, connection, Context.BIND_AUTO_CREATE))
        try {
            await("the independent client connected") { peer.get() != null }
            for (tab in tabs) {
                val data = Parcel.obtain()
                val result = Parcel.obtain()
                try {
                    data.writeInterfaceToken(B51AdmissionPeer.DESCRIPTOR)
                    data.writeString(tab.ref)
                    data.writeInt(tab.version)
                    data.writeStrongBinder(issued)
                    assertTrue("real peer transaction", checkNotNull(peer.get()).transact(B51AdmissionPeer.CHECK, data, result, 0))
                    result.readException()
                    assertTrue("same app UID", result.readInt() == Process.myUid())
                    assertTrue("actual dedicated process", result.readInt() == pid && pid != Process.myPid())
                    assertTrue("replaying a genuinely issued token denied", result.readInt() == 1)
                    assertTrue("fresh OPEN without proof denied", result.readInt() == 1)
                    assertTrue("actual authority became ready", result.readInt() == 1)
                    assertTrue("caller-supplied token still denied after readiness", result.readInt() == 1)
                    assertTrue("replayed OPEN denied", result.readInt() == 1)
                    assertTrue("no capability or trailing data", result.dataAvail() == 0)
                } finally {
                    data.recycle()
                    result.recycle()
                }
            }
            assertTrue("no unauthorized relay opened", relay.opened.get() == opened)
            assertTrue("no current relay was replaced", relay.active.get() == active && relay.closed.get() == closed)
        } finally {
            context.unbindService(connection)
        }
    }

    // Both the browser toolbar and the selection bar expose "Ask". Only the latter
    // owns the live Gecko selection. Keep this search inside the sample window.
    private fun clickSelectionAsk(test: Instrumentation, context: Context) {
        val automation = test.uiAutomation
        val original = automation.serviceInfo.flags
        val toolbar = context.resources.getResourceName(R.id.browser_selection_toolbar)
        try {
            automation.serviceInfo = automation.serviceInfo.apply {
                flags = original or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            }
            assertTrue("Ask in the selection toolbar", PersonalTabsFixture.findMatchingControl(test, 15_000, null) { node ->
                node.viewIdResourceName == toolbar && node.findAccessibilityNodeInfosByText("Ask").any {
                    it.packageName?.toString() == context.packageName && it.className?.toString() == Button::class.java.name &&
                        it.text?.toString() == "Ask" && it.isVisibleToUser && it.isEnabled && it.isClickable &&
                        it.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }
            })
        } finally {
            automation.serviceInfo = automation.serviceInfo.apply { flags = original }
        }
    }

    // The API 35 emulator's BiometricPrompt is owned by SystemUI. Browser
    // helpers deliberately reject that window. Accept only the native prompt.
    private fun awaitFixturePinPrompt(test: Instrumentation) {
        val systemUi = "com.android.systemui"
        var switched = false
        val deadline = SystemClock.elapsedRealtime() + 20_000
        do {
            val root = test.uiAutomation.rootInActiveWindow
            if (root != null && root.packageName?.toString() == systemUi) {
                val field = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                if (field != null && field.packageName?.toString() == systemUi && field.isVisibleToUser &&
                    field.isEditable && field.isPassword) return
                if (!switched) {
                    val alternative = root.findAccessibilityNodeInfosByText("Use PIN").singleOrNull {
                        it.packageName?.toString() == systemUi && it.text?.toString() == "Use PIN" &&
                            it.isVisibleToUser && it.isEnabled && it.isClickable
                    }
                    if (alternative != null) {
                        assertTrue("SystemUI PIN alternative", alternative.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                        switched = true
                    }
                }
            }
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < deadline)
        throw AssertionError("Expected the focused SystemUI credential field on the clean emulator")
    }

    private fun fixture(run: (Instrumentation, MainActivity, Context, Relay, () -> Unit) -> Unit) {
        val test = instrumentation
        PersonalTabsFixture.withFreshB49Tabs(test, this::getActivity) { activity, context, _ ->
            val relay = Relay()
            PrivateCompanionService.installRelay(context, relay).use {
                B49ProfilesFixture.RootPage().use { page ->
                    val open = {
                        test.runOnMainSync { PrivateTabsActivity.open(activity, page.address + "/read") }
                        visible(test, "Private, switch to Personal")
                        visible(test, "B49 cookie=no storage=no")
                    }
                    PersonalReturn(test, activity, context).use {
                        run(test, activity, context, relay, open)
                    }
                }
            }
        }
    }

    private inner class PersonalReturn(
        private val test: Instrumentation,
        private val initial: MainActivity,
        private val context: Context,
    ) : AutoCloseable {
        private var host = initial
        private var task = -1

        init {
            test.runOnMainSync { task = host.taskId }
            check(task >= 0) { "The Personal host must own a live task" }
        }

        private val monitor = test.addMonitor(MainActivity::class.java.name, null, false)
        private var state = "unobserved"

        // As in the Private save fixture, Android may recreate the stopped
        // Personal activity. Only its live replacement in the same task qualifies.
        private fun hasPersonalFocus(): Boolean {
            if (host.isDestroyed) {
                val resumed = monitor.lastActivity as? MainActivity
                if (resumed != null && !resumed.isDestroyed && !resumed.isFinishing && resumed.taskId == task) {
                    host = resumed
                    setActivity(resumed) // Destroy the live host before the Personal stores are reset.
                }
            }
            val destroyed = host.isDestroyed
            val finishing = host.isFinishing
            val sameTask = host.taskId == task
            val focused = host.hasWindowFocus()
            state = "originalDestroyed=${initial.isDestroyed} destroyed=$destroyed finishing=$finishing sameTask=$sameTask focused=$focused"
            return !destroyed && !finishing && sameTask && focused
        }

        override fun close() {
            // use preserves a failed test as the primary error if cleanup also fails.
            AutoCloseable { test.removeMonitor(monitor) }.use {
                test.runOnMainSync { PrivateTabsActivity.stop(context) }
                try {
                    PersonalTabsFixture.awaitWindow(host, ::hasPersonalFocus, "finish private fixture")
                } catch (failure: Throwable) {
                    failure.addSuppressed(AssertionError("B51 Personal return: $state"))
                    throw failure
                }
            }
        }
    }

    private fun ask(test: Instrumentation, activity: MainActivity, relay: Relay): String {
        B49DeviceControls.clickId(test, activity, R.id.browser_ask)
        visible(test, "Private · Not saved in Lemma")
        visible(test, "Like any external chat, Claude may retain information it processes under its own settings.")
        return askInPanel(test, relay)
    }

    private fun askInPanel(test: Instrumentation, relay: Relay,
                           kind: PrivateCompanionEventKind = PrivateCompanionEventKind.MESSAGE): String {
        val question = "B51-" + UUID.randomUUID().toString()
        assertTrue("set private composer text", PersonalTabsFixture.findControl(test, "Message Claude", 15_000, EditText::class.java) { node ->
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, question)
            })
        })
        click(test, "Send")
        visible(test, relay.replyText)
        assertTrue("actual transient event reached the live relay", relay.sent.get()?.let {
            it.transient && it.text == question && it.kind == kind &&
                (kind == PrivateCompanionEventKind.MESSAGE || (!it.context.isNullOrBlank() && !it.origin.isNullOrBlank()))
        } == true)
        assertTrue("question visible only in the live thread", PersonalTabsFixture.findControl(test, question, false, 15_000, null))
        return question
    }

    private fun emptyThread(test: Instrumentation, activity: MainActivity, previous: String,
                            previousAnswer: String = "B51 live reply") {
        B49DeviceControls.clickId(test, activity, R.id.browser_ask)
        visible(test, "Private · Not saved in Lemma")
        assertFalse("old question not restored", PersonalTabsFixture.findControl(test, previous, false, 500, null))
        assertFalse("old answer not restored", PersonalTabsFixture.findControl(test, previousAnswer, false, 500, null))
    }

    /** Exercise Personal's real pin action before observing its actual saved-list destination. */
    private fun withObservedPersonalSinks(test: Instrumentation, activity: MainActivity, context: Context,
                                         run: (() -> Unit) -> Unit) {
        val store = AtomicFile(File(context.noBackupFilesDir, "lemma-pinned-answers.v1.json"))
        val original = try { store.readFully() } catch (_: FileNotFoundException) { null }
        val control = "B51 Personal saved control " + UUID.randomUUID()
        val personalSends = AtomicInteger()
        var personalReceive: ((AskSayAnswer) -> Unit)? = null
        val chat = object : AskChatTransport {
            override val sessionId = "b51-personal-saved-control"
            override fun sendOwnerMessage(event: AskOwnerMessage, complete: (Boolean) -> Unit) {
                personalSends.incrementAndGet()
                complete(true)
            }
            override fun observeSay(receive: (AskSayAnswer) -> Unit): AutoCloseable {
                personalReceive = receive
                return AutoCloseable { personalReceive = null }
            }
        }
        try {
            test.runOnMainSync {
                activity.tray.setAttachedAskChat(chat, "ChatGPT")
                checkNotNull(personalReceive).invoke(AskSayAnswer(control, emptyList(), control,
                    provider = "ChatGPT", question = "Personal saved-list control"))
            }
            visible(test, control)
            click(test, context.getString(R.string.b47i_pin_answer))
            // AtomicFile.openRead can delete the writer's .new when a saved list already exists.
            // The button changes only after the pin worker returns. Verify the actual file too.
            val started = SystemClock.elapsedRealtime()
            val confirmed = PersonalTabsFixture.findControl(test, context.getString(R.string.b47i_unpin_answer),
                false, 20_000, Button::class.java)
            val state = "priorList=${original != null} elapsedMs=${SystemClock.elapsedRealtime() - started}"
            assertTrue("Personal pin did not show Unpin answer ($state)", confirmed)
            val saved = store.readFully()
            assertTrue("the real Personal pin action writes its saved-list record ($state)",
                String(saved, Charsets.UTF_8).contains(control))
            click(test, context.getString(R.string.ask_dismiss))
            val transport = personalTransportState(test, activity)
            run {
                test.waitForIdleSync()
                assertTrue("Private events never reach the Personal saved list", store.readFully().contentEquals(saved))
                assertTrue("Private events never use the Personal attached chat", personalSends.get() == 0)
                assertTrue("Private messages, page text and selections never use the Personal transport",
                    personalTransportState(test, activity) == transport)
            }
        } finally {
            test.runOnMainSync { activity.tray.setAttachedAskChat(null) }
            if (original == null) store.delete()
            else {
                val output = store.startWrite()
                try { output.write(original); store.finishWrite(output) }
                catch (failure: Exception) { store.failWrite(output); throw failure }
            }
        }
    }

    private fun personalTransportState(test: Instrumentation, activity: MainActivity): List<Any> =
        B34CompanionFixture.onUi(test) {
            val personal = checkNotNull(activity.companionFixture)
            listOf(personal.authorizations, personal.captureRequests.toList(), personal.prompts.toList(),
                personal.messages.mapValues { it.value.toString() }, personal.uploads.mapValues { it.value.toString() })
        }

    private fun appProcess(context: Context, suffix: String): Int? =
        context.getSystemService(ActivityManager::class.java).runningAppProcesses?.singleOrNull {
            it.uid == Process.myUid() && it.processName == context.packageName + suffix
        }?.pid

    // logcat -T takes seconds since the epoch with milliseconds; -v epoch prints the same clock.
    private fun logcatTime(millis: Long): String =
        String.format(java.util.Locale.ROOT, "%d.%03d", millis / 1000, millis % 1000)

    private fun privatePid(context: Context): Int? =
        context.getSystemService(ActivityManager::class.java).runningAppProcesses?.singleOrNull {
            it.uid == Process.myUid() && it.processName == context.packageName + ":lemma_private"
        }?.pid

    private fun assertAbsent(test: Instrumentation, context: Context, text: String, privatePid: Int) {
        val roots = listOf(File(context.applicationInfo.dataDir), context.createDeviceProtectedStorageContext().filesDir.parentFile,
            context.getExternalFilesDir(null)).filterNotNull().distinct()
        val encodings = listOf(Charsets.UTF_8, Charsets.UTF_16LE, Charsets.UTF_16BE).map { text.toByteArray(it) }
        for (root in roots) {
            if (!root.exists()) continue
            root.walkTopDown().onEnter { !java.nio.file.Files.isSymbolicLink(it.toPath()) }
                .filter { it.isFile && !java.nio.file.Files.isSymbolicLink(it.toPath()) }.forEach { file ->
                    for (needle in encodings) {
                        assertFalse("Private question persisted in app storage", contains(file, needle))
                    }
                }
        }
        for (pid in setOf(Process.myPid(), privatePid)) {
            assertFalse("Private question leaked to process logs", shell(test, "logcat -d --pid=" + pid).contains(text))
        }
    }

    // A streaming match includes database pages, WALs, XML preferences and caches, across buffer boundaries.
    private fun contains(file: File, needle: ByteArray): Boolean {
        if (!file.exists()) return false
        return try {
            file.inputStream().buffered().use { input ->
                var matched = 0
                val prefix = IntArray(needle.size)
                for (i in 1 until needle.size) {
                    var j = prefix[i - 1]
                    while (j > 0 && needle[i] != needle[j]) j = prefix[j - 1]
                    if (needle[i] == needle[j]) j++
                    prefix[i] = j
                }
                val buffer = ByteArray(65536)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) return@use false
                    for (i in 0 until count) {
                        while (matched > 0 && buffer[i] != needle[matched]) matched = prefix[matched - 1]
                        if (buffer[i] == needle[matched]) matched++
                        if (matched == needle.size) return@use true
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                false
            }
        } catch (gone: java.io.FileNotFoundException) {
            if (file.exists()) throw gone else false
        }
    }

    private fun shell(test: Instrumentation, command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(test.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }

    private fun click(test: Instrumentation, label: String) = B49DeviceControls.click(test, label)
    private fun visible(test: Instrumentation, label: String) = B49DeviceControls.visible(test, label)

    private fun await(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 20_000
        while (!condition() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100)
        assertTrue(message, condition())
    }
}
