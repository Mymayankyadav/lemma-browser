// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.ask

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.webAddress

internal class AskAnswerPanel(activity: Activity, private val openSource: (String) -> Unit) : LinearLayout(activity) {
    private val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    /** B43 VP05: frame native-ask-answer's tokens while v12 is on (read when the panel is made). */
    private val v12 = if (BrowserChromePreferences(activity).v12Look) V12Tokens.palette(activity) else null
    private val ink = v12?.text ?: if (dark) 0xfff3f1ee.toInt() else 0xff202a31.toInt()
    private val surface = v12?.surface ?: if (dark) 0xff272c31.toInt() else 0xfff6f5f1.toInt()
    private val chip = v12?.sunken ?: if (dark) 0xff383f44.toInt() else 0xffe7ecee.toInt()
    private val border = v12?.hairline ?: if (dark) 0xff4e585f.toInt() else 0xffced8dc.toInt()
    private val title = line(21f).apply { typeface = Typeface.create("serif", Typeface.BOLD) }
    private val body = line(15f).apply { setTextIsSelectable(true) }
    private val sources = LinearLayout(activity)
    private val sourceScroll = HorizontalScrollView(activity).apply {
        isHorizontalScrollBarEnabled = false
        addView(sources)
    }
    private val tools = LinearLayout(activity).apply { gravity = Gravity.END }
    private val pin = action(R.string.ask_pin)
    private val copy = action(R.string.ask_copy)
    private val dismiss = action(R.string.ask_dismiss)

    init {
        id = R.id.ask_answer
        visibility = View.GONE
        orientation = VERTICAL
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        background = rounded(surface, 14, border)
        setPadding(dp(14), dp(10), dp(14), dp(4))
        addView(title)
        addView(object : ScrollView(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val maximum = (resources.displayMetrics.heightPixels * 0.24).toInt().coerceAtLeast(dp(48))
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maximum, MeasureSpec.AT_MOST))
            }
        }.apply { addView(body) })
        addView(sourceScroll)
        addView(tools)
        for (button in listOf(pin, copy, dismiss)) tools.addView(button)
        dismiss.setOnClickListener { hide() }
    }

    fun showStatus(label: Int) {
        title.visibility = View.GONE
        body.setText(label)
        sourceScroll.visibility = View.GONE
        pin.visibility = View.GONE
        copy.visibility = View.GONE
        visibility = View.VISIBLE
    }

    fun show(answer: AskSayAnswer, pinned: Boolean, onPin: () -> Unit) {
        title.text = answer.title?.takeIf(String::isNotBlank) ?: context.getString(R.string.ask_answer_title)
        title.visibility = View.VISIBLE
        body.text = answer.say
        sources.removeAllViews()
        for (source in answer.sources) {
            val address = source.address?.let(::webAddress)?.toASCIIString()
            val reference = line(13f).apply {
                text = source.label
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                maxWidth = dp(200)
                background = rounded(chip, 14, Color.TRANSPARENT)
                setPadding(dp(10), dp(7), dp(10), dp(7))
                if (address != null) setOnClickListener { openSource(address) }
            }
            sources.addView(reference, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(6)
                topMargin = dp(7)
            })
        }
        sourceScroll.visibility = if (answer.sources.isEmpty()) View.GONE else View.VISIBLE
        pin.setText(if (pinned) R.string.ask_unpin else R.string.ask_pin)
        pin.setOnClickListener { onPin() }
        pin.visibility = View.VISIBLE
        copy.setOnClickListener {
            context.getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.ask_answer_title), answer.say))
        }
        copy.visibility = View.VISIBLE
        visibility = View.VISIBLE
    }

    fun hide() {
        visibility = View.GONE
        title.text = ""
        body.text = ""
        sources.removeAllViews()
        pin.setOnClickListener(null)
        copy.setOnClickListener(null)
    }

    private fun action(label: Int) = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
        setText(label)
        setTextColor(ink)
        isAllCaps = false
    }

    private fun line(size: Float) = TextView(context).apply {
        textSize = size
        setTextColor(ink)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun rounded(color: Int, radius: Int, stroke: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        setStroke(dp(1), stroke)
    }
}
