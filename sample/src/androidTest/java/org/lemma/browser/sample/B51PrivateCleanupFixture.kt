// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.ActivityManager
import android.app.Instrumentation
import android.app.KeyguardManager
import android.content.Context
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import junit.framework.Assert.assertFalse
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.PrivateCompanionEvent
import org.lemma.browser.shell.PrivateCompanionEventKind
import org.lemma.browser.shell.PrivateCompanionService
import org.lemma.browser.shell.PrivateCompanionTab
import org.lemma.browser.shell.PrivateTabsActivity
import org.lemma.browser.shell.R
import org.lemma.browser.shell.TabPreferences
import org.lemma.browser.shell.companion.PrivateCompanionLiveSession
import org.lemma.browser.shell.companion.PrivateCompanionRelay

/** Real UI and cross-process binder; the external endpoint alone is a synthetic live relay. */
@Suppress("DEPRECATION")
class B51PrivateCleanupFixture : GuardedBrowserFixtureTest() {
    private class Relay : PrivateCompanionRelay {
        val active = AtomicInteger()
        val closed = AtomicInteger()
        val sent = AtomicReference<PrivateCompanionEvent?>()
        val setupRequests = AtomicInteger()
        val chatRequests = AtomicInteger()
        @Volatile var allowSetup = false
        override fun open(tab: PrivateCompanionTab, receive: (String) -> Unit): PrivateCompanionLiveSession {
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
                    receive("B51 live reply")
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
        relay.allowSetup = true
        open()
        B49DeviceControls.clickId(test, activity, R.id.browser_ask)
        visible(test, "Private · Not saved in Lemma")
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
        val pageCloses = relay.closed.get()
        click(test, "Close Companion")
        await("page context is erased before the next selection") {
            relay.closed.get() > pageCloses && relay.sent.get() == null && relay.active.get() == 1
        }
        B49DeviceControls.longPress(test, "B49 cookie=no storage=no")
        click(test, "Ask")
        visible(test, "Selection attached")
        val selectionQuestion = askInPanel(test, relay, PrivateCompanionEventKind.SELECTION)
        val pid = checkNotNull(privatePid(context))
        click(test, "Stop")
        await("Stop clears context and messages") { relay.active.get() == 0 && relay.sent.get() == null }
        assertAbsent(test, context, pageQuestion, pid)
        assertAbsent(test, context, selectionQuestion, pid)
    }

    fun testPrivateProcessDeathClearsPrivateThread() = fixture { test, activity, context, relay, open ->
        open()
        val question = ask(test, activity, relay)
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
            val manager = context.getSystemService(ActivityManager::class.java)
            val privateTask = manager.appTasks.single {
                it.taskInfo.baseActivity?.className == PrivateTabsActivity::class.java.name
            }.taskInfo.taskId
            shell(test, "am task focus " + activity.taskId)
            PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "leave private to lock it")
            await("lock clears the live binder") { relay.closed.get() > closes && relay.active.get() == 0 }
            shell(test, "am task focus " + privateTask)
            visible(test, context.getString(R.string.private_tab_lock_title))
            assertFalse(PersonalTabsFixture.findControl(test, question, false, 500, null))
            assertAbsent(test, context, question, pid)
            // Unlock the actual platform credential prompt, then re-open a tab. No fake lock bypass.
            click(test, context.getString(R.string.private_tab_lock_unlock))
            await("system credential prompt") {
                test.uiAutomation.rootInActiveWindow?.packageName?.toString()?.let { it != context.packageName } == true
            }
            // API 35 may present biometric-first UI with a device-credential alternative.
            // Use the real PIN surface when offered, never a synthetic lock bypass.
            if (PersonalTabsFixture.findControl(test, "Use PIN", false, 200, null)) click(test, "Use PIN")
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
        } finally {
            prefs.setLockPrivateTabs(false)
            shell(test, "locksettings clear --old " + pin)
        }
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
                    try { run(test, activity, context, relay, open) }
                    finally {
                        test.runOnMainSync { PrivateTabsActivity.stop(context) }
                        PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "finish private fixture")
                    }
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
        visible(test, "B51 live reply")
        assertTrue("actual transient event reached the live relay", relay.sent.get()?.let {
            it.transient && it.text == question && it.kind == kind &&
                (kind == PrivateCompanionEventKind.MESSAGE || (!it.context.isNullOrBlank() && !it.origin.isNullOrBlank()))
        } == true)
        assertTrue("question visible only in the live thread", PersonalTabsFixture.findControl(test, question, false, 15_000, null))
        return question
    }

    private fun emptyThread(test: Instrumentation, activity: MainActivity, previous: String) {
        B49DeviceControls.clickId(test, activity, R.id.browser_ask)
        visible(test, "Private · Not saved in Lemma")
        assertFalse("old question not restored", PersonalTabsFixture.findControl(test, previous, false, 500, null))
        assertFalse("old answer not restored", PersonalTabsFixture.findControl(test, "B51 live reply", false, 500, null))
    }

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
