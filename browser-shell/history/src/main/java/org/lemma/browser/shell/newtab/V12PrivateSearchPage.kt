// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.newtab

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12ButtonKind
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12Button
import org.lemma.browser.shell.chrome.v12Text

/** Native private search destination; submits through the existing private address/search path. */
internal class V12PrivateSearchPage(
    activity: Activity,
    onBack: () -> Unit,
    onSearch: (String) -> Unit,
) : ScrollView(activity) {
    private val colors = V12Tokens.privatePalette(activity)
    private val wide = resources.configuration.screenWidthDp >= 600
    private fun px(dp: Int) = (dp * resources.displayMetrics.density + 0.5f).toInt()

    init {
        id = R.id.b47f_private_search_page
        setBackgroundColor(colors.page)
        isFillViewport = true
        addView(object : LinearLayout(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val width = if (wide) MeasureSpec.makeMeasureSpec(
                    minOf(MeasureSpec.getSize(widthMeasureSpec), px(640)), MeasureSpec.EXACTLY,
                ) else widthMeasureSpec
                super.onMeasure(width, heightMeasureSpec)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(if (wide) 28 else 16), px(24), px(if (wide) 28 else 16), px(24))
            addView(Button(activity).apply {
                text = "‹"
                contentDescription = activity.getString(R.string.b47f_private_back)
                minimumHeight = px(48)
                minWidth = px(48)
                setOnClickListener { onBack() }
            }, LinearLayout.LayoutParams(px(48), px(48)))
            addView(TextView(activity).apply {
                setText(R.string.b47f_private_title)
                v12Text(colors.text, if (wide) 30f else 24f, 650)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(TextView(activity).apply {
                setText(R.string.b47f_private_explanation)
                v12Text(colors.muted, 15f)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(12) })
            val field = EditText(activity).apply {
                id = R.id.b47f_private_search_input
                hint = activity.getText(R.string.b47f_private_hint)
                setSingleLine(true)
                imeOptions = EditorInfo.IME_ACTION_SEARCH
                v12Text(colors.text, 16f)
                setHintTextColor(colors.muted)
                background = GradientDrawable().apply {
                    setColor(this@V12PrivateSearchPage.colors.surface)
                    cornerRadius = px(12).toFloat()
                    setStroke(px(1), this@V12PrivateSearchPage.colors.border)
                }
                minimumHeight = px(52)
                setPadding(px(16), px(4), px(16), px(4))
            }
            val submit: () -> Unit = { field.text.toString().trim().takeIf(String::isNotBlank)?.let(onSearch) }
            field.setOnEditorActionListener { _, actionId, event ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH || event?.keyCode == KeyEvent.KEYCODE_ENTER) {
                    submit()
                    true
                } else false
            }
            addView(field, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(24) })
            addView(Button(activity).apply {
                id = R.id.b47f_private_search_submit
                setText(R.string.b47f_search_action)
                v12Button(colors, V12ButtonKind.PRIMARY)
                setOnClickListener { submit() }
            }, LinearLayout.LayoutParams(MATCH_PARENT, px(52)).apply { topMargin = px(12) })
            addView(TextView(activity).apply {
                setText(R.string.b47f_private_notice)
                v12Text(colors.muted, 13f)
                gravity = Gravity.CENTER_HORIZONTAL
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(28) })
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { gravity = Gravity.CENTER_HORIZONTAL })
    }
}
