// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.profiles.TabProfileKind

/** B43 · the browser menus in the v12 look (frames v9-b05 menu, v9-b06 link menu, v9-b07 image menu). */
class V12MenuSheetTest {
    @Test fun contextMenuFitsItsRowsBeforeItNeedsScrolling() {
        assertEquals(636, v12ContextMenuHeight(636, 780, expanded = false))
        assertEquals(578, v12ContextMenuHeight(578, 780, expanded = false))
        assertEquals(400, v12ContextMenuHeight(636, 400, expanded = false))
        assertEquals(780, v12ContextMenuHeight(636, 780, expanded = true))
        assertEquals(1, v12ContextMenuHeight(636, 0, expanded = false))
    }

    @Test fun thePageMenuRowsDrawTheFramesIcons() {
        val frame = mapOf(
            MenuIds.Forward to V12Icon.ARROW_RIGHT, MenuIds.Bookmark to V12Icon.STAR, MenuIds.DownloadPage to V12Icon.DOWNLOAD,
            MenuIds.SiteInformation to V12Icon.SITE, MenuIds.Reload to V12Icon.RELOAD,
            MenuIds.NewTab to V12Icon.PLUS, MenuIds.NewPrivateTab to V12Icon.PRIVATE, MenuIds.OpenPageInMiniBrowser to V12Icon.MINI,
            MenuIds.Bookmarks to V12Icon.STAR, MenuIds.History to V12Icon.HISTORY, MenuIds.Downloads to V12Icon.DOWNLOAD,
            MenuIds.ReadingList to V12Icon.READING, MenuIds.RecentTabs to V12Icon.LAYERS,
            MenuIds.SharePage to V12Icon.SHARE, MenuIds.FindInPage to V12Icon.SEARCH, MenuIds.PageTranslate to V12Icon.TRANSLATE,
            MenuIds.PageListen to V12Icon.LISTEN, MenuIds.ReaderView to V12Icon.READER, MenuIds.Zoom to V12Icon.ZOOM,
            MenuIds.DesktopSite to V12Icon.DESKTOP, MenuIds.AskAboutPage to V12Icon.ASK, MenuIds.Settings to V12Icon.LIST,
            MenuIds.BackToWorkspace to V12Icon.EXTERNAL,
        )
        frame.forEach { (id, icon) -> assertEquals(id, icon, v12MenuIcon(id)) }
    }

    @Test fun theProfileAwareRowsUseTheDestinationInsteadOfTheLegacyPrivateIcon() {
        assertEquals(V12Icon.PLUS, v12MenuIcon(MenuIds.NewTab, TabProfileKind.PRIVATE))
        assertEquals(V12Icon.PLUS, v12MenuIcon(MenuIds.NewPrivateTab, TabProfileKind.PERSONAL))
        assertEquals(V12Icon.PRIVATE, v12MenuIcon(MenuIds.NewPrivateTab, TabProfileKind.PRIVATE))
        assertEquals(V12Icon.PLUS, v12MenuIcon(MenuIds.OpenLinkPersonalTab, TabProfileKind.PERSONAL))
        assertEquals(V12Icon.PRIVATE, v12MenuIcon(MenuIds.OpenLinkPrivateTab, TabProfileKind.PRIVATE))
    }

    @Test fun theLinkAndImageMenuRowsDrawTheFramesIcons() {
        val frame = mapOf(
            MenuIds.OpenLinkNewTab to V12Icon.PLUS, MenuIds.OpenLinkInGroup to V12Icon.GROUP,
            MenuIds.OpenLinkPrivateTab to V12Icon.PRIVATE, MenuIds.OpenLinkInMiniBrowser to V12Icon.MINI,
            MenuIds.PreviewLink to V12Icon.PREVIEW, MenuIds.CopyLink to V12Icon.COPY, MenuIds.ShareLink to V12Icon.SHARE,
            MenuIds.DownloadLink to V12Icon.DOWNLOAD, MenuIds.AskAboutLink to V12Icon.ASK, MenuIds.AddToReadingList to V12Icon.READING,
            MenuIds.OpenImageNewTab to V12Icon.PLUS, MenuIds.DownloadImage to V12Icon.DOWNLOAD, MenuIds.CopyImage to V12Icon.COPY,
            MenuIds.ShareImage to V12Icon.SHARE, MenuIds.SearchImage to V12Icon.CAMERA, MenuIds.AskAboutImage to V12Icon.ASK,
            MenuIds.FindImageSource to V12Icon.SCAN, MenuIds.SaveToLemma to V12Icon.INBOX,
        )
        frame.forEach { (id, icon) -> assertEquals(id, icon, v12MenuIcon(id)) }
    }

    @Test fun everyReservedRowHasAnIcon() {
        val ids = MenuIds::class.java.declaredFields.filter { it.type == String::class.java }.map { it.get(null) as String }
        assertTrue(ids.size > 60)
        ids.forEach { id -> assertNotNull("No v12 icon for $id", v12MenuIcon(id)) }
        // An extension's own row has no icon of ours; it shows its label alone.
        assertNull(v12MenuIcon("extension.example"))
    }

    @Test fun theClaudeRowsTakeTheInfoInkAndNoOthers() {
        listOf(MenuIds.AskAboutPage, MenuIds.AskAboutLink, MenuIds.AskAboutImage, MenuIds.FindImageSource, MenuIds.SelectionAsk)
            .forEach { assertTrue(it, it in v12ClaudeMenuIds) }
        listOf(MenuIds.OpenLinkNewTab, MenuIds.CopyLink, MenuIds.SaveToLemma, MenuIds.Settings, MenuIds.BackToWorkspace)
            .forEach { assertFalse(it, it in v12ClaudeMenuIds) }
    }

    @Test fun theSheetsTakeTheFramesTitles() {
        assertEquals(R.string.b43_link_options, v12MenuTitle(R.string.browser_link_menu))
        assertEquals(R.string.b43_image_options, v12MenuTitle(R.string.browser_image_menu))
        assertEquals(R.string.b43_video_options, v12MenuTitle(R.string.browser_video_menu))
        assertEquals(R.string.b43_audio_options, v12MenuTitle(R.string.browser_audio_menu))
        assertEquals(R.string.browser_menu_title, v12MenuTitle(R.string.browser_menu_title))
        assertEquals(R.string.b43_private_menu_title, v12MenuTitle(R.string.browser_menu_title, private = true))
        assertEquals(R.string.browser_search_image, v12MenuTitle(R.string.browser_search_image, private = true))
    }

    @Test fun theSubjectCardShowsTheLinkOrTheImage() {
        val same: (String) -> String = { it }
        assertEquals(
            "guide to orchid potting mix" to "https://understory.garden/guides/potting-mix",
            v12MenuSubject(MenuHeader(R.string.browser_link_menu, "guide to orchid potting mix",
                "https://understory.garden/guides/potting-mix"), same),
        )
        assertEquals(
            "understory.garden" to "https://understory.garden/guides/potting-mix",
            v12MenuSubject(MenuHeader(R.string.browser_link_menu, " ", "https://understory.garden/guides/potting-mix"), same),
        )
        assertEquals(
            "steel-kettle-1800ml-front.jpg" to "cdn.kettlecraft.in",
            v12MenuSubject(MenuHeader(R.string.browser_image_menu, null,
                "https://cdn.kettlecraft.in/p/steel-kettle-1800ml-front.jpg"), same),
        )
        assertEquals(
            "A steel kettle" to "cdn.kettlecraft.in",
            v12MenuSubject(MenuHeader(R.string.browser_image_menu, "A steel kettle",
                "https://cdn.kettlecraft.in/p/steel-kettle-1800ml-front.jpg"), same),
        )
        assertNull(v12MenuSubject(MenuHeader(R.string.browser_menu_title), same))
    }
}
