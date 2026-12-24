// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import org.lemma.browser.approvals.look.*
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.companion.drive.taskSheet
import android.app.Activity
import android.app.Dialog
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12Row
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12SheetDialog
import org.lemma.browser.shell.chrome.v12Text
import java.util.concurrent.CompletableFuture

/** Only locally available context appears. The actual picker rechecks authority at selection. */
internal fun companionAddItems(
    selection: Boolean, element: Boolean, image: Boolean, video: Boolean,
    drawing: Boolean, anotherTab: Boolean, file: Boolean,
): List<CompanionChip> = buildList {
    if (selection) add(CompanionChip.SELECTION)
    if (element) add(CompanionChip.ELEMENT)
    if (image) add(CompanionChip.IMAGE)
    if (video) add(CompanionChip.VIDEO_MOMENT)
    if (drawing) add(CompanionChip.DRAWING)
    add(CompanionChip.WHOLE_PAGE)
    if (anotherTab) add(CompanionChip.ANOTHER_TAB)
    if (file) add(CompanionChip.FILE)
}

/** R20: only another eligible tab in the current group may be offered. */
internal fun companionOtherTabs(current: CompanionTab, tabs: List<CompanionTab>, eligible: (CompanionTab) -> Boolean): List<CompanionTab> =
    tabs.groupBy(CompanionTab::id).values.mapNotNull { it.singleOrNull() }
        .filter { it.id != current.id && it.group == current.group && eligible(it) }

/** Read-only, local probes: no staged chip, relay call or upload is made by opening the menu. */
internal fun probeCompanionAddItems(
    source: CompanionGecko?, page: CompanionTab, drawing: Boolean, anotherTab: Boolean, file: Boolean,
): CompletableFuture<List<CompanionChip>> {
    val selected = source?.prepare(page, CaptureRequest.Selection(), null)?.handle { _, error -> error == null }
        ?: CompletableFuture.completedFuture(false)
    fun has(kind: String) = source?.picker(page, kind)?.handle { map, error -> error == null && map.entries.isNotEmpty() }
        ?: CompletableFuture.completedFuture(false)
    val element = has("element")
    val image = has("image")
    val video = has("video")
    return CompletableFuture.allOf(selected, element, image, video).thenApply {
        companionAddItems(selected.join(), element.join(), image.join(), video.join(), drawing, anotherTab, file)
    }
}

private fun CompanionChip.addLabel(): Int = when (this) {
    CompanionChip.ELEMENT -> R.string.b47d_part_page
    CompanionChip.DRAWING -> R.string.b47d_draw_screen
    CompanionChip.FILE -> R.string.b47d_file_photo
    else -> label()
}

internal fun companionAddMenu(
    activity: Activity, chips: List<CompanionChip>, tasks: List<CompanionTask>,
    onChip: (CompanionChip) -> Unit, onTask: (CompanionTask) -> Unit,
    assistant: Assistant? = null,
): Dialog {
    val modern = BrowserChromePreferences(activity).lineLook
    val palette = V12Tokens.palette(activity)
    lateinit var dialog: Dialog
    val list = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, 0, 0, activity.dp(12))
    }
    fun heading(label: Int) {
        list.addView(TextView(activity).apply {
            if (modern) {
                val action = if (label == R.string.b47d_show_claude) R.string.line_task_show else R.string.line_task_ask
                text = activity.getString(action, (assistant ?: Assistant.OTHER).displayName(activity, true))
                lineAppearance(LineTypes.section)
            } else {
                setText(label)
                v12Text(palette.muted, 13f, 600)
            }
            setPaddingRelative(activity.dp(16), activity.dp(12), activity.dp(16), activity.dp(8))
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) isAccessibilityHeading = true
        })
    }
    fun row(label: String, icon: V12Icon, run: () -> Unit) {
        if (modern) {
            list.addView(LineRows.row(activity, label) {
                val active = dialog as LineSheet
                if (active.acceptingInput) {
                    active.dismissImmediately()
                    run()
                }
            })
            return
        }
        list.addView(V12Row(activity, palette, icon, label, height = 48).apply {
            isClickable = true
            isFocusable = true
            contentDescription = label
            setOnClickListener {
                dialog.dismiss()
                run()
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    if (chips.isNotEmpty()) {
        heading(R.string.b47d_show_claude)
        chips.forEach { chip -> row(activity.getString(chip.addLabel()), chip.v12Icon()) { onChip(chip) } }
    }
    if (tasks.isNotEmpty()) {
        heading(R.string.b47d_ask_claude)
        tasks.forEach { task ->
            val icon = when (task.id) {
                "drive" -> V12Icon.ASK
                "watch" -> V12Icon.PREVIEW
                "research" -> V12Icon.SEARCH
                "saveOptions", "save_options" -> V12Icon.BOOKMARK
                "imageSources", "image_sources" -> V12Icon.IMAGE
                else -> V12Icon.ASK
            }
            row(task.label, icon) { onTask(task) }
        }
    }
    val title = activity.getString(R.string.b47d_add_message)
    dialog = if (modern) activity.taskSheet(title, list) else v12SheetDialog(activity, palette, title,
        activity.getString(R.string.b45_close), list, secure = false)
    return dialog
}

/** Opt-in host route through the existing + menu. The host owns the setup sheet and its lifecycle. */
fun drivePreparationTask(enabled: Boolean = false, openSetup: () -> Unit): CompanionTask? =
    if (enabled) CompanionTask("drive", "Prepare a task or work in a tab", openSetup) else null
