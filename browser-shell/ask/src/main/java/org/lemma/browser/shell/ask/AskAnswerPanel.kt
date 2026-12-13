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
import org.lemma.browser.shell.chrome.V12ButtonKind
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12IconDrawable
import org.lemma.browser.shell.chrome.V12Size
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12Button
import org.lemma.browser.shell.chrome.v12Hairline
import org.lemma.browser.shell.chrome.v12IconButton
import org.lemma.browser.shell.chrome.v12Text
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
    private val title = line(if (v12 != null) 26f else 21f).apply { typeface = Typeface.create("serif", Typeface.BOLD) }
    private val body = line(if (v12 != null) 16f else 15f).apply {
        setTextIsSelectable(true)
        if (v12 != null) setLineSpacing(dp(4).toFloat(), 1f)
    }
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
        val palette = v12
        val card = if (palette != null) {
            setBackgroundColor(palette.page)
            val wide = resources.configuration.screenWidthDp > 700
            val header = LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(if (wide) V12Size.FOCUS_BAR_WIDE else V12Size.FOCUS_BAR_PHONE)
                addView(v12IconButton(activity, palette, V12Icon.BACK,
                    context.getString(R.string.b47i_back_browser)) { hide() },
                    LayoutParams(dp(48), dp(48)))
                addView(LinearLayout(activity).apply {
                    orientation = VERTICAL
                    addView(TextView(context).apply {
                        setText(R.string.b47i_attached_chat)
                        v12Text(palette.text, if (wide) 20f else 17f, 600)
                    })
                    addView(TextView(context).apply {
                        setText(R.string.b43_library_parent)
                        v12Text(palette.muted, 12f)
                    })
                }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            }
            addView(header)
            addView(v12Hairline(activity, palette), LayoutParams(LayoutParams.MATCH_PARENT, dp(1).coerceAtLeast(1)))
            LinearLayout(activity).apply {
                orientation = VERTICAL
                background = rounded(palette.surface, 12, palette.border)
                setPadding(dp(16), dp(16), dp(16), dp(16))
                val inset = dp(if (wide) 32 else 16)
                this@AskAnswerPanel.addView(this, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    setMargins(inset, dp(16), inset, 0)
                })
            }
        } else {
            background = rounded(surface, 14, border)
            setPadding(dp(14), dp(10), dp(14), dp(4))
            this
        }
        card.addView(title)
        card.addView(object : ScrollView(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val maximum = (resources.displayMetrics.heightPixels * if (v12 != null) 0.40 else 0.24).toInt().coerceAtLeast(dp(48))
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maximum, MeasureSpec.AT_MOST))
            }
        }.apply {
            addView(body)
            if (v12 != null) setPadding(0, dp(12), 0, 0)
        })
        card.addView(sourceScroll)
        if (palette != null) {
            val inset = dp(if (resources.configuration.screenWidthDp > 700) 32 else 16)
            addView(tools, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                setMargins(inset, dp(16), inset, dp(16))
            })
            for ((index, button) in listOf(pin, copy, dismiss).withIndex()) {
                button.v12Button(palette, if (button === pin) V12ButtonKind.PRIMARY else V12ButtonKind.OUTLINED)
                button.setPaddingRelative(dp(4), 0, dp(4), 0)
                tools.addView(button, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (index != 0) marginStart = dp(6)
                })
            }
            copy.setCompoundDrawablesRelative(V12IconDrawable(activity, V12Icon.COPY, palette.text, dp(16)).apply {
                setBounds(0, 0, intrinsicWidth, intrinsicHeight)
            }, null, null, null)
        } else {
            addView(tools)
            for (button in listOf(pin, copy, dismiss)) tools.addView(button)
        }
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
                v12?.let { palette ->
                    v12Button(palette, V12ButtonKind.OUTLINED)
                    background = rounded(palette.surface, 8, palette.border)
                    setPaddingRelative(dp(12), 0, dp(12), 0)
                }
                if (address != null) setOnClickListener { openSource(address) }
            }
            sources.addView(reference, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(6)
                topMargin = dp(7)
            })
        }
        sourceScroll.visibility = if (answer.sources.isEmpty()) View.GONE else View.VISIBLE
        if (v12 != null) {
            pin.setText(if (pinned) R.string.b47i_unpin_answer else R.string.b47i_pin_answer)
            pin.contentDescription = context.getString(if (pinned) R.string.ask_unpin else R.string.ask_pin)
        } else pin.setText(if (pinned) R.string.ask_unpin else R.string.ask_pin)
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
        v12?.let { v12Text(it.text, size) }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun rounded(color: Int, radius: Int, stroke: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        setStroke(dp(1), stroke)
    }
}
