// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.app.TimePickerDialog
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.tabs.TabDatabase

internal class GroupReadingSetup(private val w: GroupReadingWindow, private val initial: TabDatabase.Reading) {
    private var ask = ReadQuestion(initial.what, initial.word, initial.changedOnly)
    private var days = DayOfWeek.entries.filter { initial.weekdays and (1 shl it.ordinal) != 0 }.toMutableSet()
    private var minute = initial.minute
    private var chosen = if (w.pages.size > 5) emptyList() else w.pages
    private var saving = false

    fun question() = ask

    private fun time() = LocalTime.of(minute / 60, minute % 60)
        .format(DateTimeFormatter.ofPattern(if (minute % 60 == 0) "H" else "H:mm"))
    private fun dayTime() = w.text(R.string.line_read_day_time,
        days.sorted().joinToString(", ") { it.getDisplayName(TextStyle.FULL, Locale.getDefault()) }, time())

    fun draw(): Unit = with(w) {
        val body = column()
        val band = header(LineTiles.Group.stored(group.colour.name).band, group.name)
        val white = LineWords.white.of(activity)
        val gold = LineWords.gold.of(activity)
        band.addView(inset(ImageView(activity).apply {
            setImageDrawable(LineLoopsDrawable(LineLoops.everyWeek(chosen.size), resources.displayMetrics.density,
                white, gold, gold, white))
            adjustViewBounds = true
            maxHeight = activity.lineDp(46)
        }, y = 0))
        band.addView(inset(activity.lineWords(chosen.joinToString(" · ") { it.title },
            LineTypes.second, LineWords.white)))
        body.addView(band)
        val sentence = LineSentence(activity)
        sentence.setParts(listOf(
            LineSentence.Part(text(R.string.line_read_when)),
            LineSentence.Part(dayTime()) { dayChoice() },
            LineSentence.Part(text(R.string.line_read_when_start)),
            LineSentence.Part(if (chosen.isEmpty()) text(R.string.line_read_choose)
                else if (chosen.size == 1) text(R.string.line_read_one)
                else text(R.string.line_read_these, chosen.size)) { if (pages.size > 5) pick(false) else back() },
            LineSentence.Part(text(R.string.line_read_read, "")),
            LineSentence.Part(questionName(ask)) { factChoice() },
            LineSentence.Part(text(R.string.line_read_and)),
            LineSentence.Part(text(if (ask.changedOnly) R.string.line_read_only else R.string.line_read_all).lowercase()) {
                choices(R.string.line_read_tell, listOf(R.string.line_read_only, R.string.line_read_all),
                    if (ask.changedOnly) 0 else 1) { ask = ask.copy(changedOnly = it == 0); draw() }
            },
            LineSentence.Part("."),
        ))
        body.addView(inset(sentence))
        for ((label, answer) in listOf(R.string.line_read_signs to R.string.line_read_nowhere,
            R.string.line_read_takes to R.string.line_read_minute, R.string.line_read_fails to R.string.line_read_skip,
            R.string.line_read_group_later to R.string.line_read_limit)) {
            val row = pair().apply {
                minimumHeight = activity.lineDp(42)
                addView(activity.lineWords(text(label), LineTypes.second, LineWords.quiet), half())
                addView(activity.lineWords(text(answer), LineType(17f, 23f, 600)).apply { gravity = Gravity.END },
                    half().apply { weight = 1.7f })
            }
            body.addView(inset(row, y = 0))
        }
        val schedule = services.remindWeekly
        val prominent = initial.enabled || schedule == null
        val start = button(if (initial.enabled) R.string.line_read_start else R.string.line_read_try_now,
            if (prominent) LineButtons.Style.MAIN else LineButtons.Style.SECOND) {
            if (!saving) { if (chosen.isEmpty()) pick(true) else begin(chosen, ask) }
        }
        val foot = when {
            schedule == null -> start
            initial.enabled -> LineButtons.pair(activity,
                button(R.string.line_read_disable, LineButtons.Style.SECOND) { save(false) }, start)
            else -> LineButtons.pair(activity, start, button(R.string.line_read_setup) { save(true) })
        }
        screen(body, foot)
    }

    private fun sheet(label: Int, body: View, footer: View? = null) = with(w) {
        dialog?.dismiss()
        dialog = LineSheet(activity, text(label), body, footer = footer).also { it.show() }
    }

    private fun choices(label: Int, options: List<Int>, selected: Int, hints: List<Int>? = null, choose: (Int) -> Unit) = with(w) {
        val body = column()
        options.forEachIndexed { index, option ->
            val mark = if (selected == index) activity.lineIcon(Signs.drawable.line_icon_check, 24) else null
            body.addView(LineRows.row(activity, text(option), hints?.get(index)?.let { text(it) }, end = mark) {
                dialog?.dismiss()
                if (same()) choose(index)
            })
        }
        sheet(label, body)
    }

    private fun factChoice() = with(w) {
        val kinds = listOf("date", "price", "word", "changes")
        choices(R.string.line_read_what,
            listOf(R.string.line_read_date, R.string.line_read_price, R.string.line_read_word, R.string.line_read_changes),
            kinds.indexOf(ask.what), listOf(R.string.line_read_date_hint, R.string.line_read_price_hint,
                R.string.line_read_word_hint, R.string.line_read_changes_hint)) { index ->
            if (index != 2) {
                ask = ask.copy(what = kinds[index], word = null)
                draw()
            } else {
                val field = LineButtons.field(activity, text(R.string.line_read_field), ask.word.orEmpty())
                field.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                sheet(R.string.line_read_word, field, button(R.string.line_read_done) {
                    val next = ask.copy(what = "word", word = field.text.toString().trim())
                    if (next.valid() && same()) {
                        dialog?.dismiss()
                        ask = next
                        draw()
                    }
                })
            }
        }
    }

    private fun dayChoice() = with(w) {
        val body = column()
        val selected = days.toMutableSet()
        fun chips() {
            body.removeAllViews()
            for (week in DayOfWeek.entries.chunked(3)) {
                val row = pair()
                for (day in week) row.addView(LineButtons.button(activity,
                    day.getDisplayName(TextStyle.SHORT, Locale.getDefault()),
                    if (day in selected) LineButtons.Style.CHOSEN else LineButtons.Style.CHIP) {
                    if (!selected.add(day) && selected.size > 1) selected.remove(day)
                    chips()
                }.apply { isSelected = day in selected }, half())
                body.addView(row)
            }
        }
        chips()
        sheet(R.string.line_read_day, body, button(R.string.line_read_set_time) {
            dialog?.dismiss()
            dialog = TimePickerDialog(activity, { _, h, m ->
                if (same()) {
                    days = selected
                    minute = h * 60 + m
                    draw()
                }
            }, minute / 60, minute % 60, android.text.format.DateFormat.is24HourFormat(activity)).also { it.show() }
        })
    }

    fun pick(start: Boolean): Unit = with(w) {
        val body = column()
        val selected = chosen.toMutableSet()
        for (page in pages) {
            val mark = activity.lineIcon(Signs.drawable.line_icon_check, 24)
            mark.visibility = if (page in selected) View.VISIBLE else View.INVISIBLE
            val row = LineRows.row(activity, page.title, webAddress(page.address)?.host, end = mark) {
                if (!selected.remove(page) && selected.size < 5) selected.add(page)
                mark.visibility = if (page in selected) View.VISIBLE else View.INVISIBLE
                (mark.parent as? View)?.isSelected = page in selected
            }
            row.isSelected = page in selected
            body.addView(row)
        }
        sheet(R.string.line_read_which, body, button(if (start) R.string.line_read_start else R.string.line_read_done) {
            if (same() && selected.size in 1..5) {
                chosen = pages.filter { it in selected }
                dialog?.dismiss()
                draw()
                if (start) source.layer.post { if (same() && watching()) begin(chosen, ask) }
            }
        })
    }

    private fun save(enable: Boolean): Unit = with(w) {
        val schedule = services.remindWeekly ?: return
        if (saving || !watching() || !same()) return
        if (chosen.isEmpty()) { pick(false); return }
        saving = true
        val mask = days.fold(0) { bits, day -> bits or (1 shl day.ordinal) }
        val next = TabDatabase.Reading(group.id, ask.what, ask.word, ask.changedOnly, mask, minute, enable)
        val request = WeeklyReminder(group.id, group.name, chosen.size, days.toSet(), minute, enable)
        schedule(request) { ok ->
            saving = false
            if (same()) {
                if (!ok) host.note(text(R.string.line_read_reminder_error))
                else {
                    val dao = source.db.snapshot()
                    if (runCatching { dao.configure(next) }.isFailure) {
                        schedule(WeeklyReminder(group.id, group.name, chosen.size, days, minute, !enable)) {}
                        host.note(text(R.string.line_read_record_error))
                    } else {
                        close()
                        val caption = if (enable) text(R.string.line_read_reminds, dayTime()) else text(R.string.line_read_removed)
                        host.note(caption, text(R.string.library_undo)) {
                            if (host.services === services && source.visible() &&
                                host.groupSource(group.id, false)?.pages == pages && dao.reading(group.id)?.enabled == enable) {
                                val oldDays = DayOfWeek.entries.filter { initial.weekdays and (1 shl it.ordinal) != 0 }.toSet()
                                schedule(WeeklyReminder(group.id, group.name, chosen.size, oldDays, initial.minute, initial.enabled)) { undone ->
                                    if (undone && host.services === services && host.groupSource(group.id, false)?.pages == pages)
                                        dao.configure(initial)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
