// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.research

import android.text.InputFilter
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.R
import org.lemma.browser.shell.research.ResearchSetupDraft.AddSite
import org.lemma.browser.shell.research.ResearchSetupDraft.SiteList

/** Owner-authored question only. Opening this from More never adds the current URL, title or text. */
internal class LineResearchSetup(private val panel: LineResearchPanel) {
    private val draft = ResearchSetupDraft(ResearchSetupSeed(), ResearchSitePolicy.DEFAULT)
    private var depth = ResearchDepth.STANDARD
    private var showPages = true

    fun show(content: LinearLayout) = with(panel) {
        val question = LineButtons.field(activity, text(R.string.research_question_hint)).apply {
            id = R.id.research_question
            background = null
            minLines = 2
            maxLines = 5
            setPadding(0, dp(12), 0, dp(12))
            gravity = Gravity.TOP or Gravity.START
            lineAppearance(LineType(24f, 35f, 600, serif = true))
            filters = arrayOf(InputFilter.LengthFilter(ResearchSetupDraft.QUESTION_LIMIT))
        }
        val form = column().apply {
            setPadding(dp(20), dp(8), dp(20), dp(12))
            addView(heading(R.string.line_research_title, ::back), full())
            addView(question, full())
            addView(activity.lineWords(text(R.string.line_research_depth), LineTypes.button), full(10))
            addView(depths(), full(10))
            addView(siteRow(SiteList.PREFER), full(16))
            addView(rule())
            addView(siteRow(SiteList.AVOID), full())
            addView(rule())
            addView(option(R.string.line_research_read_as,
                activity.lineWords(text(R.string.line_research_public), LineTypes.second, LineWords.quiet)).apply {
                setOnClickListener {
                    sheet(R.string.line_research_read_as) {
                        addView(activity.lineWords(text(R.string.line_research_public)), full(8))
                        addView(activity.lineWords(text(R.string.line_research_public_explanation), LineTypes.read), full(8))
                        addView(button(R.string.line_research_done, action = ::dismiss), full(16))
                    }
                }
            }, full())
            addView(rule())
            val toggle = LineButtons.toggle(activity, text(R.string.line_research_show), showPages) {
                showPages = it
            }.apply { id = R.id.research_visible_option }
            addView(option(R.string.line_research_show, toggle).apply {
                setOnClickListener { toggle.performClick() }
            }, full())
            addView(rule())
            val who = appName?.let { text(R.string.line_research_connected, it) } ?: text(R.string.line_research_connect)
            addView(option(R.string.line_research_who, activity.lineWords(who, LineTypes.second, LineWords.quiet)), full())
        }
        content.addView(scroll(form))
        val app = appName
        if (app == null) {
            chooser()?.let { content.addView(it, full(8).apply {
                marginStart = dp(20)
                marginEnd = dp(20)
                bottomMargin = dp(16)
            }) }
            return@with
        }
        val bar = LineBar(activity)
        val more = text(R.string.line_research_more, app)
        val assistant = Assistant.entries.firstOrNull { it.name.equals(app, ignoreCase = true) } ?: Assistant.OTHER
        fun submit(extra: String) {
            if (extra.codePointCount(0, extra.length) > ResearchSetupDraft.SUB_QUESTION_LIMIT) {
                bar.editor.error = text(R.string.line_research_more_limit)
                return
            }
            val visibility = if (showPages) ResearchVisibility.VISIBLE else ResearchVisibility.BACKGROUND
            val request = draft.request(question.text.toString(), listOf(extra), depth, visibility, ResearchStart.LIVE)
            val prepared = request?.let { runCatching { ResearchSitePolicy.DEFAULT.prepare(it) }.getOrNull() }
            if (prepared == null || !start(prepared)) {
                question.error = text(R.string.research_question_required)
                question.requestFocus()
            }
        }
        bar.bind(LineBar.Model(mode = LineBar.Mode.BUBBLE, assistant = assistant, hint = more, submit = ::submit))
        bar.submission(text(R.string.line_research_start), true)
        content.addView(button(R.string.line_research_start) { submit(bar.editor.text.toString()) }.apply {
            id = R.id.research_start_button
        }, full().apply { marginStart = dp(20); marginEnd = dp(20) })
        content.addView(bar, full(8).apply { marginStart = dp(14); marginEnd = dp(14); bottomMargin = dp(12) })
    }

    private fun depths() = with(panel) {
        val stack = activity.lineLarge || activity.resources.configuration.screenWidthDp < 350
        val choices = if (stack) column() else row()
        choices.isBaselineAligned = false
        val labels = listOf(R.string.research_quick, R.string.line_research_normal, R.string.research_deep)
        val ids = listOf(R.id.research_depth_quick, R.id.research_depth_standard, R.id.research_depth_deep)
        fun select(value: ResearchDepth) {
            depth = value
            ResearchDepth.entries.forEachIndexed { index, kind ->
                val item = choices.getChildAt(index)
                item.isSelected = value == kind
                item.background = if (item.isSelected) activity.lineShape(LineFill.tint, 22, LineEdge.outline)
                    else activity.lineShape(null, 22, LineEdge.fieldEdge)
            }
        }
        for ((index, kind) in ResearchDepth.entries.withIndex()) {
            val title = text(labels[index])
            val budget = text(R.string.line_research_budget, kind.pages, kind.minutes)
            val item = column().apply {
                id = ids[index]
                minimumHeight = dp(if (stack) 58 else 110)
                setPadding(dp(12), dp(12), dp(12), dp(12))
                lineBox(title)
                addView(activity.lineWords(title, LineTypes.button), full())
                addView(activity.lineWords(budget, LineTypes.second), full(4))
                setOnClickListener { select(kind) }
            }
            choices.addView(item, (if (stack) full() else weight()).apply {
                if (index > 0) { if (stack) topMargin = dp(8) else marginStart = dp(8) }
            })
        }
        select(depth)
        choices
    }

    private fun option(label: Int, detail: View) = with(panel) {
        val stack = activity.lineLarge
        (if (stack) column() else row()).apply {
            minimumHeight = dp(57)
            setPadding(0, dp(6), 0, dp(6))
            val words = activity.lineWords(text(label), LineTypes.button)
            val summary = detail as? android.widget.TextView
            if (summary != null && !stack) {
                summary.gravity = Gravity.END
                summary.setPaddingRelative(dp(8), 0, 0, 0)
                words.maxWidth = dp(145)
                addView(words)
                addView(summary, weight())
            } else {
                addView(words, if (stack) full() else weight())
                addView(detail)
            }
        }
    }

    private fun siteRow(list: SiteList) = with(panel) {
        val title = if (list == SiteList.PREFER) R.string.research_prefer else R.string.research_avoid
        val summary = activity.lineWords(text(R.string.line_research_sites), LineTypes.second, LineWords.quiet)
        option(title, summary).apply {
            setOnClickListener {
                sheet(title) {
                    val sites = column()
                    val field = LineButtons.field(activity, text(R.string.research_site_hint)).apply {
                        id = if (list == SiteList.PREFER) R.id.research_prefer_editor else R.id.research_avoid_editor
                    }
                    fun refresh() {
                        sites.removeAllViews()
                        val entries = draft.entries(list)
                        summary.text = entries.joinToString().ifEmpty { text(R.string.line_research_sites) }
                        for (origin in entries) sites.addView(row().apply {
                            addView(activity.lineWords(origin, LineTypes.second), weight())
                            addView(activity.lineIconButton(text(R.string.research_remove_site, origin),
                                Signs.drawable.line_icon_close) {
                                draft.remove(list, origin)
                                refresh()
                            })
                        }, full())
                    }
                    refresh()
                    addView(sites, full())
                    addView(field, full(8))
                    addView(button(R.string.research_add, LineButtons.Style.SECOND) {
                        field.error = when (draft.add(list, field.text.toString())) {
                            AddSite.ADDED -> { field.text.clear(); refresh(); null }
                            AddSite.CONFLICT -> text(R.string.research_site_conflict)
                            AddSite.DUPLICATE -> text(R.string.research_site_duplicate)
                            AddSite.UNAVAILABLE -> text(R.string.research_site_unavailable)
                            AddSite.FULL -> text(R.string.research_site_limit, ResearchSetupDraft.SITE_LIMIT)
                        }
                    }, full(8))
                    addView(button(R.string.line_research_done, action = ::dismiss), full(10))
                }
            }
        }
    }
}
