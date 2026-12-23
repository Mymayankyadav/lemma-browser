// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.text.InputType
import android.view.InputDevice
import android.view.MotionEvent
import android.view.inputmethod.CursorAnchorInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import org.lemma.browser.agent.BoundDriveStep
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.PauseReason
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.StepSettlement
import org.lemma.browser.agent.tabs.DriveOpenSource
import org.lemma.browser.agent.tabs.DriveTabProfile
import org.lemma.browser.core.B52ReadChecks
import org.lemma.browser.core.BrowserPage
import org.lemma.browser.core.DriveRuntimeFixture
import org.lemma.browser.core.ProfileManager
import org.lemma.browser.shell.siteinfo.ForwardingGeckoDelegates
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Use the empty Drive window so the sample Companion does not race us to install the same extension.
 * An Activity and a runtime can both exist before Gecko handles EnsureBuiltIn. Require a real document
 * callback on that runtime before the seat installs its mapper. Synthetic about:blank cannot satisfy it.
 */
internal fun GuardedBrowserFixtureTest.b52DriveActivity(): MainActivity {
    val test = instrumentation
    setActivityIntent(FixtureTest.geckoFixtureWindowIntent(test.targetContext))
    val host = getActivity()
    val runtime = test.onUi { DriveRuntimeFixture.runtime(host) }
    var loaded = false
    val page = test.onUi {
        ProfileManager(host).openPersonal(host, CATALOGUE + "book.html") { title ->
            loaded = title == "Sample book record"
        }
    }
    try {
        test.onUi { host.setContentView(page.view) }
        b50Await(test, "a live Personal document and focus before Drive extension installation") {
            loaded && host.hasWindowFocus()
        }
    } finally {
        test.onUi { page.close() }
    }
    check(test.onUi { runtime === DriveRuntimeFixture.runtime(host) }) { "The Personal runtime changed during setup" }
    return host
}

/** Real Gecko sessions on one runtime: the Owner's Personal cookie is not a Drive capability. */
class B52PersonalDriveFixture : GuardedBrowserFixtureTest() {
    private class OrdinaryEvents : BrowserPage.Events {
        override val promptDelegate = object : GeckoSession.PromptDelegate {}
        override val permissionDelegate = object : GeckoSession.PermissionDelegate {}
        val starts = mutableListOf<String>()
        var address = ""
        var title = ""
        override fun onLocation(location: String) { address = location }
        override fun onTitle(title: String) { this.title = title }
        override fun onPageStart(location: String) { starts.add(location) }
    }

    /** Like the ordinary toolbar, wrap the page delegate only after the host binds the adopted view. */
    private class BoundNavigation(session: GeckoSession) :
        ForwardingGeckoDelegates.Navigation(session.navigationDelegate) {
        var back: Boolean? = null
        var forward: Boolean? = null
        override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
            super.onCanGoBack(session, canGoBack)
            back = canGoBack
        }

        override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
            super.onCanGoForward(session, canGoForward)
            forward = canGoForward
        }
    }

    fun testOrdinaryPageAdoptsLivePersonalSessionOnceWithoutReload() {
        val test = instrumentation
        val activity = b52DriveActivity()
        val manager = test.onUi { ProfileManager(activity) }
        val runtime = test.onUi { DriveRuntimeFixture.runtime(activity) }
        val events = OrdinaryEvents()
        fun adopt(session: GeckoSession) = manager.adoptPersonal(activity, session, events)
        test.onUi {
            // Even the correct context on the very same engine is not ownership.
            val unrelated = GeckoSession(GeckoSessionSettings.Builder().contextId("personal").build())
            unrelated.open(runtime)
            try { check(adopt(unrelated) == null && unrelated.isOpen) } finally { unrelated.close() }
        }
        AdoptionSite().use { site ->
            val sessions = mutableMapOf<String, GeckoSession>()
            val adopted = CompletableFuture<BrowserPage>()
            val spare = CompletableFuture<GeckoSession>()
            B48HardSitesFixture.Seat(activity, test, site.start, setOf(site.start.port), taskTabs = true,
                onTabSession = { ref, session -> sessions[ref] = session },
                personalHandoff = { ref, session, location ->
                    if (ref == "t1") {
                        check(location == site.second && session.textInput.view == null)
                        val page = checkNotNull(adopt(session))
                        adopted.complete(page)
                        // Failure after taking ownership must not close the new ordinary page.
                        throw IllegalStateException("Host failed after taking the page")
                    } else spare.complete(session)
                },
            ).use { seat ->
                seat.start()
                test.onUi {
                    seat.runner.pause(PauseReason.TAKE_OVER)
                    check(adopt(sessions.getValue("t1")) == null) // Private
                    check(seat.browser.switchOwnerProfile("t1", DriveTabProfile.PERSONAL))
                    val live = sessions.getValue("t1")
                    check(adopt(live) == null) // Drive still owns it
                    live.loadUri(site.first.toASCIIString())
                }
                B49DeviceControls.click(test, "Continue to second page")
                B49DeviceControls.click(test, "Mark live document")
                B49DeviceControls.visible(test, "Marked before Stop")
                test.onUi {
                    check(seat.browser.openOwnerPrivateTab())
                    check(seat.browser.switchOwnerProfile("t2", DriveTabProfile.PERSONAL))
                    check(seat.browser.selectOwnerTab("t1"))
                    check(adopt(sessions.getValue("t2")) == null) // Detached view, still owned by Drive
                    val driveInput = sessions.getValue("t1").textInput.delegate
                    check(site.firstLoads.get() == 1 && site.secondLoads.get() == 1) {
                        "Before Stop: first=${site.firstLoads.get()} second=${site.secondLoads.get()}"
                    }
                    seat.runner.stop()
                    check(seat.browser.tabs().isEmpty())
                    check(sessions.getValue("t1").textInput.delegate !== driveInput)
                }
            }
            val page = adopted.get(30, TimeUnit.SECONDS)
            val session = sessions.getValue("t1")
            lateinit var navigation: BoundNavigation
            try {
                val unused = spare.get(30, TimeUnit.SECONDS)
                check(runCatching { adopt(unused) }.exceptionOrNull() is IllegalStateException) // off UI thread
                test.onUi {
                    check(unused === sessions.getValue("t2") && unused.isOpen)
                    unused.close()
                    check(adopt(unused) == null)
                    unused.open(runtime)
                    try { check(adopt(unused) == null) } finally { unused.close() }
                    check(adopt(session) == null) // already taken
                    check(session.isOpen && (page.view as GeckoView).session === session)
                    check(session.promptDelegate === events.promptDelegate &&
                        session.permissionDelegate === events.permissionDelegate)
                    check(session.textInput.view === page.view)
                    activity.setContentView(page.view)
                    navigation = BoundNavigation(session)
                    session.navigationDelegate = navigation
                    val ordinaryInput = session.textInput.delegate
                    check(page.syncCurrentState())
                    check(events.address == site.second.toASCIIString() && events.title == "Personal adoption")
                    check(navigation.back == true && navigation.forward == false)
                    check(session.textInput.delegate === ordinaryInput)
                }
                B49DeviceControls.visible(test, "Marked before Stop")
                B49DeviceControls.click(test, "Edit Personal note")
                val input = test.onUi { session.textInput }
                val ordinary = test.onUi { input.delegate }
                val focus = EditorFocus(session, ordinary)
                val ime = activity.getSystemService(InputMethodManager::class.java)
                val began = SystemClock.elapsedRealtime()
                var typedAt: Long? = null

                // Gecko may return a connection before selection and Android IME binding settle.
                // The page signals trusted focus only for the empty note.
                fun editorReady(): Boolean {
                    if (!focus.focused || input.view !== page.view || !page.view.hasFocus() ||
                        !page.view.hasWindowFocus() || events.title != "Empty note focused" ||
                        !ime.isActive(page.view)) return false
                    val info = EditorInfo()
                    if (page.view.onCreateInputConnection(info) == null) return false
                    val type = info.inputType and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)
                    return type == InputType.TYPE_CLASS_TEXT && info.initialSelStart == 0 && info.initialSelEnd == 0
                }

                fun evidence(): String = test.onUi {
                    val info = EditorInfo()
                    val connected = page.view.onCreateInputConnection(info) != null
                    val now = SystemClock.elapsedRealtime()
                    val stage = when (events.title) {
                        "Personal adoption" -> "initial"
                        "Empty note focused" -> "readySignal"
                        "Note blurred" -> "blur"
                        "Note input untrusted" -> "untrusted"
                        "Note input mismatch" -> "word"
                        "Note state mismatch" -> "state"
                        "Ordinary input received" -> "complete"
                        else -> "other"
                    }
                    // selection is the caret that GeckoView last reported, not how many letters the note holds.
                    "stage=$stage elapsed=${now - began}ms sinceKeys=${typedAt?.let { now - it }} " +
                        "observed=${focus.focused} bound=${input.view === page.view} ordinary=${input.delegate === ordinary} " +
                        "focus=${page.view.hasFocus()} window=${page.view.hasWindowFocus()} active=${ime.isActive(page.view)} " +
                        "connection=$connected type=${info.inputType} selection=${info.initialSelStart}/${info.initialSelEnd} " +
                        "starts=${events.starts.size} loads=${site.firstLoads.get()}/${site.secondLoads.get()}"
                }

                // Only after a failure: the same document sends what its note held after each input event.
                fun typed(): String = runCatching {
                    test.onUi { session.loadUri(site.second.resolve("#typed").toASCIIString()) }
                    site.typed.get(5, TimeUnit.SECONDS)
                }.getOrDefault("values not reported")
                try {
                    tapPersonalNote(test, page) {
                        check(input.view === page.view && input.delegate === ordinary)
                        input.setDelegate(focus)
                    }
                    b50Await(test, "ordinary Personal editor") {
                        input.delegate === focus && editorReady()
                    }
                } catch (failure: IllegalStateException) {
                    throw IllegalStateException("Ordinary Personal editor: ${evidence()}", failure)
                } finally {
                    test.onUi { if (input.delegate === focus) input.setDelegate(ordinary) }
                }
                try {
                    test.onUi { check(input.delegate === ordinary && input.view === page.view && editorReady()) }
                    typedAt = SystemClock.elapsedRealtime()
                    test.sendStringSync("owner")
                    b50Await(test, "trusted input in the adopted document") { events.title == "Ordinary input received" }
                } catch (failure: IllegalStateException) {
                    throw IllegalStateException(
                        "Trusted input in the adopted document: ${evidence()} ${typed()}", failure)
                }
                test.onUi {
                    val evidence = "After typing: starts=${events.starts} " +
                        "first=${site.firstLoads.get()} second=${site.secondLoads.get()}"
                    check(events.starts.isEmpty()) { "Unexpected page start. $evidence" }
                    check(site.firstLoads.get() == 1) { "Unexpected first page count. $evidence" }
                    check(site.secondLoads.get() == 1) { "Unexpected second page count. $evidence" }
                    check(events.address == site.second.toASCIIString() && events.title == "Ordinary input received")
                    check(navigation.back == true && navigation.forward == false)
                    session.goBack()
                }
                B49DeviceControls.visible(test, "Continue to second page")
                test.onUi { session.goForward() }
                B49DeviceControls.visible(test, "Mark live document")
            } finally {
                test.onUi { page.close() }
            }
            check(test.onUi { !session.isOpen && !page.syncCurrentState() })
        }
    }

    /** Gecko can expose an Android input connection before it has focused the page's editor.
     * Forward even the Java default methods so observing focus never replaces ordinary keyboard behavior.
     */
    private class EditorFocus(
        private val adopted: GeckoSession,
        private val ordinary: GeckoSession.TextInputDelegate,
    ) : GeckoSession.TextInputDelegate {
        var focused = false
            private set

        override fun restartInput(session: GeckoSession, reason: Int) {
            ordinary.restartInput(session, reason)
            if (session !== adopted) return
            when (reason) {
                GeckoSession.TextInputDelegate.RESTART_REASON_FOCUS -> focused = true
                GeckoSession.TextInputDelegate.RESTART_REASON_BLUR -> focused = false
            }
        }

        override fun showSoftInput(session: GeckoSession) = ordinary.showSoftInput(session)
        override fun hideSoftInput(session: GeckoSession) = ordinary.hideSoftInput(session)
        override fun updateSelection(session: GeckoSession, start: Int, end: Int, compositionStart: Int, compositionEnd: Int) =
            ordinary.updateSelection(session, start, end, compositionStart, compositionEnd)
        override fun updateExtractedText(session: GeckoSession, request: ExtractedTextRequest, text: ExtractedText) =
            ordinary.updateExtractedText(session, request, text)
        override fun updateCursorAnchorInfo(session: GeckoSession, info: CursorAnchorInfo) =
            ordinary.updateCursorAnchorInfo(session, info)
    }

    /** GeckoView requests Android focus on a native DOWN. A virtual button click alone skips that path. */
    private fun tapPersonalNote(test: Instrumentation, page: BrowserPage, beforeDown: () -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) test.uiAutomation.clearCache()
        val target = Rect()
        check(PersonalTabsFixture.findMatchingControl(test, 15_000, EditText::class.java) { node ->
            val labelled = listOf(node.hintText, node.text, node.contentDescription)
                .any { it?.toString() == "Personal note" }
            if (!node.isEditable || !labelled || node.packageName?.toString() != test.targetContext.packageName) {
                return@findMatchingControl false
            }
            node.getBoundsInScreen(target)
            !target.isEmpty
        }) { "Missing the visible Personal note editor" }
        test.onUi {
            val visible = Rect()
            check(page.view.getGlobalVisibleRect(visible) && visible.contains(target.centerX(), target.centerY()))
            beforeDown()
        }
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val touch = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                target.exactCenterX(), target.exactCenterY(), 0)
            touch.source = InputDevice.SOURCE_TOUCHSCREEN
            try { test.sendPointerSync(touch) } finally { touch.recycle() }
        }
        test.waitForIdleSync()
    }

    fun testDeferredAdoptionReplaysTheCurrentDocumentAfterBinding() {
        val test = instrumentation
        val activity = b52DriveActivity()
        val sessions = mutableMapOf<String, GeckoSession>()
        val released = CompletableFuture<GeckoSession>()
        AdoptionSite().use { site ->
            B48HardSitesFixture.Seat(activity, test, site.start, setOf(site.start.port), taskTabs = true,
                onTabSession = { ref, session -> sessions[ref] = session },
                personalHandoff = { _, session, _ -> released.complete(session) },
            ).use { seat ->
                seat.start()
                test.onUi {
                    seat.runner.pause(PauseReason.TAKE_OVER)
                    check(seat.browser.switchOwnerProfile("t1", DriveTabProfile.PERSONAL))
                    sessions.getValue("t1").loadUri(site.parked.toASCIIString())
                }
                B49DeviceControls.click(test, "Advance within document")
                B49DeviceControls.visible(test, "Waiting to transfer")
                test.onUi { seat.runner.stop() }
            }
            val session = released.get(30, TimeUnit.SECONDS)
            val events = OrdinaryEvents()
            var adopted: BrowserPage? = null
            try {
                // The app has not attached the tab yet. A real same-document traversal and
                // the site's popstate handler change all four values since Drive detached.
                test.onUi {
                    check(session.isOpen && session.textInput.view == null)
                    session.goBack()
                }
                lateinit var navigation: BoundNavigation
                // The HTTP witness and Gecko's UI callbacks travel on different threads.
                // Adopt and sync once, then await the complete native state within the same deadline.
                b50Await(test, "current address, title and history after the parked document changed") {
                    if (site.changed.count != 0L) return@b50Await false
                    if (adopted == null) {
                        val page = checkNotNull(ProfileManager(activity).adoptPersonal(activity, session, events))
                        adopted = page
                        activity.setContentView(page.view)
                        navigation = BoundNavigation(session)
                        session.navigationDelegate = navigation
                        check(page.syncCurrentState())
                    }
                    events.address == site.parked.toASCIIString() && events.title == "Changed while parked" &&
                        navigation.back == false && navigation.forward == true
                }
                B49DeviceControls.visible(test, "Returned while parked")
                test.onUi {
                    check(events.address == site.parked.toASCIIString() && events.title == "Changed while parked")
                    check(navigation.back == false && navigation.forward == true)
                    check(events.starts.isEmpty() && site.parkedLoads.get() == 1)
                }
            } finally {
                test.onUi { adopted?.close() ?: session.close() }
            }
        }
    }

    private class AdoptionSite : AutoCloseable {
        private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val start = URI("http://127.0.0.1:" + server.localPort + "/start")
        val first = start.resolve("/first")
        val second = start.resolve("/second")
        val parked = start.resolve("/parked")
        val changed = CountDownLatch(1)
        val parkedLoads = AtomicInteger()
        val firstLoads = AtomicInteger()
        val secondLoads = AtomicInteger()
        val typed = CompletableFuture<String>()
        private val worker = thread(name = "B52 live Personal page", isDaemon = true) {
            while (!server.isClosed) {
                try {
                    server.accept().use { socket ->
                        socket.soTimeout = 2_000
                        val input = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                        val path = input.readLine()?.split(' ')?.getOrNull(1)
                        while (input.readLine()?.isNotEmpty() == true) Unit
                        if (path?.startsWith("/typed?") == true)
                            typed.complete(URLDecoder.decode(path.substringAfter('?'), "UTF-8"))
                        val content = when (path) {
                            "/changed" -> {
                                changed.countDown()
                                "OK"
                            }
                            "/parked" -> {
                                parkedLoads.incrementAndGet()
                                """
                                    <h1 id="status">Initial page</h1>
                                    <button onclick="advance()">Advance within document</button>
                                    <script>
                                      function advance() {
                                        history.pushState({}, '', '#waiting');
                                        document.title = 'Waiting';
                                        document.getElementById('status').textContent = 'Waiting to transfer';
                                      }
                                      addEventListener('popstate', () => {
                                        document.title = 'Changed while parked';
                                        document.getElementById('status').textContent = 'Returned while parked';
                                        fetch('/changed');
                                      });
                                    </script>
                                """.trimIndent()
                            }
                            "/first" -> {
                                firstLoads.incrementAndGet()
                                """<a href="/second">Continue to second page</a>"""
                            }
                            "/second" -> {
                                secondLoads.incrementAndGet()
                                """
                                    <h1 id="marker">Second page</h1>
                                    <button onclick="markDocument()">Mark live document</button>
                                    <p><input id="draft" aria-label="Unsaved Personal draft" autocomplete="off"></p>
                                    <p><button onclick="document.getElementById('note').hidden=false">Edit Personal note</button></p>
                                    <input id="note" aria-label="Personal note" autocomplete="off" hidden>
                                    <script>
                                      function markDocument() {
                                        document.getElementById('draft').value = 'Unsaved before Stop';
                                        document.getElementById('marker').textContent = 'Marked before Stop';
                                      }
                                      const note = document.getElementById('note');
                                      note.addEventListener('focus', event => {
                                        if (event.isTrusted && document.activeElement === note && note.value === '')
                                          document.title = 'Empty note focused';
                                      });
                                      note.addEventListener('blur', () => {
                                        if (document.title === 'Empty note focused') document.title = 'Note blurred';
                                      });
                                      note.addEventListener('input', event => {
                                        if (event.isTrusted && event.target.value === 'owner' &&
                                            document.getElementById('draft').value === 'Unsaved before Stop' &&
                                            document.getElementById('marker').textContent === 'Marked before Stop')
                                          document.title = 'Ordinary input received';
                                        else if (document.title !== 'Ordinary input received') {
                                          if (!event.isTrusted) document.title = 'Note input untrusted';
                                          else if (!'owner'.startsWith(event.target.value)) document.title = 'Note input mismatch';
                                          else if (event.target.value === 'owner') document.title = 'Note state mismatch';
                                        }
                                      });
                                      // Kept in memory and sent only when a failed case asks through #typed.
                                      const typed = [];
                                      note.addEventListener('input', event =>
                                        typed.push([note.value, note.selectionStart, event.timeStamp]));
                                      addEventListener('hashchange', () => fetch('/typed?' + encodeURIComponent(
                                        'values=[' + typed.map(e => e[0]) + '] carets=[' + typed.map(e => e[1]) +
                                        '] sinceFirstInput=[' +
                                        typed.map(e => Math.round(e[2] - typed[0][2])) + ']ms')));
                                    </script>
                                """.trimIndent()
                            }
                            else -> "<p>Starting Private</p>"
                        }
                        val body = ("""<!doctype html><meta name="viewport" content="width=device-width">""" +
                            "<title>Personal adoption</title>" + content).toByteArray()
                        socket.getOutputStream().apply {
                            write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                                "Cache-Control: no-store\r\nContent-Length: " + body.size + "\r\nConnection: close\r\n\r\n")
                                .toByteArray(Charsets.US_ASCII))
                            write(body)
                            flush()
                        }
                    }
                } catch (_: IOException) {
                    // Gecko may abandon a speculative connection.
                }
            }
        }

        override fun close() {
            server.close()
            worker.join(3_000)
            check(!worker.isAlive)
        }
    }

    fun testOwnerMapCannotAuthorizeGuardedReads() {
        val test = instrumentation
        test.onUi { B52ReadChecks.afterAudit() }
        B49ProfilesFixture.RootPage().use { root ->
            val address = URI(root.address + "/read")
            val sessions = mutableMapOf<String, GeckoSession>()
            B48HardSitesFixture.Seat(b52DriveActivity(), test, address, setOf(address.port), taskTabs = true,
                personalHandoff = { _, session, _ -> session.close() },
                onTabSession = { ref, session -> sessions[ref] = session },
            ).use { seat ->
                seat.start()
                test.onUi {
                    seat.runner.pause(PauseReason.TAKE_OVER)
                    check(seat.browser.switchOwnerProfile("t1", DriveTabProfile.PERSONAL))
                    sessions.getValue("t1").loadUri(address.toASCIIString())
                }
                seat.awaitMap { it.optString("title") == "B49 root" }
                test.onUi { B52ReadChecks.guardedPaths(seat.browser) }.get(10, TimeUnit.SECONDS)
                seat.awaitMap { it.optString("title") == "B49 root" }
            }
        }
    }

    fun testPreparedOpenAndOwnerLongPressKeepSourcePage() {
        val test = instrumentation
        B49ProfilesFixture.RootPage().use { root ->
            val address = URI(root.address + "/read")
            val sessions = mutableMapOf<String, GeckoSession>()
            B48HardSitesFixture.Seat(b52DriveActivity(), test, address, setOf(address.port), taskTabs = true,
                personalHandoff = { _, session, _ -> session.close() },
                onTabSession = { ref, session -> sessions[ref] = session },
            ).use { seat ->
                seat.useTaskControls()
                seat.start()
                fun boundOpen(step: DriveStep.OpenTab) = test.onUi {
                    val source = checkNotNull(seat.browser.currentTabBinding())
                    seat.runner.runBound(listOf(BoundDriveStep(step, source)))
                }.get(30, TimeUnit.SECONDS).single().outcome
                check(boundOpen(DriveStep.OpenTab(address)) == StepOutcome.APPLIED)
                val opener = test.onUi { checkNotNull(seat.browser.currentTabBinding()) }
                check(opener.tabRef == "t2" && opener.profile == DriveTabProfile.PRIVATE)
                check(boundOpen(DriveStep.OpenTab(address, DriveOpenSource.LINK, opener.tabRef,
                    opener.tabVersion)) == StepOutcome.APPLIED)
                val prepared = checkNotNull(test.onUi { seat.browser.prepare(DriveStep.OpenTab(address)) }
                    .get(10, TimeUnit.SECONDS))
                test.onUi {
                    val source = checkNotNull(seat.browser.currentTabBinding())
                    check(source.tabRef == "t3" && source.profile == DriveTabProfile.PRIVATE)
                    val original = sessions.getValue(source.tabRef)
                    seat.openGroupRowInPersonal("3")
                    val tabs = seat.browser.tabs()
                    val retained = checkNotNull(tabs.single { it.id == source.tabRef }.identity)
                    val child = checkNotNull(tabs.single { it.selected }.identity)
                    check(tabs.size == 4 && child.binding.tabRef != source.tabRef)
                    check(retained.binding.profile == DriveTabProfile.PRIVATE)
                    check(original.isOpen && sessions.getValue(source.tabRef) === original)
                    check(child.binding.profile == DriveTabProfile.PERSONAL && child.openerRef == source.tabRef)
                    check(child.contextId != retained.contextId)
                    check(sessions.getValue(child.binding.tabRef).settings.contextId == child.contextId)
                }
                seat.awaitMap { it.optString("title") == "B49 root" }
                test.onUi {
                    // A completed opening can leave an ungranted child selected. Even while the
                    // runner owns the step, the child must produce no URL, title or content signal.
                    val settled = seat.browser.settle(prepared) { true }
                    check(settled.isDone && settled.join() == StepSettlement())
                    check(seat.runner.giveBack())
                }
                check(boundOpen(DriveStep.OpenTab(address)) == StepOutcome.BLOCKED) // no Personal read grant
                test.onUi {
                    seat.runner.pause(PauseReason.TAKE_OVER)
                    check(seat.browser.selectOwnerTab("t3"))
                }
                seat.awaitMap { it.optString("title") == "B49 root" }
            }
        }
    }

    fun testPersonalCookieIsSharedButPrivateIsolatedAndEndHandsOff() {
        val test = instrumentation
        val activity = b52DriveActivity()
        B49ProfilesFixture.RootPage().use { root ->
            // Seed exactly the container used by a real ordinary tab. An unnamed
            // GeckoSession on this runtime is a different cookie jar.
            val seeded = CompletableFuture<Boolean>()
            val ordinary = test.onUi {
                ProfileManager(activity).openPersonal(activity, root.address + "/seed", object : BrowserPage.Events {
                    override fun onTitle(title: String) = Unit
                    override fun onPageStop(success: Boolean) { seeded.complete(success) }
                })
            }
            try {
                check(seeded.get(30, TimeUnit.SECONDS)) { "The ordinary Personal session did not seed its cookie" }
                val ordinaryContext = test.onUi {
                    val session = checkNotNull((ordinary.view as GeckoView).session)
                    check(session.isOpen && !session.settings.usePrivateMode)
                    checkNotNull(session.settings.contextId)
                }
                val adopted = CompletableFuture<GeckoSession>()
                val sessions = mutableMapOf<String, GeckoSession>()
                val address = URI(root.address + "/read")
                B48HardSitesFixture.Seat(activity, test, address, setOf(address.port), taskTabs = true,
                    personalHandoff = { _, session, _ -> adopted.complete(session) },
                    onTabSession = { ref, session -> sessions[ref] = session },
                ).use { seat ->
                    seat.start()
                    // B49's status lives in an h1, which PageMapper correctly exposes as
                    // role=heading rather than B48's role=text helper.
                    fun storage(expected: String) = seat.awaitMap { page ->
                        seat.entries(page).any { element ->
                            element.optString("role") == "heading" && element.optString("name") == expected
                        }
                    }
                    storage("B49 cookie=no storage=no") // Drive starts Private
                    test.onUi {
                        seat.runner.pause(PauseReason.TAKE_OVER)
                        val before = checkNotNull(seat.browser.currentTabBinding())
                        check(before.profile == DriveTabProfile.PRIVATE)
                        check(seat.browser.switchOwnerProfile(before.tabRef, DriveTabProfile.PERSONAL))
                        val personal = checkNotNull(seat.browser.currentTabBinding())
                        check(personal.profile == DriveTabProfile.PERSONAL && personal.tabVersion > before.tabVersion)
                        val current = sessions.getValue(before.tabRef)
                        check(!current.settings.usePrivateMode && current.settings.contextId == ordinaryContext) {
                            "Drive Personal did not use the ordinary Personal session context"
                        }
                        current.loadUri(address.toASCIIString())
                    }
                    storage("B49 cookie=yes storage=yes")
                    test.onUi {
                        check(seat.browser.openOwnerPrivateTab(address))
                        check(seat.browser.currentTabBinding()?.profile == DriveTabProfile.PRIVATE)
                    }
                    storage("B49 cookie=no storage=no")
                    test.onUi { check(seat.browser.selectOwnerTab("t1")) }
                    storage("B49 cookie=yes storage=yes")
                    // A popup inherits the live opener's container. Its close must
                    // leave both the opener and the ordinary browser signed in.
                    B49DeviceControls.click(test, "Open B49 popup")
                    B49DeviceControls.visible(test, "B49 popup loaded")
                    val child = test.onUi {
                        val active = checkNotNull(seat.browser.currentTabBinding())
                        check(active.profile == DriveTabProfile.PERSONAL && active.tabRef != "t1")
                        check(sessions.getValue(active.tabRef).settings.contextId == ordinaryContext)
                        active.tabRef
                    }
                    B49DeviceControls.click(test, "Read this root")
                    storage("B49 cookie=yes storage=yes")
                    test.onUi {
                        check(seat.browser.closeOwnerTab(child))
                        check(seat.browser.currentTabBinding()?.tabRef == "t1")
                    }
                    storage("B49 cookie=yes storage=yes")
                    test.onUi { seat.runner.stop() }
                    val returned = adopted.get(30, TimeUnit.SECONDS)
                    check(test.onUi { returned.isOpen && seat.browser.tabs().isEmpty() })
                    check(test.onUi { returned === sessions.getValue("t1") && returned.settings.contextId == ordinaryContext })
                    check(test.onUi { seat.runner.state.mode == org.lemma.browser.agent.DriveMode.STOPPED })
                    // Ordinary Personal now owns the open session; retiring the Drive did not delete its data.
                    test.onUi { returned.close() }
                }
                // Re-read through the real ordinary browser after all Drive tabs
                // have closed. No Drive-owned reader is present at this point.
                test.onUi {
                    activity.setContentView(ordinary.view)
                    ordinary.navigate(address.toASCIIString())
                }
                B49DeviceControls.visible(test, "B49 cookie=yes storage=yes")
            } finally {
                test.onUi { ordinary.close() }
            }
        }
    }
}
