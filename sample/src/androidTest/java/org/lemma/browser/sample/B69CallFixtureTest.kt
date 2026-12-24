// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.content.Context
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import org.lemma.browser.approvals.look.Assistant
import org.lemma.browser.approvals.look.LineBar
import org.lemma.browser.approvals.look.PageEvents
import org.lemma.browser.approvals.look.PageRef
import org.lemma.browser.approvals.look.displayName
import org.lemma.browser.shell.R
import org.lemma.browser.shell.companion.*
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import java.util.UUID

/** Mounted Personal chooser with real browser controls and a stand-in at the host boundary. */
class B69CallFixtureTest : GuardedBrowserFixtureTest() {
    private class Channel : CompanionCalls {
        val listener = CompanionRecipient(Assistant.CHATGPT, UUID.randomUUID())
        val cloud = CompanionRecipient(Assistant.CLAUDE, null)
        val id = UUID.randomUUID()
        val choices = mutableListOf<CompanionRecipient>()
        val words = mutableListOf<String>()
        val cancelled = mutableListOf<UUID>()
        var configured = false
        val offers get() = if (configured) listOf(listener, cloud) else listOf(listener)
        val opens = mutableListOf<Pair<CompanionDestination, String>>()
        var pastes = 0
        var disposed = 0
        var publish: ((CompanionCallStatus) -> Unit)? = null

        override fun observe(tab: String, group: String, receive: (CompanionCallStatus) -> Unit): AutoCloseable {
            publish = receive
            receive(CompanionCallStatus(CompanionCallPhase.NONE, offers = offers, configured = configured))
            return AutoCloseable { if (publish === receive) publish = null }
        }
        override fun options(tab: String, group: String) = object : CompanionCallOptions {
            override fun open(destination: CompanionDestination, words: String): CompanionOpenResult {
                opens.add(destination to words)
                return CompanionOpenResult.COPIED
            }
            override fun paste(done: (CompanionSetupResult) -> Unit) {
                configured = ++pastes == 2
                done(if (configured) CompanionSetupResult.CONFIGURED else CompanionSetupResult.NEED_TOKEN)
            }
            override fun remove(done: (CompanionSetupResult) -> Unit) = error("No remove requested")
            override fun close() { disposed++ }
        }
        override fun call(tab: String, group: String, recipient: CompanionRecipient) = choices.add(recipient)
        override fun cancel(tab: String, group: String, id: UUID) = cancelled.add(id)
        override fun useCode() = error("No copy requested")
        override fun send(tab: String, group: String, words: String, done: (Boolean) -> Unit) {
            this.words.add(words)
            done(true)
        }
    }

    private fun View.tree(): List<View> = buildList {
        if (isShown) {
            add(this@tree)
            if (this@tree is ViewGroup) for (i in 0 until childCount) addAll(getChildAt(i).tree())
        }
    }

    fun testB69ExplicitChoiceWaitingCancelAndJoinedWords() {
        val test = instrumentation
        PersonalTabsFixture.withFreshTabs(test, { activity }) { owner, _, _ ->
            val prefs = owner.getSharedPreferences(BrowserChromePreferences.FILE_NAME, Context.MODE_PRIVATE)
            val keys = listOf(BrowserChromePreferences.KEY_V12_LOOK, BrowserChromePreferences.KEY_LINE_LOOK)
            val saved = prefs.all
            val channel = Channel()
            var loaded: PageRef? = null
            val wrapper = B34CompanionFixture.onUi(test) {
                owner.companion.close()
                prefs.edit().apply { keys.forEach { putBoolean(it, true) } }.apply()
                CompanionBrowser.personal(owner, CATALOGUE, CompanionHost(transport = SampleCompanion(), calls = { channel })).also {
                    it.browser.pages.add(object : PageEvents.Listener {
                        override fun loaded(page: PageRef) { loaded = page }
                    })
                    owner.setContentView(it)
                }
            }
            fun waitFor(wanted: String, ready: () -> Boolean) {
                val deadline = SystemClock.elapsedRealtime() + 15_000
                do {
                    if (B34CompanionFixture.onUi(test, ready)) return
                    SystemClock.sleep(35)
                } while (SystemClock.elapsedRealtime() < deadline)
                error("Personal chooser did not show $wanted")
            }
            fun has(label: Int) = B34CompanionFixture.textPresent(wrapper, owner.getString(label))
            fun press(label: Int) {
                val button = wrapper.tree().filterIsInstance<TextView>().single { it.text.toString() == owner.getString(label) }
                val target = generateSequence<View>(button) { it.parent as? View }.first { it.isClickable }
                check(target.performClick())
            }
            try {
                waitFor("the selected, loaded Personal page") {
                    val shown = wrapper.browser.page
                    owner.hasWindowFocus() && shown != null && !shown.isPrivate && shown.session != null &&
                        loaded?.session === shown.session && loaded?.address == shown.address && shown.address == CATALOGUE
                }
                B34CompanionFixture.onUi(test) {
                    val anchor = wrapper.tree().single { it.id == R.id.browser_ask && it.isLongClickable }
                    check(anchor.performLongClick())
                    check(has(R.string.line_who_title) && has(R.string.line_who_copy))
                    val field = wrapper.tree().filterIsInstance<EditText>().single {
                        it.hint?.toString() == owner.getString(R.string.line_call_write)
                    }
                    field.setText("Only this draft")
                    check(channel.choices.isEmpty() && channel.words.isEmpty() && channel.opens.isEmpty())
                    val label = owner.getString(R.string.line_call_action,
                        owner.getText(R.string.line_who_copy), owner.getText(R.string.line_who_claude))
                    check(wrapper.tree().single { it.contentDescription == label }.performClick())
                    check(channel.opens == listOf(CompanionDestination.CLAUDE to "Only this draft"))
                    press(R.string.line_call_set_up)
                    check(channel.pastes == 0 && !has(R.string.line_call_wake))
                    press(R.string.line_call_paste_button)
                    check(has(R.string.line_call_need_token))
                    press(R.string.line_call_paste_button)
                    check(channel.configured && channel.disposed == 1)
                    check(channel.choices.isEmpty() && channel.words.isEmpty() && channel.opens.size == 1)
                    press(R.string.line_call_wake)
                    val publish = checkNotNull(channel.publish)
                    val waiting = CompanionCallStatus(CompanionCallPhase.WAITING, channel.id, selected = true)
                    publish(waiting)
                    check(has(R.string.line_call_waiting) && wrapper.browser.assistant == null)
                    press(R.string.line_call_cancel)
                    check(channel.cancelled == listOf(channel.id))
                    publish(CompanionCallStatus(CompanionCallPhase.CANCELLED, channel.id, offers = channel.offers))
                    press(R.string.line_call_use)
                    publish(waiting)
                    publish(CompanionCallStatus(CompanionCallPhase.NOBODY, channel.id, offers = channel.offers))
                    check(has(R.string.line_call_nobody))
                    press(R.string.line_call_use)
                    check(channel.choices == listOf(channel.cloud, channel.listener, channel.listener))
                    publish(waiting)
                    publish(CompanionCallStatus(CompanionCallPhase.JOINED, channel.id, Assistant.CHATGPT, true))
                }
                waitFor("the confirmed recipient") { wrapper.browser.assistant == Assistant.CHATGPT }
                B34CompanionFixture.onUi(test) {
                    check(B34CompanionFixture.textPresent(wrapper, owner.getString(R.string.line_call_here, Assistant.CHATGPT.displayName(owner))))
                    val bar = wrapper.tree().filterIsInstance<LineBar>().last()
                    bar.openEditor()
                    bar.editor.setText("Only these words")
                    check(channel.words.isEmpty())
                    bar.editor.onEditorAction(EditorInfo.IME_ACTION_SEND)
                    check(channel.words == listOf("Only these words"))
                    checkNotNull(channel.publish)(CompanionCallStatus(CompanionCallPhase.LEFT, channel.id))
                }
                waitFor("a neutral bar after departure") { wrapper.browser.assistant == null }
                B34CompanionFixture.onUi(test) {
                    checkNotNull(wrapper.browser.onAssistant).invoke()
                    check(has(R.string.line_call_left))
                    wrapper.setOwnerVisible(false)
                    check(channel.publish == null && !has(R.string.line_call_left))
                }
            } finally {
                B34CompanionFixture.onUi(test) {
                    wrapper.close()
                    prefs.edit().apply {
                        for (key in keys) if (key in saved) putBoolean(key, saved[key] as Boolean) else remove(key)
                    }.apply()
                }
            }
        }
    }
}
