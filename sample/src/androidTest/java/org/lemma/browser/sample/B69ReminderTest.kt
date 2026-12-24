// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.TextView
import org.lemma.browser.approvals.look.LineServices
import org.lemma.browser.approvals.look.Reminder
import org.lemma.browser.approvals.look.Undo
import org.lemma.browser.shell.R
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import java.time.LocalDate

/** Real Personal thread and buttons, local answer, no calendar or task account. */
class B69ReminderTest : GuardedBrowserFixtureTest() {
    fun testOneTaskForThisPageAndUndo() {
        val test = instrumentation
        val chrome = test.targetContext.getSharedPreferences(BrowserChromePreferences.FILE_NAME, Context.MODE_PRIVATE)
        val keys = listOf(BrowserChromePreferences.KEY_LINE_LOOK, BrowserChromePreferences.KEY_V12_LOOK)
        val before = keys.associateWith { chrome.all[it] as? Boolean }
        try {
            chrome.edit().apply { keys.forEach { putBoolean(it, true) } }.apply()
            PersonalTabsFixture.withFreshTabs(test, { activity }) { owner, _, _ ->
                B34CompanionFixture.withHttpsPage(owner, test) { _, address ->
                    val tasks = mutableListOf<Reminder>()
                    var creates = 0
                    var removes = 0
                    val fake = checkNotNull(owner.companionFixture)
                    val due = LocalDate.now().plusDays(1)
                    val sentence = "Return the form by $due."
                    B34CompanionFixture.onUi(test) {
                        owner.tray.services = LineServices(remindMe = { item, done ->
                            creates++
                            tasks.add(item)
                            owner.tray.post { done(Undo { check(tasks.remove(item)); removes++ }) }
                        })
                        owner.tray.assistant = fake.confirm().assistant
                        owner.companion.open("When must I return the form?")
                    }
                    press(owner.getString(R.string.companion_send))
                    await("one outgoing question") { fake.messages.size == 1 }
                    B34CompanionFixture.onUi(test) { fake.say("Bring the original. $sentence") }
                    await("reminder action") { find("Remind me on ") != null }
                    assertEquals(0, creates)
                    press("Remind me on ")
                    await("one task") { tasks.size == 1 }
                    val task = tasks.single()
                    assertEquals(due, task.day)
                    assertEquals(address, task.address)
                    assertEquals(sentence, task.sentence)
                    press(owner.getString(R.string.line_reminder_undo))
                    await("task removed") { tasks.isEmpty() }
                    assertEquals(1, creates)
                    assertEquals(1, removes)
                }
            }
        } finally {
            chrome.edit().apply {
                before.forEach { (key, enabled) -> if (enabled == null) remove(key) else putBoolean(key, enabled) }
            }.apply()
        }
    }

    private fun press(words: String) = await(words) {
        val target = find(words) ?: return@await false
        if (!target.getGlobalVisibleRect(Rect())) {
            target.requestRectangleOnScreen(Rect(0, 0, target.width, target.height), true)
            return@await false
        }
        check(target.performClick())
        true
    }

    private fun find(words: String): View? {
        fun visit(view: View): View? {
            if (!view.isShown) return null
            if (view.contentDescription?.toString() == words || view is TextView && view.text.startsWith(words)) {
                return generateSequence(view) { it.parent as? View }.firstOrNull { it.isClickable && it.isEnabled }
            }
            if (view is ViewGroup) for (i in 0 until view.childCount) visit(view.getChildAt(i))?.let { return it }
            return null
        }
        return WindowInspector.getGlobalWindowViews().filter { it.hasWindowFocus() }.firstNotNullOfOrNull(::visit)
    }

    private fun await(reason: String, ready: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < end) {
            if (B34CompanionFixture.onUi(instrumentation, ready)) return
            SystemClock.sleep(50)
        }
        error("Timed out waiting for $reason")
    }
}
