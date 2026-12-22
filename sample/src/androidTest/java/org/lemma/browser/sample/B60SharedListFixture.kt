// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.os.Bundle
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import kotlin.concurrent.thread
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertFalse
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.PrivateTabsActivity
import org.lemma.browser.shell.R

/** One tab list and one count for both windows, on the real windows and their real link. */
@Suppress("DEPRECATION")
class B60SharedListFixture : B60Fixture() {
    fun testBothWindowsListAndCountEveryTab() = titled { test, activity, _, page ->
        open(test, activity, page.address)
        awaitCount(test, activity, 2)
        B49DeviceControls.clickId(test, activity, R.id.browser_tabs)
        awaitOwnCards(test, activity, 1)
        tile(test, "Lemma browser fixture, Personal")
        B49DeviceControls.clickId(test, activity, R.id.tab_switcher_personal)
        PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "open the Personal list")
        tile(test, "${page.title}, Private, Preview hidden")
        awaitOwnCards(test, activity, 1)
        click(test, "Back to the page")
        awaitCount(test, activity, 2)
    }

    fun testATileOpensItsTabInItsOwnWindow() = titled { test, activity, context, page ->
        open(test, activity, page.address)
        val pid = privatePid(context)
        B49DeviceControls.clickId(test, activity, R.id.browser_tabs)
        tile(test, "Lemma browser fixture, Personal", click = true)
        PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "open the Personal tab from the Private list")
        visible(test, "Personal, switch to Private")
        B49DeviceControls.clickId(test, activity, R.id.browser_tabs)
        tile(test, "${page.title}, Private, Preview hidden", click = true)
        visible(test, "Private, switch to Personal")
        visible(test, page.heading)
        assertEquals("the live page, not a new one", pid, privatePid(context))
    }

    fun testATileClosesItsTabWithoutUndoForPrivate() = titled { test, activity, _, page ->
        open(test, activity, page.address)
        toPersonal(test, activity)
        B49DeviceControls.clickId(test, activity, R.id.browser_tabs)
        click(test, "Close ${page.title}")
        await("the Private tab closed") { !hasTile(test, page.title) }
        assertFalse("closing a Private tab is final", PersonalTabsFixture.findControl(test, "Undo", false, 1_000, null))
        click(test, "Back to the page")
        awaitCount(test, activity, 1)
    }

    fun testAPersonalTabClosedFromPrivateIsRecentlyClosed() = titled { test, activity, _, page ->
        test.runOnMainSync { assertTrue(activity.tray.openPersonalAddress(page.address)) }
        visible(test, page.heading)
        val closed = onMain(test) { checkNotNull(activity.tray.selectedPersonalTab()) }
        test.runOnMainSync { PrivateTabsActivity.openSwitcher(activity, "about:blank") }
        click(test, "Close ${page.title}")
        await("the Personal tab closed in its own window") {
            onMain(test) { activity.tray.selectedPersonalTab() != closed }
        }
        B49DeviceControls.clickId(test, activity, R.id.tab_switcher_personal)
        PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "return to the Personal list")
        B49DeviceControls.clickId(test, activity, R.id.tab_switcher_overflow)
        click(test, "Recently closed")
        visible(test, "Restore ${page.title}")
        test.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "close Recently closed")
    }

    fun testNamesStandOnlyInAProtectedWindow() = titled { test, activity, _, page ->
        open(test, activity, page.address)
        toPersonal(test, activity)
        awaitUnprotectedPersonal(test, "a Personal page can be captured")
        B49DeviceControls.clickId(test, activity, R.id.browser_tabs)
        tile(test, "${page.title}, Private, Preview hidden")
        assertTrue("the list with a Private name cannot", secure(test, MainActivity::class.java.name))
        click(test, "Back to the page")
        awaitUnprotectedPersonal(test, "the protection ends with the names")
    }

    fun testLeavingLemmaTakesTheNames() = titled { test, activity, context, page ->
        withPin(test, context) {
            showNames(test, activity, page)
            shell(test, "input keyevent KEYCODE_HOME")
            await("the names left the hidden list") { !holds(test, activity, page.title) }
            shell(test, "am task focus " + activity.taskId)
            PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "return to the list")
            tile(test, "Private 1")
            assertFalse(holds(test, activity, page.title))
            await("a list without names is not protected") { !secure(test, MainActivity::class.java.name) }
            tile(test, "Private 1", click = true)
            assertTrue("the tile leads to the lock", locked(test, context, 15_000))
        }
    }

    fun testTheEndOfThePrivateProcessTakesItsTiles() = titled { test, activity, context, page ->
        showNames(test, activity, page)
        Process.killProcess(checkNotNull(privatePid(context)))
        await("the names went with the process") { !holds(test, activity, page.title) }
        await("and so did the tile") { !hasTile(test, "Private 1") }
        await("and the protection") { !secure(test, MainActivity::class.java.name) }
    }

    fun testStopTakesTheNamesFromAnOpenList() = titled { test, activity, context, page ->
        showNames(test, activity, page)
        test.runOnMainSync { PrivateTabsActivity.stop(context) }
        await("the names went with the tabs") { !holds(test, activity, page.title) }
        await("and so did the tile") { !hasTile(test, "Private 1") }
    }

    /** Neither the saved state, nor a file, the log, a notification or an intent of the app holds a Private name. */
    fun testNamesAreNowhereButInTheOpenList() = titled { test, activity, context, page ->
        val notices = notices(test, context)
        showNames(test, activity, page)
        val saved = Bundle()
        test.runOnMainSync { test.callActivityOnSaveInstanceState(activity, saved) }
        assertAbsent("the saved state", saved.bytes(), page)
        for (file in context.dataDir.walkTopDown().filter { it.isFile && it.length() < 32L shl 20 }) {
            assertAbsent(file.relativeTo(context.dataDir).path, runCatching(file::readBytes).getOrDefault(ByteArray(0)), page)
        }
        for (notice in notices.activeNotifications) assertAbsent("a notification", notice.notification.extras.bytes(), page)
        assertAbsent("the task, its intents and Recents", (shell(test, "dumpsys activity activities") +
            shell(test, "dumpsys activity recents")).toByteArray(), page)
        assertAbsent("the log", shell(test, "logcat -d --pid=${Process.myPid()}").toByteArray(), page)

        // The same again for a window that Android rebuilds while the names are on the screen.
        val monitor = test.addMonitor(MainActivity::class.java.name, null, false)
        try {
            test.runOnMainSync(activity::recreate)
            await("the Personal window was rebuilt") {
                (monitor.lastActivity as? MainActivity)?.let { it !== activity && !it.isDestroyed && onMain(test, it::hasWindowFocus) } == true
            }
            val rebuilt = monitor.lastActivity as MainActivity
            setActivity(rebuilt)
            assertFalse("the old window let go of them", holds(test, activity, page.title))
            val again = Bundle()
            test.runOnMainSync { test.callActivityOnSaveInstanceState(rebuilt, again) }
            assertAbsent("the rebuilt window's state", again.bytes(), page)
            test.runOnMainSync { PrivateTabsActivity.stop(context) }
            PersonalTabsFixture.awaitWindow(rebuilt, rebuilt::hasWindowFocus, "finish the Private tabs")
        } finally {
            test.removeMonitor(monitor)
        }
    }

    private fun showNames(test: Instrumentation, activity: MainActivity, page: TitledPage) {
        open(test, activity, page.address)
        visible(test, page.heading)
        toPersonal(test, activity)
        B49DeviceControls.clickId(test, activity, R.id.browser_tabs)
        tile(test, "${page.title}, Private, Preview hidden")
    }

    /** Looks in the views themselves, spoken labels included, whether or not they are on the screen. */
    private fun holds(test: Instrumentation, activity: Activity, title: String): Boolean = onMain(test) {
        val found = arrayListOf<android.view.View>()
        activity.window.decorView.findViewsWithText(found, title,
            android.view.View.FIND_VIEWS_WITH_TEXT or android.view.View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
        found.isNotEmpty()
    }

    private fun tile(test: Instrumentation, label: String, click: Boolean = false) =
        assertTrue("Missing tile $label", PersonalTabsFixture.findControl(test, label, 15_000, null) {
            !click || it.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        })

    private fun hasTile(test: Instrumentation, title: String) =
        PersonalTabsFixture.findMatchingControl(test, 250, null) { it.contentDescription?.toString()?.startsWith(title) == true }

    private fun awaitCount(test: Instrumentation, activity: MainActivity, count: Int) {
        val label = activity.resources.getQuantityString(R.plurals.tab_count, count, count)
        visible(test, label)
    }

    private fun Bundle.bytes(): ByteArray = Parcel.obtain().let { parcel ->
        try {
            parcel.writeBundle(this)
            parcel.marshall()
        } finally {
            parcel.recycle()
        }
    }

    private fun assertAbsent(place: String, bytes: ByteArray, page: TitledPage) {
        val text = String(bytes, Charsets.ISO_8859_1)
        for (secret in listOf(page.title, page.path)) for (charset in listOf(Charsets.UTF_8, Charsets.UTF_16LE)) {
            assertFalse("$place holds a Private tab's details", String(secret.toByteArray(charset), Charsets.ISO_8859_1) in text)
        }
    }

    private fun titled(run: (Instrumentation, MainActivity, Context, TitledPage) -> Unit) =
        oneWindow { test, activity, context, _ -> TitledPage().use { run(test, activity, context, it) } }

    /** A page whose title and path no other test, file or log line can contain. */
    private class TitledPage : AutoCloseable {
        private val listener = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val title = "B60 " + UUID.randomUUID()
        val heading = "B60 page " + SystemClock.elapsedRealtime()
        val path = "/" + UUID.randomUUID()
        val address = "http://127.0.0.1:${listener.localPort}$path"
        private val worker = thread(name = "B60 fixture", isDaemon = true) {
            while (!listener.isClosed) runCatching {
                listener.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                    while (reader.readLine()?.isNotEmpty() == true) Unit
                    val body = "<!doctype html><meta name=viewport content='width=device-width'><title>$title</title><h1>$heading</h1>"
                    socket.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nCache-Control: no-store\r\n" +
                        "Content-Length: ${body.length}\r\nConnection: close\r\n\r\n$body").toByteArray(Charsets.US_ASCII))
                }
            }
        }

        override fun close() {
            listener.close()
            worker.join(3_000)
        }
    }
}
