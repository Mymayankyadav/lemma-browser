// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.ask

import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12ButtonKind
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12IconDrawable
import org.lemma.browser.shell.chrome.V12Palette
import org.lemma.browser.shell.chrome.V12Size
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12Button
import org.lemma.browser.shell.chrome.v12Hairline
import org.lemma.browser.shell.chrome.v12IconButton
import org.lemma.browser.shell.chrome.v12Text
import org.lemma.browser.shell.features.BrowserContentOverlay
import org.lemma.browser.shell.features.browserContentViewport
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
    private val pageTitle = TextView(activity)
    private val question = line(16f).apply { visibility = View.GONE }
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
                    addView(pageTitle.apply {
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
            val questionInset = dp(if (wide) 32 else 16)
            addView(question.apply {
                gravity = Gravity.END
                setPadding(dp(32), dp(12), dp(8), dp(12))
            }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                setMargins(questionInset, dp(8), questionInset, 0)
            })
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
                val maximum = (resources.displayMetrics.heightPixels * (if (v12 != null) 0.40 else 0.24)).toInt().coerceAtLeast(dp(48))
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
        question.visibility = View.GONE
        if (v12 != null) pageTitle.setText(R.string.b47i_attached_chat)
        body.setText(label)
        sourceScroll.visibility = View.GONE
        pin.visibility = View.GONE
        copy.visibility = View.GONE
        visibility = View.VISIBLE
    }

    fun show(answer: AskSayAnswer, pinned: Boolean, chatGpt: Boolean = false,
        ownerQuestion: CharSequence? = null, onPin: () -> Unit) {
        if (v12 != null) {
            pageTitle.setText(if (chatGpt && pinned) R.string.b47i_chatgpt_pinned
                else if (chatGpt) R.string.b47i_chatgpt_answer else R.string.b47i_attached_chat)
            question.text = ownerQuestion
            question.visibility = if (ownerQuestion.isNullOrBlank()) View.GONE else View.VISIBLE
        }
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
        question.text = ""
        question.visibility = View.GONE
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

/**
 * B47I pinned-answer content page. The attachment owner supplies the current snapshot and existing
 * Ask/open/unpin actions. This view neither stores an answer nor guesses its provider.
 * Mount only while v12Look is on; the caller owns the asynchronous store and refreshes via render().
 */
internal class V12PinnedAnswersPage(
    private val activity: Activity,
    private val onAsk: () -> Unit,
    private val onOpen: (AskSayAnswer) -> Unit,
    private val onUnpin: (AskSayAnswer) -> Unit,
    private val onDismiss: () -> Unit,
) {
    private val line = BrowserChromePreferences(activity).lineLook
    private val palette: V12Palette = V12Tokens.palette(activity)
    private val wide = activity.resources.configuration.screenWidthDp > 700
    private val overlay: BrowserContentOverlay = BrowserContentOverlay(activity, onBack = ::dismiss, onDismiss = onDismiss)
    private val content = column()
    private val rows = column()
    private var answers: List<AskSayAnswer> = emptyList()
    private var search: EditText? = null

    fun show(initial: List<AskSayAnswer>, justPinned: Boolean = false): Boolean {
        if (!BrowserChromePreferences(activity).v12Look) return false
        val viewport = browserContentViewport(activity) ?: return false
        if (line) {
            val bar = LineBar(activity)
            val heading = LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = activity.lineDp(60)
                addView(activity.lineIconButton(activity.getText(R.string.b47i_back_browser),
                    Signs.drawable.line_icon_back) { dismiss() })
                addView(activity.lineWords(activity.getText(R.string.ask_pinned_answers), LineType(26f, 32f, 640)),
                    LinearLayout.LayoutParams(0, WRAP, 1f))
                addView(activity.lineIconButton(activity.getText(R.string.b47i_pins_search),
                    Signs.drawable.line_icon_search) { bar.openEditor() })
            }
            bar.bind(LineBar.Model(mode = LineBar.Mode.SEARCH,
                hint = activity.getText(R.string.b47i_pins_search), assistantTap = onAsk,
                dismissOnSubmit = false, typed = ::showRows,
                editing = { open -> if (!open) showRows("") }, submit = ::showRows))
            search = bar.editor
            overlay.setBackgroundColor(LineFill.ground.of(activity))
            overlay.addView(column().apply {
                addView(heading)
                addView(ScrollView(activity).apply { addView(content) }, LinearLayout.LayoutParams(MATCH, 0, 1f))
                addView(bar, LinearLayout.LayoutParams(MATCH, WRAP).apply {
                    setMargins(px(12), px(6), px(12), px(10))
                })
            }, FrameLayout.LayoutParams(MATCH, MATCH))
            render(initial, justPinned)
            overlay.showIn(viewport)
            return true
        }
        overlay.setBackgroundColor(palette.page)
        overlay.addView(column().apply {
            addView(LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = px(if (wide) V12Size.FOCUS_BAR_WIDE else V12Size.FOCUS_BAR_PHONE)
                setPaddingRelative(px(if (wide) 24 else 8), 0, px(8), 0)
                addView(v12IconButton(activity, palette, V12Icon.BACK, activity.getText(R.string.b47i_back_browser)) {
                    dismiss()
                }, LinearLayout.LayoutParams(px(48), px(48)))
                addView(column().apply {
                    addView(label(activity.getText(R.string.ask_pinned_answers), if (wide) 20f else 17f, 600))
                    addView(label(activity.getText(R.string.b43_library_parent), 12f, color = palette.muted))
                }, LinearLayout.LayoutParams(0, WRAP, 1f))
            })
            addView(v12Hairline(activity, palette), LinearLayout.LayoutParams(MATCH, px(1).coerceAtLeast(1)))
            addView(ScrollView(activity).apply {
                isFillViewport = true
                addView(content)
            }, LinearLayout.LayoutParams(MATCH, 0, 1f))
        }, FrameLayout.LayoutParams(MATCH, MATCH))
        render(initial, justPinned)
        overlay.showIn(viewport)
        return true
    }

    fun dismiss(): Unit { overlay.dismiss() }

    /** Re-render after a successful store operation; preserve an active search where possible. */
    fun render(snapshot: List<AskSayAnswer>, justPinned: Boolean = false) {
        val query = search?.text?.toString().orEmpty()
        if (line) {
            answers = snapshot
            content.removeAllViews()
            content.setPadding(px(20), px(12), px(20), px(24))
            if (justPinned) content.addView(activity.lineWords(activity.getText(R.string.b47i_answer_pinned),
                LineTypes.second, LineWords.quiet).apply {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            })
            if (answers.isEmpty()) {
                content.addView(activity.lineWords(activity.getText(R.string.b47i_pins_empty_title), LineTypes.section))
                content.addView(activity.lineWords(activity.getText(R.string.b47i_pins_empty_body), LineTypes.row))
                content.addView(LineButtons.button(activity, activity.getText(R.string.b47i_ask_page), onTap = onAsk))
            }
            content.addView(rows)
            showRows(query)
            return
        }
        search = null
        answers = snapshot
        content.removeAllViews()
        val inset = px(if (wide) 32 else 16)
        content.setPadding(inset, inset, inset, px(32))
        if (snapshot.isEmpty()) {
            rows.removeAllViews()
            content.addView(ImageView(activity).apply {
                setImageResource(R.drawable.b47i_pins_empty)
                scaleType = ImageView.ScaleType.FIT_CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(MATCH, px(if (wide) 160 else 144)))
            content.place(column().apply {
                background = shape(palette.surface, 16, palette.border)
                setPadding(px(16), px(16), px(16), px(16))
                place(label(activity.getText(R.string.b47i_pins_empty_title), 18f, 600))
                place(label(activity.getText(R.string.b47i_pins_empty_body), 14f, color = palette.muted), 6)
                place(action(R.string.b47i_ask_page, primary = true, icon = V12Icon.ASK, click = onAsk), 16, WRAP)
            }, if (wide) 32 else 16)
            return
        }
        val intro = label(activity.getText(R.string.b47i_pins_intro), 14f, color = palette.muted)
        val ask = action(R.string.b47i_ask_question, icon = V12Icon.ASK, click = onAsk)
        if (wide) content.place(LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(intro, LinearLayout.LayoutParams(0, WRAP, 1f))
            addView(ask)
        }) else {
            content.place(intro)
            content.place(ask, 8, WRAP)
        }
        if (justPinned) content.place(label(activity.getText(R.string.b47i_answer_pinned), 14f, color = palette.muted).apply {
            background = shape(palette.sunken, 12)
            setPadding(px(14), px(12), px(14), px(12))
            glyph(V12Icon.CHECK, palette.accent)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }, 20)
        val field = EditText(activity).apply {
            setSingleLine(true)
            hint = activity.getText(R.string.b47i_pins_search)
            v12Text(palette.text, 16f)
            setHintTextColor(palette.muted)
            minimumHeight = px(52)
            background = shape(palette.surface, 12, palette.border)
            setPaddingRelative(px(14), 0, px(14), 0)
            glyph(V12Icon.SEARCH, palette.muted)
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            setText(query)
        }
        search = field
        content.place(field, 20)
        // The reusable list container may still be parented by an earlier render.
        (rows.parent as? LinearLayout)?.removeView(rows)
        rows.background = shape(palette.surface, 16, palette.border)
        content.place(rows, 20)
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = showRows(s?.toString().orEmpty())
            override fun afterTextChanged(s: Editable?) = Unit
        })
        showRows(query)
    }

    private fun showRows(query: String) {
        rows.removeAllViews()
        val visible = answers.filter { answer ->
            query.isBlank() || (line && answer.question.orEmpty().contains(query, ignoreCase = true)) ||
                answer.title.orEmpty().contains(query, ignoreCase = true) ||
                answer.say.contains(query, ignoreCase = true) ||
                answer.sources.any { it.label.contains(query, ignoreCase = true) }
        }
        if (line) {
            if (visible.isEmpty() && answers.isNotEmpty()) {
                rows.addView(activity.lineWords(activity.getText(R.string.b47i_pins_no_match), LineTypes.row))
            }
            for (answer in visible) {
                val title = answer.question?.takeIf(String::isNotBlank)
                    ?: answer.title?.takeIf(String::isNotBlank) ?: answer.say.take(90)
                val summary = answer.say.takeIf { it != title }?.take(180)
                    ?: answer.sources.joinToString(" · ") { it.label }.takeIf(String::isNotBlank)
                val unpin = activity.lineIconButton(activity.getString(R.string.b47i_unpin_named, title),
                    Signs.drawable.line_icon_close) { onUnpin(answer) }
                rows.addView(LineRows.row(activity, title, summary, end = unpin) { onOpen(answer) })
            }
            return
        }
        if (visible.isEmpty()) {
            rows.place(label(activity.getText(R.string.b47i_pins_no_match), 14f, color = palette.muted).apply {
                setPadding(px(16), px(16), px(16), px(16))
            })
        }
        visible.forEachIndexed { index, answer ->
            if (index != 0) rows.addView(v12Hairline(activity, palette),
                LinearLayout.LayoutParams(MATCH, px(1).coerceAtLeast(1)))
            val title = answer.title?.takeIf(String::isNotBlank) ?: answer.say.take(90)
            rows.place(LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = px(56)
                setPaddingRelative(px(12), px(8), px(4), px(8))
                addView(LinearLayout(activity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = px(48)
                    isFocusable = true
                    setOnClickListener { onOpen(answer) }
                    addView(ImageView(activity).apply {
                        background = shape(palette.accentSoft, 10)
                        setImageDrawable(V12IconDrawable(activity, V12Icon.BOOKMARK, palette.accent, px(18)))
                        scaleType = ImageView.ScaleType.CENTER
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, LinearLayout.LayoutParams(px(36), px(36)))
                    addView(column().apply {
                        setPaddingRelative(px(12), 0, px(8), 0)
                        place(label(title, 16f, 600))
                        val sourceNames = answer.sources.joinToString(" · ") { it.label }
                        val sources = listOfNotNull(answer.provider?.takeIf { it.equals("ChatGPT", true) },
                            sourceNames.takeIf(String::isNotBlank)).joinToString(" · ")
                        if (sources.isNotBlank()) place(label(sources, 12f, color = palette.tertiary).apply {
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        }, 2)
                        if (!answer.title.isNullOrBlank()) place(label(answer.say, 14f, color = palette.muted).apply {
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                        }, 2)
                    }, LinearLayout.LayoutParams(0, WRAP, 1f))
                }, LinearLayout.LayoutParams(0, WRAP, 1f))
                addView(v12IconButton(activity, palette, V12Icon.CLOSE,
                    activity.getString(R.string.b47i_unpin_named, title), color = palette.muted) {
                    onUnpin(answer)
                }, LinearLayout.LayoutParams(px(48), px(48)))
            })
        }
    }

    private fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

    private fun label(text: CharSequence, sp: Float, weight: Int = 400, color: Int = palette.text) =
        TextView(activity).apply {
            this.text = text
            v12Text(color, sp, weight)
        }

    private fun action(res: Int, primary: Boolean = false, icon: V12Icon, click: () -> Unit) = Button(activity).apply {
        setText(res)
        v12Button(palette, if (primary) V12ButtonKind.PRIMARY else V12ButtonKind.OUTLINED)
        val fill = if (primary) palette.accent else palette.surface
        background = shape(fill, 8, if (primary) fill else palette.border)
        glyph(icon, if (primary) palette.onAccent else palette.text)
        setOnClickListener { click() }
    }

    private fun TextView.glyph(icon: V12Icon, color: Int) {
        val drawable = V12IconDrawable(activity, icon, color, px(16))
        drawable.setBounds(0, 0, drawable.intrinsicWidth, drawable.intrinsicHeight)
        setCompoundDrawablesRelative(drawable, null, null, null)
        compoundDrawablePadding = px(8)
    }

    private fun LinearLayout.place(view: View, gap: Int = 0, width: Int = MATCH) {
        addView(view, LinearLayout.LayoutParams(width, WRAP).apply { topMargin = px(gap) })
    }

    private fun px(value: Int) = (value * activity.resources.displayMetrics.density + 0.5f).toInt()

    private fun shape(fill: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = px(radius).toFloat()
        stroke?.let { setStroke(px(1).coerceAtLeast(1), it) }
    }

    private companion object {
        const val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
        const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT
    }
}
