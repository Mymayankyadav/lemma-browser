// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.ask

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.v12AlertSheet
import org.lemma.browser.shell.companion.v12ChoiceSheet
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.webAddress
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.Executors

internal class AttachedAskPanel(activity: Activity, openSource: (String) -> Unit) {
    private val activity = activity
    private val ui = Handler(Looper.getMainLooper())
    private val pins = PinnedAnswers(activity.applicationContext)
    private var attachment: Attachment? = null
    private var version = 0L
    private var pendingMessage: AskOwnerMessage? = null
    private var sourceProvider = "Claude"
    private var lastOwnerQuestion: String? = null
    private var composer: V12ChatGptComposerPage? = null
    private var closed = false
    private var pinList: AlertDialog? = null
    private var pinned: android.app.Dialog? = null
    var status: Int? = null
        private set
    var statusChanged: ((Int?) -> Unit)? = null
    /** B47I: the pinned answers page's Ask opens the real Ask entry; set by the browser view. */
    var askFromPins: (() -> Unit)? = null
    private var pinsPage: V12PinnedAnswersPage? = null

    private val panel = AskAnswerPanel(activity, openSource)
    // Fullscreen hides the container while an arriving answer can still update the panel.
    val view = FrameLayout(activity).apply {
        addView(panel, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private class Attachment(val chat: AskChatTransport) {
        var answers: AutoCloseable? = null
    }

    fun attach(chat: AskChatTransport?, provider: String = "Claude") {
        if (closed) return
        sourceProvider = when {
            provider.equals("ChatGPT", ignoreCase = true) -> "ChatGPT"
            provider.equals("Claude", ignoreCase = true) || !BrowserChromePreferences(activity).lineLook -> "Claude"
            else -> activity.getString(org.lemma.browser.core.R.string.line_unnamed)
        }
        val previous = attachment
        if (chat === previous?.chat && (chat == null || previous?.answers != null)) return
        val current = chat?.let(::Attachment)
        attachment = current
        pendingMessage = null
        lastOwnerQuestion = null
        version++
        panel.hide()
        clearStatus()
        runCatching { previous?.answers?.close() }
        if (current != null) {
            current.answers = try {
                current.chat.observeSay { answer ->
                    ui.post {
                        if (attachment === current && current.answers != null) cleanAnswer(answer)?.let(::show)
                    }
                }
            } catch (_: RuntimeException) {
                showStatus(R.string.ask_chat_unavailable)
                null
            }
        }
    }

    fun send(question: String, accepted: () -> Unit) {
        val chat = attachment?.chat ?: return
        if (pendingMessage != null) return
        val event = ownerMessage(chat.sessionId, addressBarInput(question)) ?: return
        if (attachment?.answers == null) attach(chat, sourceProvider)
        val current = attachment?.takeIf { it.chat === chat && it.answers != null } ?: return
        pendingMessage = event
        lastOwnerQuestion = event.payload.text
        showStatus(R.string.ask_waiting)
        val complete = { ok: Boolean ->
            ui.post {
                if (attachment === current && pendingMessage === event) {
                    pendingMessage = null
                    if (ok) {
                        if (status == R.string.ask_waiting && statusChanged != null) clearStatus()
                        accepted()
                    } else if (status == R.string.ask_waiting) {
                        showStatus(R.string.ask_send_failed)
                    }
                }
            }
            Unit
        }
        try {
            current.chat.sendOwnerMessage(event, complete)
        } catch (_: RuntimeException) {
            complete(false)
        }
    }

    /** Native composer is launched by the actual ChatGPT provider choice. */
    fun openChatGptComposer(question: String, onSubmit: (String) -> Unit): Boolean {
        if (closed || !BrowserChromePreferences(activity).v12Look) return false
        composer?.dismiss()
        val next = V12ChatGptComposerPage(activity, question, onSubmit) { composer = null }
        if (!next.show()) return false
        composer = next
        return true
    }

    var hasPins = false
        private set

    fun readPinCount() {
        if (!closed) pins.run({ list().isNotEmpty() }) { result ->
            if (!closed) hasPins = result.getOrDefault(false)
        }
    }

    fun showPins() {
        pins.run(PinnedAnswers::list) { result ->
            if (closed || activity.isFinishing) return@run
            val answers = result.getOrElse { pinError(); return@run }
            hasPins = answers.isNotEmpty()
            pinList?.dismiss()
            pinned?.dismiss()
            pinsPage?.dismiss()
            if (BrowserChromePreferences(activity).v12Look && showPinsPage(answers)) return@run
            if (BrowserChromePreferences(activity).v12Look) {
                // B45: Pinned answers as a v12 sheet (kept when the page cannot attach to the browser viewport).
                val sheet = if (answers.isEmpty()) {
                    v12AlertSheet(activity, activity.getString(R.string.ask_pinned_answers),
                        message = activity.getString(R.string.ask_no_pinned_answers), negative = activity.getString(R.string.b45_close))
                } else {
                    v12ChoiceSheet(activity, activity.getString(R.string.ask_pinned_answers),
                        answers.map { it.title?.takeIf(String::isNotBlank) ?: it.say.take(90) }, answers.map { null }) { which ->
                        show(answers[which], fromPins = true)
                    }
                }
                sheet.show()
                pinned = sheet
                return@run
            }
            pinList = AlertDialog.Builder(activity)
                .setTitle(R.string.ask_pinned_answers)
                .apply {
                    if (answers.isEmpty()) setMessage(R.string.ask_no_pinned_answers)
                    else setItems(answers.map { it.title?.takeIf(String::isNotBlank) ?: it.say.take(90) }.toTypedArray()) { _, which ->
                        show(answers[which], fromPins = true)
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    /** B47I: the v12 pinned answers page over the browser content, backed by the same serial pin store. */
    private fun showPinsPage(answers: List<AskSayAnswer>, justPinned: Boolean = false): Boolean {
        var page: V12PinnedAnswersPage? = null
        page = V12PinnedAnswersPage(activity,
            onAsk = { page?.dismiss(); askFromPins?.invoke() },
            onOpen = { answer -> page?.dismiss(); show(answer, fromPins = true) },
            onUnpin = { answer ->
                pins.run({ setPinned(answer, false); list() }) { result ->
                    if (closed || pinsPage !== page) return@run
                    val remaining = result.getOrElse { pinError(); return@run }
                    hasPins = remaining.isNotEmpty()
                    page?.render(remaining)
                }
            },
            onDismiss = { if (pinsPage === page) pinsPage = null },
        )
        if (!page.show(answers, justPinned)) return false
        pinsPage = page
        return true
    }

    private fun show(answer: AskSayAnswer, fromPins: Boolean = false) {
        val contextual = if (!fromPins && answer.provider == null) answer.copy(
            provider = sourceProvider,
            question = if (sourceProvider == "ChatGPT") answer.question ?: lastOwnerQuestion else answer.question,
        ) else answer
        val shown = ++version
        clearStatus()
        showAnswerPanel(contextual, false, shown)
        pins.run({ contextual in list() }) { result ->
            if (!closed && version == shown && panel.visibility == View.VISIBLE && result.getOrDefault(false)) {
                showAnswerPanel(contextual, true, shown)
            }
        }
    }

    private fun showAnswerPanel(answer: AskSayAnswer, pinned: Boolean, shown: Long) {
        val chatGpt = answer.provider.equals("ChatGPT", ignoreCase = true)
        panel.show(answer, pinned, chatGpt, if (chatGpt) answer.question else null) {
            setPinned(answer, shown, !pinned)
        }
    }

    private fun setPinned(answer: AskSayAnswer, shown: Long, desired: Boolean) {
        pins.run({ setPinned(answer, desired) }) { result ->
            if (closed) return@run
            val pinned = result.getOrElse { pinError(); return@run }
            if (BrowserChromePreferences(activity).lineLook) {
                if (pinned) hasPins = true else readPinCount()
            }
            if (version == shown && panel.visibility == View.VISIBLE) showAnswerPanel(answer, pinned, shown)
        }
    }

    private fun pinError() = Toast.makeText(activity, R.string.ask_pin_failed, Toast.LENGTH_SHORT).show()

    private fun showStatus(message: Int) {
        if (message == R.string.ask_waiting && statusChanged != null) {
            // The open omnibox shows send progress. Leave the web viewport and any existing answer in place.
            if (status != null) panel.hide()
        } else {
            version++
            panel.showStatus(message)
        }
        status = message
        statusChanged?.invoke(message)
    }

    private fun clearStatus() {
        status = null
        statusChanged?.invoke(null)
    }

    fun close() {
        attach(null)
        closed = true
        pinList?.dismiss()
        pinList = null
        pinned?.dismiss()
        pinned = null
        pinsPage?.dismiss()
        pinsPage = null
        composer?.dismiss()
        composer = null
        panel.hide()
        statusChanged = null
        askFromPins = null
    }
}

internal fun cleanAnswer(answer: AskSayAnswer): AskSayAnswer? {
    val body = answer.say.trim().takeIf { it.isNotEmpty() && it.codePointCount(0, it.length) <= 2000 } ?: return null
    val sources = answer.sources.asSequence().mapNotNull { source ->
        val label = source.label.trim().take(160).takeIf(String::isNotBlank) ?: return@mapNotNull null
        val address = source.address?.takeIf { it.length <= 8192 }?.let(::webAddress)?.toASCIIString()
        AskSource(label, address)
    }.distinct().take(8).toList()
    return AskSayAnswer(body, sources, answer.title?.trim()?.take(120)?.takeIf(String::isNotBlank),
        provider = answer.provider?.trim()?.take(32)?.takeIf(String::isNotBlank),
        question = answer.question?.trim()?.take(2000)?.takeIf(String::isNotBlank))
}

internal class PinnedAnswers(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "lemma-pinned-answers.v1.json"))

    fun list(): List<AskSayAnswer> {
        val data = try { JSONArray(String(file.readFully(), Charsets.UTF_8)) }
        catch (_: FileNotFoundException) { return emptyList() }
        return (0 until data.length()).map { index ->
            val answer = data.getJSONObject(index)
            val sourceArray = answer.getJSONArray("sources")
            val sources = (0 until sourceArray.length()).map {
                val source = sourceArray.getJSONObject(it)
                AskSource(source.getString("label"), source.optString("address").takeIf(String::isNotEmpty))
            }
            AskSayAnswer(answer.getString("say"), sources, answer.optString("title").takeIf(String::isNotEmpty),
                answer.optString("page").takeIf(String::isNotEmpty),
                answer.optString("provider").takeIf(String::isNotEmpty),
                answer.optString("question").takeIf(String::isNotEmpty))
        }
    }

    fun setPinned(answer: AskSayAnswer, desired: Boolean): Boolean {
        val before = list()
        if ((answer in before) == desired) return desired
        val after = if (desired) listOf(answer) + before else before - answer
        val json = JSONArray(after.map { entry ->
            JSONObject().put("say", entry.say).put("title", entry.title.orEmpty()).put("page", entry.page.orEmpty())
                .put("provider", entry.provider.orEmpty()).put("question", entry.question.orEmpty()).put("sources", JSONArray(
                entry.sources.map { JSONObject().put("label", it.label).put("address", it.address.orEmpty()) },
            ))
        })
        val output = file.startWrite()
        try {
            output.write(json.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
        return desired
    }

    fun <T> run(operation: PinnedAnswers.() -> T, result: (Result<T>) -> Unit) {
        disk.execute {
            val outcome = runCatching { operation() }
            ui.post { result(outcome) }
        }
    }

    companion object {
        private val disk = Executors.newSingleThreadExecutor()
        private val ui = Handler(Looper.getMainLooper())
    }
}
