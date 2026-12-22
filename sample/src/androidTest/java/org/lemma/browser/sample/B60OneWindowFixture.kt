// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.ActivityManager
import android.app.Instrumentation
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import java.io.File
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertFalse
import junit.framework.Assert.assertTrue
import org.lemma.browser.agent.AndroidDriveScheduler
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.DriveState
import org.lemma.browser.approvals.DriveChrome
import org.lemma.browser.approvals.LemmaTokens
import org.lemma.browser.shell.B51AdmissionPeer
import org.lemma.browser.shell.PrivateCompanionEvent
import org.lemma.browser.shell.PrivateCompanionService
import org.lemma.browser.shell.PrivateCompanionTab
import org.lemma.browser.shell.PrivateTabsActivity
import org.lemma.browser.shell.PrivateWindowActivity
import org.lemma.browser.shell.R
import org.lemma.browser.shell.companion.PrivateCompanionLiveSession
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.companion.PrivateCompanionRelay

/**
 * Personal and Private share an Android task and stay two processes. Each older check that needs a separate Private
 * task has its one-window form here.
 */
@Suppress("DEPRECATION")
class B60OneWindowFixture : B60Fixture() {
    // One task, one window of each kind

    fun testBothWindowsStayInOneTaskAndOneRecentsEntry() = oneWindow { test, activity, context, page ->
        open(test, activity, page.address + "/read")
        val pid = checkNotNull(privatePid(context))
        assertTrue("Private still has its own process", pid != Process.myPid())
        repeat(3) { round ->
            val task = onlyTask(context).taskInfo
            assertEquals("round $round: the browser's own task", activity.taskId, task.taskId)
            assertEquals(MainActivity::class.java.name, task.baseActivity?.className)
            assertEquals("round $round: one window of each kind", 2, task.numActivities)
            assertEquals(PRIVATE, task.topActivity?.className)
            assertEquals("Recents shows this task", 0,
                task.baseIntent.flags and Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
            toPersonal(test, activity)
            assertEquals("round $round: Personal came forward in the same task", activity.taskId,
                onlyTask(context).taskInfo.taskId)
            // The one-use receiver between the windows closes itself.
            await("round $round: still one window of each kind") { onlyTask(context).taskInfo.numActivities == 2 }
            toPrivate(test, activity)
            assertEquals("round $round: the same Private process and tabs", pid, privatePid(context))
        }
    }

    /** The owner turns the setting for new tabs off while a Private window is open. */
    fun testAnOpenPrivateWindowOutlivesItsSetting() = oneWindow { test, activity, context, page ->
        open(test, activity, page.address + "/read")
        val pid = checkNotNull(privatePid(context))
        toPersonal(test, activity)
        test.runOnMainSync { BrowserChromePreferences(context).privateByDefault = false }
        toPrivate(test, activity)
        visible(test, "B49 cookie=no storage=no")
        assertEquals("the same Private window", pid, privatePid(context))
        assertEquals("in the same task", 2, onlyTask(context).taskInfo.numActivities)
        // The control beside the star, not the list: Personal has to take the switch although its setting is off.
        B49DeviceControls.click(test, "Private, switch to Personal")
        PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "switch to Personal with the setting off")
    }

    /** The browser opened with the setting off. Turning it on needs no restart. */
    fun testTheSettingJoinsTheWindowsOfAnOpenBrowser() = oneWindow(newTabsPrivate = false) { test, activity, context, page ->
        test.runOnMainSync { BrowserChromePreferences(context).privateByDefault = true }
        open(test, activity, page.address + "/read")
        assertEquals("one task for both", activity.taskId, onlyTask(context).taskInfo.taskId)
        toPersonal(test, activity)
        toPrivate(test, activity)
        assertEquals(2, onlyTask(context).taskInfo.numActivities)
    }

    // The checks above are worth nothing if they accept a second task.

    /** Without the one window, Private opens a task of its own, as on a host that did not opt in. */
    fun testASeparatePrivateTaskFailsTheTaskCheck() = oneWindow { test, activity, context, page ->
        test.runOnMainSync { BrowserChromePreferences(context).oneWindow = false }
        open(test, activity, page.address + "/read")
        assertRefused(context, PrivateTabsActivity::class.java.name)
    }

    fun testOnlyEntriesWithoutWindowsAreRemovedBeforeACase() = oneWindow { test, activity, context, _ ->
        val other = B31PageToolsHostActivity::class.java
        val second = test.startActivitySync(Intent(context, other)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK))
        try {
            assertTrue("a task of its own", second.taskId != activity.taskId)
            removeEmptyTasks(context)
            assertRefused(context, other.name)
        } finally {
            PersonalTabsFixture.finishAndAwaitDestruction(second)
        }
        // Its entry stays without a window. A case that leaves one during its own run has to fail.
        assertRefused(context, other.name)
        removeEmptyTasks(context)
        assertEquals("the browser's task stays", activity.taskId, onlyTask(context).taskInfo.taskId)
    }

    private fun assertRefused(context: Context, second: String) {
        val failure = runCatching { onlyTask(context) }.exceptionOrNull()
        assertTrue("two tasks passed as one, or the failure does not name $second: $failure",
            failure is AssertionError && second in failure.message.orEmpty())
    }

    fun testManifestKeepsThePairReorderable() = oneWindow { _, activity, context, _ ->
        val window = context.packageManager.getActivityInfo(ComponentName(context, PrivateWindowActivity::class.java), 0)
        val browser = context.packageManager.getActivityInfo(activity.componentName, 0)
        assertEquals(ActivityInfo.LAUNCH_SINGLE_TOP, window.launchMode)
        assertEquals("both windows name the same task", browser.taskAffinity, window.taskAffinity)
        assertEquals(context.packageName + ":lemma_private", window.processName)
        assertEquals(ActivityInfo.PERSIST_NEVER, window.persistableMode)
        assertFalse(window.exported)
    }

    fun testOnlyThePrivateWindowIsProtected() = oneWindow { test, activity, _, page ->
        assertFalse("Personal can be captured", secure(test, MainActivity::class.java.name))
        open(test, activity, page.address + "/read")
        assertTrue("Private cannot", secure(test, PRIVATE))
        toPersonal(test, activity)
        awaitUnprotectedPersonal(test, "Personal is not protected because of it")
        assertTrue("Private stays protected behind Personal", secure(test, PRIVATE))
        assertFalse("and Personal stays as it is", secure(test, MainActivity::class.java.name))
    }

    fun testBackReturnsToTheOtherWindowWithoutClosingIt() = oneWindow { test, activity, context, page ->
        open(test, activity, page.address + "/read")
        val pid = privatePid(context)
        test.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "go Back from Private to Personal")
        toPrivate(test, activity)
        visible(test, "B49 cookie=no storage=no")
        assertEquals("the page is the live one", pid, privatePid(context))
    }

    /** The one-window form of FixtureTest#testB29PrivateDirectOpenRetainsTabsAlongsideNativeHome. */
    fun testDirectOpenKeepsTabsAlongsideNativeHome() = oneWindow { test, activity, _, page ->
        open(test, activity, page.address + "/read")
        B49DeviceControls.clickId(test, activity, R.id.browser_tabs)
        awaitOwnCards(test, activity, 1)
        B49DeviceControls.clickId(test, activity, R.id.tab_switcher_add)
        B49DeviceControls.clickId(test, activity, R.id.browser_tabs)
        awaitOwnCards(test, activity, 2)
        B49DeviceControls.clickId(test, activity, R.id.tab_switcher_personal)
        PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "return with two Private tabs open")
        test.runOnMainSync { PrivateTabsActivity.openSwitcher(activity, page.address + "/read") }
        awaitOwnCards(test, activity, 2)
        B49DeviceControls.clickId(test, activity, R.id.tab_switcher_tab)
        visible(test, "B49 cookie=no storage=no")
    }

    // The lock: changing windows is not leaving, everything else is

    fun testLockFollowsTheBrowserAndNotTheWindow() = oneWindow { test, activity, context, page ->
        withPin(test, context) {
            open(test, activity, page.address + "/read")
            toPersonal(test, activity)
            SystemClock.sleep(4_000) // Longer than any switch may take.
            toPrivate(test, activity)
            assertFalse("a change of windows by Lemma keeps Private open", locked(test, context, 1_000))
            visible(test, "B49 cookie=no storage=no")

            toPersonal(test, activity)
            shell(test, "input keyevent KEYCODE_HOME")
            await("Lemma left the screen") { !onMain(test, activity::hasWindowFocus) }
            shell(test, "am task focus " + activity.taskId)
            PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "return to Lemma")
            B49DeviceControls.clickId(test, activity, R.id.browser_tabs)
            B49DeviceControls.clickId(test, activity, R.id.tab_switcher_private)
            assertTrue("leaving from Personal locks Private too", locked(test, context, 15_000))
        }
    }

    fun testHomeFromPrivateLocksIt() = oneWindow { test, activity, context, page ->
        withPin(test, context) {
            open(test, activity, page.address + "/read")
            shell(test, "input keyevent KEYCODE_HOME")
            await("Lemma left the screen") { !packageInFront(test, context) }
            shell(test, "am task focus " + activity.taskId)
            assertTrue(locked(test, context, 15_000))
        }
    }

    /** The one-window form of B51PrivateCleanupFixture#testLockClearsPrivateThread. */
    fun testLockClearsPrivateThread() = withRelay { test, activity, context, relay, open ->
        withPin(test, context) {
            open()
            val question = ask(test, activity, relay)
            val pid = checkNotNull(privatePid(context))
            val tab = checkNotNull(relay.lastTab.get())
            val issued = issuedToken(tab)
            val closes = relay.closed.get()
            shell(test, "input keyevent KEYCODE_HOME")
            await("the lock clears the live binder") { relay.closed.get() > closes && relay.active.get() == 0 }
            shell(test, "am task focus " + activity.taskId)
            assertTrue(locked(test, context, 15_000))
            refusedOpen(context, relay, pid, issued, tab)
            assertFalse(PersonalTabsFixture.findControl(test, question, false, 500, null))
        }
    }

    /** The one-window form of B51PrivateCleanupFixture#testRootRequiresTheCurrentVisiblePrivateLifetime. */
    fun testAHiddenPrivateWindowHasNoLiveEndpoint() = withRelay { test, activity, context, relay, open ->
        open()
        val question = ask(test, activity, relay)
        val tab = checkNotNull(relay.lastTab.get())
        val pid = checkNotNull(privatePid(context))
        val closes = relay.closed.get()
        click(test, "Close Companion")
        await("the visible tab has a fresh endpoint") { relay.closed.get() > closes && relay.active.get() == 1 }
        val issued = issuedToken(tab)
        toPersonal(test, activity)
        await("the hidden tab has no live endpoint") { relay.active.get() == 0 }
        refusedOpen(context, relay, pid, issued, tab)
        toPrivate(test, activity)
        await("a visible return creates a fresh lifetime") { relay.active.get() == 1 && relay.lastTab.get() == tab }
        assertTrue("with a different token", issuedToken(tab) !== issued)
        B49DeviceControls.clickId(test, activity, R.id.browser_ask)
        visible(test, "Private · Not saved in Lemma")
        assertFalse("and without the old thread", PersonalTabsFixture.findControl(test, question, false, 500, null))
    }

    /** The one-window form of B51PrivateCleanupFixture#testClosingPrivateTaskClearsItsPopulatedThread. */
    fun testClosingTheOneTaskClearsThePrivateThread() = withRelay { test, activity, context, relay, open ->
        open()
        ask(test, activity, relay)
        val closes = relay.closed.get()
        val manager = context.getSystemService(ActivityManager::class.java)
        // What swiping the one Recents entry away does.
        onlyTask(context).finishAndRemoveTask()
        await("Android removed both windows and retired the live thread") {
            manager.appTasks.isEmpty() && relay.closed.get() > closes && relay.active.get() == 0 && relay.sent.get() == null
        }
    }

    // Private storage ends with its tabs, as before. B49ProfilesFixture has the separate-task forms.

    fun testTemporaryRootDoesNotSurvivePrivateProcessDeath() = oneWindow { test, activity, context, page ->
        seed(test, activity, page)
        val before = checkNotNull(privatePid(context))
        toPersonal(test, activity)
        assertEquals("the hidden window keeps its process", before, privatePid(context))
        Process.killProcess(before)
        await("the old Private process ended") { privatePid(context) != before }
        val leftover = File(File(context.noBackupFilesDir, "lemma-b6-foreground-private"), "b60-old-process-fixture")
        leftover.parentFile?.mkdirs()
        leftover.writeText("synthetic previous process data")
        open(test, activity, page.address + "/read")
        visible(test, "B49 cookie=no storage=no")
        assertFalse("start-up removed what the old process left", leftover.exists())
        assertEquals("no window of the dead process stays behind", 2, onlyTask(context).taskInfo.numActivities)
    }

    fun testStopEndsTheTrayBehindPersonal() = oneWindow { test, activity, context, page ->
        seed(test, activity, page)
        toPersonal(test, activity)
        open(test, activity, page.address + "/read")
        visible(test, "B49 cookie=no storage=no")
        test.runOnMainSync { PrivateTabsActivity.stop(context) }
        PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "close every Private tab through Stop")
        assertEquals("only Personal is left", 1, onlyTask(context).taskInfo.numActivities)
        open(test, activity, page.address + "/read")
        visible(test, "B49 cookie=no storage=no")
    }

    fun testNotificationActionClosesTabsBehindPersonal() = oneWindow { test, activity, context, page ->
        val notices = notices(test, context)
        fun notice() = notices.activeNotifications.singleOrNull { it.tag == NOTICE }?.notification
        seed(test, activity, page)
        await("the Private notification exists") { notice() != null }
        val action = checkNotNull(notice()).actions.single()
        toPersonal(test, activity)
        action.actionIntent.send()
        await("Stop removes its notification") { notice() == null }
        PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "stay in Personal")
        open(test, activity, page.address + "/read")
        visible(test, "B49 cookie=no storage=no")
    }

    fun testDriveStopClosesTabsBehindPersonal() = oneWindow { test, activity, context, page ->
        val notices = notices(test, context)
        seed(test, activity, page)
        await("the Private notification exists") { notices.activeNotifications.any { it.tag == NOTICE } }
        toPersonal(test, activity)
        try {
            val stopped = AtomicInteger()
            test.runOnMainSync {
                lateinit var chrome: DriveChrome
                chrome = DriveChrome(activity, LemmaTokens.warmPaper, AndroidDriveScheduler(), {}, {}, {
                    PrivateTabsActivity.stopDrive(activity) {
                        stopped.incrementAndGet()
                        chrome.update(DriveState(DriveMode.STOPPED), "Claude", "Fixture", 0L)
                    }
                }, { _, _ -> false }, { CompletableFuture.completedFuture(null) }, { CompletableFuture.completedFuture(null) })
                chrome.setBrowserView(View(activity))
                activity.setContentView(chrome)
                chrome.update(DriveState(DriveMode.DRIVING), "Claude", "Fixture", SystemClock.elapsedRealtime() + 60_000)
            }
            click(test, "Stop Claude's drive session")
            await("Drive Stop reached its owner") { stopped.get() == 1 }
            await("Drive Stop closes the Private tabs") { notices.activeNotifications.none { it.tag == NOTICE } }
        } finally {
            test.runOnMainSync { activity.setContentView(activity.companion) }
        }
    }

    fun testMediaInBothWindowsSurvivesASwitchAndEndsWithStop() = oneWindow { test, activity, context, page ->
        val notices = notices(test, context)
        for (stage in listOf("before", "after")) {
            test.runOnMainSync { PrivateTabsActivity.open(activity, page.address + "/media-private-$stage") }
            click(test, "Play private-$stage")
            visible(test, "Played private-$stage")
            toPersonal(test, activity)
            test.runOnMainSync { assertTrue(activity.tray.openPersonalAddress(page.address + "/media-personal-$stage")) }
            click(test, "Play personal-$stage")
            visible(test, "Played personal-$stage")
            assertTrue("the hidden Private tray is live", notices.activeNotifications.any { it.tag == NOTICE })
            test.runOnMainSync { PrivateTabsActivity.stop(context) }
            await("Stop ends the Private tray") { notices.activeNotifications.none { it.tag == NOTICE } }
            PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "stay in Personal")
        }
    }

    private class Relay : PrivateCompanionRelay {
        val opened = AtomicInteger()
        val active = AtomicInteger()
        val closed = AtomicInteger()
        val lastTab = AtomicReference<PrivateCompanionTab>()
        val sent = AtomicReference<PrivateCompanionEvent?>()

        override fun open(tab: PrivateCompanionTab, receive: (String) -> Unit): PrivateCompanionLiveSession {
            lastTab.set(tab)
            opened.incrementAndGet()
            active.incrementAndGet()
            return object : PrivateCompanionLiveSession {
                private var open = true

                override fun send(event: PrivateCompanionEvent): Boolean {
                    if (!open || !event.transient) return false
                    sent.set(event)
                    receive(REPLY)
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

    private fun withRelay(run: (Instrumentation, MainActivity, Context, Relay, () -> Unit) -> Unit) =
        oneWindow { test, activity, context, page ->
            val relay = Relay()
            PrivateCompanionService.installRelay(context, relay).use {
                run(test, activity, context, relay) { open(test, activity, page.address + "/read") }
            }
        }

    private fun ask(test: Instrumentation, activity: MainActivity, relay: Relay): String {
        val question = "B60-" + UUID.randomUUID()
        B49DeviceControls.clickId(test, activity, R.id.browser_ask)
        visible(test, "Private · Not saved in Lemma")
        assertTrue("set the composer text", PersonalTabsFixture.findControl(test, "Message Claude", 15_000, EditText::class.java) { node ->
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, question)
            })
        })
        click(test, "Send")
        visible(test, REPLY)
        assertEquals(question, relay.sent.get()?.text)
        return question
    }

    private fun issuedToken(tab: PrivateCompanionTab): IBinder {
        val type = PrivateCompanionService::class.java
        val service = checkNotNull(type.getDeclaredField("instance").apply { isAccessible = true }.get(null))
        val sessions = type.getDeclaredField("sessions").apply { isAccessible = true }.get(service) as Map<*, *>
        return synchronized(sessions) {
            val endpoint = checkNotNull(sessions[tab.ref])
            endpoint.javaClass.getDeclaredField("client").apply { isAccessible = true }.get(endpoint) as IBinder
        }
    }

    /** The same independent peer in the Private process that B51 uses. */
    private fun refusedOpen(context: Context, relay: Relay, pid: Int, issued: IBinder, tab: PrivateCompanionTab) {
        val before = relay.opened.get()
        val peer = AtomicReference<IBinder>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) { peer.set(service) }
            override fun onServiceDisconnected(name: ComponentName) { peer.set(null) }
        }
        assertTrue(context.bindService(Intent(context, B51AdmissionPeer::class.java), connection, Context.BIND_AUTO_CREATE))
        val data = Parcel.obtain()
        val result = Parcel.obtain()
        try {
            await("the independent client connected") { peer.get() != null }
            data.writeInterfaceToken(B51AdmissionPeer.DESCRIPTOR)
            data.writeString(tab.ref)
            data.writeInt(tab.version)
            data.writeStrongBinder(issued)
            assertTrue(checkNotNull(peer.get()).transact(B51AdmissionPeer.CHECK, data, result, 0))
            result.readException()
            assertEquals(Process.myUid(), result.readInt())
            assertEquals("the dedicated process", pid, result.readInt())
            repeat(5) { assertEquals("admission check $it", 1, result.readInt()) }
            assertEquals(before, relay.opened.get())
        } finally {
            data.recycle()
            result.recycle()
            context.unbindService(connection)
        }
    }

    private companion object {
        const val REPLY = "B60 live reply"
    }
}
