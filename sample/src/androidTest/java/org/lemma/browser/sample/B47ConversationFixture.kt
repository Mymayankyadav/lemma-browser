// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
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
        }
    }
}
