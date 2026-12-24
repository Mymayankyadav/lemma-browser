// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.settings

import android.app.Activity
import org.lemma.browser.approvals.look.*
import org.lemma.browser.shell.R
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.history.SharedBookmarkFile
import org.lemma.browser.shell.history.SharedBookmarkUndo
import org.lemma.browser.core.R as Signs

/** The same setup surface accepts a shared file's preview before its first write. */
internal fun lineSetupSheet(
    activity: Activity,
    summary: String,
    launch: () -> Unit,
    preview: SharedBookmarkFile? = null,
    available: () -> Boolean = { !activity.isFinishing && !activity.isDestroyed },
): LineSheet {
    fun words(id: Int) = activity.getString(id)
    val store = HistoryStore.personal(activity)
    val content = activity.settingsColumn()
    val sheet = LineSheet(activity, words(R.string.line_setup_steps), content)
    val star = activity.settingsColumn()
    val instructions = activity.lineWords(words(R.string.line_setup_how), LineTypes.read)
    var working = false
    var applied = false
    var undo: SharedBookmarkUndo? = null
    lateinit var bring: (String?) -> Unit
    bring = { detail ->
        star.removeAllViews()
        val change = undo
        val confirm = if (change != null) {
            LineButtons.button(activity, words(R.string.library_undo), LineButtons.Style.SECOND) {
                if (!working && sheet.acceptingInput && available()) {
                    working = true
                    bring(detail)
                    store.undoSharedBookmarks(change) { result ->
                        working = false
                        if (result.isSuccess) undo = null
                        if (sheet.isShowing && available()) bring(result.fold(
                            onSuccess = { count -> activity.resources.getQuantityString(R.plurals.line_setup_removed, count, count) },
                            onFailure = { words(R.string.library_error) }))
                    }
                }
            }.apply { isEnabled = !working }
        } else if (preview != null && !applied) {
            LineButtons.button(activity, words(R.string.line_setup_bring), LineButtons.Style.SECOND) {
                if (!working && sheet.acceptingInput && available()) {
                    working = true
                    bring(preview.name + "\n" + words(R.string.line_setup_importing))
                    store.importSharedBookmarks(preview) { result ->
                        working = false
                        result.fold(onSuccess = { change ->
                            applied = true
                            undo = change
                            if (sheet.isShowing && available()) bring(activity.resources.getQuantityString(
                                R.plurals.library_bookmarks_imported, change.count, change.count))
                        }, onFailure = {
                            if (sheet.isShowing && available()) bring(preview.name + "\n" + words(R.string.library_error))
                        })
                    }
                }
            }.apply { isEnabled = !working }
        } else if (applied) activity.lineIcon(Signs.drawable.line_icon_check, 24) else null
        star.addView(LineRows.row(activity, words(R.string.line_setup_stars), detail,
            Signs.drawable.line_icon_star, end = confirm, onTap = if (preview != null) null else ({
                instructions.requestRectangleOnScreen(android.graphics.Rect(0, 0, instructions.width, instructions.height), false)
                instructions.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
            })))
    }
    bring(preview?.let { it.name + "\n" + activity.resources.getQuantityString(R.plurals.line_setup_file_stars, it.count, it.count) })
    content.addView(star)
    val held = summary == words(R.string.b32_settings_default_browser_yes)
    val unavailable = summary == words(R.string.b32_settings_default_browser_unavailable)
    val choose = {
        if (available()) { sheet.dismiss(); launch() }
    }
    val button = when {
        held -> activity.lineIcon(Signs.drawable.line_icon_check, 24)
        unavailable -> null
        else -> LineButtons.button(activity, words(R.string.line_site_role_action), LineButtons.Style.SECOND, onTap = choose)
    }
    content.addView(LineRows.row(activity, words(R.string.line_site_links),
        if (held || unavailable) summary else words(R.string.line_site_settings), Signs.drawable.line_icon_link,
        end = button, onTap = if (held || unavailable) null else choose))
    content.addView(LineRows.row(activity, words(R.string.line_site_passwords),
        words(R.string.line_site_phone_passwords), Signs.drawable.line_icon_key))
    content.addView(instructions)
    content.addView(activity.lineWords(words(R.string.line_setup_back), LineTypes.second, LineWords.quiet))
    if (preview == null) store.query({ countStars() }) { result ->
        if (sheet.isShowing && available()) result.getOrNull()?.let { count ->
            bring(activity.resources.getQuantityString(R.plurals.line_setup_count, count, count))
        }
    }
    return sheet
}
