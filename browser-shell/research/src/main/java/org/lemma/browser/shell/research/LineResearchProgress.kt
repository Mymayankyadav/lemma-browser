// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.research

import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.R

internal class LineResearchProgress(
    private val panel: LineResearchPanel,
    private val search: LineResearchRun,
    content: LinearLayout,
) {
    private val started = SystemClock.elapsedRealtime()
    private var shownMinute = 0L
    private val header = panel.column()
    private val rows = panel.column().apply { id = R.id.research_progress_sources }
    private val footer = panel.column()
    private val loops = ImageView(panel.activity)
    private val status = panel.activity.lineWords("", LineTypes.read, LineWords.white)
    private val more = panel.activity.lineIconButton(panel.text(R.string.line_research_actions),
        Signs.drawable.line_icon_more, tint = LineWords.white) { actions() }

    init {
        with(panel) {
            content.id = R.id.research_progress_card
            header.setPadding(dp(20), dp(8), dp(20), dp(18))
            header.setBackgroundColor(LineFill.neel.of(activity))
            header.addView(row().apply {
                addView(activity.lineIconButton(text(R.string.line_research_back),
                    Signs.drawable.line_icon_down, tint = LineWords.white, onTap = ::back))
                addView(View(activity), weight())
                addView(more)
            }, full())
            header.addView(activity.lineWords(search.request.question,
                LineType(24f, 35f, 500, serif = true), LineWords.white), full())
            header.addView(loops, full(10).apply { height = dp(52) })
            status.id = R.id.research_progress_state
            status.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            header.addView(status, full(5))

            content.addView(scroll(column().apply {
                addView(header, full())
                addView(column().apply {
                    setPadding(dp(20), dp(12), dp(20), dp(12))
                    addView(activity.lineWords(text(R.string.line_research_so_far), LineTypes.section), full())
                    addView(rows, full())
                }, full())
            }))
            footer.setPadding(dp(20), dp(8), dp(20), dp(16))
            content.addView(footer, full())
        }
    }

    fun updateMinutes() {
        if (search.reading && (SystemClock.elapsedRealtime() - started) / 60_000 != shownMinute) refresh()
    }

    fun refresh() = with(panel) {
        if (search.finished) dismiss()
        more.visibility = if (search.finished) View.GONE else View.VISIBLE
        val total = search.request.depth.pages
        val count = search.pagesUsed.coerceIn(0, total)
        val elapsed = (SystemClock.elapsedRealtime() - started) / 60_000
        shownMinute = elapsed
        val left = (search.request.depth.minutes - elapsed).coerceAtLeast(0)
        val caption = when (search.state) {
            ResearchState.PLANNED -> text(R.string.line_research_wait, appName.orEmpty())
            ResearchState.PAUSED -> text(R.string.research_paused)
            ResearchState.STOPPED -> text(R.string.research_stopped)
            ResearchState.FAILED -> text(R.string.research_failed)
            ResearchState.DONE -> text(R.string.research_done)
            ResearchState.RUNNING -> when (search.phase) {
                ResearchPhase.PLANNING -> text(R.string.research_planning)
                ResearchPhase.READING -> text(R.string.line_research_reading, (count + 1).coerceAtMost(total), total, left)
                ResearchPhase.CHECKING -> text(R.string.research_checking)
                ResearchPhase.WRITING -> text(R.string.research_writing)
            }
        }
        status.text = caption
        val done = if (search.state == ResearchState.DONE) 8 else 8 * count / total
        val pattern = LineLoops.search(done).copy(now = !search.finished && search.state != ResearchState.PAUSED)
        loops.setImageDrawable(LineLoopsDrawable(pattern, activity.resources.displayMetrics.density,
            LineWords.white.of(activity), LineFill.marigold.of(activity),
            LineFill.marigold.of(activity), LineWords.lightQuiet.of(activity)))
        rows.removeAllViews()
        if (!search.finished && search.request.visibility == ResearchVisibility.BACKGROUND) {
            rows.addView(activity.lineWords(text(R.string.line_research_without_preview),
                LineTypes.second, LineWords.quiet), full(10))
        } else for (page in search.shown) {
            rows.addView(rule())
            rows.addView(source(page), full())
        }

        footer.removeAllViews()
        val command = when {
            search.finished -> button(R.string.line_research_done, action = ::back)
            search.state == ResearchState.PAUSED -> button(R.string.line_research_resume, action = search::resume)
                .apply { id = R.id.research_resume_button }
            else -> button(R.string.research_pause, LineButtons.Style.SECOND, search::pause)
                .apply { id = R.id.research_pause_button }
        }
        fun notice(id: Int, vararg args: Any) {
            footer.addView(activity.lineWords(text(id, *args), LineTypes.second).apply {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }, full().apply { bottomMargin = dp(8) })
        }
        fun stop() = button(R.string.research_stop, LineButtons.Style.SECOND, search::stop).apply {
            id = R.id.research_stop_button
        }
        when {
            search.finished -> footer.addView(command, full())
            !search.connected -> {
                notice(R.string.line_research_unjoined)
                val choose = chooser()
                footer.addView(if (choose == null) stop() else LineButtons.pair(activity, choose, stop()), full())
            }
            !search.reading || search.reportWait == null -> footer.addView(command, full())
            search.awaitingReport -> {
                val message = if (search.report == LineResearchRun.Report.ASKED) R.string.line_research_asked
                    else R.string.line_research_wait
                notice(message, appName.orEmpty())
                footer.addView(LineButtons.pair(activity, command, stop()), full())
            }
            else -> {
                val late = search.report == LineResearchRun.Report.LATE
                if (late) notice(R.string.line_research_late)
                val ask = button(if (late) R.string.line_research_again else R.string.line_research_report) {
                    search.requestReport(::afterReportWait)
                }.apply { id = R.id.research_report_button }
                val other = if (late) stop() else command
                val pair = if (activity.lineLarge || activity.resources.configuration.screenWidthDp < 360) {
                    column().apply { addView(ask, full()); addView(other, full(8)) }
                } else row().apply {
                    addView(ask, weight())
                    addView(other, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(10) })
                }
                footer.addView(pair, full())
            }
        }
    }

    private fun source(page: LineResearchPage) = with(panel) {
        val blocked = page.status == ResearchSourceStatus.QUARANTINED
        val read = page.status == ResearchSourceStatus.READ
        val finding = page.finding.takeUnless { blocked }
        val title = tidyLabel(page.title, 1_000) ?: sourceOrigin(page.address)
        val line = tidyLabel(finding?.line, 240)
        val confidence = when (finding?.confidence) {
            ResearchConfidence.AGREE -> R.string.line_research_agree
            ResearchConfidence.OWN_PAGE -> R.string.line_research_own_page
            ResearchConfidence.DIFFERS -> R.string.line_research_differs
            ResearchConfidence.DID_NOT_OPEN -> R.string.line_research_closed
            null -> if (read) R.string.research_done else R.string.line_research_closed
        }
        val first = when {
            blocked -> text(R.string.line_research_blocked)
            line != null -> line
            !read -> text(R.string.line_research_closed)
            else -> title
        }
        val second = if ((line == null && read) || blocked) sourceOrigin(page.address) else title
        row().apply {
            minimumHeight = dp(64)
            setPadding(0, dp(8), 0, dp(8))
            gravity = Gravity.CENTER_VERTICAL
            val icon = when {
                !read -> Signs.drawable.line_icon_warn
                finding?.confidence == ResearchConfidence.DIFFERS -> Signs.drawable.line_icon_info
                else -> Signs.drawable.line_icon_check
            }
            addView(activity.lineIcon(icon, 24, if (read) LineWords.leafWords else LineWords.alarmWords).apply {
                if (finding != null) contentDescription = text(confidence)
            }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(24) })
            addView(column().apply {
                addView(activity.lineWords(first, LineTypes.button), full())
                addView(activity.lineWords(second, LineTypes.second, LineWords.quiet), full(2))
            }, weight())
            if (read && ResearchSitePolicy.DEFAULT.sourceUrl(page.address) != null) {
                setOnClickListener { search.open(page) }
            }
        }
    }

    fun actions(leaving: Boolean = false) = with(panel) {
        if (search.finished) return@with
        sheet(R.string.line_research_actions) {
            if (leaving) {
                addView(activity.lineWords(text(R.string.line_research_leaving), LineTypes.second), full(10))
                addView(button(R.string.line_research_back, action = ::dismiss), full(10))
            } else {
                if (search.state == ResearchState.RUNNING) {
                    val field = LineButtons.field(activity, text(R.string.research_source_hint)).apply {
                        id = R.id.research_source_editor
                    }
                    addView(field, full(12))
                    addView(button(R.string.line_research_add, LineButtons.Style.SECOND) {
                        if (search.add(field.text.toString())) dismiss()
                        else field.error = text(R.string.research_source_unavailable)
                    }.apply { id = R.id.research_add_source_button }, full(10))
                }
                val last = search.shown.lastOrNull { it.status != ResearchSourceStatus.QUARANTINED }
                val address = last?.let { ResearchSitePolicy.DEFAULT.sourceUrl(it.address) }
                if (last != null && address != null) {
                    val name = text(R.string.line_research_skip, sourceOrigin(address))
                    addView(LineButtons.button(activity, name, LineButtons.Style.SECOND) {
                        search.skip(last)
                        dismiss()
                    }.apply { id = R.id.research_skip_site_button }, full(10))
                }
            }
            addView(button(R.string.research_stop, LineButtons.Style.STOP) {
                search.stop()
                dismiss()
            }.apply { id = R.id.research_stop_button }, full(10))
        }
    }
}
