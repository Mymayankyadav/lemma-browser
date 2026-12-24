// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.lemma.browser.approvals.look.*

/** Order is stable within each section, including on the one allowed retry of an unread page. */
internal class GroupResults(
    private val w: GroupReadingWindow, private val ask: ReadQuestion, private val rows: List<PageFinding>,
) {
    private val changed = rows.filter { it.state == "changed" }
    private val others = rows - changed.toSet()

    private fun title(): String = with(w) {
        if (changed.size > 1) return text(if (ask.what == "date") R.string.line_read_moved else R.string.line_read_multiple,
            number(changed.size).replaceFirstChar { it.titlecase() }, number(rows.size))
        val one = changed.singleOrNull()
        if (one != null) return when (ask.what) {
            "date" -> text(R.string.line_read_changed_date, one.page.title)
            "price" -> text(R.string.line_read_changed_price, one.page.title)
            "word" -> text(R.string.line_read_changed_word, one.page.title, ask.word.orEmpty())
            else -> text(R.string.line_read_changed_words, one.page.title)
        }
        if (rows.any { it.last != null }) return text(R.string.line_read_same_all)
        if (rows.size == 1) return text(when (ask.what) {
            "date" -> R.string.line_read_first_single
            "price" -> R.string.line_read_single_price
            else -> R.string.line_read_single_page
        })
        text(when (ask.what) {
            "date" -> R.string.line_read_first_date
            "price" -> R.string.line_read_first_price
            else -> R.string.line_read_first
        }, number(rows.size))
    }

    private fun open(row: PageFinding): Unit = with(w) {
        if (!same() || !watching()) return
        close()
        host.selectReadingPage(group.id, row.page)
    }

    fun draw(timedOut: Boolean) = with(w) {
        val body = column()
        val band = header(if (changed.isEmpty()) LineFill.leaf else LineFill.hibiscus, title(), group.name)
        if (timedOut || rows.none { it.last != null }) band.addView(inset(activity.lineWords(
            text(if (timedOut) R.string.line_read_timeout else R.string.line_read_group_saved),
            LineTypes.second, LineWords.white)))
        body.addView(band)
        for (row in changed) {
            val before = row.last?.value
            val after = row.value
            val value = if (ask.what != "changes" && before != null && after != null)
                text(R.string.line_read_was_now, date(before), date(after)) else describe(row)
            body.addView(inset(activity.lineWords(row.page.title, LineTypes.second, LineWords.quiet), y = 4))
            body.addView(inset(activity.lineWords(value, LineType(27f, 33f, 630), LineWords.leafWords), y = 4))
            val actions = pair()
            actions.addView(button(R.string.line_read_open) { open(row) }, half())
            val calendar = services.moveInCalendar
            if (ask.what == "date" && calendar != null && before != null && after != null) {
                actions.addView(button(R.string.line_read_move, LineButtons.Style.SECOND) {
                    if (same() && watching()) calendar(row.page.title, LocalDate.parse(before), LocalDate.parse(after))
                }, half())
            }
            body.addView(inset(actions))
        }
        if (changed.isNotEmpty() && others.isNotEmpty()) body.addView(inset(activity.lineWords(
            text(R.string.line_read_others, number(others.size)), LineTypes.sheet)))
        for (row in others) {
            val mayRetry = row.state == "unopened" && canRetry(row.page)
            val detail = if (row.state == "unopened" && !mayRetry) text(R.string.line_read_unopened) else describe(row)
            body.addView(LineRows.row(activity, row.page.title, detail, face = LineRows.letter(activity, row.page.title)) {
                if (mayRetry) retry(row.page) else open(row)
            })
        }
        val records = source.db.snapshot().readings(group.id).groupBy { it.readAt }
        if (records.isNotEmpty()) {
            val caption = if (records.size == 1) text(R.string.line_read_history_one)
                else text(R.string.line_read_history, number(records.size))
            body.addView(LineRows.row(activity, caption) {
                if (!same() || !watching()) return@row
                val history = column()
                val format = DateTimeFormatter.ofPattern("EEEE, d MMMM").withZone(ZoneId.systemDefault())
                for ((time, items) in records) {
                    history.addView(inset(activity.lineWords(format.format(Instant.ofEpochMilli(time)), LineTypes.sheet)))
                    for (item in items) {
                        val detail = when {
                            item.state == "unopened" -> text(R.string.line_read_unopened)
                            item.what == "changes" && item.state == "found" -> text(R.string.line_read_recorded)
                            else -> describe(PageFinding(ReadingTarget("", item.address, item.name, true),
                                item.state, item.value), item.what)
                        }
                        history.addView(LineRows.row(activity, item.name, detail))
                    }
                }
                dialog = LineSheet(activity, caption, history).also { it.show() }
            })
        }
        screen(body, button(R.string.line_read_done) { close() })
    }
}
