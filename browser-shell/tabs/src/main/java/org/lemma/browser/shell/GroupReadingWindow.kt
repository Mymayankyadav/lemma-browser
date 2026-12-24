// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.app.Dialog
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.pagetools.PageFact

/** One foreground reading owns both Watch and List. Changing the view never starts another read. */
internal class GroupReadingWindow(
    val host: ManualTabView,
    val source: ReadingSource,
    private val parked: Boolean,
    private val present: () -> Boolean,
    private val allowed: (String) -> Boolean,
    private val done: ((List<GroupReading.Row>?, Boolean) -> Unit)?,
) : AutoCloseable {
    val activity = source.activity
    val services = host.services
    val group = source.group
    val pages = source.pages
    val setup by lazy { GroupReadingSetup(this, source.settings()) }
    var dialog: Dialog? = null
    private val main = Handler(Looper.getMainLooper())
    private var watch = false
    private var closed = false
    private var runner: ReadingRun? = null
    private var current = pages
    private var last = emptyList<PageFinding>()
    private var partial: List<PageFinding>? = null
    private val retried = mutableSetOf<String>()
    private var question = ReadQuestion()
    private val frame = object : FrameLayout(activity) {
        override fun onWindowFocusChanged(focus: Boolean) {
            super.onWindowFocusChanged(focus)
            if (!focus) runner?.tick()
        }
        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            if (!closed) back()
        }
    }
    private val shield = View(activity).apply { isClickable = true; isFocusable = true }
    private val display = column()
    private val pulse = object : Runnable {
        override fun run() {
            if (closed) return
            if (host.services !== services || host.readingWindow !== this@GroupReadingWindow) {
                back()
                return
            }
            runner?.tick()
            val ended = partial
            if (ended != null && watching()) {
                partial = null
                finish(ended, true)
            }
            if (!closed) main.postDelayed(this, if (runner == null) 500 else 125)
        }
    }

    fun text(id: Int, vararg args: Any) = activity.getString(id, *args)
    fun number(n: Int): String = activity.resources.getStringArray(R.array.line_tray_numbers).getOrNull(n) ?: n.toString()
    fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    fun pair() = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
    fun wide() = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
    fun half() = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
    fun button(id: Int, style: LineButtons.Style = LineButtons.Style.MAIN, tap: () -> Unit) =
        LineButtons.button(activity, text(id), style, tap).apply { filterTouchesWhenObscured = true }
    fun inset(view: View, x: Int = 20, y: Int = 10) = column().apply {
        setPadding(activity.lineDp(x), activity.lineDp(y), activity.lineDp(x), activity.lineDp(y))
        addView(view, wide())
    }

    fun same(): Boolean {
        if (closed || host.readingWindow !== this || host.services !== services) return false
        val active = host.groupSource(group.id, parked) ?: return false
        return active.placement == source.placement && active.pages == pages && active.db === source.db &&
            (!parked || pages.all { allowed(it.address) })
    }
    fun watching() = !closed && source.visible() && frame.isShown && host.readingForeground(source) &&
        source.layer.indexOfChild(frame) == source.layer.childCount - 1 && present()

    fun show(start: Boolean, ask: ReadQuestion? = null): Boolean {
        if (closed || host.readingWindow != null) return false
        host.readingWindow = this
        return try {
            frame.isSaveFromParentEnabled = false
            frame.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            frame.addView(shield, MATCH_PARENT, MATCH_PARENT)
            frame.addView(display, MATCH_PARENT, MATCH_PARENT)
            source.layer.addView(frame, MATCH_PARENT, MATCH_PARENT)
            if (!start || pages.size > 5) {
                setup.draw()
                if (pages.size > 5) setup.pick(start)
                main.postDelayed(pulse, 500)
                true
            } else begin(pages, ask ?: setup.question())
        } catch (_: RuntimeException) {
            close()
            false
        }.also { if (!it) close() }
    }

    fun screen(body: LinearLayout, foot: View? = null) {
        display.removeAllViews()
        display.setBackgroundColor(LineFill.ground.of(activity))
        display.addView(ScrollView(activity).apply { addView(body, MATCH_PARENT, WRAP_CONTENT) },
            LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        if (foot != null) display.addView(inset(foot), wide())
    }

    fun header(colour: LineColour, title: String, caption: String? = null) = column().apply {
        setBackgroundColor(colour.of(activity))
        addView(activity.lineIconButton(text(R.string.line_read_this), Signs.drawable.line_icon_back, tint = LineWords.white) { back() })
        if (caption != null) addView(inset(activity.lineWords(caption, LineTypes.second, LineWords.white), y = 2))
        addView(inset(activity.lineWords(title, LineType(30f, 34f, 640), LineWords.white, balanced = true)))
    }

    fun begin(selected: List<ReadingTarget>, ask: ReadQuestion): Boolean {
        if (!watching() || !same() || runner != null || !pages.containsAll(selected) || selected.size !in 1..5 ||
            !source.placement.fits(ask, selected)) return false
        current = selected
        question = ask
        watch = false
        val previous = runCatching { source.previous(ask) }.getOrElse { return false }
        val today = LocalDate.now()
        val run = ReadingRun(selected, ask, previous, today, SystemClock::elapsedRealtime,
            ::same, ::watching, { page, answer ->
                GroupReadingPage(frame, page, { url -> watching() && same() && allowed(url) }, { watch }, { words ->
                    PageFact.find(words, ask.what, ask.word, today)?.let { words.substring(it.span) }
                }, answer).start()
            }, ::progress, ::finish)
        runner = run
        progress()
        if (!run.start()) {
            runner = null
            close()
            return false
        }
        main.removeCallbacks(pulse)
        if (!closed && runner != null) main.postDelayed(pulse, 125)
        return true
    }

    private fun progress() {
        val run = runner ?: return
        val index = run.found.size.coerceAtMost(current.lastIndex)
        val caption = text(R.string.line_read_reading, index + 1, current.size)
        val looking = if (run.paused) text(R.string.line_read_paused)
            else text(R.string.line_read_looking, questionName(question))
        val stop = { run.stop() }
        val change = { watch = !watch; progress() }
        if (watch && !run.paused) {
            display.removeAllViews()
            display.setBackgroundColor(0)
            display.addView(View(activity), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            display.addView(LineStrip(activity, LineStrip.State.READ, caption,
                current[index].title + " · " + looking, text(R.string.line_read_list), change, stop,
                LineStrip.progress(activity, LineStrip.State.READ, index, current.size, caption, change)), wide())
            return
        }
        val body = column()
        body.addView(header(LineFill.leaf, group.name, caption).apply {
            addView(LineStrip.progress(activity, LineStrip.State.READ, index, current.size, caption, change))
        })
        current.forEachIndexed { at, page ->
            val row = run.found.getOrNull(at)
            val state = when {
                row != null -> describe(row)
                at == index -> looking
                at == index + 1 -> text(R.string.line_read_next)
                else -> text(R.string.line_read_after)
            }
            val sign = when {
                row?.state == "changed" -> activity.lineWords(text(R.string.line_read_changed), tint = LineWords.leafWords)
                row?.state in listOf("found", "unchanged") -> activity.lineIcon(Signs.drawable.line_icon_check, 24, LineWords.leafWords)
                row == null && at == index -> View(activity).apply {
                    val size = activity.lineDp(24)
                    layoutParams = LinearLayout.LayoutParams(size, size)
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setStroke(activity.lineDp(2), LineWords.leafWords.of(activity),
                            activity.lineDp(3).toFloat(), activity.lineDp(2).toFloat())
                    }
                }
                else -> null
            }
            body.addView(LineRows.row(activity, page.title, state, face = LineRows.letter(activity, page.title), end = sign))
        }
        val foot = column().apply {
            addView(activity.lineWords(text(R.string.line_read_watching), LineTypes.second, LineWords.quiet), wide())
            addView(LineButtons.pair(activity,
                button(R.string.line_read_watch, LineButtons.Style.SECOND, change),
                LineButtons.button(activity, activity.getText(Signs.string.line_stop), LineButtons.Style.STOP, stop)), wide())
        }
        screen(body, foot)
    }

    fun questionName(ask: ReadQuestion): String = when (ask.what) {
        "word" -> text(R.string.line_read_by, ask.word.orEmpty())
        "price" -> text(R.string.line_read_price).lowercase()
        "changes" -> text(R.string.line_read_changes).lowercase()
        else -> text(R.string.line_read_date).lowercase()
    }

    private fun finish(rows: List<PageFinding>?, timedOut: Boolean) {
        val count = runner?.found?.size ?: 0
        runner = null
        // An ordinary group may time out while the Activity is hidden. Retain only its extracted facts.
        // Recheck the exact live group on return before saving or exposing even this partial reading.
        if (timedOut && rows != null && done == null && !watching()) {
            partial = rows
            return
        }
        if (rows == null || !same() || done != null && !watching()) {
            close()
            if (done == null) host.note(text(R.string.line_read_stopped,
                number(count).replaceFirstChar { it.titlecase() }, number(current.size)))
            done?.invoke(null, false)
            return
        }
        if (runCatching {
            source.record(question, rows)
            if (done != null) check(same() && watching() && host.finishReading(source, question, rows))
        }.isFailure) {
            close()
            host.note(text(R.string.line_read_record_error))
            done?.invoke(null, false)
            return
        }
        if (done != null) {
            val output = rows.map { GroupReading.Row(it.page.handle, it.output(question.changedOnly), it.state) }
            close()
            done.invoke(output, timedOut)
            return
        }
        last = if (last.isEmpty()) rows else last.map { old -> rows.firstOrNull { it.page == old.page } ?: old }
        GroupResults(this, question, last).draw(timedOut)
    }

    fun date(raw: String) = runCatching { LocalDate.parse(raw).format(DateTimeFormatter.ofPattern("d MMMM")) }.getOrDefault(raw)
    fun canRetry(page: ReadingTarget) = page.handle !in retried

    fun retry(page: ReadingTarget) {
        if (same() && watching() && retried.add(page.handle)) begin(listOf(page), question)
    }

    fun describe(row: PageFinding, what: String = question.what): String {
        val value = row.value?.let(::date)
        return when (row.state) {
            "unopened" -> text(R.string.line_read_failed)
            "sign_in" -> text(R.string.line_read_sign_in)
            "skipped" -> text(R.string.line_read_skipped)
            "missing" -> text(when (what) {
                "price" -> R.string.line_read_no_price
                "date" -> R.string.line_read_no_date
                else -> R.string.line_read_no_value
            })
            else -> when {
                what == "changes" -> text(when (row.state) {
                    "changed" -> R.string.line_read_changed
                    "unchanged" -> R.string.line_read_unchanged
                    else -> R.string.line_read_recorded
                })
                row.state == "changed" && row.last?.value != null -> text(R.string.line_read_was, value.orEmpty(), date(row.last.value))
                row.state == "unchanged" -> text(R.string.line_read_same, value.orEmpty())
                else -> value.orEmpty()
            }
        }
    }

    fun back() { runner?.stop() ?: close() }

    override fun close() {
        if (closed) return
        closed = true
        runner?.close()
        runner = null
        partial = null
        main.removeCallbacks(pulse)
        dialog?.dismiss()
        dialog = null
        source.layer.removeView(frame)
        if (host.readingWindow === this) host.readingWindow = null
    }
}
