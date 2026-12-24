// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.content.Context
import android.os.SystemClock
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.lemma.browser.shell.GroupReading
import org.lemma.browser.shell.TabGroupColour
import org.lemma.browser.shell.TabPreferences
import org.lemma.browser.shell.omnibox.BrowserChromePreferences

/** Four synthetic pages. Personal opens the selected last page, whose cookie each read must lack. */
class B69GroupReadingTest : GuardedBrowserFixtureTest() {
    fun testGroupReadsOnlyAfterStartInFourSeparateContexts() {
        val test = instrumentation
        val context = test.targetContext
        val chrome = context.getSharedPreferences(BrowserChromePreferences.FILE_NAME, Context.MODE_PRIVATE)
        val keys = listOf(BrowserChromePreferences.KEY_LINE_LOOK, BrowserChromePreferences.KEY_V12_LOOK)
        val before = keys.associateWith { chrome.all[it] as? Boolean }
        val preferences = TabPreferences(context)
        val previous = preferences.tabGroupsEnabled
        try {
            chrome.edit().apply { keys.forEach { putBoolean(it, true) } }.apply()
            preferences.tabGroupsEnabled = true
            PersonalTabsFixture.withFreshTabs(test, { activity }) { owner, _, _ ->
                Pages().use { pages ->
                    val group = ui {
                        val group = checkNotNull(owner.tray.tabGroups).create("Open days", TabGroupColour.GREEN)
                        check(owner.tray.openTabGroupAddresses(group, pages.addresses))
                        // The phone switcher covers the selected tab until the owner returns to it.
                        check(owner.tray.handleBack())
                        group.id
                    }
                    pages.ready.get(15, TimeUnit.SECONDS)
                    val deadline = SystemClock.elapsedRealtime() + 15_000
                    while (ui { owner.title.toString() != "Notice 4" || !owner.hasWindowFocus() }) {
                        check(SystemClock.elapsedRealtime() < deadline) { "The selected Personal notice did not finish opening" }
                        SystemClock.sleep(40)
                    }
                    test.waitForIdleSync()
                    val members = ui {
                        val ids = checkNotNull(GroupReading.members(owner.tray, group))
                        check(ids.size == 4 && ids.distinct().size == 4)
                        check(GroupReading.open(owner.tray, group, false))
                        check(owner.tray.handleBack())
                        ids
                    }
                    fun request(order: List<String>, watching: Boolean) =
                        GroupReading.Ask("date", null, true, "all", "skip", "close", order) { watching }
                    ui {
                        assertNull(GroupReading.run(owner.tray, group, request(members, false)) { _, _ -> fail() })
                        assertNull(GroupReading.run(owner.tray, group, request(members.reversed(), true)) { _, _ -> fail() })
                    }
                    assertTrue("Setup cannot open another page", pages.visits.all { it == 4 })
                    pages.visits.clear()
                    val tray = ui { B69ReadingTray(owner.tray) }
                    val original = ui { tray.open() to tray.live() }
                    val completed = CompletableFuture<List<GroupReading.Row>>()
                    ui {
                        checkNotNull(GroupReading.run(owner.tray, group, request(members, true)) { rows, expired ->
                            if (rows == null || expired) completed.completeExceptionally(AssertionError("Reading aborted"))
                            else completed.complete(rows)
                        })
                    }
                    val rows = completed.get(70, TimeUnit.SECONDS)
                    assertEquals(members, rows.map { it.page })
                    assertEquals(listOf("found", "unopened", "found", "found"), rows.map { it.state })
                    assertEquals(listOf("2037-01-11", null, "2037-01-13", "2037-01-14"), rows.map { it.value })
                    assertEquals(listOf(1, 2, 3, 4), pages.visits.distinct())
                    assertTrue("Neither a Personal cookie nor a preceding read is sent", pages.cookies.isEmpty())
                    assertEquals(original, ui { tray.open() to tray.live() })
                }
            }
        } finally {
            preferences.tabGroupsEnabled = previous
            chrome.edit().apply {
                for ((key, value) in before) if (value == null) remove(key) else putBoolean(key, value)
            }.apply()
        }
    }

    fun testAfterwardsKeepsStoredPagesLazyUntilTheOwnerLooks() {
        val test = instrumentation
        val context = test.targetContext
        val chrome = context.getSharedPreferences(BrowserChromePreferences.FILE_NAME, Context.MODE_PRIVATE)
        val keys = listOf(BrowserChromePreferences.KEY_LINE_LOOK, BrowserChromePreferences.KEY_V12_LOOK)
        val before = keys.associateWith { chrome.all[it] as? Boolean }
        val preferences = TabPreferences(context)
        val previous = preferences.tabGroupsEnabled
        try {
            chrome.edit().apply { keys.forEach { putBoolean(it, true) } }.apply()
            preferences.tabGroupsEnabled = true
            PersonalTabsFixture.withFreshTabs(test, { activity }) { owner, _, _ ->
                Pages().use { pages ->
                    val tray = ui { B69ReadingTray(owner.tray) }
                    val group = ui { checkNotNull(owner.tray.tabGroups).create("Stored", TabGroupColour.GREEN).id }
                    val members = ui { tray.store(group, pages.addresses.takeLast(2)) }
                    test.waitForIdleSync()
                    val original = ui { tray.open() to tray.live() }
                    ui {
                        assertEquals(members, GroupReading.members(owner.tray, group))
                        check(GroupReading.open(owner.tray, group, false))
                        check(owner.tray.handleBack())
                    }
                    assertTrue(pages.visits.isEmpty())
                    val completed = CompletableFuture<List<GroupReading.Row>>()
                    ui {
                        val ask = GroupReading.Ask("date", null, true, "all", "skip", "keep", members) { true }
                        checkNotNull(GroupReading.run(owner.tray, group, ask) { rows, expired ->
                            if (rows == null || expired) completed.completeExceptionally(AssertionError("Reading aborted"))
                            else completed.complete(rows)
                        })
                    }
                    assertEquals(members, completed.get(40, TimeUnit.SECONDS).map { it.page })
                    test.waitForIdleSync()
                    assertEquals(listOf(3, 4), pages.visits.toList())
                    assertEquals(original.first + members, ui { tray.open() })
                    assertEquals(original.second, ui { tray.live() })
                    ui { tray.look(members.first()) }
                    pages.looked.get(15, TimeUnit.SECONDS)
                    assertEquals(listOf(3, 4, 3), pages.visits.toList())
                    assertTrue(pages.cookies.isEmpty())
                }
            }
        } finally {
            preferences.tabGroupsEnabled = previous
            chrome.edit().apply {
                for ((key, value) in before) if (value == null) remove(key) else putBoolean(key, value)
            }.apply()
        }
    }

    private fun <T> ui(action: () -> T) = B34CompanionFixture.onUi(instrumentation, action)

    private class Pages : AutoCloseable {
        private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        // Cookies ignore ports. Share the marker across all four pages in this run only.
        private val path = "/b69-reading-${UUID.randomUUID()}/"
        val addresses = (1..4).map { "http://127.0.0.1:${socket.localPort}$path$it" }
        val ready = CompletableFuture<Unit>()
        val looked = CompletableFuture<Unit>()
        val visits = CopyOnWriteArrayList<Int>()
        val cookies = CopyOnWriteArrayList<Int>()

        init {
            thread(name = "Group reading fixture", isDaemon = true) {
                while (!socket.isClosed) {
                    try {
                        socket.accept().use { connection ->
                            connection.soTimeout = 2_000
                            val input = connection.getInputStream().bufferedReader(Charsets.US_ASCII)
                            val headers = generateSequence(input::readLine).take(64).takeWhile(String::isNotEmpty).toList()
                            val page = headers.firstOrNull()?.substringBefore(" HTTP/")?.removePrefix("GET $path")
                                ?.toIntOrNull()?.takeIf { it in 1..4 } ?: return@use
                            visits.add(page)
                            if (headers.any { it.startsWith("Cookie:", true) && "reading-test=" in it }) cookies.add(page)
                            if (page == 2) return@use
                            val body = "<!doctype html><title>Notice $page</title><main><article>" +
                                "<p>Apply by ${10 + page} January 2037.</p>" +
                                "<p>Meet the tutors and visit the library on the open day.</p></article></main>"
                            val response = "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nCache-Control: no-store\r\n" +
                                "Set-Cookie: reading-test=$page; Path=$path\r\nConnection: close\r\nContent-Length: ${body.length}\r\n\r\n"
                            connection.getOutputStream().write((response + body).toByteArray())
                            if (page == 4) ready.complete(Unit)
                            if (page == 3 && visits.count { it == 3 } == 2) looked.complete(Unit)
                        }
                    } catch (_: java.io.IOException) {
                        // The failed page and retired temporary sessions can leave midway through a request.
                    }
                }
            }
        }

        override fun close() = socket.close()
    }
}
