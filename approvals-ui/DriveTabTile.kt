// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.content.Context
import android.widget.Button
import org.lemma.browser.approvals.look.*

/** Each label is replaced in place as soon as the protected group withdraws its page titles. */
internal class DriveTabTile(context: Context, private val item: DriveGroupRow) : Button(context) {
    init {
        lineDriveControl(item.tileWords(), item.selected)
        isSaveEnabled = false
        isSelected = item.selected
    }

    fun title(value: String?) {
        text = item.tileWords(value)
    }
}

internal fun Button.lineDriveControl(words: String, selected: Boolean = false) {
    isAllCaps = false
    isSaveEnabled = false
    isSingleLine = false
    maxLines = Int.MAX_VALUE
    ellipsize = null
    minimumHeight = context.lineDp(52)
    minimumWidth = context.lineDp(48)
    minHeight = context.lineDp(52)
    minWidth = context.lineDp(48)
    text = words
    lineAppearance(LineTypes.button)
    val x = context.lineDp(12)
    val y = context.lineDp(10)
    background = context.lineShape(if (selected) LineFill.marigoldPale else LineFill.tint, 22)
    setPadding(x, y, x, y)
}
