// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.omnibox

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import org.lemma.browser.shell.PrivateTabsActivity
import org.lemma.browser.shell.settings.ToolbarShortcut as LineShortcut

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

/** B60: a window that knows its own answer. The Private process does not hold the host's setting. */
internal interface OneWindowHolder { val oneWindow: Boolean }

/** Device-local settings contract used by the toolbar and the Browser settings screen. */
class BrowserChromePreferences internal constructor(
    private val store: SharedPreferences,
    private val launchLook: Boolean? = null,
    private val launchPrivateByDefault: Boolean? = null,
    private val launchOneWindow: Boolean? = null,
    private val launchLineLook: Boolean? = null,
) {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE),
        (context as? PrivateTabsActivity)?.launchLook,
        (context as? PrivateTabsActivity)?.launchPrivateByDefault,
        (context as? OneWindowHolder)?.oneWindow,
        (context as? PrivateTabsActivity)?.launchLineLook,
    )

    var addressBarPosition: AddressBarPosition
        get() = AddressBarPosition.fromValue(store.getString(KEY_ADDRESS_BAR_POSITION,
            if (v12Look) AddressBarPosition.TOP.value else AddressBarPosition.BOTTOM.value))
        set(position) { store.edit().putString(KEY_ADDRESS_BAR_POSITION, position.value).apply() }

    var toolbarShortcut: ToolbarShortcut
        get() = ToolbarShortcut.fromValue(store.getString(KEY_TOOLBAR_SHORTCUT, null))
        set(shortcut) { store.edit().putString(KEY_TOOLBAR_SHORTCUT, shortcut.value).apply() }

    /** Keep the owner's original shortcut intact across look changes. */
    internal val lineToolbarShortcut: LineShortcut
        get() {
            if (!lineLook) return LineShortcut.PERSONAL_OR_PRIVATE
            val saved = store.getString(KEY_LINE_TOOLBAR_SHORTCUT, null)
            return LineShortcut.entries.firstOrNull { it.name.equals(saved, ignoreCase = true) }
                ?: LineShortcut.PERSONAL_OR_PRIVATE
        }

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

    /** Explicit per-host opt-in. A v12 or beta host alone keeps its existing chrome. */
    var lineLook: Boolean
        get() = v12Look && (launchLineLook ?: store.getBoolean(KEY_LINE_LOOK, false))
        set(enabled) { store.edit().putBoolean(KEY_LINE_LOOK, enabled).apply() }

    var quietWhenStudying: Boolean
        get() = store.getBoolean(KEY_QUIET_WHEN_STUDYING, true)
        set(enabled) { store.edit().putBoolean(KEY_QUIET_WHEN_STUDYING, enabled).apply() }

    /** B49 is explicitly opted into by an embedding host; legacy tabs and chrome remain the default. */
    var privateByDefault: Boolean
        get() = launchPrivateByDefault ?: store.getBoolean(KEY_B49_PRIVATE_BY_DEFAULT, false)
        set(enabled) { store.edit().putBoolean(KEY_B49_PRIVATE_BY_DEFAULT, enabled).apply() }

    /** The Private destination, menu badges and mode switch require the isolated Strict runtime. */
    internal fun profileRoutingEnabled(apiLevel: Int = Build.VERSION.SDK_INT): Boolean =
        apiLevel >= Build.VERSION_CODES.Q && privateByDefault

    /**
     * B60: Personal and Private tabs share one Android window stack, one tab list and one count. The embedding host
     * opts in after its browser window allows it (see docs/current/B60.md); with it off, Private keeps its own task.
     */
    var oneWindow: Boolean
        get() = launchOneWindow ?: store.getBoolean(KEY_ONE_WINDOW, false)
        set(enabled) { store.edit().putBoolean(KEY_ONE_WINDOW, enabled).apply() }

    /** The shared list and lock need the v12 list and the isolated Private runtime. */
    internal fun oneWindowEnabled(apiLevel: Int = Build.VERSION.SDK_INT): Boolean =
        oneWindowPossible(apiLevel) && profileRoutingEnabled(apiLevel)

    /** What the owner's own setting for new tabs decides on top of. */
    internal fun oneWindowPossible(apiLevel: Int = Build.VERSION.SDK_INT): Boolean =
        apiLevel >= Build.VERSION_CODES.Q && oneWindow && v12Look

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
            if (key == null || key == KEY_ADDRESS_BAR_POSITION || key == KEY_TOOLBAR_SHORTCUT ||
                key == KEY_LINE_TOOLBAR_SHORTCUT || key == KEY_SEARCH_ENGINE ||
                key == KEY_CUSTOM_SEARCH_URL || key == KEY_V12_LOOK || key == KEY_LINE_LOOK || key == KEY_B49_PRIVATE_BY_DEFAULT
            ) onChanged()
        }
        store.registerOnSharedPreferenceChangeListener(listener)
        return AutoCloseable { store.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    companion object {
        const val FILE_NAME = "lemma.browser.chrome"
        const val KEY_ADDRESS_BAR_POSITION = "address_bar_position"
        const val KEY_TOOLBAR_SHORTCUT = "toolbar_shortcut"
        internal const val KEY_LINE_TOOLBAR_SHORTCUT = "line_toolbar_shortcut"
        const val KEY_SEARCH_SUGGESTIONS = "search_suggestions"
        const val KEY_SEARCH_ENGINE = "search_engine"
        const val KEY_CUSTOM_SEARCH_URL = "custom_search_url"
        const val KEY_LINE_LOOK = "line_look"
        const val KEY_QUIET_WHEN_STUDYING = "quiet_when_studying"
        const val KEY_V12_LOOK = "v12_look"
        const val KEY_B49_PRIVATE_BY_DEFAULT = "b49_private_by_default"
        const val KEY_ONE_WINDOW = "b60_one_window"
    }
}
