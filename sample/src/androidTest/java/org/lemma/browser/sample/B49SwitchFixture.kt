// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import java.io.IOException
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertSame
import junit.framework.Assert.assertTrue
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.shell.PrivateTabsActivity
import org.lemma.browser.shell.R
import org.lemma.browser.shell.companion.CompanionEvent
import org.lemma.browser.shell.settings.AskSharing
import org.lemma.browser.shell.settings.BrowserPreferences

/** The real mode button, native confirmation and two-process replacement. */
@Suppress("DEPRECATION")
class B49SwitchFixture : GuardedBrowserFixtureTest() {
    fun testPersonalRecreationAfterVoteThenPublication() = recreateAfterVote(publish = true)

    fun testPersonalRecreationAfterVoteThenRejection() = recreateAfterVote(publish = false)

    private fun recreateAfterVote(publish: Boolean) {
        val test = instrumentation
        PersonalTabsFixture.withFreshB49Tabs(test, this::getActivity) { initial, _, _ ->
            val task = onMain(test) { initial.taskId }
            val monitor = test.addMonitor(MainActivity::class.java.name, null, false)
            var pending: B49SwitchRecoveryFixture.Recreation? = null
            try {
                val vote = onMain(test) { B49SwitchRecoveryFixture.Recreation(initial.tray) }
                pending = vote
                onMain(test) { initial.recreate() }
                await("Personal host recreated in the original task") {
                    onMain(test) {
                        val current = monitor.lastActivity as? MainActivity
                        if (!initial.isDestroyed || current == null || current === initial ||
                            current.taskId != task || current.isDestroyed || current.isFinishing) false else {
                            setActivity(current)
                            current.hasWindowFocus()
                        }
                    }
                }
                val current = getActivity()
                onMain(test) { vote.decide(current.tray, publish) }
                test.waitForIdleSync()
                onMain(test) { vote.checkResult(current.tray, publish) }
            } finally {
                test.removeMonitor(monitor)
                pending?.cancel()
                test.waitForIdleSync()
            }
        }
    }

    fun testNarrowTargetsFilledFormStayAndBlankReplacement() {
        val test = instrumentation
        PersonalTabsFixture.withFreshB49Tabs(test, this::getActivity) { initial, _, snapshot ->
            val task = onMain(test) { initial.taskId }
            var activity = initial
            var root = onMain(test) { activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) }
            var originalWidth = onMain(test) { root.layoutParams.width }
            fun narrowWidth() = (320 * resourcesDensity(activity)).roundToInt()
            fun sourceRetired(id: String): Boolean {
                // A destroyed Activity also reports no live selection. Verify the committed tab list.
                if (onMain(test) { activity.tray.selectedPersonalTab()?.id == id }) return false
                val rows = snapshot.readLines().drop(1)
                return rows.isNotEmpty() && rows.none { it.substringBefore('\t') == id }
            }
            val monitor = test.addMonitor(MainActivity::class.java.name, null, false)
            fun followPersonalWindow() {
                // Android may reclaim the stopped host while the separate Private task is in front.
                val resumed = monitor.lastActivity as? MainActivity ?: return
                if (!activity.isDestroyed || resumed.isDestroyed || resumed.isFinishing || resumed.taskId != task) return
                activity = resumed
                setActivity(resumed) // withFreshTabs must destroy the live host before removing its Room store.
                root = resumed.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
                originalWidth = root.layoutParams.width
                root.layoutParams = root.layoutParams.apply { width = narrowWidth() }
            }
            fun returnedToBlankPersonal(): Boolean = onMain(test) {
                followPersonalWindow()
                !activity.isDestroyed && activity.hasWindowFocus() && root.width == narrowWidth() &&
                    activity.findViewById<View>(R.id.new_tab_search)?.isShown == true
            }
            try {
                onMain(test) {
                    root.layoutParams = root.layoutParams.apply { width = narrowWidth() }
                }
                test.waitForIdleSync()
                onMain(test) {
                    val mode = activity.findViewById<View>(R.id.b49_profile_switch)
                    val star = activity.findViewById<View>(R.id.browser_ask)
                    val row = mode.parent as ViewGroup
                    val minimum = (48 * resourcesDensity(activity)).roundToInt()
                    assertEquals("Personal, switch to Private", mode.contentDescription.toString())
                    assertSame(row, star.parent)
                    assertEquals(row.indexOfChild(mode) + 1, row.indexOfChild(star))
                    assertEquals((320 * resourcesDensity(activity)).roundToInt(), root.width)
                    for (control in listOf(mode, star)) {
                        val rect = Rect()
                        assertTrue(control.getGlobalVisibleRect(rect))
                        assertTrue(rect.width() >= minimum && rect.height() >= minimum)
                    }
                    // Reader's separate 48dp target and the site chip may not starve the address.
                    val address = activity.findViewById<View>(R.id.browser_omnibox)
                    val addressRect = Rect()
                    assertTrue("Address target must remain visible at 320dp", address.getGlobalVisibleRect(addressRect))
                    assertTrue("Address target must retain at least 48dp", addressRect.width() >= minimum)
                }
                val original = onMain(test) { checkNotNull(activity.tray.selectedPersonalTab()) }
                onMain(test) { assertTrue(activity.findViewById<View>(R.id.b49_profile_switch).performClick()) }
                assertTrue("Clean loaded catalogue switches without asking",
                    control(test, "Private, switch to Personal", false))
                assertTrue("A clean document must not show pending-work confirmation",
                    !control(test, "Switch to Private?", false))
                await("Only the clean source tab is retired") {
                    sourceRetired(original.id)
                }
                assertTrue(control(test, "Private, switch to Personal", true))
                assertTrue(control(test, "Personal, switch to Private", false))
                await("Return to blank Personal for the dirty form") {
                    returnedToBlankPersonal()
                }

                FormPage().use { form ->
                    onMain(test) {
                        activity.tray.openOmnibox()
                        activity.findViewById<EditText>(R.id.browser_address).apply {
                            setText(form.address)
                            onEditorAction(EditorInfo.IME_ACTION_GO)
                        }
                    }
                    await("The real form loads") { onMain(test) { activity.title.toString() == "B49 unsaved form" } }
                    await("The 320dp form article is Reader-eligible") {
                        onMain(test) { activity.findViewById<View>(R.id.page_reader_button)?.isShown == true }
                    }
                    onMain(test) {
                        val address = activity.findViewById<View>(R.id.browser_omnibox)
                        val measured = Rect()
                        assertTrue("Reader must leave address visible", address.getGlobalVisibleRect(measured))
                        assertTrue("Reader must leave 48dp of address", measured.width() >=
                            (48 * resourcesDensity(activity)).roundToInt())
                    }
                    // Gecko exposes an empty HTML input's accessible label as its hint.
                    // Require the exact labelled editor, never its neighbouring static text.
                    assertTrue("The Unsaved draft editor must accept input",
                        PersonalTabsFixture.findMatchingControl(test, 15_000, EditText::class.java) { node ->
                            val labelled = listOf(node.hintText, node.text, node.contentDescription)
                                .any { it?.toString() == "Unsaved draft" }
                            node.isEditable && labelled &&
                                node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                                    putString(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Keep this draft")
                                })
                        })
                    assertTrue("The draft value must appear in the page", control(test, "Keep this draft", false))
                    await("The actual page receives a trusted input event") {
                        onMain(test) { activity.title.toString() == "B49 edited form" }
                    }
                    // Close the keyboard, not the page, before tapping the mode button.
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                        onMain(test) { root.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true }) {
                        test.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    }
                    val selected = onMain(test) { checkNotNull(activity.tray.selectedPersonalTab()) }
                    onMain(test) { assertTrue(activity.findViewById<View>(R.id.b49_profile_switch).performClick()) }
                    assertTrue(control(test, "Switch to Private?", false))
                    assertTrue(control(test, "Stay", true))
                    await("Stay restores the form window") { onMain(test) { activity.hasWindowFocus() } }
                    assertEquals(selected, onMain(test) { activity.tray.selectedPersonalTab() })
                    assertTrue(control(test, "Keep this draft", false))
                    onMain(test) { assertTrue(activity.findViewById<View>(R.id.b49_profile_switch).performClick()) }
                    assertTrue(control(test, "Switch to Private", true, Button::class.java))
                    assertTrue(control(test, "Private, switch to Personal", false))
                    await("The old Personal tab was removed after Private admission") {
                        sourceRetired(selected.id)
                    }
                    // Private is now a blank native home. Its switch needs no confirmation.
                    assertTrue(control(test, "Private, switch to Personal", true))
                    assertTrue(control(test, "Personal, switch to Private", false))
                    await("Personal receives a fresh native home") {
                        returnedToBlankPersonal()
                    }
                }
            } finally {
                try {
                    val focused = onMain(test) {
                        followPersonalWindow()
                        activity.hasWindowFocus()
                    }
                    if (!focused) test.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    onMain(test) { root.layoutParams = root.layoutParams.apply { width = originalWidth } }
                } finally {
                    test.removeMonitor(monitor)
                }
            }
        }
    }

    fun testInheritedFrameDraftRequiresTheSwitchConfirmation() {
        val test = instrumentation
        PersonalTabsFixture.withFreshB49Tabs(test, this::getActivity) { activity, _, _ ->
            FormPage(inherited = true).use { form ->
                onMain(test) { assertTrue(activity.tray.openPersonalAddress(form.address)) }
                await("The inherited form loads") { onMain(test) { activity.title.toString() == "B49 inherited form" } }
                assertTrue(PersonalTabsFixture.findMatchingControl(test, 15_000, EditText::class.java) { node ->
                    node.isEditable && listOf(node.hintText, node.text, node.contentDescription)
                        .any { it?.toString() == "Frame draft" } &&
                        node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                            putString(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Keep frame draft")
                        })
                })
                await("A trusted input reaches the inherited frame") {
                    onMain(test) { activity.title.toString() == "B49 trusted frame edit" }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    onMain(test) { activity.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true }) {
                    test.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                }
                val edited = onMain(test) { checkNotNull(activity.tray.selectedPersonalTab()) }
                onMain(test) { assertTrue(activity.findViewById<View>(R.id.b49_profile_switch).performClick()) }
                assertTrue(control(test, "Switch to Private?", false))
                assertTrue(control(test, "Stay", true))
                await("Stay keeps the frame form") { onMain(test) { activity.hasWindowFocus() } }
                assertEquals(edited, onMain(test) { activity.tray.selectedPersonalTab() })
                assertTrue(control(test, "Keep frame draft", false))
            }
        }
    }

    fun testClosedShadowDraftRequiresStayOrExplicitSwitch() {
        val test = instrumentation
        PersonalTabsFixture.withFreshB49Tabs(test, this::getActivity) { activity, context, snapshot ->
            FormPage(shadow = true).use { form ->
                val task = onMain(test) { activity.taskId }
                check(task >= 0)
                val peer = onMain(test) { checkNotNull(activity.tray.selectedPersonalTab()).id }
                onMain(test) { assertTrue(activity.tray.openPersonalAddress(form.address)) }
                await("The shadow form loads") { onMain(test) { activity.title.toString() == "B49 shadow form" } }
                assertTrue(PersonalTabsFixture.findMatchingControl(test, 15_000, EditText::class.java) { node ->
                    node.isEditable && listOf(node.hintText, node.text, node.contentDescription)
                        .any { it?.toString() == "Shadow draft" } &&
                        node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                            putString(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Keep shadow draft")
                        })
                })
                await("A trusted input reaches the window with only the host visible") {
                    onMain(test) { activity.title.toString() == "B49 trusted shadow edit" }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    onMain(test) { activity.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true }) {
                    test.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                }
                val edited = onMain(test) { checkNotNull(activity.tray.selectedPersonalTab()) }
                assertTrue(edited.id != peer)
                val monitor = test.addMonitor(MainActivity::class.java.name, null, false)
                AutoCloseable {
                    AutoCloseable { test.removeMonitor(monitor) }.use {
                        onMain(test) { PrivateTabsActivity.stop(context) }
                        PersonalTabsFixture.awaitWindow(activity, {
                            val host = if (activity.isDestroyed) monitor.lastActivity as? MainActivity else activity
                            if (host == null || host.isDestroyed || host.isFinishing || host.taskId != task) false else {
                                if (host !== activity) setActivity(host)
                                host.hasWindowFocus()
                            }
                        }, "return to the remaining Personal tab")
                    }
                }.use {
                    fun tapMode() {
                        onMain(test) { assertTrue(activity.findViewById<View>(R.id.b49_profile_switch).performClick()) }
                        assertTrue(control(test, "Switch to Private?", false))
                    }
                    tapMode()
                    assertTrue(control(test, "Stay", true))
                    await("Stay keeps the shadow form") { onMain(test) { activity.hasWindowFocus() } }
                    assertEquals(edited, onMain(test) { activity.tray.selectedPersonalTab() })
                    assertTrue(control(test, "Keep shadow draft", false))
                    tapMode()
                    assertTrue(control(test, "Switch to Private", true, Button::class.java))
                    assertTrue(control(test, "Private, switch to Personal", false))
                    await("Only the edited tab leaves the persisted Personal tabs") {
                        val live = snapshot.readLines().drop(1).map { it.substringBefore('\t') }
                        peer in live && edited.id !in live
                    }
                }
            }
        }
    }

    fun testStayKeepsReplyAndSwitchRetiresOnlyTheAsk() {
        val test = instrumentation
        PersonalTabsFixture.withFreshB49Tabs(test, this::getActivity) { owner, context, snapshot ->
            val prefs = BrowserPreferences.from(owner)
            val restore = onMain(test) { prefs.set(BrowserPreferences.AskShares, AskSharing.NOTHING) }
            try {
                // Keep a live ungrouped Personal peer while the question's source retires.
                B34CompanionFixture.withHttpsPage(owner, test) { _, _ ->
                    val peer = onMain(test) { checkNotNull(owner.tray.selectedPersonalTab()).id }
                    onMain(test) { check(owner.tray.openPersonalAddress(CATALOGUE + "book.html")) }
                    await("second Personal page") { onMain(test) {
                        owner.title.toString() == "Sample book record" &&
                            owner.tray.selectedPersonalTab()?.id?.let { it != peer } == true
                    } }
                    B34CompanionFixture.withHttpsPage(owner, test) { _, _ ->
                        val source = onMain(test) { checkNotNull(owner.tray.selectedPersonalTab()).id }
                        check(source != peer)
                        val fake = checkNotNull(owner.companionFixture)
                        val prompt = "Compare these plans"
                        val answer = "Annual costs less [1]."
                        val quote = "Annual plan"
                        val citation = owner.getString(R.string.companion_reference, 1, quote)
                        val question = "Which plan should I choose?"
                        val cancelled = owner.getString(R.string.b49_cancelled_question, question)
                        val choices = listOf("Use annual", "Use monthly")
                        val attachment = onMain(test) { owner.companion.open(prompt); fake.confirm() }
                        await("listening") { onMain(test) { B34CompanionFixture.header(owner).contains("listening") } }
                        onMain(test) { check(owner.findViewById<View>(R.id.companion_send).performClick()) }
                        fun visibleText(): List<TextView> {
                            val panel = owner.findViewById<View>(R.id.companion_panel)
                            val views = mutableListOf<TextView>()
                            fun collect(v: View) {
                                if (!v.isShown) return
                                if (v is TextView) views.add(v)
                                if (v is ViewGroup) for (i in 0 until v.childCount) collect(v.getChildAt(i))
                            }
                            collect(panel)
                            return views
                        }
                        // The observer can see the send before the UI posts the owner's turn.
                        await("sent turn in conversation") { onMain(test) {
                            fake.messages.size == 1 && visibleText().any { it !is EditText && it.text.toString() == prompt }
                        } }
                        val step = JSONObject().put("kind", "say").put("text", answer)
                            .put("refs", JSONArray().put(JSONObject().put("n", 1)
                                .put("element_id", "pm:b49-plan").put("quote", quote)))
                            .put("ask_owner", JSONObject().put("id", "b49-plan").put("question", question)
                                .put("choices", JSONArray(choices)).put("allow_text", true)
                                .put("expires_at", Instant.now().plusSeconds(600).toString()))
                        // Deliver the reply through the same fixture observer used for conversation links.
                        onMain(test) {
                            val field = SampleCompanion::class.java.getDeclaredField("receiver").apply { isAccessible = true }
                            @Suppress("UNCHECKED_CAST")
                            val receive = field.get(fake) as (CompanionEvent) -> Unit
                            receive(CompanionEvent.Say("ungrouped", attachment.sessionId, null, step.toString()))
                        }
                        fun expectHistory(retired: Boolean) = await("ordered conversation, retired=$retired") {
                            onMain(test) {
                                val views = visibleText()
                                val expected = listOf(prompt, answer, citation, if (retired) cancelled else question)
                                val labels = views.filterNot { it is EditText }.map { it.text.toString() }
                                val reply = views.filterIsInstance<EditText>().filter {
                                    it.hint?.toString() == owner.getString(R.string.b47e_reply_hint)
                                }
                                val buttons = views.filterIsInstance<Button>().filter { it.text.toString() in choices }
                                labels.filter { it in expected } == expected &&
                                    if (retired) question !in labels && buttons.isEmpty() && reply.isEmpty()
                                    else cancelled !in labels && choices.all { choice ->
                                        buttons.any { it.text.toString() == choice && it.isEnabled && it.isClickable }
                                    } && reply.singleOrNull()?.isEnabled == true
                            }
                        }
                        fun requestSwitch() {
                            onMain(test) { check(owner.companion.hide()) }
                            await("switch visible") { onMain(test) { owner.findViewById<View>(R.id.b49_profile_switch).isShown } }
                            onMain(test) { check(owner.findViewById<View>(R.id.b49_profile_switch).performClick()) }
                            check(control(test, "Switch to Private?", false))
                        }
                        expectHistory(false)
                        requestSwitch()
                        check(control(test, "Stay", true))
                        await("Personal focus") { onMain(test) { owner.hasWindowFocus() } }
                        onMain(test) {
                            check(owner.tray.selectedPersonalTab()?.id == source)
                            owner.companion.open()
                        }
                        expectHistory(false)
                        val task = onMain(test) { owner.taskId }
                        val monitor = test.addMonitor(MainActivity::class.java.name, null, false)
                        try {
                            requestSwitch()
                            check(control(test, "Switch to Private", true, Button::class.java))
                            check(control(test, "Private, switch to Personal", false))
                            await("committed source removal") {
                                val ids = snapshot.readLines().drop(1).map { it.substringBefore('\t') }
                                source !in ids && peer in ids
                            }
                        } finally {
                            try {
                                onMain(test) { PrivateTabsActivity.stop(context) }
                                await("Personal peer resumed") { onMain(test) {
                                    // Teardown must target the live host even if Android discarded the conversation.
                                    val current = if (owner.isDestroyed) monitor.lastActivity as? MainActivity else owner
                                    if (current == null || current.taskId != task || current.isDestroyed || current.isFinishing) {
                                        false
                                    } else {
                                        if (current !== owner) setActivity(current)
                                        current.hasWindowFocus() && current.tray.selectedPersonalTab()?.id == peer
                                    }
                                } }
                            } finally {
                                test.removeMonitor(monitor)
                            }
                        }
                        check(getActivity() === owner) { "Personal host recreated before in-memory history could be verified" }
                        onMain(test) { owner.companion.open() }
                        expectHistory(true)
                    }
                }
            } finally {
                onMain(test) {
                    if (!owner.isDestroyed) owner.companion.hide()
                    restore?.undo()
                }
            }
        }
    }

    private fun resourcesDensity(activity: MainActivity) = activity.resources.displayMetrics.density

    private fun control(test: Instrumentation, label: String, click: Boolean, type: Class<*>? = null): Boolean =
        PersonalTabsFixture.findControl(test, label, click, 15_000, type)

    private fun await(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(50)
        }
        assertTrue(message, condition())
    }

    private fun <T> onMain(test: Instrumentation, action: () -> T): T {
        val value = AtomicReference<Result<T>>()
        test.runOnMainSync { value.set(runCatching(action)) }
        return value.get().getOrThrow()
    }

    private class FormPage(private val shadow: Boolean = false, private val inherited: Boolean = false) : AutoCloseable {
        private fun inheritedForm() = """
            <!doctype html><meta name="viewport" content="width=device-width">
            <title>B49 inherited form</title>
            <iframe title="Draft frame" srcdoc="<input aria-label='Frame draft'>"></iframe>
            <script>
              const frame = document.querySelector('iframe');
              frame.addEventListener('load', () => frame.contentDocument.addEventListener('input', event => {
                if (event.isTrusted && event.target.value === 'Keep frame draft') document.title = 'B49 trusted frame edit';
              }));
            </script>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        private fun shadowForm() = """
            <!doctype html><meta name="viewport" content="width=device-width">
            <title>B49 shadow form</title><draft-editor></draft-editor>
            <script>
              const host = document.querySelector('draft-editor');
              const root = host.attachShadow({ mode: 'closed' });
              const editor = document.createElement('input');
              editor.setAttribute('aria-label', 'Shadow draft');
              root.append(editor);
              addEventListener('input', event => {
                if (event.isTrusted && event.target === host && event.composedPath()[0] === host &&
                    editor.value === 'Keep shadow draft') document.title = 'B49 trusted shadow edit';
              });
            </script>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        private val listener = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val address = "http://127.0.0.1:${listener.localPort}/form"
        private val worker = thread(name = "B49 form fixture", isDaemon = true) {
            while (!listener.isClosed) {
                try {
                    listener.accept().use { socket ->
                        socket.soTimeout = 2_000
                        val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                        while (reader.readLine()?.isNotEmpty() == true) Unit
                        val body = if (shadow) shadowForm() else if (inherited) inheritedForm() else ("""
                            <!doctype html><meta name="viewport" content="width=device-width">
                            <title>B49 unsaved form</title>
                            <label for="draft">Unsaved draft</label><input id="draft" name="draft">
                            <article><h1>Garden notebook</h1>
                            <p>The gardener writes about soil, sunlight and watering in a notebook every day.</p>
                            </article>
                            <script>
                              const draft = document.getElementById('draft');
                              draft.addEventListener('input', event => {
                                if (event.isTrusted && draft.value === 'Keep this draft') {
                                  document.title = 'B49 edited form';
                                }
                              });
                              addEventListener('beforeunload', event => {
                                if (draft.value) { event.preventDefault(); event.returnValue = ''; }
                              });
                            </script>
                        """.trimIndent() + "<article>" +
                            "<p>The gardener writes about soil, sunlight and watering in a notebook every day.</p>".repeat(80) +
                            "</article>").toByteArray(Charsets.UTF_8)
                        socket.getOutputStream().apply {
                            write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                                "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                            write(body)
                            flush()
                        }
                    }
                } catch (_: IOException) {
                    // Gecko can close a speculative connection.
                }
            }
        }

        override fun close() {
            listener.close()
            worker.join(3_000)
            check(!worker.isAlive)
        }
    }
}
