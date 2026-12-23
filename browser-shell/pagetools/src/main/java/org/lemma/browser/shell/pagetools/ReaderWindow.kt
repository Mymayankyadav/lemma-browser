// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import android.app.Activity
import android.app.Dialog
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import org.json.JSONObject
import org.lemma.browser.shell.R
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.retireWithSession
import org.lemma.browser.shell.sessionPortDrain
import org.lemma.browser.shell.chrome.V12ButtonKind
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12IconDrawable
import org.lemma.browser.shell.chrome.V12Sheet
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.ripple
import org.lemma.browser.shell.chrome.v12Chip
import org.lemma.browser.shell.chrome.v12Hairline
import org.lemma.browser.shell.chrome.v12RoundedButton
import org.lemma.browser.shell.chrome.v12SlotBackground
import org.lemma.browser.shell.chrome.v12Text
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import java.text.NumberFormat
import java.util.Locale

internal enum class ReaderTheme(val label: Int) {
    DAY(R.string.page_reader_day), NIGHT(R.string.page_reader_night), SEPIA(R.string.page_reader_sepia)
}

internal enum class ReaderSpacing(val label: Int) {
    COMPACT(R.string.page_reader_compact), REGULAR(R.string.page_reader_regular), WIDE(R.string.page_reader_wide)
}

internal class ReaderStyle {
    var theme = ReaderTheme.DAY
    var spacing = ReaderSpacing.REGULAR
    var size = 1
    val sizeValue get() = SIZES[size]
    val sizeCount get() = SIZES.size
    /** B43: the size as the v12 panel shows it, against the regular size (reader.css `--reading-size`). */
    val sizePercent get() = PERCENTS[size]

    internal companion object {
        private val SIZES = listOf("small", "regular", "large", "largest")
        /** 1.05, 1.25, 1.5 and 1.8rem against the regular 1.25rem; ReaderStyleTest reads them from reader.css. */
        val PERCENTS = listOf(84, 100, 120, 144)
    }
}

internal class ReaderChrome(
    val bar: (((() -> Unit) -> Unit) -> View?),
    val bookmark: (() -> Unit)?,
    val resume: (() -> Unit) -> Unit,
)

internal class ReaderWindow @JvmOverloads constructor(
    private val activity: Activity,
    private val privateMode: Boolean,
    private val runtime: GeckoRuntime,
    private val request: ReaderRequest,
    private val url: String,
    private val fallbackTitle: String,
    private val style: ReaderStyle,
    private val send: SendToReader?,
    private val listen: Boolean,
    private val notification: NarrationNotification,
    private val chrome: ReaderChrome? = null,
    private val onDismiss: () -> Unit,
) : AutoCloseable {
    private val ui = Handler(Looper.getMainLooper())
    private val drain = sessionPortDrain()
    /** B43 VP03: frame v9-b10 when the v12 look is on (read when the reader opens). */
    private val line = BrowserChromePreferences(activity).lineLook
    private val v12 = activity.toolV12()
    private val palette = V12Tokens.palette(activity)
    private val viewer = GeckoView(activity).apply {
        setAutofillEnabled(false)
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
    }
    private val session = GeckoSession(GeckoSessionSettings.Builder()
        .usePrivateMode(privateMode).useTrackingProtection(privateMode).build())
    private val status = TextView(activity).apply {
        setText(R.string.page_listen_loading)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private var port: WebExtension.Port? = null
    private var narration: AndroidNarration? = null
    private var article: ReaderArticle? = null
    private var articleLocale: Locale = Locale.getDefault()
    private var secondaryDialog: Dialog? = null
    private var voiceDialog: LineSheet? = null
    private var refreshVoices: (() -> Unit)? = null
    private var popover: PopupWindow? = null
    private var closed = false
    private val playbackTick = Runnable {
        narration?.takeIf { line && !closed && it.playing }?.let(::showPlayback)
    }
    private val close = icon(android.R.drawable.ic_menu_close_clear_cancel, R.string.page_reader_close) {
        close()
    }.apply { if (v12) v12Glyph(V12Icon.ARROW_LEFT, palette.text) }
    private val appearance = activity.toolButton(R.string.page_reader_appearance, ::showAppearance).apply {
        if (v12) {
            // Frame v9-b10: "Aa" in a 48 slot; TalkBack keeps the full name.
            text = "Aa"
            contentDescription = activity.getString(R.string.page_reader_appearance)
            v12Text(palette.text, 17f, 600)
            background = v12SlotBackground(palette)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 0)
        }
    }
    private val sendButton = send?.let { handler ->
        activity.toolButton(R.string.page_reader_send) { article?.let(handler) }.apply {
            isEnabled = false
            if (v12) {
                v12RoundedButton(palette, V12ButtonKind.OUTLINED)
                textSize = 14f
                val book = V12IconDrawable(activity, V12Icon.READING, palette.text, activity.dp(18))
                book.setBounds(0, 0, book.intrinsicWidth, book.intrinsicHeight)
                setCompoundDrawablesRelative(book, null, null, null)
                compoundDrawablePadding = activity.dp(6)
                setPaddingRelative(activity.dp(12), 0, activity.dp(12), 0)
            }
        }
    }
    private val listenButton = activity.toolButton(R.string.page_listen, ::startListening).apply {
        isEnabled = false
        if (v12) v12RoundedButton(palette, V12ButtonKind.OUTLINED)
    }
    private val play = icon(android.R.drawable.ic_media_play, R.string.browser_play) {
        narration?.let { if (it.playing) it.pause() else it.play() }
    }.apply {
        if (v12) {
            setImageDrawable(V12IconDrawable(activity, V12Icon.PLAY, palette.onAccent, activity.dp(26)))
            scaleType = android.widget.ImageView.ScaleType.CENTER
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(palette.ripple),
                android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(palette.accent)
                }, null)
        }
    }
    private val back = icon(android.R.drawable.ic_media_rew, R.string.page_listen_previous) { narration?.move(-15) }
        .apply { if (v12) v12Skip(V12Icon.ROTATE_CCW, "\u2212") }
    private val forward = icon(android.R.drawable.ic_media_ff, R.string.page_listen_next) { narration?.move(15) }
        .apply { if (v12) v12Skip(V12Icon.ROTATE_CW, "+") }
    private val speed = (if (line) lineAudioChip(R.string.page_listen_speed, ::pickSpeed)
        else activity.toolButton(R.string.page_listen_speed, ::pickSpeed)).apply {
        if (v12 && !line) {
            v12Chip(palette, on = true)
            minHeight = activity.dp(48)
            minimumHeight = activity.dp(48)
        }
    }
    private val voice by lazy { lineAudioChip(R.string.line_audio_voice) { pickVoice() } }
    private val offlineVoices by lazy {
        lineAudioChip(R.string.line_audio_offline_voices) { pickVoice(onlyOffline = true) }.apply {
            visibility = View.GONE
        }
    }
    /** B43: the v12 player names what it reads and how (frame v9-b10); the platform player has neither line. */
    private val playerTitle = TextView(activity).apply {
        v12Text(palette.text, 14.5f, 600)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    private val playerStatus = TextView(activity).apply {
        v12Text(palette.tertiary, 12f)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val position = if (line) android.widget.SeekBar(activity).apply {
        contentDescription = activity.getString(R.string.line_audio_position)
        progressTintList = android.content.res.ColorStateList.valueOf(LineFill.marigold.of(activity))
        thumbTintList = progressTintList
        progressBackgroundTintList = android.content.res.ColorStateList.valueOf(LineFill.track.of(activity))
        setPadding(activity.lineDp(6), 0, activity.lineDp(6), 0)
        setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: android.widget.SeekBar, value: Int, user: Boolean) = Unit
            override fun onStartTrackingTouch(bar: android.widget.SeekBar) = Unit
            override fun onStopTrackingTouch(bar: android.widget.SeekBar) { narration?.selectSentence(bar.progress) }
        })
    } else null

    private val player = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        if (line) {
            background = activity.lineShape(LineFill.raised, 32)
            val inset = activity.lineDp(16)
            setPadding(inset, activity.lineDp(14), inset, inset)
            playerStatus.setTextColor(LineWords.white.of(activity))
            playerStatus.textSize = 18f
            playerStatus.typeface = activity.lineWords("", LineTypes.section).typeface
            addView(LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(playerStatus, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(activity.lineIconButton(activity.getString(R.string.line_audio_close),
                    Signs.drawable.line_icon_close, tint = LineWords.white) { closePlayer() })
            })
            addView(checkNotNull(position), MATCH_PARENT, activity.lineDp(30))
            back.contentDescription = activity.getString(R.string.line_prev_sentence)
            forward.contentDescription = activity.getString(R.string.line_next_sentence)
            back.setOnClickListener { narration?.let { it.selectSentence(it.sentenceIndex - 1) } }
            forward.setOnClickListener { narration?.let { it.selectSentence(it.sentenceIndex + 1) } }
            back.lineControl(Signs.drawable.line_icon_undo)
            forward.lineControl(Signs.drawable.line_icon_redo)
            play.lineControl(Signs.drawable.line_icon_play, true)
            addView(linePlayerControls(), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = activity.lineDp(6)
            })
            addView(offlineVoices, MATCH_PARENT, WRAP_CONTENT)
        } else if (v12) {
            // Frame `.player`: the surface over a hairline, 10 12 at the edges, the controls 18 apart.
            setBackgroundColor(palette.surface)
            elevation = activity.dp(8).toFloat()
            addView(v12Hairline(activity, palette))
            addView(LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPaddingRelative(activity.dp(12), activity.dp(10), activity.dp(12), 0)
                addView(LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(playerTitle)
                    addView(playerStatus)
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = activity.dp(8) })
                addView(speed, WRAP_CONTENT, WRAP_CONTENT)
            })
            addView(LinearLayout(activity).apply {
                gravity = Gravity.CENTER
                setPadding(0, activity.dp(4), 0, activity.dp(12))
                addView(back, LinearLayout.LayoutParams(activity.dp(48), activity.dp(48)))
                addView(play, LinearLayout.LayoutParams(activity.dp(56), activity.dp(56)).apply {
                    marginStart = activity.dp(18)
                    marginEnd = activity.dp(18)
                })
                addView(forward, LinearLayout.LayoutParams(activity.dp(48), activity.dp(48)))
            })
        } else {
            addView(LinearLayout(activity).apply {
                for (control in listOf(back, play, forward)) addView(control, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            })
            addView(speed, MATCH_PARENT, WRAP_CONTENT)
        }
    }
    /** The v12 top bar, which the text panel hangs from (frame `.aapanel`, 10 inside its end). */
    private var v12Bar: View? = null
    private val dialog = activity.toolScreen(privateMode, LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        if (line) {
            setBackgroundColor(LineFill.paper.of(activity))
            addView(LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(activity.lineDp(12), activity.lineDp(4), activity.lineDp(12), 0)
                addView(activity.lineIconButton(activity.getString(R.string.page_reader_close),
                    Signs.drawable.line_icon_close, onTap = { close() }))
                addView(View(activity), LinearLayout.LayoutParams(0, 0, 1f))
                addView(activity.lineIconButton(activity.getString(R.string.page_listen),
                    Signs.drawable.line_icon_ear) { if (listenButton.isEnabled) startListening() })
                val settings = activity.lineIconButton(activity.getString(R.string.page_reader_appearance),
                    Signs.drawable.line_icon_sun) { showAppearance() }
                addView(settings)
                v12Bar = settings
                chrome?.bookmark?.let { save ->
                    addView(activity.lineIconButton(activity.getText(R.string.line_reader_star),
                        Signs.drawable.line_icon_bookmark) { leaveReader(save) })
                }
                sendButton?.let { button ->
                    addView(activity.lineIconButton(activity.getString(R.string.page_reader_send),
                        Signs.drawable.line_icon_book) { if (button.isEnabled) button.performClick() })
                }
            })
            status.setTextColor(LineWords.paperQuiet.of(activity))
            status.textSize = 17f
            addView(status, MATCH_PARENT, WRAP_CONTENT)
            addView(viewer, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(player, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                setMargins(activity.lineDp(12), activity.lineDp(8), activity.lineDp(12), activity.lineDp(20))
            })
            chrome?.bar?.invoke(::leaveReader)?.let { bar ->
                addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    setMargins(activity.lineDp(12), 0, activity.lineDp(12), activity.lineDp(10))
                })
            }
            return@apply
        }
        if (v12) {
            // Frame v9-b10 `.rtop`: back, "Reader view", Aa and Send to Reader in one 56 bar over a hairline.
            addView(LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = activity.dp(56)
                setPaddingRelative(activity.dp(6), 0, activity.dp(6), 0)
                addView(close, LinearLayout.LayoutParams(activity.dp(48), activity.dp(48)))
                addView(TextView(activity).apply {
                    setText(R.string.page_reader)
                    v12Text(palette.text, 16f, 600)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = activity.dp(2) })
                addView(appearance, LinearLayout.LayoutParams(activity.dp(48), activity.dp(48)))
                sendButton?.let {
                    addView(it, LinearLayout.LayoutParams(WRAP_CONTENT, activity.dp(48)).apply {
                        marginStart = activity.dp(2)
                        marginEnd = activity.dp(6)
                    })
                }
            }.also { v12Bar = it }, MATCH_PARENT, WRAP_CONTENT)
            addView(v12Hairline(activity, palette))
            status.v12Text(palette.muted, 14f)
            status.setPaddingRelative(activity.dp(V12Sheet.INSET), activity.dp(8), activity.dp(V12Sheet.INSET), activity.dp(8))
            addView(status, MATCH_PARENT, WRAP_CONTENT)
            addView(viewer, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(listenButton, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                setMargins(activity.dp(V12Sheet.INSET), activity.dp(8), activity.dp(V12Sheet.INSET), activity.dp(12))
            })
            addView(player, MATCH_PARENT, WRAP_CONTENT)
            return@apply
        }
        addView(LinearLayout(activity).apply {
            addView(close, WRAP_CONTENT, WRAP_CONTENT)
            addView(appearance, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        })
        sendButton?.let { addView(it, MATCH_PARENT, WRAP_CONTENT) }
        addView(status, MATCH_PARENT, WRAP_CONTENT)
        addView(viewer, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        addView(listenButton, MATCH_PARENT, WRAP_CONTENT)
        addView(player, MATCH_PARENT, WRAP_CONTENT)
    })

    fun show() {
        dialog.setOnDismissListener { close() }
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLoadRequest(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest):
                GeckoResult<AllowOrDeny> = if (request.uri == this@ReaderWindow.request.viewerUrl) GeckoResult.allow()
                else GeckoResult.deny()
        }
        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onCrash(session: GeckoSession) = showFailure()
            override fun onKill(session: GeckoSession) = showFailure()
        }
        try {
            session.open(runtime)
            session.webExtensionController.setMessageDelegate(request.extension, object : WebExtension.MessageDelegate {
                override fun onConnect(candidate: WebExtension.Port) {
                    val sender = candidate.sender
                    if (closed || sender.session !== session || !sender.isTopLevel ||
                        sender.environmentType != WebExtension.MessageSender.ENV_TYPE_EXTENSION ||
                        sender.webExtension.id != ReaderSource.EXTENSION_ID || sender.url != request.viewerUrl ||
                        port != null || !request.cache()) {
                        candidate.disconnect()
                        return
                    }
                    port = candidate
                    drain.track(candidate)
                    candidate.setDelegate(object : WebExtension.PortDelegate {
                        override fun onDisconnect(candidate: WebExtension.Port) {
                            drain.disconnecting(candidate)
                            if (port === candidate) port = null
                        }

                        override fun onPortMessage(message: Any, candidate: WebExtension.Port) {
                            if (closed || candidate !== port || article != null) return
                            val data = message as? JSONObject ?: return
                            when (data.optString("type")) {
                                "article" -> showArticle(data)
                                "unavailable" -> showFailure()
                            }
                        }
                    })
                    sendStyle()
                }
            }, ReaderSource.VIEW_PORT)
            viewer.setSession(session)
            dialog.show()
            dialog.window?.setLayout(MATCH_PARENT, MATCH_PARENT)
            session.loadUri(request.viewerUrl)
            ui.postDelayed({ if (article == null) showFailure() }, 8000L)
        } catch (_: IllegalStateException) {
            close()
        } catch (_: android.view.WindowManager.BadTokenException) {
            close()
        }
    }

    private fun showArticle(data: JSONObject) {
        val text = data.optString("text")
        if (text.isBlank() || text.length > 120_000) return showFailure()
        val title = data.optString("title").take(300).ifBlank { fallbackTitle }
        article = ReaderArticle(title, url, text)
        articleLocale = Locale.forLanguageTag(data.optString("language")).takeIf { it.language.isNotEmpty() }
            ?: Locale.getDefault()
        status.visibility = View.GONE
        sendButton?.isEnabled = true
        listenButton.isEnabled = true
        if (listen) startListening()
    }

    private fun showFailure() {
        narration?.close()
        narration = null
        article = null
        player.visibility = View.GONE
        listenButton.isEnabled = false
        sendButton?.isEnabled = false
        status.visibility = View.VISIBLE
        status.setText(R.string.page_reader_unavailable)
    }

    private fun leaveReader(action: () -> Unit) {
        if (closed) return
        close()
        chrome?.resume?.invoke(action)
    }

    private fun showAppearance() {
        if (line) return showLineAppearance()
        if (v12) return showV12Appearance()
        val controls = activity.toolColumn()
        val size = TextView(activity)
        val smaller = activity.toolButton(R.string.page_reader_smaller) {}
        val larger = activity.toolButton(R.string.page_reader_larger) {}
        fun renderSize() {
            size.text = activity.getString(R.string.page_reader_size_level, style.size + 1, style.sizeCount)
            smaller.isEnabled = style.size > 0
            larger.isEnabled = style.size < style.sizeCount - 1
            sendStyle()
        }
        smaller.setOnClickListener {
            style.size--
            renderSize()
        }
        larger.setOnClickListener {
            style.size++
            renderSize()
        }
        controls.addView(size)
        controls.addView(smaller)
        controls.addView(larger)
        addChoices(controls, R.string.page_reader_spacing, ReaderSpacing.entries.map { activity.getString(it.label) }, style.spacing.ordinal) {
            style.spacing = ReaderSpacing.entries[it]
            sendStyle()
        }
        addChoices(controls, R.string.page_reader_theme, ReaderTheme.entries.map { activity.getString(it.label) }, style.theme.ordinal) {
            style.theme = ReaderTheme.entries[it]
            sendStyle()
        }
        renderSize()
        secondaryDialog = activity.toolDialog(privateMode, R.string.page_reader_appearance, controls).also {
            it.show()
        }
    }

    /**
     * B43: frame v9-b10's text panel: Text size with its − and + steppers, line spacing as the segmented control and
     * the Day, Sepia and Night tiles; a popover under Aa (a sheet in a private tab, which keeps it secure).
     */
    private fun lineDialog(title: Int, content: View, dismissed: (() -> Unit)? = null) {
        retireVoicePicker()
        secondaryDialog?.dismiss()
        secondaryDialog = LineSheet(activity, activity.getText(title), content).also { sheet ->
            if (privateMode) sheet.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            if (dismissed != null) sheet.setOnDismissListener { dismissed() }
            sheet.show()
        }
    }

    private fun retireVoicePicker() {
        if (voiceDialog == null) return
        voiceDialog = null
        refreshVoices = null
        narration?.dismissVoiceChoices()
    }

    private fun showLineAppearance() {
        val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val percent = activity.lineWords("", LineTypes.section).apply {
            gravity = Gravity.CENTER
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val less = activity.lineIconButton(activity.getText(R.string.page_reader_smaller), Signs.drawable.line_icon_minus) {}
        val more = activity.lineIconButton(activity.getText(R.string.page_reader_larger), Signs.drawable.line_icon_plus) {}
        fun size() {
            percent.text = NumberFormat.getPercentInstance().format(style.sizePercent / 100.0)
            less.isEnabled = style.size > 0
            more.isEnabled = style.size < style.sizeCount - 1
            less.alpha = if (less.isEnabled) 1f else .45f
            more.alpha = if (more.isEnabled) 1f else .45f
        }
        less.setOnClickListener { style.size--; size(); sendStyle() }
        more.setOnClickListener { style.size++; size(); sendStyle() }
        size()
        column.addView(LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(less)
            addView(percent, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(more)
        })
        fun choices(title: Int, labels: List<Int>, selected: Int, change: (Int) -> Unit) {
            column.addView(activity.lineWords(activity.getText(title), LineTypes.row))
            val options = LinearLayout(activity).apply {
                if (activity.lineLarge || activity.resources.configuration.screenWidthDp < 390) orientation = LinearLayout.VERTICAL
            }
            fun draw(index: Int) {
                options.removeAllViews()
                labels.forEachIndexed { i, label ->
                    val choice = LineButtons.button(activity, activity.getText(label),
                        if (i == index) LineButtons.Style.CHOSEN else LineButtons.Style.CHIP) {
                        change(i)
                        sendStyle()
                        draw(i)
                    }
                    val params = if (options.orientation == LinearLayout.VERTICAL) LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                        else LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                    options.addView(choice, params.apply { setMargins(0, activity.lineDp(6), activity.lineDp(4), activity.lineDp(12)) })
                }
            }
            draw(selected)
            column.addView(options)
        }
        choices(R.string.page_reader_theme, ReaderTheme.entries.map { it.label }, style.theme.ordinal) {
            style.theme = ReaderTheme.entries[it]
        }
        choices(R.string.page_reader_spacing, ReaderSpacing.entries.map { it.label }, style.spacing.ordinal) {
            style.spacing = ReaderSpacing.entries[it]
        }
        lineDialog(R.string.page_reader_appearance, column)
    }

    private fun showV12Appearance() {
        val gap = activity.dp(14)
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(gap, gap, gap, gap)
        }
        val size = TextView(activity).apply {
            v12Text(palette.text, 14f, 500)
            gravity = Gravity.CENTER
            minWidth = activity.dp(40)
            setPadding(activity.dp(2), 0, activity.dp(2), 0)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val smaller = v12Stepper(activity, palette, V12Icon.MINUS, R.string.page_reader_smaller)
        val larger = v12Stepper(activity, palette, V12Icon.PLUS, R.string.page_reader_larger)
        fun renderSize() {
            // The frame reads "110%"; TalkBack keeps the kit's "Text size, 2 of 4".
            size.text = NumberFormat.getPercentInstance().format(style.sizePercent / 100.0)
            size.contentDescription = activity.getString(R.string.page_reader_size_level, style.size + 1, style.sizeCount)
            smaller.isEnabled = style.size > 0
            larger.isEnabled = style.size < style.sizeCount - 1
            sendStyle()
        }
        smaller.setOnClickListener {
            style.size--
            renderSize()
        }
        larger.setOnClickListener {
            style.size++
            renderSize()
        }
        content.addView(v12PanelLine(activity, palette, R.string.b43_reader_text_size, LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(smaller, LinearLayout.LayoutParams(activity.dp(48), activity.dp(48)))
            addView(size, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(larger, LinearLayout.LayoutParams(activity.dp(48), activity.dp(48)))
        }))
        // The frame's words for the kit's three spacings (Compact, Regular and Wide), in the kit's order.
        val spacings = listOf(R.string.b43_reader_tight, R.string.b43_reader_normal, R.string.b43_reader_loose)
        content.addView(v12PanelLine(activity, palette, R.string.b43_reader_spacing,
            v12Segments(activity, palette, spacings.map(activity::getString), style.spacing.ordinal) {
                style.spacing = ReaderSpacing.entries[it]
                sendStyle()
            }), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = gap })
        content.addView(v12ThemeTiles(activity, palette, style.theme) {
            style.theme = it
            sendStyle()
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = gap })
        renderSize()
        if (privateMode) {
            // A private tab's panels are secure sheets (a popover cannot keep FLAG_SECURE).
            secondaryDialog = activity.toolDialog(privateMode, R.string.page_reader_appearance, content).also { it.show() }
            return
        }
        popover?.dismiss()
        popover = v12Popover(activity, palette, content, v12Bar ?: appearance, width = 316, endGap = 10, topGap = 8)
    }

    private fun addChoices(controls: LinearLayout, label: Int, choices: List<String>, selected: Int, changed: (Int) -> Unit) {
        controls.addView(TextView(activity).apply {
            setText(label)
            if (v12) {
                v12Text(palette.muted, V12Sheet.HEADING_SP, 600)
                isAllCaps = true
                letterSpacing = V12Sheet.HEADING_TRACKING
                setPaddingRelative(activity.dp(V12Sheet.INSET), activity.dp(10), activity.dp(V12Sheet.INSET), activity.dp(6))
            }
        })
        controls.addView(android.widget.RadioGroup(activity).apply {
            choices.forEachIndexed { index, choice ->
                addView(android.widget.RadioButton(activity).apply {
                    id = View.generateViewId()
                    text = choice
                    minHeight = activity.dp(48)
                    isChecked = index == selected
                    if (v12) v12CheckRow(palette)
                }, MATCH_PARENT, WRAP_CONTENT)
            }
            setOnCheckedChangeListener { _, id ->
                indexOfChild(findViewById(id)).takeIf { it >= 0 }?.let(changed)
            }
        })
    }

    private fun sendStyle() {
        port?.postMessage(JSONObject().put("type", "style")
            .put("line", line).put("night", line && activity.lineNight)
            .apply { if (line) put("left", activity.getString(R.string.line_minutes_left)) }
            .put("theme", style.theme.name.lowercase(Locale.ROOT)).put("size", style.sizeValue)
            .put("spacing", style.spacing.name.lowercase(Locale.ROOT)))
    }

    private fun closePlayer() {
        ui.removeCallbacks(playbackTick)
        retireVoicePicker()
        secondaryDialog?.dismiss()
        narration?.close()
        narration = null
        player.visibility = View.GONE
        port?.postMessage(JSONObject().put("type", "highlight").put("start", -1).put("end", -1))
    }

    private fun ImageButton.lineControl(drawable: Int, main: Boolean = false) {
        setImageResource(drawable)
        val ink = if (main) LineWords.onGold else LineWords.white
        imageTintList = android.content.res.ColorStateList.valueOf(ink.of(activity))
        scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        val pad = activity.lineDp(if (main) 16 else 13)
        setPadding(pad, pad, pad, pad)
        background = if (main) activity.lineShape(LineFill.marigold, 31) else null
    }

    private fun lineAudioChip(label: Int, action: () -> Unit) = activity.lineWords(activity.getString(label),
        LineType(17f, 20f, 580), LineWords.white).apply {
        gravity = Gravity.CENTER
        minimumHeight = activity.lineDp(48)
        setPadding(activity.lineDp(17), 0, activity.lineDp(17), 0)
        background = activity.lineShape(null, 24, LineEdge.raisedEdge)
        isFocusable = true
        setOnClickListener { action() }
    }

    private fun linePlayerControls(): View {
        fun controls(items: List<View>) = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            items.forEachIndexed { index, control ->
                if (index > 0) addView(View(activity), LinearLayout.LayoutParams(0, 0, 1f))
                val size = when (control) { play -> 62; back, forward -> 54; else -> null }
                addView(control, if (size == null) LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
                    else LinearLayout.LayoutParams(activity.lineDp(size), activity.lineDp(size)))
            }
        }
        return if (activity.lineLarge) LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(controls(listOf(back, play, forward)), MATCH_PARENT, WRAP_CONTENT)
            addView(controls(listOf(speed, voice)), MATCH_PARENT, WRAP_CONTENT)
        } else controls(listOf(speed, back, play, forward, voice))
    }

    private fun startListening() {
        val data = article ?: return
        if (closed || narration != null) return
        player.visibility = View.VISIBLE
        listenButton.visibility = View.GONE
        val title = if (privateMode) activity.getString(R.string.page_listen) else data.title
        playerTitle.text = title
        val player = AndroidNarration(activity, title, data.text, articleLocale, notification, ::showPlayback) { sentence ->
            port?.postMessage(JSONObject().put("type", "highlight")
                .put("start", sentence?.start ?: -1).put("end", sentence?.end ?: -1))
        }
        if (line) player.enableVoiceChoice(NarrationVoicePreferences(activity, privateMode),
            privateMode = privateMode, sampleSentence = activity.getString(R.string.line_audio_sample))
        narration = player
        showPlayback(player)
        player.play()
    }

    private fun showPlayback(narration: AndroidNarration) {
        if (closed || (line && this.narration !== narration)) return
        val ready = narration.state == AndroidNarration.State.READY
        listOf(play, back, forward, speed).forEach {
            it.isEnabled = ready
            if (v12) it.alpha = if (ready) 1f else 0.4f
        }
        val words = when (narration.state) {
            AndroidNarration.State.PREPARING -> R.string.page_listen_loading
            AndroidNarration.State.UNAVAILABLE -> R.string.page_listen_unavailable
            AndroidNarration.State.READY -> when {
                narration.buffering -> R.string.page_listen_loading
                narration.playing -> R.string.page_listen_playing
                else -> R.string.page_listen_paused
            }
        }
        if (line) {
            voice.isEnabled = narration.state != AndroidNarration.State.PREPARING
            voice.alpha = if (voice.isEnabled) 1f else 0.4f
            status.visibility = View.GONE
            val remaining = if (ready) narration.secondsLeft else null
            val label = if (narration.needsInternet) activity.getString(R.string.line_audio_voice_network)
                else remaining?.let { activity.getString(R.string.line_audio_left, it / 60, it % 60) }
                    ?: activity.getString(words)
            if (playerStatus.text.toString() != label) playerStatus.text = label
            offlineVoices.visibility = if (narration.needsInternet) View.VISIBLE else View.GONE
            refreshVoices?.invoke()
            ui.removeCallbacks(playbackTick)
            if (narration.playing) ui.postDelayed(playbackTick, 1_000L)
            position?.apply {
                max = narration.lastSentence
                progress = narration.sentenceIndex
                isEnabled = ready && max > 0
                setOnKeyListener { _, key, event ->
                    val direction = when (key) {
                        android.view.KeyEvent.KEYCODE_DPAD_LEFT -> -1
                        android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> 1
                        else -> 0
                    }
                    if (direction != 0 && event.action == android.view.KeyEvent.ACTION_DOWN)
                        narration.selectSentence(narration.sentenceIndex + direction)
                    direction != 0
                }
            }
            play.setImageResource(if (narration.playing) Signs.drawable.line_icon_pause else Signs.drawable.line_icon_play)
        } else if (v12) {
            // Frame v9-b10 names the state under the title in the player, so the line over the article goes.
            status.visibility = View.GONE
            playerStatus.setText(words)
            play.setImageDrawable(V12IconDrawable(activity, if (narration.playing) V12Icon.PAUSE else V12Icon.PLAY,
                palette.onAccent, activity.dp(26)))
        } else {
            status.visibility = View.VISIBLE
            status.setText(words)
            play.setImageResource(if (narration.playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play)
        }
        play.contentDescription = activity.getString(if (narration.playing) R.string.browser_pause else R.string.browser_play)
        speed.text = activity.getString(R.string.page_listen_speed, localRate(narration.speed))
        if (v12 || line) {
            // The frame's chip reads "1.2×"; TalkBack keeps "Playback speed, 1.2×".
            speed.contentDescription = speed.text
            speed.text = activity.getString(R.string.page_listen_rate, localRate(narration.speed))
        }
    }

    private fun pickSpeed() {
        val active = narration ?: return
        val rates = (8..20).map { it / 10f }
        val choices = activity.toolColumn()
        val labels = rates.map { activity.getString(R.string.page_listen_rate, localRate(it)) }
        if (line) {
            rates.forEachIndexed { i, rate ->
                choices.addView(LineRows.row(activity, labels[i],
                    icon = if (rate == active.speed) Signs.drawable.line_icon_check else null) {
                    if (narration === active) active.setSpeed(rate)
                    secondaryDialog?.dismiss()
                })
            }
            return lineDialog(R.string.page_listen_choose_speed, choices)
        }
        addChoices(choices, R.string.page_listen_choose_speed, labels, rates.indexOf(active.speed)) {
            active.setSpeed(rates[it])
            secondaryDialog?.dismiss()
        }
        secondaryDialog = activity.toolDialog(privateMode, R.string.page_listen_choose_speed, choices).also { it.show() }
    }

    private fun pickVoice(onlyOffline: Boolean = false) {
        val active = narration ?: return
        if (!line || closed) return
        retireVoicePicker()
        active.pause()
        val choices = activity.toolColumn()
        var sheet: LineSheet? = null
        var offlineOnly = onlyOffline
        fun currentSheet(): LineSheet? = sheet?.takeIf {
            !closed && narration === active && voiceDialog === it && it.acceptingInput
        }
        fun render() {
            choices.removeAllViews()
            if (active.needsInternet) {
                choices.addView(activity.lineWords(activity.getText(R.string.line_audio_voice_network),
                    LineTypes.second, LineWords.quiet))
                if (!offlineOnly) choices.addView(LineRows.row(activity,
                    activity.getText(R.string.line_audio_offline_voices)) {
                    if (currentSheet() != null) {
                        offlineOnly = true
                        active.dismissVoiceChoices()
                        render()
                    }
                })
            }
            if (active.voices.none { !offlineOnly || !it.needsNetwork }) {
                choices.addView(activity.lineWords(activity.getText(R.string.page_listen_unavailable),
                    LineTypes.second, LineWords.quiet))
                choices.addView(LineRows.row(activity, activity.getText(R.string.line_audio_voice_settings)) {
                    val current = currentSheet()
                    if (current != null) {
                        retireVoicePicker()
                        current.dismissImmediately()
                        try {
                            activity.startActivity(android.content.Intent("com.android.settings.TTS_SETTINGS"))
                        } catch (_: android.content.ActivityNotFoundException) {
                            activity.startActivity(android.content.Intent(android.provider.Settings.ACTION_SETTINGS))
                        }
                    }
                })
            }
            active.voices.forEachIndexed { index, option ->
                if (offlineOnly && option.needsNetwork) return@forEachIndexed
                val row = LineRows.row(activity, activity.getString(R.string.line_audio_voice_number, index + 1),
                    detail = if (option.needsNetwork) activity.getString(R.string.line_audio_voice_network) else null,
                    icon = if (option.id == active.selectedVoiceId) Signs.drawable.line_icon_check else null) {
                    if (currentSheet() != null) active.chooseVoice(option.id)
                }
                row.isSelected = option.id == active.selectedVoiceId
                choices.addView(row)
                if (option.needsNetwork && option.id == active.candidateVoiceId) {
                    choices.addView(LineRows.row(activity, activity.getText(R.string.line_audio_use_article)) {
                        val current = currentSheet()
                        if (current != null && active.useVoiceForArticle(option.id)) {
                            retireVoicePicker()
                            current.dismissImmediately()
                        }
                    })
                }
            }
        }
        render()
        lineDialog(R.string.line_audio_voice, choices) {
            if (voiceDialog === sheet) {
                voiceDialog = null
                refreshVoices = null
                active.dismissVoiceChoices()
            }
        }
        sheet = secondaryDialog as? LineSheet
        voiceDialog = sheet
        refreshVoices = { if (currentSheet() != null) render() }
    }

    private fun localRate(rate: Float): String = NumberFormat.getNumberInstance().apply {
        maximumFractionDigits = 1
    }.format(rate.toDouble())

    private fun icon(icon: Int, label: Int, action: () -> Unit) = ImageButton(activity).apply {
        minimumWidth = activity.dp(48)
        minimumHeight = activity.dp(48)
        setImageResource(icon)
        contentDescription = activity.getString(label)
        setOnClickListener { action() }
    }

    /** B43: a v12 22 icon in a 48 slot. */
    private fun ImageButton.v12Glyph(icon: V12Icon, color: Int) {
        setImageDrawable(V12IconDrawable(activity, icon, color, activity.dp(22)))
        scaleType = android.widget.ImageView.ScaleType.CENTER
        background = v12SlotBackground(palette)
    }

    /** B43: the player's skip slot (frame `.skip`): the turn icon over "−15" or "+15", dimmed while it cannot act. */
    private fun ImageButton.v12Skip(icon: V12Icon, sign: String) {
        setImageDrawable(V12SkipDrawable(activity, icon, sign + NumberFormat.getIntegerInstance().format(15), palette.text))
        scaleType = android.widget.ImageView.ScaleType.CENTER
        background = v12SlotBackground(palette)
    }

    override fun close() {
        if (closed) return
        closed = true
        voiceDialog = null
        refreshVoices = null
        ui.removeCallbacksAndMessages(null)
        narration?.close()
        narration = null
        article = null
        val current = port
        port = null
        session.webExtensionController.setMessageDelegate(request.extension, null, ReaderSource.VIEW_PORT)
        // A natural disconnect may already be between delegate delivery and dispatcher shutdown.
        // Leave that port tracked, but only ask a still-current peer to close.
        drain.closeThen({ if (it === current) it.retireWithSession(drain) }) {
            try {
                viewer.releaseSession()
            } finally {
                if (session.isOpen) session.close()
            }
        }
        secondaryDialog?.dismiss()
        popover?.dismiss()
        dialog.dismiss()
        onDismiss()
    }
}
