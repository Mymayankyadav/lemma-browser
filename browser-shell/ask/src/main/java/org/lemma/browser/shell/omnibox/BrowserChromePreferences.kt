// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.omnibox

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import org.lemma.browser.shell.PrivateTabsActivity

enum class AddressBarPosition(val value: String) {
    BOTTOM("bottom"), TOP("top");

    companion object {
        internal fun fromValue(value: String?): AddressBarPosition = entries.firstOrNull { it.value == value } ?: BOTTOM
    }
}

enum class ToolbarShortcut(val value: String) {
    FORWARD("forward"), NEW_TAB("new_tab"), SHARE("share"), BOOKMARK("bookmark"), DRAW_TO_ASK("draw_to_ask");

    companion object {
        internal fun fromValue(value: String?): ToolbarShortcut = entries.firstOrNull { it.value == value } ?: FORWARD
    }
}

/** Device-local settings contract used by the toolbar and the Browser settings screen. */
class BrowserChromePreferences internal constructor(
    private val store: SharedPreferences,
    private val launchLook: Boolean? = null,
    private val launchPrivateByDefault: Boolean? = null,
) {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE),
        (context as? PrivateTabsActivity)?.launchLook,
        (context as? PrivateTabsActivity)?.launchPrivateByDefault,
    )

    var addressBarPosition: AddressBarPosition
        get() = AddressBarPosition.fromValue(store.getString(KEY_ADDRESS_BAR_POSITION,
            if (v12Look) AddressBarPosition.TOP.value else AddressBarPosition.BOTTOM.value))
        set(position) { store.edit().putString(KEY_ADDRESS_BAR_POSITION, position.value).apply() }

    var toolbarShortcut: ToolbarShortcut
        get() = ToolbarShortcut.fromValue(store.getString(KEY_TOOLBAR_SHORTCUT, null))
        set(shortcut) { store.edit().putString(KEY_TOOLBAR_SHORTCUT, shortcut.value).apply() }

    var searchSuggestionsEnabled: Boolean
        get() = store.getBoolean(KEY_SEARCH_SUGGESTIONS, false)
        set(enabled) { store.edit().putBoolean(KEY_SEARCH_SUGGESTIONS, enabled).apply() }

    var searchEngine: BrowserSearchEngine
        get() = BrowserSearchEngine.fromValue(store.getString(KEY_SEARCH_ENGINE, null))
        set(engine) { store.edit().putString(KEY_SEARCH_ENGINE, engine.value).apply() }

    var customSearchUrl: String?
        get() = store.getString(KEY_CUSTOM_SEARCH_URL, null)
        set(template) {
            require(template == null || BrowserSearchEngine.isValidCustomSearchUrl(template))
            store.edit().putString(KEY_CUSTOM_SEARCH_URL, template).apply()
        }

    /**
     * B42 · draw the v12 browser chrome (lemma-control assets-v12 spec). The host sets it from the app's own look
     * (Beta testing turns on the v12 look in the app); it defaults to off, and with it off the toolbar keeps its
     * earlier look.
     */
    var v12Look: Boolean
        get() = launchLook ?: store.getBoolean(KEY_V12_LOOK, false)
        set(enabled) { store.edit().putBoolean(KEY_V12_LOOK, enabled).apply() }

    /** B49 is explicitly opted into by an embedding host; legacy tabs and chrome remain the default. */
    var privateByDefault: Boolean
        get() = launchPrivateByDefault ?: store.getBoolean(KEY_B49_PRIVATE_BY_DEFAULT, false)
        set(enabled) { store.edit().putBoolean(KEY_B49_PRIVATE_BY_DEFAULT, enabled).apply() }

    /** The Private destination, menu badges and mode switch require the isolated Strict runtime. */
    internal fun profileRoutingEnabled(apiLevel: Int = Build.VERSION.SDK_INT): Boolean =
        apiLevel >= Build.VERSION_CODES.Q && privateByDefault

    fun searchTerms(address: String): String? = searchEngine.searchTerms(address, customSearchUrl)

    internal fun searchAddress(query: String): String? = searchEngine.searchAddress(query, customSearchUrl)

    internal fun observeSearchChanges(onChanged: () -> Unit): AutoCloseable {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == KEY_SEARCH_SUGGESTIONS || key == KEY_SEARCH_ENGINE || key == KEY_CUSTOM_SEARCH_URL) {
                onChanged()
            }
        }
        store.registerOnSharedPreferenceChangeListener(listener)
        return AutoCloseable { store.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    internal fun observeChromeChanges(onChanged: () -> Unit): AutoCloseable {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == KEY_ADDRESS_BAR_POSITION || key == KEY_TOOLBAR_SHORTCUT || key == KEY_SEARCH_ENGINE ||
                key == KEY_CUSTOM_SEARCH_URL || key == KEY_V12_LOOK || key == KEY_B49_PRIVATE_BY_DEFAULT
            ) onChanged()
        }
        store.registerOnSharedPreferenceChangeListener(listener)
        return AutoCloseable { store.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    companion object {
        const val FILE_NAME = "lemma.browser.chrome"
        const val KEY_ADDRESS_BAR_POSITION = "address_bar_position"
        const val KEY_TOOLBAR_SHORTCUT = "toolbar_shortcut"
        const val KEY_SEARCH_SUGGESTIONS = "search_suggestions"
        const val KEY_SEARCH_ENGINE = "search_engine"
        const val KEY_CUSTOM_SEARCH_URL = "custom_search_url"
        const val KEY_V12_LOOK = "v12_look"
        const val KEY_B49_PRIVATE_BY_DEFAULT = "b49_private_by_default"
    }
}
