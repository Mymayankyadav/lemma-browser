// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.library

import android.content.Context
import android.view.View
import android.widget.Button
import android.widget.EditText
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.R

/** A full-screen library has its own window, with a visible note above that window's keyboard. */
internal class OverlayNotes(owner: LineHost, private val visible: LineNote) : LineHost by owner {
    override fun note(words: CharSequence, button: CharSequence?, onButton: (() -> Unit)?) {
        visible.show(words, button, onButton)
    }
}

internal fun Context.libraryTitle(title: Int): String = getString(when (title) {
    R.string.history_visits -> R.string.line_list_history
    R.string.history_bookmarks -> R.string.line_list_stars
    R.string.library_reading_list -> R.string.line_list_read
    R.string.library_downloads -> R.string.line_list_files
    else -> title
})

internal fun Context.libraryHint(original: Int) = getString(when (original) {
    R.string.history_search_visits -> if (lineLarge) R.string.line_list_find_page else R.string.line_list_find_history
    R.string.history_search_bookmarks -> R.string.line_list_find_star
    else -> original
})

internal fun Button.libraryLook(primary: Boolean = false) {
    minimumHeight = context.lineDp(48)
    minHeight = minimumHeight
    val fill = if (!primary) LineFill.tint else if (context.lineNight) LineFill.marigold else LineFill.button
    val words = if (!primary) LineWords.words else if (context.lineNight) LineWords.onGold else LineWords.buttonWords
    background = context.lineShape(fill, 24)
    lineAppearance(LineTypes.smallButton, words)
    setPaddingRelative(context.lineDp(12), context.lineDp(8), context.lineDp(12), context.lineDp(8))
    isAllCaps = false
}

internal fun EditText.libraryInput() {
    minimumHeight = context.lineDp(58)
    background = context.lineShape(null, 18, LineEdge.fieldEdge)
    setHintTextColor(LineWords.quiet.of(context))
    setPaddingRelative(context.lineDp(16), context.lineDp(6), context.lineDp(16), context.lineDp(6))
    lineAppearance(LineTypes.row)
    importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    isSaveEnabled = false
}

internal fun Context.libraryMessage(row: LibraryRow.Message): View {
    val history = row.label == getString(R.string.library_history_empty)
    val failure = row.label == getString(R.string.line_list_bad_history) || row.label == getString(R.string.line_list_bad)
    if (row.label == getString(R.string.library_loading)) return LineStates.waiting(this, row.label)
    if (row.label == getString(R.string.line_list_no_private)) return LineRows.row(this, row.label,
        icon = Signs.drawable.line_icon_eyeoff, tint = LineWords.quiet)
    val detail = when {
        failure -> getString(R.string.line_list_still_here)
        history -> getString(R.string.line_list_empty_history)
        else -> row.label
    }
    val action = row.action?.let { event ->
        LineButtons.button(this, if (history) getString(R.string.line_list_open) else event.label) {
            if (event.enabled) event.run()
        }.apply { isEnabled = event.enabled }
    }
    if (!row.artwork && !failure) return lineWords(detail, LineTypes.read, LineWords.quiet).apply {
        setPaddingRelative(0, lineDp(18), 0, lineDp(18))
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    return LineStates.state(this, if (failure) row.label else getString(R.string.line_list_empty), detail, action,
        if (failure) Signs.drawable.line_sign_failed else Signs.drawable.line_sign_empty, failed = failure).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
}
