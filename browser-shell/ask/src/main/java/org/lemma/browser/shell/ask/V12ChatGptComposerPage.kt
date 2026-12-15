// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.ask

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12ButtonKind
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12Button
import org.lemma.browser.shell.chrome.v12Text
import org.lemma.browser.shell.features.BrowserContentOverlay
import org.lemma.browser.shell.features.browserContentViewport

/** The explicit v12 ChatGPT draft page; sending still uses the owner-confirmed provider action. */
internal class V12ChatGptComposerPage(
    private val activity: Activity,
    question: String,
    private val onSubmit: (String) -> Unit,
    private val onDismiss: () -> Unit,
) {
    private val palette = V12Tokens.palette(activity)
    private val wide = activity.resources.configuration.screenWidthDp >= 600
    private val overlay = BrowserContentOverlay(activity, onBack = ::dismiss, onDismiss = onDismiss)
    private val input = EditText(activity).apply {
        id = R.id.b47i_chatgpt_input
        setText(question)
        setSelection(text.length)
        minLines = 3
        maxLines = 6
        hint = activity.getText(R.string.b47i_chatgpt_question)
        v12Text(palette.text, 16f)
        setHintTextColor(palette.muted)
        background = GradientDrawable().apply {
            setColor(palette.surface)
            cornerRadius = dp(12).toFloat()
            setStroke(dp(1), palette.border)
        }
        setPadding(dp(16), dp(16), dp(16), dp(16))
    }

    fun show(): Boolean {
        val viewport = browserContentViewport(activity) ?: return false
        overlay.id = R.id.b47i_chatgpt_composer_page
        overlay.setBackgroundColor(palette.page)
        val form = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(if (wide) 32 else 16), dp(24), dp(if (wide) 32 else 16), dp(24))
            addView(TextView(activity).apply {
                setText(R.string.b47i_chatgpt_composer)
                v12Text(palette.text, if (wide) 30f else 24f, 650)
            })
            addView(TextView(activity).apply {
                setText(R.string.b47i_chatgpt_description)
                v12Text(palette.muted, 15f)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
            addView(TextView(activity).apply {
                setText(R.string.b47i_chatgpt_question)
                v12Text(palette.text, 16f, 600)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(28) })
            addView(input, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
            addView(Button(activity).apply {
                id = R.id.b47i_chatgpt_send
                setText(R.string.b47i_chatgpt_continue)
                v12Button(palette, V12ButtonKind.PRIMARY)
                setOnClickListener {
                    val draft = input.text.toString().trim()
                    if (draft.isNotBlank()) {
                        dismiss()
                        onSubmit(draft)
                    }
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, dp(52)).apply { topMargin = dp(20) })
            addView(Button(activity).apply {
                setText(R.string.b47i_chatgpt_cancel)
                v12Button(palette, V12ButtonKind.OUTLINED)
                setOnClickListener { dismiss() }
            }, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)).apply { topMargin = dp(12) })
        }
        overlay.addView(ScrollView(activity).apply {
            isFillViewport = true
            setBackgroundColor(palette.page)
            addView(form)
        }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        overlay.showIn(viewport)
        return true
    }

    fun dismiss() { overlay.dismiss() }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density + 0.5f).toInt()
}
