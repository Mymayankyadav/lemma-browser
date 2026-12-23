// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.settings

import android.content.SharedPreferences
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.lemma.browser.shell.TabPreferenceFile
import org.lemma.browser.shell.TabPreferences
import org.lemma.browser.shell.newtab.NewTabPreferences
import org.lemma.browser.shell.newtab.NewTabShortcutMode
import org.lemma.browser.shell.omnibox.AddressBarPosition as ChromeAddressBar
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.omnibox.BrowserSearchEngine
import org.lemma.browser.shell.omnibox.ToolbarShortcut as ChromeShortcut

class SharedBrowserPreferencesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun lineUsesTwentyOneOnlyBeforeAnOwnerChoiceAndUndoRestoresTheMissingKey() {
        val chrome = TestSharedPreferences()
        val toolbar = BrowserChromePreferences(chrome)
        val file = tabFile()
        val settings = settings(chrome = chrome, file = file)
        toolbar.lineLook = true
        assertEquals(TabAge.DAYS_14, settings[BrowserPreferences.InactiveTabsDays])
        toolbar.v12Look = true
        assertEquals(TabAge.DAYS_21, settings[BrowserPreferences.InactiveTabsDays])
        val explicit = checkNotNull(settings.set(BrowserPreferences.InactiveTabsDays, TabAge.DAYS_14))
        assertEquals(TabAge.DAYS_14, settings[BrowserPreferences.InactiveTabsDays])
        assertTrue(explicit.undo())
        assertEquals(TabAge.DAYS_21, settings[BrowserPreferences.InactiveTabsDays])
        toolbar.lineLook = false
        assertEquals(TabAge.DAYS_14, settings[BrowserPreferences.InactiveTabsDays])
        settings.set(BrowserPreferences.InactiveTabsDays, TabAge.NEVER)
        toolbar.lineLook = true
        assertEquals(TabAge.NEVER, settings[BrowserPreferences.InactiveTabsDays])
        val tabs = TabPreferenceFile(file)
        tabs.set(TabPreferences.FORGOTTEN_SINCE, "1234")
        assertEquals(1234L, tabs.read().forgottenSince)
        assertNull(tabs.read().inactiveTabsDays)
        tabs.set(TabPreferences.FORGOTTEN_SINCE, "")
        assertNull(tabs.read().forgottenSince)
    }

    @Test
    fun lineAddressChoicesCanBeUndoneWithoutReplacingTheOldShortcut() {
        val chrome = TestSharedPreferences()
        val toolbar = BrowserChromePreferences(chrome)
        val preferences = settings(chrome = chrome)
        toolbar.toolbarShortcut = ChromeShortcut.NEW_TAB
        toolbar.lineLook = true
        val key = BrowserPreferences.LineToolbarShortcut
        val profile = ToolbarShortcut.PERSONAL_OR_PRIVATE
        assertEquals(profile, preferences[key])
        val change = checkNotNull(preferences.set(key, ToolbarShortcut.SHARE))
        assertEquals(profile, toolbar.lineToolbarShortcut)
        toolbar.v12Look = true
        assertEquals(ToolbarShortcut.SHARE, toolbar.lineToolbarShortcut)
        assertTrue(change.undo())
        assertNull(chrome.getString(BrowserChromePreferences.KEY_LINE_TOOLBAR_SHORTCUT, null))
        val choices = listOf(ToolbarShortcut.SHARE, ToolbarShortcut.LISTEN, ToolbarShortcut.BOOKMARK,
            ToolbarShortcut.DRAW_TO_ASK, profile)
        val observed = mutableListOf<ToolbarShortcut>()
        toolbar.observeChromeChanges { observed += toolbar.lineToolbarShortcut }.use {
            for (choice in choices) {
                preferences.set(key, choice)
                assertEquals(choice, toolbar.lineToolbarShortcut)
                assertEquals(choice, preferences[key])
                assertEquals(ChromeShortcut.NEW_TAB, toolbar.toolbarShortcut)
            }
        }
        assertEquals(choices, observed)
        preferences.set(key, ToolbarShortcut.LISTEN)
        toolbar.lineLook = false
        assertEquals(ChromeShortcut.NEW_TAB, toolbar.toolbarShortcut)
        toolbar.toolbarShortcut = ChromeShortcut.BOOKMARK
        toolbar.lineLook = true
        assertEquals(ToolbarShortcut.LISTEN, toolbar.lineToolbarShortcut)
        assertEquals(ToolbarShortcut.BOOKMARK, preferences[BrowserPreferences.ToolbarShortcut])
    }

    @Test
    fun activeToolbarObserverReceivesSettingsChangesAndUndo() {
        val chrome = TestSharedPreferences()
        val toolbar = BrowserChromePreferences(chrome)
        val storage = MemoryPreferenceStorage()
        val settings = settings(storage, chrome)
        val placements = mutableListOf<ChromeAddressBar>()

        toolbar.observeChromeChanges { placements += toolbar.addressBarPosition }.use {
            val position = checkNotNull(settings.set(BrowserPreferences.AddressBar, AddressBarPosition.TOP))
            assertEquals(ChromeAddressBar.TOP, toolbar.addressBarPosition)
            assertTrue(position.undo())
        }
        assertEquals(listOf(ChromeAddressBar.TOP, ChromeAddressBar.BOTTOM), placements)
        assertNull(chrome.getString(BrowserChromePreferences.KEY_ADDRESS_BAR_POSITION, null))
        assertFalse(BrowserPreferences.AddressBar.storageId in storage.read())

        settings.set(BrowserPreferences.ToolbarShortcut, ToolbarShortcut.BOOKMARK)
        assertEquals(ChromeShortcut.BOOKMARK, toolbar.toolbarShortcut)
        toolbar.toolbarShortcut = ChromeShortcut.SHARE
        assertEquals(ToolbarShortcut.SHARE, settings[BrowserPreferences.ToolbarShortcut])

        val shortcuts = checkNotNull(settings.set(BrowserPreferences.NewTabShortcuts, NewTabShortcuts.HIDE_SHORTCUTS))
        assertEquals(NewTabShortcutMode.HIDE,
            NewTabShortcutMode.fromPreference(chrome.getString(NewTabPreferences.SHORTCUTS_KEY, null)))
        assertTrue(shortcuts.undo())
        assertNull(chrome.getString(NewTabPreferences.SHORTCUTS_KEY, null))
    }

    @Test
    fun v12AddressRowDefaultAndUndoAgreeWithToolbar() {
        val chrome = TestSharedPreferences()
        val toolbar = BrowserChromePreferences(chrome)
        toolbar.v12Look = true
        val settings = settings(chrome = chrome)
        assertEquals(AddressBarPosition.TOP, settings[BrowserPreferences.AddressBar])
        assertEquals(ChromeAddressBar.TOP, toolbar.addressBarPosition)
        val change = checkNotNull(settings.set(BrowserPreferences.AddressBar, AddressBarPosition.BOTTOM))
        assertEquals(AddressBarPosition.BOTTOM, settings[BrowserPreferences.AddressBar])
        assertEquals(ChromeAddressBar.BOTTOM, toolbar.addressBarPosition)
        assertTrue(change.undo())
        assertEquals(AddressBarPosition.TOP, settings[BrowserPreferences.AddressBar])
        assertEquals(ChromeAddressBar.TOP, toolbar.addressBarPosition)
        toolbar.v12Look = false
        assertEquals(AddressBarPosition.BOTTOM, settings[BrowserPreferences.AddressBar])
        assertEquals(ChromeAddressBar.BOTTOM, toolbar.addressBarPosition)
    }

    @Test
    fun searchChoiceWritesBothLegacyFieldsTogetherAndUndoRespectsLaterChanges() {
        val chrome = TestSharedPreferences()
        val toolbar = BrowserChromePreferences(chrome)
        val settings = settings(chrome = chrome)
        val earlierTemplate = "https://earlier.example.test/?q=%s"
        toolbar.customSearchUrl = earlierTemplate
        toolbar.searchEngine = BrowserSearchEngine.BING
        val actual = mutableListOf<Pair<BrowserSearchEngine, String?>>()

        toolbar.observeSearchChanges { actual += toolbar.searchEngine to toolbar.customSearchUrl }.use {
            val template = "https://custom.example.test/?q=%s"
            val custom = checkNotNull(SearchEngine.Custom.parse(template))
            val change = checkNotNull(settings.set(BrowserPreferences.SearchEngine, custom))
            assertEquals(template, toolbar.customSearchUrl)
            assertEquals(BrowserSearchEngine.CUSTOM, toolbar.searchEngine)
            assertTrue(actual.isNotEmpty())
            assertTrue(actual.all { it == (BrowserSearchEngine.CUSTOM to template) })
            actual.clear()
            assertTrue(change.undo())
            assertTrue(actual.isNotEmpty())
            assertTrue(actual.all { it == (BrowserSearchEngine.BING to earlierTemplate) })

            val stale = checkNotNull(settings.set(BrowserPreferences.SearchEngine, custom))
            toolbar.searchEngine = BrowserSearchEngine.ECOSIA
            assertFalse(stale.undo())
            assertEquals(SearchEngine.BuiltIn(BuiltInSearchEngine.ECOSIA), settings[BrowserPreferences.SearchEngine])
        }

        settings.set(BrowserPreferences.SearchSuggestions, true)
        assertTrue(toolbar.searchSuggestionsEnabled)
        toolbar.searchSuggestionsEnabled = false
        assertFalse(settings[BrowserPreferences.SearchSuggestions])
    }

    @Test
    fun migrationPreservesActiveChoicesAndSeedsMissingBackingsOnce() {
        val chrome = TestSharedPreferences()
        val toolbar = BrowserChromePreferences(chrome)
        toolbar.addressBarPosition = ChromeAddressBar.BOTTOM
        val legacy = MemoryPreferenceStorage(mapOf(
            BrowserPreferences.SchemaId to 2,
            BrowserPreferences.AddressBar.storageId to "TOP",
            BrowserPreferences.ToolbarShortcut.storageId to "BOOKMARK",
            BrowserPreferences.SearchSuggestions.storageId to true,
            BrowserPreferences.LockPrivateTabs.storageId to true,
            BrowserPreferences.InactiveTabsDays.storageId to "DAYS_21",
            BrowserPreferences.TextSizePercent.storageId to 150,
        ))
        val file = tabFile()
        val legacyTabs = TabPreferenceFile(file)
        legacyTabs.set(TabPreferences.LOCK_PRIVATE_TABS, "false")

        val settings = settings(legacy, chrome, file)
        assertEquals(AddressBarPosition.BOTTOM, settings[BrowserPreferences.AddressBar])
        assertEquals(ChromeShortcut.BOOKMARK, toolbar.toolbarShortcut)
        assertTrue(toolbar.searchSuggestionsEnabled)
        assertEquals(21, legacyTabs.read().inactiveTabsDays)
        assertFalse(settings[BrowserPreferences.LockPrivateTabs])
        assertEquals(150, settings[BrowserPreferences.TextSizePercent])
        assertEquals("TOP", legacy.readValue(BrowserPreferences.AddressBar.storageId))
        assertEquals(BrowserPreferences.SchemaVersion, legacy.readValue(BrowserPreferences.SchemaId))

        chrome.edit().remove(BrowserChromePreferences.KEY_TOOLBAR_SHORTCUT).apply()
        assertEquals(ToolbarShortcut.FORWARD, settings(legacy, chrome, file)[BrowserPreferences.ToolbarShortcut])
    }

    @Test
    fun legacyTabsReadAtomicallyAndUndoRestoresTheExactPriorValue() {
        val file = tabFile()
        val legacy = TabPreferenceFile(file)
        legacy.set(TabPreferences.CLOSE_TABS_AFTER, "90")
        legacy.set("futureKey", "retained")
        val settings = settings(file = file)

        val change = checkNotNull(settings.set(BrowserPreferences.CloseTabsAfter, TabAge.DAYS_7))
        assertEquals(7, legacy.read().closeTabsAfter)
        assertTrue(change.undo())
        assertEquals(90, legacy.read().closeTabsAfter)

        val stale = checkNotNull(settings.set(BrowserPreferences.InactiveTabsDays, TabAge.DAYS_7))
        legacy.set(TabPreferences.INACTIVE_TABS_DAYS, "21")
        assertFalse(stale.undo())
        assertEquals(TabAge.DAYS_21, settings[BrowserPreferences.InactiveTabsDays])
        assertEquals("retained", SharedTabPreferenceFile(file).read().getProperty("futureKey"))
    }

    @Test
    fun privateLockRequiresCredentialsAndABusyLockNeverReplacesSavedTabs() {
        val file = tabFile()
        val legacy = TabPreferenceFile(file)
        legacy.set(TabPreferences.LOCK_PRIVATE_TABS, "false")
        var deviceSecure = false
        val settings = settings(file = file, secure = { deviceSecure })
        assertFalse(settings.privateTabLockAvailable)
        assertThrows(IOException::class.java) { settings.set(BrowserPreferences.LockPrivateTabs, true) }
        assertFalse(legacy.read().lockPrivateTabs)

        deviceSecure = true
        RandomAccessFile(File(file.parentFile, "${file.name}.lock"), "rw").use { holder ->
            holder.channel.lock().use {
                assertThrows(IOException::class.java) { settings.set(BrowserPreferences.LockPrivateTabs, true) }
                assertFalse(legacy.read().lockPrivateTabs)
            }
        }
        settings.set(BrowserPreferences.LockPrivateTabs, true)
        assertTrue(legacy.read().lockPrivateTabs)
        val undo = checkNotNull(settings.set(BrowserPreferences.LockPrivateTabs, false))
        deviceSecure = false
        assertFalse(undo.undo())
        assertFalse(legacy.read().lockPrivateTabs)
    }

    private fun tabFile(): File = folder.root.resolve("tab-preferences")

    private fun settings(
        browser: BrowserPreferenceStorage = MemoryPreferenceStorage(),
        chrome: TestSharedPreferences = TestSharedPreferences(),
        file: File = tabFile(),
        secure: () -> Boolean = { true },
    ): BrowserPreferences {
        val backing = SharedBrowserPreferenceStorage(browser, AndroidPreferenceStorage(chrome), SharedTabPreferenceFile(file), secure)
        return BrowserPreferences(backing, backing::previousSharedValues)
    }

    private class TestSharedPreferences : SharedPreferences {
        private val values = mutableMapOf<String, Any>()
        private val listeners = mutableSetOf<SharedPreferences.OnSharedPreferenceChangeListener>()

        override fun getAll(): Map<String, Any> = values.toMap()
        override fun contains(key: String): Boolean = key in values
        override fun getString(key: String, defValue: String?): String? = values[key] as? String ?: defValue
        override fun getBoolean(key: String, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
        override fun getInt(key: String, defValue: Int): Int = values[key] as? Int ?: defValue
        override fun getLong(key: String, defValue: Long): Long = values[key] as? Long ?: defValue
        override fun getFloat(key: String, defValue: Float): Float = values[key] as? Float ?: defValue
        override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? =
            (values[key] as? Set<*>)?.filterIsInstance<String>()?.toSet() ?: defValues

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
            listeners.add(listener)
        }

        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
            listeners.remove(listener)
        }

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val changed = mutableMapOf<String, Any?>()
            override fun putString(key: String, value: String?) = apply { changed[key] = value }
            override fun putStringSet(key: String, value: Set<String>?) = apply { changed[key] = value?.toSet() }
            override fun putBoolean(key: String, value: Boolean) = apply { changed[key] = value }
            override fun putInt(key: String, value: Int) = apply { changed[key] = value }
            override fun putLong(key: String, value: Long) = apply { changed[key] = value }
            override fun putFloat(key: String, value: Float) = apply { changed[key] = value }
            override fun remove(key: String) = apply { changed[key] = null }
            override fun clear() = apply { values.keys.forEach { changed[it] = null } }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                val notifications = changed.filter { values[it.key] != it.value }
                notifications.forEach { (name, value) -> if (value == null) values.remove(name) else values[name] = value }
                notifications.keys.forEach { key -> listeners.toList().forEach { it.onSharedPreferenceChanged(this@TestSharedPreferences, key) } }
            }
        }
    }
}
