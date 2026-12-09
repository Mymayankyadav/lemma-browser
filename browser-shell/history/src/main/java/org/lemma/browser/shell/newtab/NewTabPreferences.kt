// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.newtab

import android.content.Context
import org.lemma.browser.shell.omnibox.BrowserChromePreferences

enum class NewTabShortcutMode(val preferenceValue: String) {
    MOST_VISITED("most_visited"),
    MY_SHORTCUTS("my_shortcuts"),
    HIDE("hide");

    companion object {
        fun fromPreference(value: String?): NewTabShortcutMode =
            entries.firstOrNull { it.preferenceValue == value } ?: MOST_VISITED
    }
}

object NewTabPreferences {
    const val FILE_NAME = BrowserChromePreferences.FILE_NAME
    const val SHORTCUTS_KEY = "new_tab_shortcuts"

    fun shortcutMode(context: Context): NewTabShortcutMode = NewTabShortcutMode.fromPreference(
        context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE).getString(SHORTCUTS_KEY, null),
    )

    fun setShortcutMode(context: Context, mode: NewTabShortcutMode) {
        context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE).edit()
            .putString(SHORTCUTS_KEY, mode.preferenceValue).apply()
    }
}
