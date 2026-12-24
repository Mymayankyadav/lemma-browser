// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.TextView
import androidx.room.Room
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertTrue
import org.lemma.browser.approvals.look.LineBar
import org.lemma.browser.approvals.look.LineServices
import org.lemma.browser.approvals.look.OtherDevice
import org.lemma.browser.approvals.look.TutorNote
import org.lemma.browser.approvals.look.Undo
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.history.HistoryDatabase
import org.lemma.browser.shell.history.HistoryEntry
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.history.ReadingListEntry
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.mozilla.geckoview.GeckoView
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Real documents and real 493 controls; the data store is observed, not used to perform the action. */
@android.annotation.TargetApi(29)
internal object B69ReadingSelectionFixture {
    fun run(instrumentation: Instrumentation) = Documents().use { documents ->
        val context = instrumentation.targetContext
        val store = HistoryStore.personal(context)
        val chrome = context.getSharedPreferences(BrowserChromePreferences.FILE_NAME, Context.MODE_PRIVATE)
        val keys = listOf(BrowserChromePreferences.KEY_LINE_LOOK, BrowserChromePreferences.KEY_V12_LOOK)
        val previous = keys.associateWith { chrome.all[it] as? Boolean }
        var activity: LinePartsActivity? = null
        var shell: ManualTabView? = null
        fun reading(): Set<String> = (await<List<ReadingListEntry>> { store.readingList(false, "", it) } +
            await<List<ReadingListEntry>> { store.readingList(true, "", it) }).map { it.address }.toSet()
        val baseline = reading()
        try {
            chrome.edit().apply { keys.forEach { putBoolean(it, true) } }.apply()
            val owner = instrumentation.startActivitySync(Intent(context, LinePartsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as LinePartsActivity
            activity = owner
            val view = ui(instrumentation) {
                ManualTabView.personal(owner, "about:blank").also { shell = it; owner.setContentView(it) }
            }
            waitFor("Personal window focus") { ui(instrumentation) { view.isShown && view.hasWindowFocus() && view.canReceivePersonalTab() } }
            for ((index, address) in documents.addresses.withIndex()) {
                assertTrue(ui(instrumentation) { view.openPersonalAddress(address) })
                waitFor("loaded synthetic title ${index + 1}") {
                    await<List<HistoryEntry>> { store.historyEntries(documents.token, it) }
                        .any { it.address == address && it.title == documents.titles[index] }
                }
            }
            assertEquals(baseline, reading())

            fun chooseThree() {
                ui(instrumentation) { view.openTabSwitcher() }
                waitFor("Pages menu") { ui(instrumentation) { descriptionButton(context.getString(R.string.line_list_pages)) != null } }
                assertTrue(ui(instrumentation) { checkNotNull(descriptionButton(context.getString(R.string.line_list_pages))).performClick() })
                tap(instrumentation, context.getString(R.string.line_choose_pages))
                documents.titles.forEach { tap(instrumentation, it) }
                waitFor("three selected pages") {
                    ui(instrumentation) { label(context.getString(R.string.line_chosen, 3)) != null }
                }
            }

            chooseThree()
            assertEquals(baseline, reading())
            tap(instrumentation, context.getString(R.string.line_multi_later))
            waitFor("three reading-list additions") { reading() == baseline + documents.addresses }
            tap(instrumentation, context.getString(R.string.library_undo))
            waitFor("reading-list Undo") { reading() == baseline }

            // Leave other tabs alone; only this fixture's three pages are selected for closure.
            chooseThree()
            tap(instrumentation, context.getString(R.string.line_close_chosen, 3))
            assertEquals(baseline, reading())
        } finally {
            try { ui(instrumentation) { shell?.close(); activity?.finish() } } finally {
                chrome.edit().apply {
                    for ((key, value) in previous) if (value == null) remove(key) else putBoolean(key, value)
                }.apply()
                for (address in documents.addresses) await<Unit> { store.removeReadingList(address, it) }
                val ownVisits = await<List<HistoryEntry>> { store.historyEntries(documents.token, it) }
                    .filter { it.address in documents.addresses }.map { it.id }
                if (ownVisits.isNotEmpty()) await<List<HistoryEntry>> { store.deleteVisits(ownVisits, it) }
            }
        }
    }

    /** Serve only the fixture document. The other end of each owner action is a local stand-in. */
    fun share(instrumentation: Instrumentation) = Documents("?utm_source=sample&chapter=2").use { documents ->
        val context = instrumentation.targetContext
        val store = HistoryStore.personal(context)
        val chrome = context.getSharedPreferences(BrowserChromePreferences.FILE_NAME, Context.MODE_PRIVATE)
        val keys = listOf(BrowserChromePreferences.KEY_LINE_LOOK, BrowserChromePreferences.KEY_V12_LOOK)
        val previous = keys.associateWith { chrome.all[it] as? Boolean }
        val shortcut = "line_toolbar_shortcut"
        val saved = chrome.getString(shortcut, null)
        val address = documents.addresses.first()
        val title = documents.titles.first()
        var activity: LinePartsActivity? = null
        var shell: ManualTabView? = null
        val offered = listOf("Tablet", "East", "West", "Fourth").map { OtherDevice(UUID.randomUUID().toString(), it) }
        val sends = mutableListOf<Triple<OtherDevice, String, String>>()
        val gifts = mutableListOf<TutorNote>()
        var undos = 0
        var requests = 0
        try {
            chrome.edit().apply { keys.forEach { putBoolean(it, true) } }.putString(shortcut, "SHARE").apply()
            val owner = instrumentation.startActivitySync(Intent(context, LinePartsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as LinePartsActivity
            activity = owner
            val view = ui(instrumentation) {
                ManualTabView.personal(owner, "about:blank").also { browser ->
                    shell = browser
                    owner.setContentView(browser)
                    browser.services = LineServices(
                        devices = { answer -> requests++; browser.post { answer(offered) } },
                        sendPage = { device, url, name, done ->
                            sends.add(Triple(device, url, name))
                            browser.post { done(true) }
                        },
                        giveToTutor = { note, done -> gifts.add(note); done(Undo { undos++ }) },
                    )
                }
            }
            waitFor("Personal window") { ui(instrumentation) { view.hasWindowFocus() && view.canReceivePersonalTab() } }
            assertTrue(ui(instrumentation) { view.openPersonalAddress(address) })
            waitFor("fixture article") { ui(instrumentation) { view.page?.title == title && view.page?.address == address } }

            fun text(id: Int, vararg args: String) = context.getString(id, *args)
            fun openSheet() {
                val share = text(R.string.line_address_share)
                waitFor("address action") { ui(instrumentation) { descriptionButton(share) != null } }
                assertTrue(ui(instrumentation) { checkNotNull(descriptionButton(share)).performClick() })
                waitFor("device choices") { ui(instrumentation) {
                    offered.take(3).all { label(text(R.string.line_send_page_to, it.name), visible = false) != null }
                } }
                assertTrue(ui(instrumentation) { label(text(R.string.line_send_page_to, offered.last().name), false) == null })
            }
            openSheet()
            assertTrue(ui(instrumentation) { sends.isEmpty() && gifts.isEmpty() })
            tap(instrumentation, text(R.string.line_send_page_to, "Tablet"))
            waitFor("confirmed delivery") { ui(instrumentation) { label(text(R.string.line_sent_page_to, "Tablet")) != null } }
            assertEquals(listOf(Triple(offered.first(), address.replace("utm_source=sample&", ""), title)),
                ui(instrumentation) { sends.toList() })

            openSheet()
            val tracking = text(R.string.line_without_tracking)
            waitFor("tracking switch") { ui(instrumentation) {
                label(tracking, false)?.let { it.requestRectangleOnScreen(Rect(0, 0, it.width, it.height), true) }
                descriptionButton(tracking) != null
            } }
            assertTrue(ui(instrumentation) { checkNotNull(descriptionButton(tracking)).performClick() })
            tap(instrumentation, text(R.string.line_give_page))
            waitFor("tutor handoff") { ui(instrumentation) { label(text(R.string.line_tutor_done)) != null } }
            assertEquals(listOf(title to address), ui(instrumentation) { gifts.single().pages })
            tap(instrumentation, text(R.string.line_menu_undo))
            assertTrue(ui(instrumentation) { requests == 2 && sends.size == 1 && undos == 1 })
        } finally {
            try { ui(instrumentation) { shell?.close(); activity?.finish() } } finally {
                chrome.edit().apply {
                    for ((key, value) in previous) if (value == null) remove(key) else putBoolean(key, value)
                }.putString(shortcut, saved).apply()
                val visits = await<List<HistoryEntry>> { store.historyEntries(documents.token, it) }
                    .filter { it.address == address }.map { it.id }
                if (visits.isNotEmpty()) await<List<HistoryEntry>> { store.deleteVisits(visits, it) }
            }
        }
    }

    private fun documentsOnScreen(
        test: Instrumentation, documents: Documents, check: (ManualTabView, Documents) -> Unit,
    ) = documents.use { docs ->
        val context = test.targetContext
        val store = HistoryStore.personal(context)
        val chrome = context.getSharedPreferences(BrowserChromePreferences.FILE_NAME, Context.MODE_PRIVATE)
        val keys = listOf(BrowserChromePreferences.KEY_LINE_LOOK, BrowserChromePreferences.KEY_V12_LOOK)
        val before = keys.associateWith { chrome.all[it] as? Boolean }
        var activity: LinePartsActivity? = null
        var shell: ManualTabView? = null
        try {
            chrome.edit().apply { keys.forEach { putBoolean(it, true) } }.apply()
            val owner = test.startActivitySync(Intent(context, LinePartsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as LinePartsActivity
            activity = owner
            val view = ui(test) {
                ManualTabView.personal(owner, "about:blank").also { shell = it; owner.setContentView(it) }
            }
            waitFor("Personal window focus") { ui(test) { view.hasWindowFocus() && view.canReceivePersonalTab() } }
            check(view, docs)
        } finally {
            try { ui(test) { shell?.close(); activity?.finish() } } finally {
                chrome.edit().apply {
                    for ((key, value) in before) if (value == null) remove(key) else putBoolean(key, value)
                }.apply()
                val visits = await<List<HistoryEntry>> { store.historyEntries(docs.token, it) }
                    .filter { it.address in docs.addresses }.map { it.id }
                if (visits.isNotEmpty()) await<List<HistoryEntry>> { store.deleteVisits(visits, it) }
            }
        }
    }

    private fun gecko(view: View): GeckoView? {
        if (!isVisible(view)) return null
        if (view is GeckoView) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) gecko(view.getChildAt(i))?.let { return it }
        return null
    }

    fun missing(test: Instrumentation) {
        val explanation = "<p>We moved the old school catalogue into the new library. " +
            "You can still find every subject in the department index, or ask our librarian for help.</p>"
        documentsOnScreen(test, Documents(content = listOf(explanation, "<p>Gone</p>"), missing = setOf(0, 1))) { view, docs ->
            val missing = test.targetContext.getString(R.string.line_missing)
            val front = test.targetContext.getString(R.string.line_missing_front)
            assertTrue(ui(test) { view.openPersonalAddress(docs.addresses.first()) })
            waitFor("site explanation with a 404 notice") { ui(test) {
                view.page?.title == docs.titles.first() && label(missing) != null && gecko(view) != null
            } }
            assertTrue(ui(test) { label(front, visible = false) == null })
            assertTrue(ui(test) { view.openPersonalAddress(docs.addresses[1]) })
            waitFor("short 404 replacement with front page action") { ui(test) {
                label(missing) != null && button(front) != null
            } }
            assertTrue(ui(test) { label(test.targetContext.getString(R.string.line_missing_copy), visible = false) == null })
        }
    }

    fun progress(test: Instrumentation) {
        val token = "riverstone"
        val paragraphs = (1..14).joinToString("") {
            "<p>On day $it, the $token expedition measured the depth and speed of the river. " +
                "Students compared the new measurements with the charts at the field station.</p>"
        }
        val article = "<main><article>$paragraphs</article></main><form><p>$token</p></form>" +
            "<script>addEventListener('scroll', () => document.title += ' scrolled', {once:true})</script>"
        val short = "<article>" + (1..3).joinToString("") {
            "<p>Marigold researchers investigated rainfall throughout neighbouring valleys during September. " +
                "Their observations from station $it describe temperature variations, unusually abundant vegetation, " +
                "and seasonal differences between neighbouring communities.</p>"
        } + "</article>"
        documentsOnScreen(test, Documents(content = listOf(article, short))) { view, docs ->
            val context = test.targetContext
            val path = File(context.noBackupFilesDir, "lemma-browsing.db").absolutePath
            val db = Room.databaseBuilder(context, HistoryDatabase::class.java, path).build()
            try {
                val tray = ui(test) { B69ReadingTray(view) }
                val address = docs.addresses.first()
                assertTrue(ui(test) { view.openPersonalAddress(address) })
                waitFor("fourteen article hits, excluding the form") { ui(test) { tray.mentions(token) == 14 } }
                val bounds = ui(test) { Rect().also { assertTrue(checkNotNull(gecko(view)).getGlobalVisibleRect(it)) } }
                val down = SystemClock.uptimeMillis()
                for (i in 0..12) {
                    val action = when (i) { 0 -> MotionEvent.ACTION_DOWN; 12 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, bounds.exactCenterX(),
                        bounds.top + bounds.height() * (.75f - i / 24f), 0)
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    try { test.sendPointerSync(event) } finally { event.recycle() }
                    SystemClock.sleep(20)
                }
                waitFor("article scrolling") { ui(test) { view.page?.title == docs.titles.first() + " scrolled" } }
                assertTrue(ui(test) { view.openPersonalAddress(docs.addresses[1]) })
                waitFor("short article") { ui(test) { tray.mentions("marigold") == 3 } }
                waitFor("persisted article distance") {
                    db.history().readingPosition(address)?.let { it.words >= 150 && it.scrolled == true && it.percent > 0 } == true
                }
                assertTrue(ui(test) { view.openPersonalAddress(docs.addresses.last()) })
                waitFor("short article record") {
                    db.history().readingPosition(docs.addresses[1])?.words?.let { it in 1..149 } == true
                }
                ui(test) { view.openTabSwitcher() }
                waitFor("page list editor") { ui(test) { view.findViewById<EditText>(R.id.tab_switcher_search_input) != null } }
                ui(test) {
                    val editor = checkNotNull(view.findViewById<EditText>(R.id.tab_switcher_search_input))
                    (editor.parent as LineBar).openEditor()
                    editor.setText(token)
                }
                waitFor("fourteen matches on the original page") { ui(test) {
                    label(context.getString(R.string.line_tray_hits, token, 14), visible = false) != null
                } }
                db.openHelper.readableDatabase.query("SELECT * FROM reading_progress WHERE address = ?", arrayOf(address)).use { row ->
                    assertTrue(row.moveToFirst())
                    for (column in 0 until row.columnCount) {
                        assertTrue(row.getString(column)?.contains(token, ignoreCase = true) != true)
                    }
                }
            } finally {
                db.close()
            }
        }
    }

    private fun openMenu(activity: MainActivity, instrumentation: Instrumentation) {
        fun menu() = activity.findViewById<View>(R.id.browser_menu)
            ?.takeIf { it.hasWindowFocus() && isVisible(it) && it.isEnabled }
        waitFor("page menu") { ui(instrumentation) { menu() != null } }
        assertTrue(ui(instrumentation) { checkNotNull(menu()).performClick() })
    }

    @JvmStatic
    fun pageStar(activity: MainActivity, instrumentation: Instrumentation) = Documents().use { documents ->
        val store = HistoryStore.personal(activity)
        val address = documents.addresses.first()
        fun saved() = await<Boolean> { store.isBookmarked(address, it) }
        fun showStar(expected: Boolean, toggle: Boolean) {
            openMenu(activity, instrumentation)
            val words = activity.getString(if (expected) R.string.line_menu_starred else R.string.line_menu_bookmark)
            // A tile starts disabled until the store returns. Only the tile can make this decision.
            fun tile() = (label(words)?.parent as? View)?.takeIf { it.isClickable && it.isEnabled }
            waitFor("enabled $words tile") { ui(instrumentation) { tile() != null } }
            assertEquals(expected, saved())
            ui(instrumentation) {
                val star = checkNotNull(tile())
                assertEquals(expected, star.isSelected)
                if (toggle) assertTrue(star.performClick())
            }
        }
        try {
            assertTrue(ui(instrumentation) { activity.tray.openPersonalAddress(address) })
            waitFor("new Personal page") {
                await<List<HistoryEntry>> { store.historyEntries(documents.token, it) }
                    .any { it.address == address && it.title == documents.titles.first() }
            }
            showStar(expected = false, toggle = true)
            waitFor("stored star") { saved() }
            showStar(expected = true, toggle = true)
            waitFor("removed star") { !saved() }
            showStar(expected = false, toggle = false)
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        } finally {
            if (saved()) await<Boolean> { store.toggleBookmark(address, documents.titles.first(), it) }
            val visits = await<List<HistoryEntry>> { store.historyEntries(documents.token, it) }
                .filter { it.address == address }.map { it.id }
            if (visits.isNotEmpty()) await<List<HistoryEntry>> { store.deleteVisits(visits, it) }
        }
    }

    /** Stop at the separate device-save decision. The caller chooses whether to cancel or publish. */
    @JvmStatic
    fun openPdfOffer(activity: MainActivity, instrumentation: Instrumentation, address: String) {
        B30MenuFixture.awaitPrintablePage(activity, instrumentation, address)
        openMenu(activity, instrumentation)
        tap(instrumentation, activity.getString(R.string.line_menu_more_tools))
        tap(instrumentation, activity.getString(R.string.line_menu_print))
        val save = activity.getString(R.string.line_print_save)
        PersonalTabsFixture.awaitWindow(activity, {
            label(activity.getString(R.string.line_print_keep), false) != null &&
                (label(save, false)?.parent as? View)?.isEnabled == true
        }, "render the PDF preview and enable Save")
        tap(instrumentation, save)
        waitFor("PDF save confirmation") { ui(instrumentation) {
            label(activity.getString(R.string.line_file_pdf)) != null &&
                button(activity.getString(R.string.line_file_save_here)) != null
        } }
    }

    private fun tap(instrumentation: Instrumentation, words: String) {
        waitFor("control $words") {
            ui(instrumentation) {
                label(words, visible = false)?.let { it.requestRectangleOnScreen(Rect(0, 0, it.width, it.height), true) }
                button(words) != null
            }
        }
        assertTrue(ui(instrumentation) { checkNotNull(button(words)).performClick() })
    }

    private fun isVisible(view: View): Boolean = view.isShown && view.getGlobalVisibleRect(Rect())

    private fun label(words: String, visible: Boolean = true): TextView? {
        fun find(view: View): TextView? {
            if (!view.isShown) return null
            if (view is TextView && view.text.toString() == words && (!visible || isVisible(view))) return view
            if (view is ViewGroup) for (index in 0 until view.childCount) find(view.getChildAt(index))?.let { return it }
            return null
        }
        return WindowInspector.getGlobalWindowViews().filter { it.hasWindowFocus() }.firstNotNullOfOrNull(::find)
    }

    private fun button(words: String): View? = generateSequence<View>(label(words)) { it.parent as? View }
        .firstOrNull { it.isClickable && it.isEnabled && it.hasWindowFocus() && isVisible(it) }

    private fun descriptionButton(words: String): View? {
        fun find(view: View): View? {
            if (!isVisible(view)) return null
            if (view.contentDescription?.toString() == words && view.isClickable && view.isEnabled) return view
            if (view is ViewGroup) for (index in 0 until view.childCount) find(view.getChildAt(index))?.let { return it }
            return null
        }
        return WindowInspector.getGlobalWindowViews().filter { it.hasWindowFocus() }.firstNotNullOfOrNull(::find)
    }

    private fun <T> ui(instrumentation: Instrumentation, block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }

    private fun waitFor(what: String, ready: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 10_000
        while (!ready()) {
            check(SystemClock.elapsedRealtime() < end) { "Timed out waiting for $what" }
            SystemClock.sleep(32)
        }
    }

    private fun <T> await(start: ((Result<T>) -> Unit) -> Unit): T {
        val result = LinkedBlockingQueue<Result<T>>()
        start { result.add(it) }
        return checkNotNull(result.poll(10, TimeUnit.SECONDS)) { "Reading fixture callback missing" }.getOrThrow()
    }

    private class Documents(
        query: String = "", private val content: List<String> = emptyList(), private val missing: Set<Int> = emptySet(),
    ) : AutoCloseable {
        val token = UUID.randomUUID().toString()
        val titles = (1..3).map { "B69 reading ${token.take(8)} page $it" }
        private val listener = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val addresses = (1..3).map { "http://127.0.0.1:${listener.localPort}/$token/$it$query" }
        @Volatile private var closed = false
        private val server = Thread({
            while (!closed) {
                val connection = try { listener.accept() } catch (_: java.io.IOException) { break }
                try { connection.use { socket ->
                    socket.soTimeout = 5_000
                    val input = socket.getInputStream().bufferedReader()
                    val path = input.readLine()?.split(' ')?.getOrNull(1)
                    while (!input.readLine().isNullOrEmpty()) { }
                    val index = (1..3).indexOfFirst { path == "/$token/$it$query" }
                    val html = if (index < 0) "" else "<!doctype html><meta name='viewport' content='width=device-width,initial-scale=1'>" +
                        "<title>${titles[index]}</title><h1>${titles[index]}</h1>" +
                        (content.getOrNull(index) ?: "<p>A synthetic reading selection.</p>")
                    val body = html.toByteArray(Charsets.UTF_8)
                    val status = if (index < 0 || index in missing) "404 Not Found" else "200 OK"
                    val header = "HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\nCache-Control: no-store\r\n" +
                        "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                    socket.getOutputStream().apply { write(header.toByteArray(Charsets.UTF_8)); write(body); flush() }
                } } catch (_: java.io.IOException) { /* Closing a page may cancel a local request. */ }
            }
        }, "B69-reading-documents").apply { isDaemon = true; start() }

        override fun close() { closed = true; listener.close(); server.join(1_000) }
    }
}
