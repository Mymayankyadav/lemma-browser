// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.settings

import android.content.Context
import org.lemma.browser.shell.R

internal fun Context.lineSettingsIndex(catalog: List<SettingGroup>): LineSettingsIndex {
    fun section(title: Int, more: Boolean, vararg matches: Pair<Int, Int>) =
        LineSettingsIndex.Section(getString(title), more, matches.map { getString(it.first) to getString(it.second) })
    return LineSettingsIndex(catalog, listOf(
        section(R.string.line_pref_pages, false,
            R.string.b32_settings_lock_private_tabs to R.string.line_pref_private_lock,
            R.string.b32_settings_inactive_tabs to R.string.line_pref_forgotten,
        ),
        section(R.string.line_pref_looking, false,
            R.string.b32_settings_search_engine to R.string.line_pref_search,
            R.string.b32_settings_tracking to R.string.line_pref_trackers,
            R.string.b32_settings_password_manager to R.string.line_pref_passwords,
        ),
        section(R.string.line_pref_keep, false,
            R.string.b32_settings_delete_data to R.string.line_pref_clear,
        ),
        section(R.string.line_pref_searching, true,
            R.string.b32_settings_search_suggestions to R.string.line_pref_suggest,
            R.string.b32_settings_new_tab_shortcuts to R.string.line_pref_new,
        ),
        section(R.string.line_pref_safety, true,
            R.string.b32_settings_https_only to R.string.line_pref_safe,
            R.string.b32_settings_secure_dns to R.string.line_pref_dns,
            R.string.b32_settings_safe_browsing to R.string.line_pref_warn,
            R.string.b32_settings_gpc to R.string.line_pref_gpc,
        ),
        section(R.string.line_pref_sites, true,
            R.string.b32_settings_permission_location to R.string.b32_settings_permission_location,
            R.string.b32_settings_permission_camera to R.string.b32_settings_permission_camera,
            R.string.b32_settings_permission_microphone to R.string.b32_settings_permission_microphone,
            R.string.b32_settings_permission_autoplay to R.string.line_pref_play,
            R.string.b32_settings_permission_pop_ups to R.string.line_pref_windows,
            R.string.b32_settings_permission_clipboard to R.string.line_pref_clipboard,
        ),
    ), getString(R.string.line_pref_rest))
}
