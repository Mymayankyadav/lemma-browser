// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import android.app.Activity
import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import org.lemma.browser.shell.R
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

    private companion object { val SIZES = listOf("small", "regular", "large", "largest") }
}

internal class ReaderWindow(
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
    private val onDismiss: () -> Unit,
) : AutoCloseable {
    private val ui = Handler(Looper.getMainLooper())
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
    private var secondaryDialog: AlertDialog? = null
    private var closed = false
    private val close = icon(android.R.drawable.ic_menu_close_clear_cancel, R.string.page_reader_close) {
        close()
    }
    private val appearance = activity.toolButton(R.string.page_reader_appearance, ::showAppearance)
    private val sendButton = send?.let { handler ->
        activity.toolButton(R.string.page_reader_send) { article?.let(handler) }.apply { isEnabled = false }
    }
    private val listenButton = activity.toolButton(R.string.page_listen, ::startListening).apply {
        isEnabled = false
    }
    private val play = icon(android.R.drawable.ic_media_play, R.string.browser_play) {
        narration?.let { if (it.playing) it.pause() else it.play() }
    }
    private val back = icon(android.R.drawable.ic_media_rew, R.string.page_listen_previous) { narration?.move(-15) }
    private val forward = icon(android.R.drawable.ic_media_ff, R.string.page_listen_next) { narration?.move(15) }
    private val speed = activity.toolButton(R.string.page_listen_speed, ::pickSpeed)
    private val player = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        addView(LinearLayout(activity).apply {
            for (control in listOf(back, play, forward)) addView(control, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        })
        addView(speed, MATCH_PARENT, WRAP_CONTENT)
    }
    private val dialog = activity.toolScreen(privateMode, LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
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
                    sendStyle()
                    candidate.setDelegate(object : WebExtension.PortDelegate {
                        override fun onPortMessage(message: Any, candidate: WebExtension.Port) {
                            if (closed || candidate !== port || article != null) return
                            val data = message as? JSONObject ?: return
                            when (data.optString("type")) {
                                "article" -> showArticle(data)
                                "unavailable" -> showFailure()
                            }
                        }
                    })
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

    private fun showAppearance() {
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

    private fun addChoices(controls: LinearLayout, label: Int, choices: List<String>, selected: Int, changed: (Int) -> Unit) {
        controls.addView(TextView(activity).apply { setText(label) })
        controls.addView(android.widget.RadioGroup(activity).apply {
            choices.forEachIndexed { index, choice ->
                addView(android.widget.RadioButton(activity).apply {
                    id = View.generateViewId()
                    text = choice
                    minHeight = activity.dp(48)
                    isChecked = index == selected
                }, MATCH_PARENT, WRAP_CONTENT)
            }
            setOnCheckedChangeListener { _, id ->
                indexOfChild(findViewById(id)).takeIf { it >= 0 }?.let(changed)
            }
        })
    }

    private fun sendStyle() {
        port?.postMessage(JSONObject().put("type", "style")
            .put("theme", style.theme.name.lowercase(Locale.ROOT)).put("size", style.sizeValue)
            .put("spacing", style.spacing.name.lowercase(Locale.ROOT)))
    }

    private fun startListening() {
        val data = article ?: return
        if (closed || narration != null) return
        player.visibility = View.VISIBLE
        listenButton.visibility = View.GONE
        val title = if (privateMode) activity.getString(R.string.page_listen) else data.title
        val player = AndroidNarration(activity, title, data.text, articleLocale, notification, ::showPlayback) { sentence ->
            port?.postMessage(JSONObject().put("type", "highlight")
                .put("start", sentence?.start ?: -1).put("end", sentence?.end ?: -1))
        }
        narration = player
        showPlayback(player)
        player.play()
    }

    private fun showPlayback(narration: AndroidNarration) {
        if (closed) return
        val ready = narration.state == AndroidNarration.State.READY
        listOf(play, back, forward, speed).forEach { it.isEnabled = ready }
        status.visibility = View.VISIBLE
        status.setText(when (narration.state) {
            AndroidNarration.State.PREPARING -> R.string.page_listen_loading
            AndroidNarration.State.UNAVAILABLE -> R.string.page_listen_unavailable
            AndroidNarration.State.READY -> when {
                narration.buffering -> R.string.page_listen_loading
                narration.playing -> R.string.page_listen_playing
                else -> R.string.page_listen_paused
            }
        })
        play.setImageResource(if (narration.playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play)
        play.contentDescription = activity.getString(if (narration.playing) R.string.browser_pause else R.string.browser_play)
        speed.text = activity.getString(R.string.page_listen_speed, localRate(narration.speed))
    }

    private fun pickSpeed() {
        val active = narration ?: return
        val rates = (8..20).map { it / 10f }
        val choices = activity.toolColumn()
        val labels = rates.map { activity.getString(R.string.page_listen_rate, localRate(it)) }
        addChoices(choices, R.string.page_listen_choose_speed, labels, rates.indexOf(active.speed)) {
            active.setSpeed(rates[it])
            secondaryDialog?.dismiss()
        }
        secondaryDialog = activity.toolDialog(privateMode, R.string.page_listen_choose_speed, choices).also { it.show() }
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

    override fun close() {
        if (closed) return
        closed = true
        ui.removeCallbacksAndMessages(null)
        narration?.close()
        narration = null
        article = null
        port?.disconnect()
        port = null
        session.webExtensionController.setMessageDelegate(request.extension, null, ReaderSource.VIEW_PORT)
        viewer.releaseSession()
        if (session.isOpen) session.close()
        secondaryDialog?.dismiss()
        dialog.dismiss()
        onDismiss()
    }
}
