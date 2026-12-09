// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.research

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.research.ResearchSetupDraft.AddSite
import org.lemma.browser.shell.research.ResearchSetupDraft.SiteList

/** Installed by the host's Claude transport. Suggestions are requested only by an owner tap. */
fun interface ResearchQuestionSuggester {
    fun suggest(question: String, transport: ResearchStart, onResult: (List<String>?) -> Unit)
}

class ResearchSetupSheet(
    private val activity: Activity,
    private val sites: ResearchSitePolicy = ResearchSitePolicy.DEFAULT,
    private val suggest: ResearchQuestionSuggester? = null,
    private val liveAvailable: () -> Boolean = { false },
    private val afterStarted: () -> Unit = {},
    private val start: (ResearchRequest) -> Boolean,
) {
    private val style = ResearchUiStyle(activity)
    private var showing: Dialog? = null

    fun show(seed: ResearchSetupSeed = ResearchSetupSeed()) {
        if (activity.isFinishing || activity.isDestroyed) return
        dismiss()
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val form = Form(dialog, ResearchSetupDraft(seed, sites))
        dialog.setContentView(FrameLayout(activity).apply {
            addView(form.content, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply {
                topMargin = style.dp(24)
            })
        })
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.38f)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        }
        dialog.setOnDismissListener { if (showing === dialog) showing = null }
        showing = dialog
        dialog.show()
        val width = if (activity.resources.configuration.screenWidthDp > 560) style.dp(560) else MATCH_PARENT
        dialog.window?.setLayout(width, MATCH_PARENT)
        form.content.requestFocus()
    }

    fun dismiss() {
        showing?.dismiss()
    }

    private inner class Form(private val dialog: Dialog, private val draft: ResearchSetupDraft) {
        private var depth = ResearchDepth.STANDARD
        private var researchVisibility = ResearchVisibility.VISIBLE
        private var transport = ResearchStart.HAND_OFF
        private val subQuestions = mutableListOf<EditText>()
        private var nextSuggestion = 0L
        private var activeSuggestion: Long? = null
        private val question = style.editor(
            R.string.research_question_hint, multiline = true, limit = ResearchSetupDraft.QUESTION_LIMIT,
        ).apply {
            id = R.id.research_question
            minLines = 2
            maxLines = 6
            setText(draft.question)
        }
        private val suggestionHeading = style.heading(R.string.research_suggestions_label).apply {
            visibility = View.GONE
            setTextColor(style.ai)
        }
        private val suggestionRows = style.column()
        private val suggestionButton = style.button(R.string.research_suggest_questions, click = ::requestSuggestions).apply {
            id = R.id.research_suggest
        }
        private val suggestionStatus = style.line(14f, style.muted).apply {
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        private val budget = style.line(14f, style.muted)
        private val error = style.line(14f, style.warning).apply {
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        private val startButton = style.button(R.string.research_start, ResearchUiStyle.Action.PRIMARY, ::startRun).apply {
            id = R.id.research_start_button
        }
        val content: LinearLayout = style.column().apply {
            id = R.id.research_setup
            isFocusableInTouchMode = true
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            background = style.rounded(style.surface, 22, topOnly = true)
            setPaddingRelative(style.dp(16), style.dp(8), style.dp(16), style.dp(16))
            addView(header(), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(ScrollView(activity).apply {
                addView(fields(), FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(error, style.stacked(8))
            addView(startButton, style.stacked(10))
        }

        init {
            updateBudget()
            updateSuggestionControls()
            question.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) {
                    question.error = null
                    if (activeSuggestion == null) suggestionStatus.visibility = View.GONE
                    updateSuggestionControls()
                }
                override fun afterTextChanged(text: Editable?) = Unit
            })
        }

        private fun header() = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(style.line(20f, bold = true).apply {
                setText(R.string.research_setup_title)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(style.button(R.string.research_close) { dialog.dismiss() }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }

        private fun fields() = style.column().apply {
            draft.sourceUrl?.let { url ->
                addView(style.line(14f, style.ai).apply { text = activity.getString(R.string.research_starting_page, url) }, style.stacked(8))
            }
            addView(style.heading(R.string.research_question_label).apply { labelFor = question.id })
            addView(question)
            addView(suggestionHeading)
            addView(suggestionRows)
            addView(suggestionButton, style.stacked(8))
            addView(suggestionStatus, style.stacked(6))
            addView(style.heading(R.string.research_depth))
            addView(depthChoices())
            addView(budget, style.stacked(6))
            addView(siteField(SiteList.PREFER))
            addView(siteField(SiteList.AVOID))
            addView(style.heading(R.string.research_show_me))
            addView(visibilityChoices())
            addView(style.heading(R.string.research_claude_connection))
            addView(transportChoices())
        }

        private fun depthChoices() = RadioGroup(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            val options = listOf(
                Triple(ResearchDepth.QUICK, R.id.research_depth_quick, R.string.research_quick),
                Triple(ResearchDepth.STANDARD, R.id.research_depth_standard, R.string.research_standard),
                Triple(ResearchDepth.DEEP, R.id.research_depth_deep, R.string.research_deep),
            )
            for ((_, id, text) in options) {
                addView(radio(text, id).apply {
                    buttonDrawable = null
                    gravity = Gravity.CENTER
                    background = StateListDrawable().apply {
                        addState(intArrayOf(android.R.attr.state_checked), style.rounded(style.aiSoft, 12, style.ai))
                        addState(intArrayOf(android.R.attr.state_focused), style.rounded(style.field, 12, style.action))
                        addState(intArrayOf(), style.rounded(style.field, 12, style.border))
                    }
                }, RadioGroup.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    if (id != R.id.research_depth_quick) marginStart = style.dp(5)
                })
            }
            check(R.id.research_depth_standard)
            setOnCheckedChangeListener { _, picked ->
                options.firstOrNull { it.second == picked }?.let { depth = it.first }
                updateBudget()
            }
        }

        private fun visibilityChoices() = RadioGroup(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(radio(R.string.research_visible, R.id.research_visible_option))
            addView(radio(R.string.research_background, R.id.research_background_option))
            check(R.id.research_visible_option)
            setOnCheckedChangeListener { _, picked ->
                researchVisibility = if (picked == R.id.research_background_option) ResearchVisibility.BACKGROUND
                else ResearchVisibility.VISIBLE
            }
        }

        private fun transportChoices() = RadioGroup(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(radio(R.string.research_hand_off, R.id.research_hand_off_option))
            addView(radio(R.string.research_live, R.id.research_live_option).apply {
                isEnabled = liveAvailable()
                if (!isEnabled) setText(R.string.research_live_unavailable)
            })
            check(R.id.research_hand_off_option)
            setOnCheckedChangeListener { _, picked ->
                transport = if (picked == R.id.research_live_option) ResearchStart.LIVE else ResearchStart.HAND_OFF
                if (activeSuggestion == null) suggestionStatus.visibility = View.GONE
            }
        }

        private fun radio(text: Int, choiceId: Int) = RadioButton(activity).apply {
            id = choiceId
            setText(text)
            setTextColor(ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(style.muted, style.ai, style.ink),
            ))
            buttonTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(style.action, style.muted),
            )
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            minHeight = style.dp(48)
            setPaddingRelative(style.dp(6), style.dp(6), style.dp(6), style.dp(6))
        }

        private fun updateBudget() {
            budget.text = activity.getString(R.string.research_depth_budget, depth.pages, depth.minutes)
        }

        private fun requestSuggestions() {
            val suggester = suggest ?: return
            val value = question.text.toString().trim()
            if (value.isEmpty() || activeSuggestion != null) return
            val selectedTransport = transport
            if (selectedTransport == ResearchStart.LIVE && !liveAvailable()) {
                showSuggestionStatus(R.string.research_live_unavailable)
                return
            }
            val ticket = ++nextSuggestion
            activeSuggestion = ticket
            showSuggestionStatus(R.string.research_suggest_loading)
            updateSuggestionControls()
            try {
                suggester.suggest(value, selectedTransport) { result ->
                    val suggestions = ResearchSetupDraft.claudeSuggestions(result)
                    activity.runOnUiThread {
                        if (!dialog.isShowing || activeSuggestion != ticket) return@runOnUiThread
                        activeSuggestion = null
                        suggestionStatus.visibility = View.GONE
                        if (value == question.text.toString().trim() && selectedTransport == transport) {
                            if (suggestions.isEmpty()) showSuggestionStatus(R.string.research_suggest_unavailable)
                            else suggestions.forEach(::addSubQuestion)
                        }
                        updateSuggestionControls()
                    }
                }
            } catch (_: RuntimeException) {
                if (activeSuggestion == ticket) {
                    activeSuggestion = null
                    showSuggestionStatus(R.string.research_suggest_unavailable)
                    updateSuggestionControls()
                }
            }
        }

        private fun showSuggestionStatus(message: Int) {
            suggestionStatus.setText(message)
            suggestionStatus.visibility = View.VISIBLE
        }

        private fun updateSuggestionControls() {
            suggestionHeading.visibility = if (subQuestions.isEmpty()) View.GONE else View.VISIBLE
            suggestionButton.visibility = if (suggest == null || subQuestions.isNotEmpty()) View.GONE else View.VISIBLE
            suggestionButton.isEnabled = activeSuggestion == null && question.text.isNotBlank()
        }

        private fun addSubQuestion(suggestion: String) {
            val number = subQuestions.size + 1
            val edit = style.editor(
                R.string.research_question_hint, multiline = true, limit = ResearchSetupDraft.SUB_QUESTION_LIMIT,
            ).apply {
                hint = activity.getString(R.string.research_sub_question, number)
                maxLines = 4
                setText(suggestion)
            }
            subQuestions.add(edit)
            val row = editableRow(edit, R.string.research_remove) { row ->
                subQuestions.remove(edit)
                suggestionRows.removeView(row)
                updateSuggestionControls()
            }
            row.getChildAt(1).contentDescription = activity.getString(R.string.research_remove_sub_question, number)
            suggestionRows.addView(row, style.stacked(5))
        }

        private fun siteField(list: SiteList): LinearLayout {
            val isPrefer = list == SiteList.PREFER
            val label = if (isPrefer) R.string.research_prefer else R.string.research_avoid
            val rows = style.column()
            val site = style.editor(R.string.research_site_hint).apply {
                id = if (isPrefer) R.id.research_prefer_editor else R.id.research_avoid_editor
            }
            fun addSite() {
                val errorMessage = when (draft.add(list, site.text.toString())) {
                    AddSite.ADDED -> {
                        val origin = draft.entries(list).last()
                        val row = editableRow(style.line(14f, style.ink).apply { text = origin }, R.string.research_remove) { row ->
                            draft.remove(list, origin)
                            rows.removeView(row)
                        }
                        row.getChildAt(1).contentDescription = activity.getString(R.string.research_remove_site, origin)
                        rows.addView(row, style.stacked(4))
                        site.text.clear()
                        null
                    }
                    AddSite.UNAVAILABLE -> activity.getString(R.string.research_site_unavailable)
                    AddSite.DUPLICATE -> activity.getString(R.string.research_site_duplicate)
                    AddSite.CONFLICT -> activity.getString(R.string.research_site_conflict)
                    AddSite.FULL -> activity.getString(R.string.research_site_limit, ResearchSetupDraft.SITE_LIMIT)
                }
                site.error = errorMessage
                if (errorMessage != null) site.requestFocus()
            }
            site.setOnEditorActionListener { _, action, _ ->
                if (action == EditorInfo.IME_ACTION_DONE) {
                    addSite()
                    true
                } else false
            }
            return style.column().apply {
                addView(style.heading(label).apply { labelFor = site.id })
                addView(rows)
                addView(editableRow(site, R.string.research_add) { addSite() }.apply {
                    getChildAt(1).contentDescription = activity.getString(
                        if (isPrefer) R.string.research_add_prefer else R.string.research_add_avoid,
                    )
                }, style.stacked(4))
            }
        }

        private fun editableRow(field: View, buttonLabel: Int, click: (LinearLayout) -> Unit) = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(field, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(style.button(buttonLabel) { click(this) }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                marginStart = style.dp(8)
            })
        }

        private fun startRun() {
            if (!draft.sourceAvailable()) {
                showError(R.string.research_starting_page_unavailable)
                return
            }
            val request = draft.request(
                question.text.toString(), subQuestions.map { it.text.toString() }, depth, researchVisibility, transport,
            )
            if (request == null) {
                question.error = activity.getString(R.string.research_question_required)
                question.requestFocus()
                return
            }
            if (transport == ResearchStart.LIVE && !liveAvailable()) {
                showError(R.string.research_live_unavailable)
                return
            }
            startButton.isEnabled = false
            val started = try {
                start(request)
            } catch (_: RuntimeException) {
                false
            }
            if (started) {
                dialog.dismiss()
                afterStarted()
            } else {
                startButton.isEnabled = true
                showError(R.string.research_start_unavailable)
            }
        }

        private fun showError(message: Int) {
            error.setText(message)
            error.visibility = View.VISIBLE
        }
    }
}
