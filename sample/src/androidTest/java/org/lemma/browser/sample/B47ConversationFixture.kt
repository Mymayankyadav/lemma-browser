// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.widget.ImageView
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import java.io.ByteArrayOutputStream
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.companion.CompanionAsk
import java.time.Instant

/** Runs from the existing B34 contract device test, without touching Part D's fixture. */
object B47ConversationFixture {
    @JvmStatic fun exercise(test: Instrumentation) {
        test.runOnMainSync {
            val context = test.targetContext
            var clock = Instant.parse("2026-12-14T00:00:00Z")
            val expiry = clock.plusSeconds(60)
            val ask = CompanionAsk("question-1", "Which lecture?", listOf("First", "Second"), true, expiry)
            val replies = mutableListOf<String>()
            var answered = false
            val full = B34ContractFixture.questionCard(context, ask, false, { clock }, { answered }) {
                replies.add(it)
                answered = true
            }
            fun visible(root: View): List<View> {
                if (root.visibility != View.VISIBLE) return emptyList()
                return listOf(root) + if (root is ViewGroup)
                    (0 until root.childCount).flatMap { visible(root.getChildAt(it)) } else emptyList()
            }
            check(visible(full).filterIsInstance<EditText>().size == 1)
            check(visible(full).filterIsInstance<Button>().map { it.text.toString() } ==
                listOf("First", "Second", context.getString(R.string.companion_send)))
            val replyField = visible(full).filterIsInstance<EditText>().single()
            replyField.setText("Third")
            check(visible(full).filterIsInstance<Button>().last().performClick())
            check(replies == listOf("Third"))
            check(visible(full).filterIsInstance<Button>().isEmpty())

            answered = false
            val peek = B34ContractFixture.questionCard(context, ask, true, { clock }, { answered }) {
                replies.add(it)
                answered = true
            }
            check(visible(peek).filterIsInstance<EditText>().isEmpty())
            check(visible(peek).filterIsInstance<Button>().map { it.text.toString() } == listOf("First", "Second"))
            val stale = visible(peek).filterIsInstance<Button>().first()
            clock = expiry
            // Even before the scheduled UI refresh, a stale tap cannot send.
            stale.performClick()
            B34ContractFixture.refreshQuestionCard(peek)
            check(replies == listOf("Third"))
            check(visible(peek).filterIsInstance<Button>().isEmpty())
            check(visible(peek).filterIsInstance<TextView>().any { it.text.toString() == context.getString(R.string.b47e_not_answered) })
            walkPanels(test)
        }
    }
    /** Walk 14 header/body, 16 question-only peek, 25 rendered turns; both palettes and panel orientations. */
    private fun walkPanels(test: Instrumentation) {
        val base = test.targetContext
        val preferences = BrowserChromePreferences(base)
        val old = preferences.v12Look
        preferences.v12Look = true
        try {
            for (night in listOf(false, true)) for (tablet in listOf(false, true)) {
                val config = Configuration(base.resources.configuration).apply {
                    uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                        (if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                    smallestScreenWidthDp = if (tablet) 800 else 390
                }
                val context = base.createConfigurationContext(config)
                val events = mutableListOf<String>()
                val panel = B34ContractFixture.conversationPanel(context) { events.add(it) }
                B34ContractFixture.conversationSide(panel, tablet)
                fun visible(root: View = panel): List<View> =
                    if (root.visibility != View.VISIBLE) emptyList() else listOf(root) +
                        if (root is ViewGroup) (0 until root.childCount).flatMap { visible(root.getChildAt(it)) } else emptyList()
                fun has(text: String) = visible().filterIsInstance<TextView>().any { it.text.toString() == text }
                fun button(text: String) = visible().filterIsInstance<Button>().single { it.text.toString() == text }
                B34ContractFixture.conversationEmpty(panel)
                B34ContractFixture.conversationHeader(panel, false)
                check(has(context.getString(R.string.companion_handoff)))
                check(panel.findViewById<TextView>(R.id.companion_state).currentTextColor == B34ContractFixture.conversationInk(context))
                check(has(context.getString(R.string.b47e_group_tabs, "Study group", 2)))
                check(has(context.getString(R.string.b47e_visible_handoff)))
                check(!has(context.getString(R.string.companion_keep)))
                val off = B34ContractFixture.conversationKeepSwitch(context, false, true) { events.add("keep:$it") }
                check(!off.isChecked)
                off.performClick()
                check(events.last() == "keep:true")
                val on = B34ContractFixture.conversationKeepSwitch(context, true, true) { events.add("keep:$it") }
                check(on.isChecked)
                on.performClick()
                check(events.last() == "keep:false")
                B34ContractFixture.conversationHeader(panel, true)
                check(has(context.getString(R.string.companion_listening, 12)))
                check(has(context.getString(R.string.b47e_visible_listening)))
                check(button(context.getString(R.string.companion_stop)).performClick())
                check(events.last() == "stop")
                val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
                val preview = ByteArrayOutputStream().use {
                    try { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it)); it.toByteArray() }
                    finally { bitmap.recycle() }
                }
                B34ContractFixture.conversationContent(panel, null, preview)
                check(!has(context.getString(R.string.b47e_visible_listening)))
                check(has("Compare plans") && has("Annual plan costs less [1]."))
                check(has(context.getString(R.string.b47e_this_page)) && has("Lecture 7"))
                check(visible().filterIsInstance<ImageView>().any {
                    it.contentDescription == context.getString(R.string.b35_drawing_thumbnail) && it.drawable != null
                })
                check(has(context.getString(R.string.companion_reference, 1, "Plans table")))
                check(button(context.getString(R.string.companion_show)).performClick())
                check(events.last() == "reference:pm:plans")
                check(!has("Invalid link"))
                check(button("Tab 2 · Lecture 7").performClick())
                check(events.last() == "link:lecture-2")
                val ask = CompanionAsk("walk-16", "Which lecture?", listOf("One", "Two"), true, Instant.now().plusSeconds(120))
                B34ContractFixture.conversationContent(panel, ask, preview)
                B34ContractFixture.conversationPeek(panel, true)
                check(has("Which lecture?") && has("One") && has("Two"))
                check(!has("Compare plans") && !has("Annual plan costs less [1]."))
                check(visible().filterIsInstance<EditText>().isEmpty())
                check(button("One").performClick())
                check(events.last() == "reply:One")
                B34ContractFixture.conversationPeek(panel, false)
                check(has("Compare plans") && has("Which lecture?"))
            }
            preferences.v12Look = false
            val legacy = B34ContractFixture.conversationPanel(base) { }
            B34ContractFixture.conversationEmpty(legacy)
            B34ContractFixture.conversationHeader(legacy, false)
            fun legacyVisible(root: View): List<View> =
                if (root.visibility != View.VISIBLE) emptyList() else listOf(root) +
                    if (root is ViewGroup) (0 until root.childCount).flatMap { legacyVisible(root.getChildAt(it)) } else emptyList()
            val labels = legacyVisible(legacy).filterIsInstance<TextView>().map { it.text.toString() }
            check(base.getString(R.string.companion_keep) in labels)
            check(base.getString(R.string.b47e_visible_handoff) !in labels)
            check(base.getString(R.string.b47e_group_tabs, "Study group", 2) !in labels)
        } finally { preferences.v12Look = old }
    }
}
