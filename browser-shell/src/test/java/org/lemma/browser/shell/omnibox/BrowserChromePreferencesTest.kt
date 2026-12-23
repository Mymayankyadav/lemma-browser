// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.omnibox

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class BrowserChromePreferencesTest {
    @Test fun studyQuietIsOnAtFirstAndHonoursTheOwnersChoiceOnTheNextLaunch() {
        val values = mutableMapOf<String, Any?>()
        val store = fakePreferences(values)
        assertTrue(BrowserChromePreferences(store).quietWhenStudying)
        assertTrue(values.isEmpty())
        BrowserChromePreferences(store).quietWhenStudying = false
        assertFalse(BrowserChromePreferences(store).quietWhenStudying)
        assertFalse(BrowserChromePreferences(store).lineLook)
    }

    @Test fun privateLaunchUsesTheHostLookWithoutWritingToItsCachedPreferences() {
        val values = mutableMapOf<String, Any?>()
        val store = fakePreferences(values)
        assertTrue(BrowserChromePreferences(store, launchLook = true).v12Look)
        assertTrue(values.isEmpty())
        BrowserChromePreferences(store).v12Look = true
        assertFalse(BrowserChromePreferences(store, launchLook = false).v12Look)
        assertTrue(BrowserChromePreferences(store).v12Look)
    }

    @Test fun privateLaunchUsesTheCurrentHostOptInEvenWhenThePrivateProcessHasCachedTheOpposite() {
        val values = mutableMapOf<String, Any?>()
        val store = fakePreferences(values)
        assertFalse(BrowserChromePreferences(store).privateByDefault)
        assertTrue(BrowserChromePreferences(store, launchPrivateByDefault = true).privateByDefault)
        assertTrue(values.isEmpty())
        BrowserChromePreferences(store).privateByDefault = true
        assertFalse(BrowserChromePreferences(store, launchPrivateByDefault = false).privateByDefault)
        assertTrue(BrowserChromePreferences(store).privateByDefault)
    }

    @Test fun profileRoutingRequiresBothTheHostOptInAndAndroid10OrLater() {
        val store = fakePreferences(mutableMapOf())
        val preferences = BrowserChromePreferences(store)
        for (api in listOf(26, 27, 28, 29, 35)) assertFalse(preferences.profileRoutingEnabled(api))
        preferences.privateByDefault = true
        for (api in 26..28) assertFalse(preferences.profileRoutingEnabled(api))
        assertTrue(preferences.profileRoutingEnabled(29))
        assertTrue(preferences.profileRoutingEnabled(35))
        assertFalse(BrowserChromePreferences(store, launchPrivateByDefault = false).profileRoutingEnabled(35))
        val optedInLaunch = BrowserChromePreferences(store, launchPrivateByDefault = true)
        assertFalse(optedInLaunch.profileRoutingEnabled(28))
        assertTrue(optedInLaunch.profileRoutingEnabled(29))
    }

    @Test fun defaultsAndPersistedValuesAreTheSettingsContract() {
        val values = mutableMapOf<String, Any?>()
        val store = fakePreferences(values)
        val preferences = BrowserChromePreferences(store)
        assertEquals("lemma.browser.chrome", BrowserChromePreferences.FILE_NAME)
        assertEquals(AddressBarPosition.BOTTOM, preferences.addressBarPosition)
        assertEquals(ToolbarShortcut.FORWARD, preferences.toolbarShortcut)
        assertEquals(BrowserSearchEngine.GOOGLE, preferences.searchEngine)
        assertFalse(preferences.searchSuggestionsEnabled)
        assertNull(preferences.customSearchUrl)

        preferences.addressBarPosition = AddressBarPosition.TOP
        preferences.toolbarShortcut = ToolbarShortcut.BOOKMARK
        preferences.searchSuggestionsEnabled = true
        preferences.searchEngine = BrowserSearchEngine.CUSTOM
        preferences.customSearchUrl = "https://search.invalid/results?language=en&query=%s"
        assertEquals(mapOf(
            "address_bar_position" to "top",
            "toolbar_shortcut" to "bookmark",
            "search_suggestions" to true,
            "search_engine" to "custom",
            "custom_search_url" to "https://search.invalid/results?language=en&query=%s",
        ), values)

        val restored = BrowserChromePreferences(store)
        assertEquals(AddressBarPosition.TOP, restored.addressBarPosition)
        assertEquals(ToolbarShortcut.BOOKMARK, restored.toolbarShortcut)
        assertEquals(BrowserSearchEngine.CUSTOM, restored.searchEngine)
        assertTrue(restored.searchSuggestionsEnabled)
        assertEquals("https://search.invalid/results?language=en&query=orchid%20%2B%20lotus", restored.searchAddress("orchid + lotus"))
        values["address_bar_position"] = "future value"
        values["toolbar_shortcut"] = "future value"
        assertEquals(AddressBarPosition.BOTTOM, restored.addressBarPosition)
        assertEquals(ToolbarShortcut.FORWARD, restored.toolbarShortcut)
        assertEquals(listOf("forward", "new_tab", "share", "bookmark", "draw_to_ask"), ToolbarShortcut.entries.map(ToolbarShortcut::value))
        preferences.toolbarShortcut = ToolbarShortcut.DRAW_TO_ASK
        assertEquals(ToolbarShortcut.DRAW_TO_ASK, restored.toolbarShortcut)
    }

    @Test fun v12DefaultsToTopButExplicitPositionsAndTheOldDefaultArePreserved() {
        val store = fakePreferences(mutableMapOf())
        val preferences = BrowserChromePreferences(store)
        assertEquals(AddressBarPosition.BOTTOM, preferences.addressBarPosition)
        preferences.v12Look = true
        assertEquals(AddressBarPosition.TOP, preferences.addressBarPosition)
        preferences.v12Look = false
        assertEquals(AddressBarPosition.BOTTOM, preferences.addressBarPosition)
        preferences.v12Look = true
        preferences.addressBarPosition = AddressBarPosition.BOTTOM
        assertEquals(AddressBarPosition.BOTTOM, BrowserChromePreferences(store).addressBarPosition)
        preferences.addressBarPosition = AddressBarPosition.TOP
        assertEquals(AddressBarPosition.TOP, BrowserChromePreferences(store).addressBarPosition)
    }

    @Test fun searchTermsAreShownOnlyForTheSelectedEngineResults() {
        val google = BrowserSearchEngine.GOOGLE
        assertEquals("https://www.google.com/search?q=orchid%20%26%20lotus", google.searchAddress("orchid & lotus", null))
        assertEquals("orchid & lotus", google.searchTerms("https://www.google.com/search?q=orchid+%26+lotus&source=test", null))
        assertNull(google.searchTerms("https://not-google.invalid/search?q=orchid", null))
        assertNull(google.searchTerms("https://www.google.com/images?q=orchid", null))

        val custom = BrowserSearchEngine.CUSTOM
        val template = "https://search.invalid/find/%s"
        assertTrue(BrowserSearchEngine.isValidCustomSearchUrl(template))
        assertEquals("orchid + lotus", custom.searchTerms(custom.searchAddress("orchid + lotus", template)!!, template))
        assertNull(custom.searchAddress("orchid", null))
        assertNull(custom.searchAddress("orchid", "https://user:fixture@search.invalid/?q=%s"))
        assertFalse(BrowserSearchEngine.isValidCustomSearchUrl("https://%s.search.invalid/"))
        assertFalse(BrowserSearchEngine.isValidCustomSearchUrl("javascript:%s"))
        assertFalse(BrowserSearchEngine.isValidCustomSearchUrl("https://search.invalid/?q=%s#%s"))
    }

    @Test fun searchOptOutNotifiesTheLiveObserverAndClosingUnregistersIt() {
        val preferences = BrowserChromePreferences(fakePreferences(mutableMapOf()))
        val observed = mutableListOf<Boolean>()
        val observer = preferences.observeSearchChanges { observed.add(preferences.searchSuggestionsEnabled) }
        preferences.searchSuggestionsEnabled = true
        preferences.searchSuggestionsEnabled = false
        preferences.addressBarPosition = AddressBarPosition.TOP
        assertEquals(listOf(true, false), observed)
        observer.close()
        preferences.searchSuggestionsEnabled = true
        assertEquals(listOf(true, false), observed)
    }

    @Test fun v12LookIsOffByDefaultPersistsAndRedrawsTheChrome() {
        val values = mutableMapOf<String, Any?>()
        val store = fakePreferences(values)
        val preferences = BrowserChromePreferences(store)
        assertFalse(preferences.v12Look)
        assertEquals("v12_look", BrowserChromePreferences.KEY_V12_LOOK)
        var redraws = 0
        val observer = preferences.observeChromeChanges { redraws++ }
        preferences.v12Look = true
        assertEquals(mapOf("v12_look" to true), values)
        assertTrue(BrowserChromePreferences(store).v12Look)
        assertEquals(1, redraws)
        observer.close()
        preferences.v12Look = false
        assertFalse(BrowserChromePreferences(store).v12Look)
        assertEquals(1, redraws)
    }

    @Test fun lineNeedsBothOptInsAndOnlyInvalidatesTheChrome() {
        val values = mutableMapOf<String, Any?>()
        val store = fakePreferences(values)
        val preferences = BrowserChromePreferences(store)
        assertFalse(preferences.lineLook)
        preferences.v12Look = true
        assertFalse(preferences.lineLook)
        var redraws = 0
        val observer = preferences.observeChromeChanges { redraws++ }
        val search = preferences.observeSearchChanges { error("a look change must not restart a search") }
        preferences.lineLook = true
        assertEquals(true, values["line_look"])
        assertTrue(BrowserChromePreferences(store).lineLook)
        assertEquals(1, redraws)
        preferences.v12Look = false
        assertFalse(preferences.lineLook)
        assertEquals(2, redraws)
        observer.close()
        preferences.lineLook = false
        assertEquals(2, redraws)
        search.close()
    }

    @Test fun privateLaunchLineOverridesStalePrivateCacheWithoutWriting() {
        val values = mutableMapOf<String, Any?>()
        val store = fakePreferences(values)
        fun privateLook(v12: Boolean, line: Boolean) =
            BrowserChromePreferences(store, launchLook = v12, launchLineLook = line).lineLook
        assertTrue(privateLook(true, true))
        assertFalse(privateLook(false, true))
        assertTrue(values.isEmpty())
        values["line_look"] = true
        assertFalse(privateLook(true, false))
        assertEquals(mapOf("line_look" to true), values)
    }

    private fun fakePreferences(values: MutableMap<String, Any?>): SharedPreferences {
        val listeners = mutableSetOf<SharedPreferences.OnSharedPreferenceChangeListener>()
        lateinit var store: SharedPreferences
        store = fake { method, args ->
            when (method) {
                "getString", "getBoolean" -> values.getOrDefault(args[0] as String, args[1])
                "registerOnSharedPreferenceChangeListener" -> { listeners.add(args[0] as SharedPreferences.OnSharedPreferenceChangeListener); null }
                "unregisterOnSharedPreferenceChangeListener" -> { listeners.remove(args[0] as SharedPreferences.OnSharedPreferenceChangeListener); null }
                "edit" -> fake<SharedPreferences.Editor> { edit, fields ->
                    when (edit) {
                        "putString", "putBoolean" -> {
                            val key = fields[0] as String
                            values[key] = fields[1]
                            editorFinish { listeners.toList().forEach { it.onSharedPreferenceChanged(store, key) } }
                        }
                        else -> error("Unexpected editor operation $edit")
                    }
                }
                else -> error("Unexpected preference operation $method")
            }
        }
        return store
    }

    private fun editorFinish(onApply: () -> Unit = {}): SharedPreferences.Editor = fake { method, _ ->
        check(method == "apply")
        onApply()
        null
    }

    private inline fun <reified T> fake(crossinline handler: (String, List<Any?>) -> Any?): T =
        T::class.java.cast(Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            handler(method.name, args?.toList().orEmpty())
        })
}
