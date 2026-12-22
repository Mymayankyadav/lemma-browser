// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.Switch
import android.text.TextUtils
import android.widget.TextView
import org.lemma.browser.approvals.DriveButton
import org.lemma.browser.approvals.DriveButtonKind
import org.lemma.browser.approvals.DriveFace
import org.lemma.browser.approvals.DriveTones
import org.lemma.browser.approvals.driveDots
import org.lemma.browser.approvals.driveHeading
import org.lemma.browser.approvals.driveRule
import org.lemma.browser.approvals.driveText
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12Sheet
import org.lemma.browser.shell.chrome.V12Palette
import org.lemma.browser.shell.chrome.V12Row
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12SheetDialog
import org.lemma.browser.shell.chrome.v12Switch
import org.lemma.browser.shell.chrome.v12Text

/** The existing state control keeps its id and minutes; this is the group's secondary line. */
internal fun companionGroupLine(context: Context): TextView = TextView(context).apply {
    maxLines = 1
    ellipsize = TextUtils.TruncateAt.END
    setPadding(context.dp(12), 0, context.dp(4), 0)
}

internal fun TextView.conversationGroup(palette: V12Palette, group: String, count: Int) {
    v12Text(palette.muted, 12f, 500)
    text = context.getString(R.string.b47e_group_tabs, group, count)
}

/** Keep is an attachment request, not a local claim that Claude is listening. */
internal fun companionKeepSwitch(
    context: Context, palette: V12Palette, listening: Boolean, enabled: Boolean, change: (Boolean) -> Unit,
): Switch = Switch(context).apply {
    setText(R.string.companion_keep)
    contentDescription = text
    v12Switch(palette)
    v12Text(palette.text, 15f, 500)
    minimumHeight = context.dp(52)
    gravity = Gravity.CENTER_VERTICAL
    setPaddingRelative(context.dp(16), 0, context.dp(16), 0)
    isChecked = listening
    isEnabled = enabled
    setOnCheckedChangeListener { _, checked -> change(checked) }
}

internal fun conversationVisibilityCopy(listening: Boolean): Int =
    if (listening) R.string.b47e_visible_listening else R.string.b47e_visible_handoff

internal fun companionOverflow(
    activity: Activity,
    entries: List<Pair<String, () -> Unit>>,
    listening: Boolean,
    keepEnabled: Boolean,
    change: (Boolean) -> Unit,
): Dialog {
    val palette = V12Tokens.palette(activity)
    lateinit var dialog: Dialog
    val content = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        entries.forEach { (label, run) ->
            addView(V12Row(activity, palette, null, label, height = 52).apply {
                isClickable = true
                isFocusable = true
                contentDescription = label
                setOnClickListener { dialog.dismiss(); run() }
            })
        }
        addView(companionKeepSwitch(activity, palette, listening, keepEnabled) { checked ->
            dialog.dismiss()
            change(checked)
        })
    }
    dialog = v12SheetDialog(activity, palette, activity.getString(R.string.b45_menu_title),
        activity.getString(R.string.b45_close), content, secure = false)
    return dialog
}

/** Task status is supplied by the trusted host; no browser attachment is inferred here. */
sealed interface DriveTaskHeaderState {
    data object Planning : DriveTaskHeaderState
    data class PausedTabs(val total: Int, val privateCount: Int) : DriveTaskHeaderState {
        init { require(total >= 0 && privateCount in 0..total) }
    }
    data class PausedDecisions(val count: Int) : DriveTaskHeaderState {
        init { require(count > 0) }
    }
}

fun DriveTaskHeaderState.description(): String = when (this) {
    DriveTaskHeaderState.Planning -> "Planning · No active Drive session"
    is DriveTaskHeaderState.PausedTabs -> "Paused · $total ${if (total == 1) "tab" else "tabs"} · $privateCount private"
    is DriveTaskHeaderState.PausedDecisions -> "Paused · $count ${if (count == 1) "decision" else "decisions"} waiting"
}

/** Native header for a host-owned task, independent of any selected browser tab. */
fun driveTaskHeader(context: Context, name: String, state: DriveTaskHeaderState, stop: () -> Unit): LinearLayout {
    val tones = DriveTones.of(V12Sheet.night(context))
    return LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        isSaveFromParentEnabled = false
        // Large text leaves no room for a name beside the button.
        val beside = resources.configuration.fontScale < 1.5f
        addView(LinearLayout(context).apply {
            orientation = if (beside) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = if (beside) Gravity.CENTER_VERTICAL else Gravity.NO_GRAVITY
            setPadding(context.dp(4), context.dp(6), 0, context.dp(10))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(context).apply {
                    text = name
                    driveText(tones.text, 20f, DriveFace.BOLD)
                    driveHeading()
                })
                addView(TextView(context).apply {
                    text = state.description().driveDots()
                    driveText(tones.muted, 14.5f)
                })
            }, if (beside) LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                else LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(DriveButton(context).apply {
                text = context.getString(R.string.companion_stop)
                look(tones, DriveButtonKind.SOFT)
                setOnClickListener {
                    if (isEnabled) {
                        isEnabled = false
                        stop()
                    }
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { if (beside) marginStart = context.dp(12) else topMargin = context.dp(8) })
        })
        addView(context.driveRule(tones.hairline))
    }
}

/** B51 disclosure is deliberately separate from the saved Personal Companion header. */
internal object PrivateCompanionHeader {
    const val TITLE = "Private · Not saved in Lemma"
    const val DISCLOSURE = "Like any external chat, Claude may retain information it processes under its own settings."
    fun tabLine(number: Int) = "Private tab $number · Live chat only"
}
