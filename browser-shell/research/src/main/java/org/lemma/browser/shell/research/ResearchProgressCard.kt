// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.research

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Toast
import org.lemma.browser.shell.R

/** A native card for either the browser or the Companion. The favicon resolver reads a local cache. */
class ResearchProgressCard(
    context: Context,
    private val controller: ResearchRunController,
    private val host: ResearchReportHost,
    private val favicon: (String) -> Drawable? = { null },
) : LinearLayout(context) {
    private val style = ResearchUiStyle(context)
    private val main = Handler(Looper.getMainLooper())
    private val refresh = Runnable { if (isAttachedToWindow) render(controller.progress()) }
    private var observation: AutoCloseable? = null
    private var shown: ResearchProgress? = null
    private var sourcesShown = emptyList<ResearchSource>()

    private val phase = style.line(18f, bold = true).apply {
        id = R.id.research_progress_phase
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val state = style.line(14f, style.ai, bold = true).apply {
        id = R.id.research_progress_state
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val budget = style.line(13f, style.muted)
    private val pages = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
        progressTintList = ColorStateList.valueOf(style.ai)
        progressBackgroundTintList = ColorStateList.valueOf(style.field)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }
    private val sourceRows = style.column()
    private val sourceList = object : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val limit = style.dp((resources.configuration.screenHeightDp / 4).coerceIn(72, 200))
            val size = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) limit
            else MeasureSpec.getSize(heightMeasureSpec).coerceAtMost(limit)
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(size, MeasureSpec.AT_MOST))
        }
    }.apply {
        id = R.id.research_progress_sources
        isNestedScrollingEnabled = true
        addView(sourceRows, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    private val sourceInput = style.editor(R.string.research_source_hint).apply {
        id = R.id.research_source_editor
        setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) {
                addEnteredSource()
                true
            } else false
        }
    }
    private val sourceForm = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        visibility = GONE
        addView(sourceInput, LayoutParams(0, WRAP_CONTENT, 1f))
        addView(style.button(R.string.research_add, click = ::addEnteredSource).apply {
            contentDescription = context.getString(R.string.research_add_source)
        }, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = style.dp(8) })
    }
    private val feedback = style.line(14f, style.warning).apply {
        visibility = GONE
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val add = style.button(R.string.research_add_source, click = ::toggleSourceForm).apply {
        id = R.id.research_add_source_button
    }
    private val skip = style.button(R.string.research_skip_site) { controller.skipSite() }.apply {
        id = R.id.research_skip_site_button
    }
    private val pause = style.button(R.string.research_pause) { controller.pause() }.apply { id = R.id.research_pause_button }
    private val resume = style.button(R.string.research_resume, click = ::resumeRun).apply { id = R.id.research_resume_button }
    // The Watch surface can pause after ACTION_DOWN. Keep the two actions distinct so a
    // touch which started on Pause can never turn into Resume when the state redraws.
    private val pauseActions = FrameLayout(context).apply {
        addView(pause, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(resume, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    private val stop = style.button(R.string.research_stop, ResearchUiStyle.Action.STOP) { controller.stop() }.apply {
        id = R.id.research_stop_button
    }
    private val actions = style.column().apply {
        addView(style.pair(add, skip))
        addView(style.pair(pauseActions, stop), style.stacked(8))
    }
    private val report = style.button(R.string.research_report_ready, ResearchUiStyle.Action.PRIMARY) {
        shown?.readerRef?.let(host::openResearchReport)
    }.apply { id = R.id.research_report_button }
    private val reportSources = style.button(R.string.research_open_sources) {
        shown?.let { progress ->
            if (!host.openResearchSources(progress.request.question, progress.citedUrls)) {
                Toast.makeText(context, R.string.research_open_sources_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }.apply { id = R.id.research_open_sources_button }

    init {
        id = R.id.research_progress_card
        visibility = GONE
        orientation = VERTICAL
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        background = style.rounded(style.surface, 16, style.border)
        setPaddingRelative(style.dp(12), style.dp(12), style.dp(12), style.dp(12))
        addView(phase)
        addView(state, style.stacked(2))
        addView(budget, style.stacked(4))
        addView(pages, LayoutParams(MATCH_PARENT, style.dp(8)).apply { topMargin = style.dp(6) })
        addView(sourceList, style.stacked(8))
        addView(actions, style.stacked(8))
        addView(sourceForm, style.stacked(8))
        addView(feedback, style.stacked(8))
        addView(report, style.stacked(8))
        addView(reportSources, style.stacked(8))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        observation = controller.observe {
            main.removeCallbacks(refresh)
            main.post(refresh)
        }
        render(controller.progress())
    }

    override fun onDetachedFromWindow() {
        observation?.close()
        observation = null
        main.removeCallbacks(refresh)
        super.onDetachedFromWindow()
    }

    private fun render(progress: ResearchProgress?) {
        visibility = if (progress == null) GONE else VISIBLE
        if (progress == null) return
        val active = when (progress.state) {
            ResearchState.PLANNED, ResearchState.RUNNING, ResearchState.PAUSED -> true
            ResearchState.STOPPED, ResearchState.DONE, ResearchState.FAILED -> false
        }
        val paused = progress.state == ResearchState.PAUSED
        if (!active || shown?.runId != progress.runId) {
            sourceForm.visibility = GONE
            sourceInput.text.clear()
            sourceInput.error = null
        }
        if (!active || shown?.runId != progress.runId || shown?.state != progress.state) feedback.visibility = GONE
        shown = progress
        val limit = progress.request.depth.pages
        val phaseText = when (progress.phase) {
            ResearchPhase.PLANNING -> context.getString(R.string.research_planning)
            ResearchPhase.READING -> context.getString(R.string.research_reading, progress.pagesRead, limit)
            ResearchPhase.CHECKING -> context.getString(R.string.research_checking)
            ResearchPhase.WRITING -> context.getString(R.string.research_writing)
        }
        if (phase.text != phaseText) phase.text = phaseText
        val stateLabel = when (progress.state) {
            ResearchState.PAUSED -> R.string.research_paused
            ResearchState.STOPPED -> R.string.research_stopped
            ResearchState.DONE -> R.string.research_done
            ResearchState.FAILED -> R.string.research_failed
            ResearchState.PLANNED, ResearchState.RUNNING -> null
        }
        state.visibility = if (stateLabel == null) GONE else VISIBLE
        stateLabel?.let {
            val stateText = context.getString(it)
            if (state.text != stateText) state.text = stateText
        }
        budget.text = context.getString(R.string.research_time_budget, elapsed(progress.elapsedMillis), progress.request.depth.minutes)
        pages.max = limit
        pages.progress = progress.pagesRead
        pages.contentDescription = context.getString(R.string.research_page_budget, progress.pagesRead, limit)
        renderSources(progress.sources)
        actions.visibility = if (active) VISIBLE else GONE
        skip.isEnabled = progress.currentSourceUrl != null || progress.lastSourceUrl != null
        pause.visibility = if (paused) GONE else VISIBLE
        resume.visibility = if (paused) VISIBLE else GONE
        val reportReady = progress.state == ResearchState.DONE && progress.readerRef != null
        report.visibility = if (reportReady) VISIBLE else GONE
        reportSources.visibility = if (reportReady && progress.citedUrls.isNotEmpty()) VISIBLE else GONE
    }

    private fun renderSources(sources: List<ResearchSource>) {
        sourceList.visibility = if (sources.isEmpty()) GONE else VISIBLE
        if (sourcesShown == sources) return
        sourcesShown = sources
        sourceRows.removeAllViews()
        for (source in sources) sourceRows.addView(sourceRow(source), style.stacked(4))
    }

    private fun sourceRow(source: ResearchSource): View {
        val title = source.title.ifBlank { source.url }
        val quarantined = source.status == ResearchSourceStatus.QUARANTINED
        val description = when (source.status) {
            ResearchSourceStatus.READ -> source.usedFor?.let { context.getString(R.string.research_used_for, it) }
            ResearchSourceStatus.SKIPPED -> context.getString(R.string.research_source_skipped)
            ResearchSourceStatus.QUARANTINED -> context.getString(R.string.research_source_quarantined)
        }
        return LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(style.dp(8), style.dp(6), style.dp(8), style.dp(6))
            if (quarantined) background = style.rounded(style.warningSoft, 12)
            addView(sourceIcon(source, title), LayoutParams(style.dp(28), style.dp(28)))
            addView(style.column().apply {
                addView(style.line(15f, bold = true).apply { text = title })
                if (description != null) addView(style.line(13f, if (quarantined) style.warning else style.muted).apply {
                    text = description
                })
            }, LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = style.dp(10) })
        }
    }

    private fun sourceIcon(source: ResearchSource, title: String): View {
        val drawable = favicon(source.favicon ?: source.url)
        val icon = if (drawable != null) ImageView(context).apply {
            setImageDrawable(drawable.constantState?.newDrawable(resources, context.theme) ?: drawable)
            scaleType = ImageView.ScaleType.FIT_CENTER
        } else style.line(13f, style.ai, bold = true).apply {
            gravity = Gravity.CENTER
            background = style.rounded(style.aiSoft, 8)
            text = String(Character.toChars(title.codePointAt(0))).uppercase()
        }
        icon.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        return icon
    }

    private fun elapsed(millis: Long): String {
        val seconds = millis / 1_000
        return if (seconds < 60) context.getString(R.string.research_time_seconds, seconds)
        else context.getString(R.string.research_time_minutes, seconds / 60, seconds % 60)
    }

    private fun toggleSourceForm() {
        sourceForm.visibility = if (sourceForm.visibility == VISIBLE) GONE else VISIBLE
        if (sourceForm.visibility == VISIBLE) sourceInput.requestFocus()
    }

    private fun addEnteredSource() {
        val url = sourceInput.text.toString().trim()
        if (!controller.canAddSource(url)) {
            sourceInput.error = context.getString(R.string.research_source_unavailable)
            return
        }
        controller.addSource(url)
        context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(sourceInput.windowToken, 0)
        sourceInput.text.clear()
        sourceInput.error = null
        sourceForm.visibility = GONE
        add.requestFocus()
    }

    private fun resumeRun() {
        if (!controller.resume()) {
            feedback.setText(R.string.research_resume_unavailable)
            feedback.visibility = VISIBLE
        }
    }
}
