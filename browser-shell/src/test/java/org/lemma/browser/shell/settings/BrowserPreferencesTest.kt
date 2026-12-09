// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserPreferencesTest {
    @Test
    fun defaultsCoverBrowserGroupsAndTabContract() {
        val storage = MemoryPreferenceStorage()
        val preferences = BrowserPreferences(storage)
        assertEquals(SearchEngine.BuiltIn(BuiltInSearchEngine.GOOGLE), preferences[BrowserPreferences.SearchEngine])
        assertFalse(preferences[BrowserPreferences.SearchSuggestions])
        assertEquals(AddressBarPosition.BOTTOM, preferences[BrowserPreferences.AddressBar])
        assertEquals(ToolbarShortcut.FORWARD, preferences[BrowserPreferences.ToolbarShortcut])
        assertEquals(Homepage.LemmaNewTab, preferences[BrowserPreferences.Homepage])
        assertEquals(NewTabShortcuts.MOST_VISITED, preferences[BrowserPreferences.NewTabShortcuts])
        assertEquals(LemmaLinkTarget.MINI_BROWSER, preferences[BrowserPreferences.OpenLemmaLinksIn])
        assertTrue(preferences[BrowserPreferences.TabGroupsEnabled])
        assertEquals(14, preferences[BrowserPreferences.InactiveTabsDays].days)
        assertEquals(TabAge.NEVER, preferences[BrowserPreferences.CloseTabsAfter])
        assertTrue(preferences[BrowserPreferences.LockPrivateTabs])
        assertFalse(preferences[BrowserPreferences.DeleteDataOnExit])
        assertEquals(SafeBrowsingMode.STANDARD, preferences[BrowserPreferences.SafeBrowsing])
        assertTrue(preferences[BrowserPreferences.HttpsOnly])
        assertEquals(OriginExceptions.EMPTY, preferences[BrowserPreferences.HttpsOnlyExceptions])
        assertEquals(TrackingProtectionMode.STANDARD, preferences[BrowserPreferences.TrackingProtection])
        assertEquals(OriginExceptions.EMPTY, preferences[BrowserPreferences.TrackingExceptions])
        assertEquals(ThirdPartyCookieMode.ALLOW, preferences[BrowserPreferences.ThirdPartyCookies])
        assertFalse(preferences[BrowserPreferences.GlobalPrivacyControl])
        assertEquals(SecureDnsMode.Off, preferences[BrowserPreferences.SecureDns])
        assertEquals(PermissionState.ASK, preferences[BrowserPreferences.permissionDefault(SitePermission.CAMERA)])
        assertEquals(PermissionState.OFF, preferences[BrowserPreferences.permissionDefault(SitePermission.NOTIFICATIONS)])
        assertEquals(PermissionState.ON, preferences[BrowserPreferences.permissionDefault(SitePermission.JAVASCRIPT)])
        assertEquals(SitePermissionExceptions.EMPTY, preferences[BrowserPreferences.permissionExceptions(SitePermission.CAMERA)])
        assertEquals("Downloads", preferences[BrowserPreferences.DownloadLocation])
        assertFalse(preferences[BrowserPreferences.AskWhereToSave])
        assertEquals(PdfViewer.LEMMA_READER, preferences[BrowserPreferences.OpenPdfsIn])
        assertEquals(100, preferences[BrowserPreferences.TextSizePercent])
        assertFalse(preferences[BrowserPreferences.ForceEnableZoom])
        assertTrue(preferences[BrowserPreferences.ReaderViewSuggestion])
        assertEquals(TranslationMode.OFFER, preferences[BrowserPreferences.TranslatePages])
        assertTrue(preferences[BrowserPreferences.ReadingLanguages].isEmpty())
        assertEquals(AutoplayMode.BLOCK_AUDIBLE, preferences[BrowserPreferences.Autoplay])
        assertTrue(preferences[BrowserPreferences.BackgroundPlay])
        assertTrue(preferences[BrowserPreferences.PictureInPictureOnLeave])
        assertEquals(AskChat.CLAUDE, preferences[BrowserPreferences.DefaultChat])
        assertEquals(AskSharing.NOTHING, preferences[BrowserPreferences.AskShares])
        assertFalse(preferences[BrowserPreferences.ScreenshotsInAsk])
        val keyIds = BrowserPreferences.allKeys.map { it.id }
        assertEquals(keyIds.distinct(), keyIds)
        assertEquals(mapOf(BrowserPreferences.SchemaId to BrowserPreferences.SchemaVersion), storage.read())
    }

    @Test
    fun migrationPreservesSavedChoicesAndLeavesLegacyDataIntact() {
        val existingChoice = BrowserPreferences.TabGroupsEnabled.storageId
        val original = mapOf(
            "addressBar" to "top",
            "toolbarShortcut" to "new-tab",
            "searchEngine" to "https://search.example.test/?query=%s",
            "searchSuggestions" to "off",
            "inactiveTabsDays" to 21,
            "closeTabsAfter" to "0",
            "lockPrivateTabs" to false,
            "tabGroupsEnabled" to false,
            "httpsOnlyExceptions" to setOf("HTTP://fixture.test:80/page", "not a site", "https://secure.test/"),
            "futureHostValue" to "retained",
            existingChoice to true,
        )
        val storage = MemoryPreferenceStorage(original)
        val preferences = BrowserPreferences(storage)

        assertEquals(AddressBarPosition.TOP, preferences[BrowserPreferences.AddressBar])
        assertEquals(ToolbarShortcut.NEW_TAB, preferences[BrowserPreferences.ToolbarShortcut])
        assertEquals("https://search.example.test/?query=fixture", preferences[BrowserPreferences.SearchEngine].searchUrl("fixture"))
        assertFalse(preferences[BrowserPreferences.SearchSuggestions])
        assertEquals(TabAge.DAYS_21, preferences[BrowserPreferences.InactiveTabsDays])
        assertEquals(TabAge.NEVER, preferences[BrowserPreferences.CloseTabsAfter])
        assertFalse(preferences[BrowserPreferences.LockPrivateTabs])
        assertTrue(preferences[BrowserPreferences.TabGroupsEnabled])
        assertEquals(setOf("http://fixture.test"), preferences[BrowserPreferences.HttpsOnlyExceptions].origins.map { it.value }.toSet())
        assertEquals("TOP", storage.read()[BrowserPreferences.AddressBar.storageId])
        assertEquals("DAYS_21", storage.read()[BrowserPreferences.InactiveTabsDays.storageId])
        assertEquals(original, storage.read().filterKeys(original::containsKey))

        preferences.set(BrowserPreferences.AddressBar, AddressBarPosition.BOTTOM)
        val migrated = storage.read()
        assertEquals(AddressBarPosition.BOTTOM, BrowserPreferences(storage)[BrowserPreferences.AddressBar])
        assertEquals(migrated, storage.read())
    }

    @Test
    fun upgradesActualOmniboxAndTabStoreKeysWithoutOverwritingSavedSettings() {
        val storage = MemoryPreferenceStorage(mapOf(
            BrowserPreferences.SchemaId to 1,
            BrowserPreferences.AddressBar.storageId to "BOTTOM",
        ))
        val preferences = BrowserPreferences(storage) {
            legacyBrowserPreferences(
                chrome = mapOf("address_bar_position" to "top", "toolbar_shortcut" to "bookmark",
                    "search_suggestions" to true, "search_engine" to "custom",
                    "custom_search_url" to "https://search.example.test/?q=%s", "new_tab_shortcuts" to "hide"),
                tabs = mapOf("inactiveTabsDays" to "21", "closeTabsAfter" to "never", "tabGroupsEnabled" to "false",
                    "lockPrivateTabs" to "false"),
            )
        }

        assertEquals(AddressBarPosition.BOTTOM, preferences[BrowserPreferences.AddressBar])
        assertEquals(ToolbarShortcut.BOOKMARK, preferences[BrowserPreferences.ToolbarShortcut])
        assertTrue(preferences[BrowserPreferences.SearchSuggestions])
        assertEquals("https://search.example.test/?q=fixture", preferences[BrowserPreferences.SearchEngine].searchUrl("fixture"))
        assertEquals(NewTabShortcuts.HIDE_SHORTCUTS, preferences[BrowserPreferences.NewTabShortcuts])
        assertEquals(TabAge.DAYS_21, preferences[BrowserPreferences.InactiveTabsDays])
        assertEquals(TabAge.NEVER, preferences[BrowserPreferences.CloseTabsAfter])
        assertFalse(preferences[BrowserPreferences.TabGroupsEnabled])
        assertFalse(preferences[BrowserPreferences.LockPrivateTabs])
        assertEquals(BrowserPreferences.SchemaVersion, storage.read()[BrowserPreferences.SchemaId])
    }

    @Test
    fun rejectsInvalidValuesWithoutChangingTheEffectiveSetting() {
        val storage = MemoryPreferenceStorage(mapOf(
            BrowserPreferences.SchemaId to BrowserPreferences.SchemaVersion,
            BrowserPreferences.TextSizePercent.storageId to "not a size",
            BrowserPreferences.AddressBar.storageId to 2,
            BrowserPreferences.Homepage.storageId to "url:javascript:alert(0)",
        ))
        val preferences = BrowserPreferences(storage)
        assertEquals(100, preferences[BrowserPreferences.TextSizePercent])
        assertEquals(AddressBarPosition.BOTTOM, preferences[BrowserPreferences.AddressBar])
        assertEquals(Homepage.LemmaNewTab, preferences[BrowserPreferences.Homepage])
        assertThrows(IllegalArgumentException::class.java) { preferences.set(BrowserPreferences.TextSizePercent, 121) }
        assertEquals("not a size", storage.read()[BrowserPreferences.TextSizePercent.storageId])
    }

    @Test
    fun notifiesOnAutosaveAndUndoAndKeepsWritesAfterReopen() {
        val storage = MemoryPreferenceStorage()
        val preferences = BrowserPreferences(storage)
        val seen = mutableListOf<Pair<String, AddressBarPosition>>()
        val subscription = preferences.observe { key -> seen += key.id to preferences[BrowserPreferences.AddressBar] }
        val change = checkNotNull(preferences.set(BrowserPreferences.AddressBar, AddressBarPosition.TOP))
        assertEquals(AddressBarPosition.TOP, BrowserPreferences(storage)[BrowserPreferences.AddressBar])
        assertNull(preferences.set(BrowserPreferences.AddressBar, AddressBarPosition.TOP))
        assertTrue(change.undo())
        assertFalse(change.undo())
        assertEquals(AddressBarPosition.BOTTOM, BrowserPreferences(storage)[BrowserPreferences.AddressBar])
        assertEquals(listOf("addressBarPosition" to AddressBarPosition.TOP, "addressBarPosition" to AddressBarPosition.BOTTOM), seen)
        subscription.close()
        preferences.set(BrowserPreferences.AddressBar, AddressBarPosition.TOP)
        assertEquals(2, seen.size)
    }

    @Test
    fun undoNeverOverwritesALaterChangeToTheSamePreference() {
        val preferences = BrowserPreferences(MemoryPreferenceStorage())
        val stale = checkNotNull(preferences.set(BrowserPreferences.AddressBar, AddressBarPosition.TOP))
        preferences.set(BrowserPreferences.AddressBar, AddressBarPosition.BOTTOM)
        val latest = checkNotNull(preferences.set(BrowserPreferences.AddressBar, AddressBarPosition.TOP))
        preferences.set(BrowserPreferences.ForceEnableZoom, true)
        assertFalse(stale.undo())
        assertTrue(latest.undo())
        assertEquals(AddressBarPosition.BOTTOM, preferences[BrowserPreferences.AddressBar])
        assertTrue(preferences[BrowserPreferences.ForceEnableZoom])
    }

    @Test
    fun customSearchAndHomepageRoundTripWithoutCredentialOrQueryInjection() {
        assertNull(SearchEngine.Custom.parse("https://%s.example.test/"))
        assertNull(SearchEngine.Custom.parse("https://example.test/#%s"))
        assertNull(SearchEngine.Custom.parse("https://example.test/?a=%s&b=%s"))
        assertNull(SearchEngine.Custom.parse("https://owner@search.example.test/?q=%s"))
        assertNull(Homepage.Url.parse("https://owner:password@example.test/"))
        assertNull(SecureDnsMode.Provider.parse("http://dns.example.test/"))
        val storage = MemoryPreferenceStorage()
        val preferences = BrowserPreferences(storage)
        val engine = checkNotNull(SearchEngine.Custom.parse("https://search.example.test/?q=%s&src=fixture"))
        val homepage = checkNotNull(Homepage.Url.parse("https://example.test/page?section=first"))
        val secureDns = checkNotNull(SecureDnsMode.Provider.parse("https://dns.example.test/dns-query"))
        preferences.set(BrowserPreferences.SearchEngine, engine)
        preferences.set(BrowserPreferences.Homepage, homepage)
        preferences.set(BrowserPreferences.SecureDns, secureDns)
        preferences.set(BrowserPreferences.ReadingLanguages, setOf("EN-us", "hi-in"))
        val reopened = BrowserPreferences(storage)
        assertEquals(engine, reopened[BrowserPreferences.SearchEngine])
        assertEquals("https://search.example.test/?q=a%26scope%3Dall+%E0%A4%A8&src=fixture", engine.searchUrl("a&scope=all न"))
        assertEquals(homepage, reopened[BrowserPreferences.Homepage])
        assertEquals(secureDns, reopened[BrowserPreferences.SecureDns])
        assertEquals(setOf("en-US", "hi-IN"), reopened[BrowserPreferences.ReadingLanguages])
    }
}

internal class MemoryPreferenceStorage(initial: Map<String, Any?> = emptyMap()) : BrowserPreferenceStorage {
    private val values = initial.toMutableMap()

    override fun read(): Map<String, Any?> = values.toMap()

    override fun write(values: Map<String, Any>) {
        this.values.putAll(values)
    }
}
