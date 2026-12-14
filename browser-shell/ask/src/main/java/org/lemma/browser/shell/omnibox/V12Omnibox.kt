// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.omnibox

import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12Icon

/**
 * B43 · BB83 (#83): the address sheet in the v12 look (frame v9-b02-omnibox). A pure model, so the JVM tests can
 * read the chips, section headings, row icons and sizes; OmniboxOverlay draws it.
 */
internal object V12Omnibox {
    /** Scope chips in frame order. Each keeps its id; its TalkBack name is "<label> suggestions". */
    val chips: List<Pair<SuggestionScope, Int>> = listOf(
        SuggestionScope.ALL to R.id.omnibox_scope_all,
        SuggestionScope.TABS to R.id.omnibox_scope_tabs,
        SuggestionScope.BOOKMARKS to R.id.omnibox_scope_bookmarks,
        SuggestionScope.HISTORY to R.id.omnibox_scope_history,
        SuggestionScope.LEMMA to R.id.omnibox_scope_lemma,
        SuggestionScope.MONEY to R.id.omnibox_scope_money,
        SuggestionScope.ASK to R.id.omnibox_scope_ask,
    )

    /** The action chips under the list, each with its 16 icon from the v12 set. */
    val actions: List<Pair<Int, V12Icon>> = listOf(
        R.id.omnibox_paste_and_go to V12Icon.COPY,
        R.id.omnibox_copy_link to V12Icon.LINK,
        R.id.omnibox_share to V12Icon.SHARE,
        R.id.omnibox_edit_url to V12Icon.EDIT,
        R.id.omnibox_voice to V12Icon.MIC,
        R.id.omnibox_search_image to V12Icon.CAMERA,
    )

    const val FIELD = 48
    const val FIELD_ICON = 18
    const val FIELD_RING = 2
    const val FIELD_INSET = 16
    const val FIELD_SP = 15f
    const val ROW = 48
    const val CHIP_GAP = 6

    /** "All" reads "All on" while it is the current scope; the other chips keep their label. */
    fun chipLabel(scope: SuggestionScope, label: String, current: Boolean, allOn: String): String =
        if (scope == SuggestionScope.ALL && current) allOn else label

    /** The 22 icon of a suggestion row. */
    fun icon(group: SuggestionGroup, action: SuggestionAction): V12Icon = when {
        action == SuggestionAction.SearchImage -> V12Icon.CAMERA
        action is SuggestionAction.Search -> V12Icon.SEARCH
        action is SuggestionAction.Ask -> V12Icon.ASK
        action is SuggestionAction.SwitchTab -> V12Icon.TABS
        else -> when (group) {
            SuggestionGroup.COMMANDS -> V12Icon.SETTINGS
            SuggestionGroup.CLIPBOARD -> V12Icon.COPY
            SuggestionGroup.TABS -> V12Icon.TABS
            SuggestionGroup.LIBRARY -> V12Icon.HISTORY
            SuggestionGroup.LEMMA, SuggestionGroup.MONEY -> V12Icon.LIST
            SuggestionGroup.WEB -> V12Icon.SEARCH
            SuggestionGroup.ANSWERS -> V12Icon.HINT
            SuggestionGroup.ASK -> V12Icon.ASK
        }
    }

    /** Search suggestions and history rows carry the frame's "fill in" arrow: it copies the row into the field. */
    fun fillIn(group: SuggestionGroup, action: SuggestionAction): String? = when {
        group == SuggestionGroup.WEB && action is SuggestionAction.Search -> action.query
        group == SuggestionGroup.LIBRARY && action is SuggestionAction.Navigate -> action.address
        else -> null
    }

    /**
     * The bold part of a row title: what a search suggestion adds to the typed text ("orchid **food**"), or the typed
     * text inside any other title ("Note · **Orchid** watering log"). Null when nothing matches.
     */
    fun emphasis(group: SuggestionGroup, title: String, typed: String): IntRange? {
        val query = typed.trim()
        if (query.isEmpty() || title.isEmpty()) return null
        if (group == SuggestionGroup.WEB) {
            // The typed text keeps its trailing space here: "orchid " completes to "orchid food" with "food" in bold.
            val prefix = typed.trimStart()
            return if (title.length > prefix.length && title.startsWith(prefix, ignoreCase = true)) prefix.length until title.length else null
        }
        val start = title.indexOf(query, ignoreCase = true)
        return if (start < 0) null else start until start + query.length
    }
}
