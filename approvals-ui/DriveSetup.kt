// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.content.res.ColorStateList
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import org.lemma.browser.core.R

enum class SetupRuleColor { ALLOW, ASK, YOUR_TURN, BLOCK }

data class DriveSetupRule(val decision: SetupRuleColor, val description: String)

data class DriveSetupPreset(val id: String, val label: String, val rules: List<DriveSetupRule>)

data class DriveSetupRequest(
    val client: String,
    val host: String,
    val task: String,
    val presets: List<DriveSetupPreset>,
    val selectedPreset: String,
    val minutes: Int = 30,
    val historySearch: Boolean = false,
) {
    init {
        require(presets.isNotEmpty() && presets.any { it.id == selectedPreset })
        require(minutes in setOf(15, 30, 60))
    }
}

data class DriveSetupSelection(val preset: String, val minutes: Int, val historySearch: Boolean, val task: String)

internal class DriveSetupPanel(val view: LinearLayout, val selection: () -> DriveSetupSelection)

internal fun DriveChrome.createDriveSetup(
    request: DriveSetupRequest,
    draft: DriveSetupSelection,
    start: (DriveSetupSelection) -> Unit,
): DriveSetupPanel {
    var preset = request.presets.first { it.id == draft.preset }
    var duration = draft.minutes
    val layout = panel()
    layout.addView(label("${request.client} asks to drive your browser", LemmaTokens.Type.caption, palette.trustAi, bold = true))
    layout.addView(label("Let ${request.client} drive", LemmaTokens.Type.headline, palette.textPrimary).apply {
        typeface = context.resources.getFont(R.font.lemma_drive_display_medium)
    })
    layout.addView(label("Task · in your words", LemmaTokens.Type.supporting, palette.textSecondary).apply {
        setPadding(0, dp(12), 0, dp(6))
    })
    val task = EditText(context).apply {
        hint = "Your task"
        contentDescription = "Task · in your words"
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        setText(draft.task)
        textSize = LemmaTokens.Type.body
        setTextColor(palette.textPrimary.toInt())
        setHintTextColor(palette.textSecondary.toInt())
        typeface = context.resources.getFont(R.font.lemma_drive_body_regular)
        background = round(palette.surfaceRaised, LemmaTokens.Shape.radius3, palette.borderDefault)
        setPadding(dp(12), dp(9), dp(12), dp(9))
    }
    layout.addView(task, LinearLayout.LayoutParams(DriveChrome.MATCH, DriveChrome.WRAP))
    layout.addView(label("From ${request.client} · ${request.host}", LemmaTokens.Type.caption, palette.textSecondary).apply {
        setPadding(0, dp(8), 0, dp(8))
    })
    layout.addView(label("Rules for this session", LemmaTokens.Type.supporting, palette.textPrimary, bold = true))
    val presets = horizontal()
    val rules = stack()
    val presetButtons = mutableMapOf<String, Button>()
    fun markPreset() {
        for ((id, choice) in presetButtons) {
            choice.isSelected = id == preset.id
            choice.setTextColor((if (choice.isSelected) palette.selectionFg else palette.textPrimary).toInt())
            choice.background = round(
                if (choice.isSelected) palette.selectionSubtle else palette.surfaceMuted, LemmaTokens.Shape.radius2,
            )
        }
        rules.removeAllViews()
        for (rule in preset.rules) {
            val name = when (rule.decision) {
                SetupRuleColor.ALLOW -> "Allow"
                SetupRuleColor.ASK -> "Ask me"
                SetupRuleColor.YOUR_TURN -> "Your turn"
                SetupRuleColor.BLOCK -> "Block"
            }
            val tone = when (rule.decision) {
                SetupRuleColor.ALLOW -> palette.statusSuccess
                SetupRuleColor.ASK -> palette.trustAi
                SetupRuleColor.YOUR_TURN -> palette.trustYours
                SetupRuleColor.BLOCK -> palette.trustBlocked
            }
            rules.addView(horizontal().apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(label(name, LemmaTokens.Type.supporting, tone, bold = true),
                    LinearLayout.LayoutParams(dp(85), DriveChrome.WRAP))
                addView(label(rule.description, LemmaTokens.Type.supporting, palette.textSecondary),
                    LinearLayout.LayoutParams(0, DriveChrome.WRAP, 1f))
                setPadding(0, dp(6), 0, dp(6))
            })
        }
    }
    for (option in request.presets) {
        val button = button(option.label, "${option.label} preset") {
            preset = option
            markPreset()
        }
        presetButtons[option.id] = button
        presets.addView(button, LinearLayout.LayoutParams(0, DriveChrome.WRAP, 1f))
    }
    layout.addView(presets, LinearLayout.LayoutParams(DriveChrome.MATCH, DriveChrome.WRAP))
    layout.addView(rules)
    markPreset()

    layout.addView(label("Length", LemmaTokens.Type.supporting, palette.textPrimary, bold = true))
    val durations = horizontal()
    val timeButtons = mutableMapOf<Int, Button>()
    fun markDuration() {
        for ((minutes, option) in timeButtons) {
            option.isSelected = minutes == duration
            option.setTextColor((if (option.isSelected) palette.selectionFg else palette.textPrimary).toInt())
            option.background = round(
                if (option.isSelected) palette.selectionSubtle else palette.surfaceMuted, LemmaTokens.Shape.radius2,
            )
        }
    }
    for ((minutes, caption) in listOf(15 to "15 min", 30 to "30 min", 60 to "1 h")) {
        val option = button(caption, "$minutes minutes") {
            duration = minutes
            markDuration()
        }
        timeButtons[minutes] = option
        durations.addView(option, LinearLayout.LayoutParams(0, DriveChrome.WRAP, 1f))
    }
    markDuration()
    layout.addView(durations)
    val history = Switch(context).apply {
        text = "History search"
        contentDescription = "Allow browsing history search"
        setTextColor(palette.textPrimary.toInt())
        textSize = LemmaTokens.Type.supporting
        typeface = context.resources.getFont(R.font.lemma_drive_body_regular)
        thumbTintList = ColorStateList.valueOf(palette.actionBg.toInt())
        trackTintList = ColorStateList.valueOf(palette.surfaceTrack.toInt())
        isChecked = draft.historySearch
        minHeight = dp(LemmaTokens.Shape.button)
    }
    layout.addView(history)
    fun selection() = DriveSetupSelection(preset.id, duration, history.isChecked, task.text.toString())
    layout.addView(button("Start", "Start ${request.client}'s drive session", primary = true) {
        val chosen = selection()
        startAfterEditing(task) { start(chosen) }
    }, LinearLayout.LayoutParams(DriveChrome.MATCH, DriveChrome.WRAP))
    layout.addView(label("Touch the page at any time to take over.", LemmaTokens.Type.caption, palette.textSecondary).apply {
        setPadding(0, dp(8), 0, 0)
    })
    return DriveSetupPanel(layout, ::selection)
}
