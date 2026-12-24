// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.marks

import android.app.Activity
import android.content.ClipboardManager
import android.content.ClipData
import android.graphics.Canvas
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import org.json.JSONObject
import org.lemma.browser.agent.watch.*
import org.lemma.browser.approvals.look.*
import org.lemma.browser.shell.R
import org.lemma.browser.shell.companion.GuidePenHost
import org.lemma.browser.shell.pagetools.AndroidNarration
import org.lemma.browser.shell.pagetools.NarrationCommands
import org.lemma.browser.shell.pagetools.NarrationNotification
import org.lemma.browser.shell.pagetools.NarrationVoicePreferences
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/** An in-window owner control. Only its own Put/Turn/Untick buttons have a route to a single edit. */
internal class GuideWindow(
    private val activity: Activity, private val page: View,
    private val tab: String, private val origin: String, private val assistant: Assistant,
    private val document: PenDocument, private val host: GuidePenHost,
    private val main: Executor, private val visible: () -> Boolean,
    private val request: (PenPage, () -> Boolean, () -> Unit) -> Unit,
    private val away: () -> Unit, private val stop: () -> Unit,
) : FrameLayout(activity), AutoCloseable {
    private var scan: PenPage? = null
    private var pen: GuidePen? = null
    private var guidance: ViewStep.Guide? = null
    private var index = -1
    private var retired = false
    private var busy = false
    private var expired = false
    private var requested = false
    private var shared = false
    private var quiet = false
    private var mark: RectF? = null
    private var narration: AndroidNarration? = null
    private val documents = Executors.newSingleThreadExecutor()
    private var requestVersion = 0
    private var rendering = 0
    private val left = mutableSetOf<String>()
    private val list = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        val side = context.lineDp(20)
        setPadding(side, side / 2, side, side)
    }
    private val lines = object : ScrollView(activity) {
        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val height = (this@GuideWindow.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels)
            super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec((height * .42f).toInt(), MeasureSpec.AT_MOST))
        }
    }
    private val timeout = Runnable {
        if (active() && index == -1 && guidance == null) {
            expired = true
            summary()
        }
    }

    init {
        isSaveFromParentEnabled = false
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        setWillNotDraw(false)
        lines.background = context.lineShape(LineFill.sheet, 28)
        lines.isClickable = true
        lines.addView(list, MATCH_PARENT, WRAP_CONTENT)
        addView(lines, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        addView(LineButtons.button(activity, text(R.string.line_menu_stop)) { stop() },
            LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.END or Gravity.TOP))
    }

    private fun text(id: Int, vararg arguments: Any) = activity.getString(id, *arguments)
    private fun active() = !retired && isAttachedToWindow && visible() && document.current()
    val lookingAway get() = quiet
    fun start() = rescan { summary() }

    fun receive(guide: ViewStep.Guide): ViewRefusal? {
        val state = pen ?: return ViewRefusal.DENIED
        if (!active() || quiet || busy || !shared || guidance != null) return ViewRefusal.DENIED
        state.show(guide)?.let { return it }
        guidance = guide
        removeCallbacks(timeout)
        if (index == -1) summary() else if (index in state.boxes.indices) describe(state.boxes[index])
        return null
    }

    private fun ask() {
        val snapshot = scan ?: return
        if (!active() || quiet || busy) return
        expired = false
        requested = true
        shared = false
        val epoch = ++requestVersion
        removeCallbacks(timeout)
        postDelayed(timeout, MarkQuestionWait)
        fun ready() = epoch == requestVersion && active() && !quiet && guidance == null && !expired
        request(snapshot, ::ready) { if (ready()) shared = true }
    }

    private fun rescan(done: () -> Unit) {
        if (!active() || busy) return
        busy = true
        mark = null
        invalidate()
        document.scan().whenCompleteAsync({ next, _ ->
            busy = false
            if (!active()) return@whenCompleteAsync
            if (next == null || scan?.boxes?.map { it.id }?.let { it != next.boxes.map(PenBox::id) } == true) {
                fail(R.string.line_group_changed)
                return@whenCompleteAsync
            }
            scan = next
            pen?.close()
            val state = GuidePen(next.boxes, tab, origin, false, host, ::active)
            pen = state
            if (guidance?.let(state::show) != null) guidance = null
            done()
        }, main)
    }

    private fun clear() {
        rendering++
        list.removeAllViews()
        lines.scrollTo(0, 0)
        narration?.close()
        narration = null
    }

    private fun say(words: String, type: LineType = LineTypes.read) {
        list.addView(context.lineWords(words, type).apply {
            setPadding(0, context.lineDp(4), 0, context.lineDp(4))
        })
    }

    private fun button(label: String, main: Boolean = false, tap: () -> Unit) {
        val version = rendering
        val style = if (main) LineButtons.Style.MAIN else LineButtons.Style.SECOND
        list.addView(LineButtons.button(context, label, style) {
            if (active() && !busy && version == rendering) tap()
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.lineDp(6) })
    }

    private fun fail(reason: Int) {
        clear()
        mark = null
        invalidate()
        say(text(reason))
        button(text(R.string.line_pen_close), true, stop)
    }

    private fun progress(boxes: List<PenBox>) {
        val count = boxes.count { it.filled || it.id in left }
        val loops = LineLoops.pen(count, boxes.size)
        val ink = LineWords.words.of(context)
        list.addView(ImageView(context).apply {
            setImageDrawable(LineLoopsDrawable(loops, resources.displayMetrics.density, ink,
                ink, LineWords.gold.of(context), LineWords.quiet.of(context)))
        }, MATCH_PARENT, context.lineDp(36))
    }

    private fun summary() {
        val state = pen ?: return
        clear()
        index = -1
        val boxes = state.boxes
        val count = resources.getStringArray(R.array.line_pen_numbers).getOrNull(boxes.size) ?: boxes.size.toString()
        say(if (boxes.size == 1) text(R.string.line_pen_box) else text(R.string.line_pen_boxes, count), LineTypes.sheet)
        progress(boxes)
        if (expired && !state.answered) say(text(R.string.line_pen_timeout, assistant.displayName(context)))
        else if (state.answered) {
            say(text(R.string.line_pen_ready, boxes.count { state.from(it) == GuideFrom.LEMMA }))
            say(text(R.string.line_pen_own, boxes.count { state.from(it) == GuideFrom.YOU }))
            say(text(R.string.line_pen_optional, boxes.count { state.from(it) == GuideFrom.EMPTY }))
        } else if (requested) list.addView(LineStates.waiting(context, text(R.string.line_pen_open)))
        say(text(R.string.line_pen_scope), LineTypes.second)
        button(text(R.string.line_show_where), true) { go(0) }
        if (expired && !state.answered) button(text(R.string.line_pen_retry)) { ask(); summary() }
        else if (!requested && boxes.any { !it.ownerOnly }) {
            button(text(R.string.line_pen_ask, assistant.displayName(context))) { ask(); summary() }
        } else button(text(R.string.line_pen_open)) { go(0) }
        button(text(R.string.line_pen_list)) { allBoxes() }
    }

    private fun allBoxes() {
        val state = pen ?: return
        clear()
        mark = null
        invalidate()
        progress(state.boxes)
        state.boxes.forEachIndexed { i, box ->
            val label = if (box.ownerOnly) text(R.string.line_pen_own_label) else box.label
            button("${i + 1}. $label") { go(i, true) }
            state.help(box)?.let { say(it.text, LineTypes.second) }
        }
        button(text(R.string.line_pen_read)) { speak(state.boxes.filterNot { it.ownerOnly }.joinToString(". ") { it.label }) }
    }

    /** Reading uses the installed reader voice and never opts into a network voice. */
    private fun speak(words: String) {
        if (words.isBlank() || quiet) return
        narration?.close()
        val locale = Locale.getDefault()
        val silent = object : NarrationNotification {
            override fun started(commands: NarrationCommands, title: String) = Unit
            override fun paused(commands: NarrationCommands, title: String) = Unit
            override fun clear(commands: NarrationCommands) = Unit
        }
        var began = false
        narration = AndroidNarration(context, "", words, locale, silent, { voice ->
            if (!began && voice === narration && active() && !quiet && voice.state == AndroidNarration.State.READY) {
                began = true
                voice.play()
            }
        }, {}).also { it.enableVoiceChoice(NarrationVoicePreferences(context, false), true, words) }
    }

    private fun go(from: Int, exact: Boolean = false) {
        val snapshot = scan ?: return
        index = if (exact) from else (from until snapshot.boxes.size).firstOrNull { i ->
            val field = snapshot.boxes[i]
            !field.filled || field.checkedBefore || field.reversed
        } ?: snapshot.boxes.size
        val box = snapshot.boxes.getOrNull(index) ?: return finish()
        quiet = box.ownerOnly
        if (quiet) away()
        busy = true
        mark = null
        invalidate()
        document.locate(snapshot, box).whenCompleteAsync({ geometry, _ ->
            busy = false
            if (!active()) return@whenCompleteAsync
            if (geometry == null) return@whenCompleteAsync fail(R.string.line_group_changed)
            if (!quiet) mark = place(geometry)
            describe(box)
            invalidate()
        }, main)
    }

    private fun place(geometry: JSONObject): RectF? {
        val raw = geometry.optJSONArray("rect") ?: return null
        val where = IntArray(2).also(page::getLocationOnScreen)
        val here = IntArray(2).also(::getLocationOnScreen)
        val scaleX = page.width / geometry.getDouble("width")
        val scaleY = page.height / geometry.getDouble("height")
        fun x(i: Int) = (raw.getDouble(i) * scaleX).toFloat() + where[0] - here[0]
        fun y(i: Int) = (raw.getDouble(i) * scaleY).toFloat() + where[1] - here[1]
        return RectF(x(0), y(1), x(2), y(3))
    }

    override fun onDraw(canvas: Canvas) {
        val box = mark ?: return
        if (quiet || !active()) return
        penStroke(context, canvas, MarkType.BOX, box, lines.top.toFloat())
        penStroke(context, canvas, MarkType.ARROW, box, lines.top.toFloat())
    }

    private fun describe(box: PenBox) {
        val state = pen ?: return
        clear()
        progress(state.boxes)
        if (box.ownerOnly) {
            say(text(R.string.line_pen_owner), LineTypes.sheet)
            say(text(R.string.line_pen_look_away))
            button(text(R.string.line_pen_next), true) { advance() }
            return
        }
        say(box.label, LineTypes.sheet)
        val words = state.help(box)?.words
        if (box.reversed || box.checkedBefore) {
            say(text(if (box.reversed) R.string.line_pen_date else R.string.line_pen_checked))
            val edit = if (box.reversed) PenEdit.TURN else PenEdit.UNTICK
            val tap = state.offer(box, edit)
            if (tap != null) button(text(if (box.reversed) R.string.line_pen_turn else R.string.line_pen_untick), true) {
                commit(tap)
            }
            button(text(if (box.reversed) R.string.line_pen_leave else R.string.line_pen_keep)) { advance() }
            return
        }
        state.help(box)?.let { help ->
            if (help.title != box.label) say(help.title, LineTypes.section)
            say(help.text)
        }
        if (words != null) {
            if (!GuidePen.ordinaryWords(words)) say(text(R.string.line_pen_hidden))
            else {
                say(words, LineTypes.title)
                state.offer(box, PenEdit.PUT)?.let { receipt ->
                    button(text(R.string.line_pen_put), true) { commit(receipt) }
                }
                button(text(R.string.line_pen_copy)) {
                    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(box.label, words))
                }
            }
        }
        if (box.ordinaryInput && !box.filled) button(text(R.string.line_pen_typed)) { ownWords(box) }
        button(text(R.string.line_pen_next), words == null) { advance() }
        button(text(R.string.line_pen_list)) { allBoxes() }
    }

    private fun ownWords(box: PenBox) {
        clear()
        say(box.label, LineTypes.sheet)
        val writing = EditText(activity).apply {
            isSaveEnabled = false
            importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            setSingleLine()
        }
        list.addView(writing)
        button(text(R.string.line_pen_put), true) {
            val value = writing.text.toString()
            pen?.offer(box, PenEdit.PUT, value)?.let { commit(it, value) }
        }
        button(text(R.string.line_pen_next)) { advance() }
        writing.requestFocus()
    }

    private fun commit(receipt: PenTap, typed: String? = null) {
        val state = pen ?: return
        val snapshot = scan ?: return
        if (typed != null) {
            context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(windowToken, 0)
            page.requestFocus()
        }
        val result = state.tap(receipt, snapshot.boxes.getOrNull(index), typed) { edit ->
            busy = true
            document.edit(snapshot, edit).whenCompleteAsync({ accepted, _ ->
                busy = false
                if (!active()) return@whenCompleteAsync
                if (accepted != true) return@whenCompleteAsync fail(R.string.line_group_changed)
                if (edit.action != PenEdit.PUT) advance()
                else {
                    clear()
                    say(text(R.string.line_pen_done), LineTypes.sheet)
                    say(text(R.string.line_pen_once))
                    button(text(R.string.line_pen_next_box), true) { advance() }
                    button(text(R.string.line_pen_remove)) {
                        rescan {
                            val box = scan?.boxes?.getOrNull(index) ?: return@rescan
                            pen?.offer(box, PenEdit.REMOVE, edit.words)?.let { commit(it) }
                        }
                    }
                }
            }, main)
        }
        when (result) {
            PenResult.APPLIED -> Unit
            PenResult.RECORD -> fail(R.string.line_pen_record)
            PenResult.HIDDEN -> fail(R.string.line_pen_hidden)
            PenResult.RULE -> fail(R.string.line_pen_rule)
            PenResult.OWNER -> fail(R.string.line_pen_owner)
            PenResult.WORDS_CHANGED -> describe(receipt.box)
            else -> fail(R.string.line_group_changed)
        }
    }

    private fun advance() {
        val previous = index
        quiet = false
        rescan {
            val field = scan?.boxes?.getOrNull(previous)
            if (field != null && !field.required && !field.filled) left += field.id
            go(previous + 1)
        }
    }

    private fun finish() {
        val snapshot = scan ?: return
        requestVersion++
        quiet = true
        away()
        clear()
        mark = null
        invalidate()
        val files = snapshot.boxes.filter { it.kind == "file" && it.filled }
        if (files.isEmpty()) return review()
        val field = files.singleOrNull()?.takeUnless { it.framed }
        val pdf = document.offeredPdf()
        if (field == null || pdf == null) return review(unchecked = true)
        inspect(snapshot, field, pdf, { pdf.shortPage() ?: 0 }) { number ->
            review(pdf, if (number > 0) mapOf(field.id to number) else emptyMap())
        }
    }

    /** Verify the same occupied box before and after any local read. Stop cancels outstanding work. */
    private fun <T : Any> inspect(snapshot: PenPage, field: PenBox, pdf: PenPdf, read: () -> T, show: (T) -> Unit) {
        if (!active() || busy || !quiet) return
        busy = true
        clear()
        list.addView(LineStates.waiting(context, text(R.string.line_pen_checking)))
        document.prove(snapshot, field, pdf).thenComposeAsync({ same ->
            check(same && active() && quiet && scan === snapshot)
            CompletableFuture.supplyAsync({ read() }, documents)
        }, main).thenComposeAsync({ result ->
            check(active() && quiet && scan === snapshot)
            document.prove(snapshot, field, pdf).thenApply { same -> check(same); result }
        }, main).whenCompleteAsync({ result, error ->
            busy = false
            if (!active() || !quiet || scan !== snapshot) return@whenCompleteAsync
            if (error != null || result == null) review(unchecked = true)
            else show(result)
        }, main)
    }

    private fun review(pdf: PenPdf? = null, pages: Map<String, Int> = emptyMap(), unchecked: Boolean = false) {
        val snapshot = scan ?: return
        clear()
        val warnings = GuidePen.review(snapshot.boxes, pages)
        if (unchecked) say(text(R.string.line_pen_unchecked))
        else if (warnings.isEmpty()) say(text(R.string.line_pen_ok), LineTypes.sheet)
        warnings.forEachIndexed { i, issue ->
            val words = when (issue) {
                is PenIssue.Future -> text(R.string.line_pen_future, issue.box.label)
                is PenIssue.Empty -> text(R.string.line_pen_empty, issue.box.label.ifBlank { text(R.string.line_pen_own_label) })
                is PenIssue.ShortPage -> text(R.string.line_pen_short, issue.page, text(R.string.line_pen_pdf))
            }
            if (issue is PenIssue.ShortPage && pdf != null) {
                say("${i + 1}. $words")
                button(text(R.string.line_pen_open_page, issue.page)) {
                    inspect(snapshot, issue.box, pdf, { pdf.preview(issue.page) }) { image ->
                        clear()
                        list.addView(ImageView(activity).apply {
                            isSaveEnabled = false
                            adjustViewBounds = true
                            contentDescription = text(R.string.line_pen_page, issue.page)
                            setImageBitmap(image)
                        }, MATCH_PARENT, WRAP_CONTENT)
                        button(text(R.string.line_pen_review)) { review(pdf, pages) }
                    }
                }
            } else button("${i + 1}. $words") { go(snapshot.boxes.indexOf(issue.box), true) }
        }
        say(text(R.string.line_pen_end))
        button(text(R.string.line_pen_close), true, stop)
    }

    override fun close() {
        if (retired) return
        retired = true
        documents.shutdownNow()
        requestVersion++
        removeCallbacks(timeout)
        scan?.let(document::release)
        scan = null
        pen?.close()
        pen = null
        guidance = null
        clear()
        (parent as? ViewGroup)?.removeView(this)
    }

    companion object { private const val MarkQuestionWait = 20_000L }
}
