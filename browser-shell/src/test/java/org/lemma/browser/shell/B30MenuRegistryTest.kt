// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.profiles.OpenSource
import org.lemma.browser.shell.profiles.ProfileLinkActions
import org.lemma.browser.shell.profiles.ProfileLinkTarget
import org.lemma.browser.shell.profiles.TabProfileKind

class B30MenuRegistryTest {
    private val page = MenuContext(MenuTarget.PAGE, isPrivate = false, url = "https://example.invalid/lesson", title = "Lesson")
    private val link = page.copy(target = MenuTarget.LINK, linkUrl = "https://example.invalid/source", linkText = "Original source")
    private val image = page.copy(target = MenuTarget.IMAGE, imageUrl = "https://example.invalid/figure.png")
    private val media = page.copy(
        target = MenuTarget.MEDIA,
        mediaUrl = "https://example.invalid/lecture.mp4",
        mediaSource = MenuMediaSource.DIRECT_FILE,
    )
    private val selection = page.copy(target = MenuTarget.SELECTION, quote = "A selected sentence.")

    @Test fun missingHandlersLeaveNoRowsOrCallableActions() {
        val registry = MenuRegistry()
        listOf(page.copy(mediaPage = true), link, image, media, selection).forEach { context ->
            assertTrue(registry.actions(context).isEmpty())
        }
        assertFalse(registry.perform(MenuIds.QuickDelete, page))
        assertFalse(registry.perform(MenuIds.SelectionAsk, selection))
        assertFalse(registry.perform(MenuIds.SelectionExplain, selection))
        assertFalse(registry.perform(MenuIds.SelectionDefine, selection))
        assertFalse(registry.perform(MenuIds.MakeCard, selection))
        assertFalse(registry.perform(MenuIds.MediaCopyAddress, media))

        registry.register(MenuIds.DownloadPage) { }
        registry.host.highlight = { }
        assertEquals(listOf(MenuIds.DownloadPage), registry.ids(page))
        assertEquals(listOf(MenuIds.Highlight), registry.ids(selection))
        assertTrue(registry.ids(link).isEmpty())
    }

    @Test fun pageRowsFollowTheSpecifiedOrderAndMediaPageGate() {
        val registry = fullRegistry()
        val context = page.copy(mediaPage = true)
        assertEquals(
            listOf(
                MenuIds.Forward, MenuIds.Bookmark, MenuIds.DownloadPage, MenuIds.SiteInformation, MenuIds.Reload,
                MenuIds.NewTab, MenuIds.NewPrivateTab, MenuIds.OpenPageInMiniBrowser,
                MenuIds.Bookmarks, MenuIds.History, MenuIds.Downloads, MenuIds.ReadingList, MenuIds.RecentTabs,
                MenuIds.SharePage, MenuIds.FindInPage, MenuIds.PagePictureInPicture, MenuIds.PageTranslate,
                MenuIds.PageListen, MenuIds.ReaderView, MenuIds.Zoom, MenuIds.DesktopSite, MenuIds.Print,
                MenuIds.AddToHomeScreen, MenuIds.OpenInApp,
                MenuIds.AskAboutPage, MenuIds.DrawToAsk, MenuIds.ResearchThis, MenuIds.WatchWithClaude,
                MenuIds.LetClaudeDrive, MenuIds.PageSaveOptions, MenuIds.WhatClaudeSaw,
                MenuIds.PinnedAnswers, MenuIds.BrowsingMemories, MenuIds.DriveTasks, MenuIds.Settings,
                MenuIds.BackToWorkspace, MenuIds.QuickDelete,
            ),
            registry.ids(context),
        )
        assertEquals(
            listOf(
                MenuGroup.ICONS, MenuGroup.TABS, MenuGroup.YOUR_BROWSING, MenuGroup.THIS_PAGE,
                MenuGroup.WITH_CLAUDE, MenuGroup.LEMMA, MenuGroup.QUICK_DELETE,
            ),
            registry.actions(context).map(MenuAction::group).distinct(),
        )
        assertFalse(registry.isAvailable(MenuIds.PageSaveOptions, page))
        assertFalse(registry.perform(MenuIds.PageSaveOptions, page))
        assertTrue(registry.isAvailable(MenuIds.MediaSaveOptions, media))
    }

    @Test fun v12OverflowHasOnlyTheSettledBrowserActionsInOrder() {
        val registry = fullRegistry()
        val offered = registry.actions(page.copy(mediaPage = true))
        val expected = listOf(MenuIds.Forward, MenuIds.Reload, MenuIds.Bookmark, MenuIds.DownloadPage,
            MenuIds.NewTab, MenuIds.NewPrivateTab, MenuIds.FindInPage, MenuIds.History, MenuIds.Downloads,
            MenuIds.SharePage, MenuIds.DesktopSite, MenuIds.Settings)
        assertEquals(expected, V12BrowserOverflow.actions(offered).map(MenuAction::id))
        assertTrue(offered.any { it.group == MenuGroup.WITH_CLAUDE })
        val privateActions = registry.actions(page.copy(isPrivate = true))
        assertEquals(expected.filter { id -> privateActions.any { it.id == id } },
            V12BrowserOverflow.actions(privateActions).map(MenuAction::id))
        assertEquals(emptyList<MenuAction>(), V12BrowserOverflow.actions(emptyList()))
        val partial = offered.filter { it.id == MenuIds.Reload || it.id == MenuIds.AskAboutPage }
        assertEquals(listOf(MenuIds.Reload), V12BrowserOverflow.actions(partial).map(MenuAction::id))
    }

    @Test fun v12MoreToolsIsSyntheticOrderedAndKeepsTheRegistryIntact() {
        val registry = fullRegistry()
        val context = page.copy(mediaPage = true)
        val offered = registry.actions(context)
        val expectedFirst = listOf(MenuIds.Forward, MenuIds.Reload, MenuIds.Bookmark, MenuIds.DownloadPage,
            MenuIds.NewTab, MenuIds.NewPrivateTab, MenuIds.FindInPage, MenuIds.History, MenuIds.Downloads,
            MenuIds.SharePage, MenuIds.DesktopSite, MenuIds.MoreTools, MenuIds.Settings)
        val expectedMore = listOf(MenuIds.Bookmarks, MenuIds.ReadingList, MenuIds.RecentTabs,
            MenuIds.OpenPageInMiniBrowser, MenuIds.PageTranslate, MenuIds.PageListen, MenuIds.ReaderView,
            MenuIds.PagePictureInPicture, MenuIds.Zoom, MenuIds.Print, MenuIds.AddToHomeScreen, MenuIds.OpenInApp,
            MenuIds.PinnedAnswers, MenuIds.BrowsingMemories, MenuIds.DriveTasks, MenuIds.QuickDelete)
        assertEquals(expectedFirst, V12BrowserOverflow.pageOneIds(offered))
        assertEquals(expectedMore, V12BrowserOverflow.moreActions(offered).map(MenuAction::id))
        val rendered = V12BrowserOverflow.actions(offered) + V12BrowserOverflow.moreActions(offered)
        assertFalse(rendered.any { it.group == MenuGroup.WITH_CLAUDE })
        val claudeIds = listOf(MenuIds.AskAboutPage, MenuIds.DrawToAsk, MenuIds.ResearchThis,
            MenuIds.WatchWithClaude, MenuIds.LetClaudeDrive, MenuIds.PageSaveOptions, MenuIds.WhatClaudeSaw)
        assertTrue(offered.map(MenuAction::id).containsAll(claudeIds))
        assertTrue(claudeIds.none { id -> id in expectedFirst || id in expectedMore })
        assertFalse(registry.isAvailable(MenuIds.MoreTools, context))
        assertFalse(registry.perform(MenuIds.MoreTools, context))

        val private = registry.actions(context.copy(isPrivate = true))
        assertEquals(listOf(MenuIds.Forward, MenuIds.Reload, MenuIds.Bookmark, MenuIds.DownloadPage,
            MenuIds.NewTab, MenuIds.NewPrivateTab, MenuIds.FindInPage, MenuIds.SharePage,
            MenuIds.DesktopSite, MenuIds.MoreTools), V12BrowserOverflow.pageOneIds(private))
        assertEquals(listOf(MenuIds.PageTranslate, MenuIds.PageListen, MenuIds.ReaderView, MenuIds.Zoom,
            MenuIds.Print, MenuIds.OpenInApp), V12BrowserOverflow.moreActions(private).map(MenuAction::id))
        assertFalse(private.any { it.group == MenuGroup.WITH_CLAUDE })

        val partial = offered.filter { it.id in listOf(MenuIds.Settings, MenuIds.Reload, MenuIds.Zoom, MenuIds.WatchWithClaude) }
        assertEquals(listOf(MenuIds.Reload, MenuIds.MoreTools, MenuIds.Settings), V12BrowserOverflow.pageOneIds(partial))
        assertEquals(listOf(MenuIds.Zoom), V12BrowserOverflow.moreActions(partial).map(MenuAction::id))
        val noMore = partial.filterNot { it.id == MenuIds.Zoom }
        assertEquals(listOf(MenuIds.Reload, MenuIds.Settings), V12BrowserOverflow.pageOneIds(noMore))
        assertTrue(V12BrowserOverflow.moreActions(noMore).isEmpty())
        assertEquals(emptyList<String>(), V12BrowserOverflow.pageOneIds(emptyList()))

        // Projection does not reorder or remove the legacy registry rows or their callbacks.
        assertEquals(offered.map(MenuAction::id), registry.ids(context))
        assertEquals(listOf(MenuGroup.ICONS, MenuGroup.TABS, MenuGroup.YOUR_BROWSING, MenuGroup.THIS_PAGE,
            MenuGroup.WITH_CLAUDE, MenuGroup.LEMMA, MenuGroup.QUICK_DELETE), registry.actions(context).map(MenuAction::group).distinct())
        var zoomCalls = 0
        registry.register(MenuIds.Zoom) { zoomCalls++ }
        V12BrowserOverflow.moreActions(registry.actions(context)).single { it.id == MenuIds.Zoom }.handler(context)
        assertEquals(1, zoomCalls)
    }

    @Test fun v12SelectionFrameOrderPreservesEveryLiveActionAndLegacyOrder() {
        val registry = fullRegistry()
        val legacy = listOf(MenuIds.SelectionCopy, MenuIds.SelectionSearch, MenuIds.SelectionAsk, MenuIds.SelectionExplain,
            MenuIds.SelectionTranslate, MenuIds.SelectionDefine, MenuIds.Highlight, MenuIds.MakeCard,
            MenuIds.SelectionShare, MenuIds.SelectionSelectAll)
        val frame = listOf(MenuIds.SelectionCopy, MenuIds.SelectionSearch, MenuIds.SelectionAsk, MenuIds.SelectionExplain,
            MenuIds.SelectionTranslate, MenuIds.Highlight, MenuIds.MakeCard, MenuIds.SelectionDefine,
            MenuIds.SelectionShare, MenuIds.SelectionSelectAll)
        val extension = MenuAction("selection.fixture-extra", MenuGroup.SELECTION, "Extra") { }
        registry.register(MenuTarget.SELECTION, extension)
        assertEquals(legacy + extension.id, registry.ids(selection))
        assertEquals(legacy + extension.id, registry.actions(selection, v12Look = false).map(MenuAction::id))
        val v12 = registry.actions(selection, v12Look = true)
        assertEquals(frame + extension.id, v12.map(MenuAction::id))
        assertEquals(v12.map(MenuAction::id), V12SelectionBar.rows(registry.ids(selection)).flatten())

        val private = selection.copy(isPrivate = true)
        assertEquals(listOf(MenuIds.SelectionCopy, MenuIds.SelectionSearch, MenuIds.SelectionTranslate,
            MenuIds.SelectionShare, MenuIds.SelectionSelectAll), registry.actions(private, v12Look = true).map(MenuAction::id))
        for (context in listOf(page, link, image, media)) {
            assertEquals(registry.ids(context), registry.actions(context, v12Look = true).map(MenuAction::id))
        }
        val requests = mutableListOf<MenuAskRequest>()
        registry.host.askAbout = { requests += it }
        for (id in listOf(MenuIds.SelectionAsk, MenuIds.SelectionExplain, MenuIds.SelectionDefine)) {
            registry.actions(selection, v12Look = true).single { it.id == id }.handler(selection)
        }
        assertEquals(listOf(MenuAskIntent.ASK, MenuAskIntent.EXPLAIN, MenuAskIntent.DEFINE)
            .map { MenuAskRequest(selection, it) }, requests)
    }

    @Test fun pagePictureInPictureDispatchesWithoutAMediaElement() {
        val pinned = mutableListOf<MenuContext>()
        val registry = MenuRegistry().apply { register(MenuIds.PagePictureInPicture) { pinned += it } }
        val row = registry.actions(page).single()
        assertEquals("Picture-in-picture", row.label)
        row.handler(page)
        assertFalse(registry.perform(row.id, media))
        assertFalse(registry.perform(row.id, page.copy(isPrivate = true)))
        assertEquals(listOf(page), pinned)
    }

    @Test fun privateMenusExcludePersonalGroupsAndHooksEvenWhenRegistered() {
        val registry = fullRegistry()
        val privatePage = page.copy(isPrivate = true, mediaPage = true)
        assertEquals(
            listOf(
                MenuIds.Forward, MenuIds.Bookmark, MenuIds.DownloadPage, MenuIds.SiteInformation, MenuIds.Reload,
                MenuIds.NewTab, MenuIds.NewPrivateTab, MenuIds.SharePage, MenuIds.FindInPage, MenuIds.PageTranslate,
                MenuIds.PageListen, MenuIds.ReaderView, MenuIds.Zoom, MenuIds.DesktopSite, MenuIds.Print, MenuIds.OpenInApp,
                MenuIds.BackToWorkspace,
            ),
            registry.ids(privatePage),
        )
        assertEquals(
            listOf(MenuGroup.ICONS, MenuGroup.TABS, MenuGroup.THIS_PAGE, MenuGroup.WORKSPACE),
            registry.actions(privatePage).map(MenuAction::group).distinct(),
        )
        listOf(
            link to listOf(MenuIds.OpenLinkInMiniBrowser, MenuIds.PreviewLink, MenuIds.AskAboutLink, MenuIds.AddToReadingList),
            image to listOf(MenuIds.AskAboutImage, MenuIds.FindImageSource, MenuIds.SaveToLemma),
            media to listOf(MenuIds.AskAboutMoment, MenuIds.MediaSaveMoment, MenuIds.MediaSaveOptions),
            selection to listOf(
                MenuIds.SelectionAsk, MenuIds.SelectionExplain, MenuIds.SelectionDefine, MenuIds.Highlight, MenuIds.MakeCard,
            ),
        ).forEach { (personal, forbidden) ->
            val private = personal.copy(isPrivate = true)
            assertEquals(registry.ids(personal) - forbidden.toSet(), registry.ids(private))
            forbidden.forEach { assertFalse(registry.perform(it, private)) }
        }
        assertFalse(registry.perform(MenuIds.AskAboutPage, privatePage))
        assertFalse(registry.perform(MenuIds.QuickDelete, privatePage))
    }

    @Test fun contextAndSelectionRowsFollowTheirTargetOrders() {
        val registry = fullRegistry()
        listOf(
            link to listOf(
                MenuIds.OpenLinkNewTab, MenuIds.OpenLinkInGroup, MenuIds.OpenLinkPrivateTab, MenuIds.OpenLinkInMiniBrowser,
                MenuIds.PreviewLink, MenuIds.CopyLink, MenuIds.CopyLinkText, MenuIds.ShareLink, MenuIds.DownloadLink,
                MenuIds.AskAboutLink, MenuIds.AddToReadingList,
            ),
            image to listOf(
                MenuIds.OpenImageNewTab, MenuIds.DownloadImage, MenuIds.CopyImage, MenuIds.ShareImage,
                MenuIds.SearchImage, MenuIds.AskAboutImage, MenuIds.FindImageSource, MenuIds.SaveToLemma,
            ),
            media to listOf(
                MenuIds.MediaPictureInPicture, MenuIds.AskAboutMoment, MenuIds.MediaSaveMoment, MenuIds.MediaSaveOptions,
                MenuIds.MediaCopyAddress, MenuIds.MediaLoop, MenuIds.MediaShowControls,
            ),
            selection to listOf(
                MenuIds.SelectionCopy, MenuIds.SelectionSearch, MenuIds.SelectionAsk, MenuIds.SelectionExplain,
                MenuIds.SelectionTranslate, MenuIds.SelectionDefine, MenuIds.Highlight, MenuIds.MakeCard,
                MenuIds.SelectionShare, MenuIds.SelectionSelectAll,
            ),
        ).forEach { (context, expected) -> assertEquals(context.target.name, expected, registry.ids(context)) }

        assertEquals(
            listOf(MenuImageSearchProvider.GOOGLE_LENS, MenuImageSearchProvider.BING, MenuImageSearchProvider.TINEYE, MenuImageSearchProvider.YANDEX),
            MenuImageSearchProvider.ordered(),
        )
        assertEquals(
            listOf(MenuImageSearchProvider.TINEYE, MenuImageSearchProvider.GOOGLE_LENS, MenuImageSearchProvider.BING, MenuImageSearchProvider.YANDEX),
            MenuImageSearchProvider.ordered(MenuImageSearchProvider.TINEYE),
        )
    }

    @Test fun studySelectionDispatchUsesOnlyTheQuoteUrlAndTitle() {
        val cards = mutableListOf<MenuQuote>()
        val highlights = mutableListOf<MenuQuote>()
        val asks = mutableListOf<MenuAskRequest>()
        val registry = MenuRegistry(MenuHost().apply {
            makeCard = { cards += it }
            highlight = { highlights += it }
            askAbout = { asks += it }
        })
        val context = selection.copy(quote = "  <b>Quoted text</b>\n", linkText = "Unrelated page data")
        val expected = MenuQuote("  <b>Quoted text</b>\n", "https://example.invalid/lesson", "Lesson")

        assertTrue(registry.perform(MenuIds.MakeCard, context))
        assertEquals(listOf(expected), cards)
        assertTrue(highlights.isEmpty())
        assertTrue(registry.perform(MenuIds.Highlight, context))
        assertEquals(listOf(expected), highlights)
        assertEquals(listOf(expected), cards)
        assertTrue(asks.isEmpty())
        assertFalse(registry.perform(MenuIds.MakeCard, context.copy(url = null)))
        assertFalse(registry.perform(MenuIds.Highlight, context.copy(quote = " ")))
        assertFalse(registry.perform(MenuIds.MakeCard, link.copy(quote = context.quote)))

        assertTrue(registry.perform(MenuIds.SelectionAsk, context))
        assertTrue(registry.perform(MenuIds.SelectionExplain, context))
        assertTrue(registry.perform(MenuIds.SelectionDefine, context))
        assertEquals(
            listOf(MenuAskIntent.ASK, MenuAskIntent.EXPLAIN, MenuAskIntent.DEFINE).map { MenuAskRequest(context, it) },
            asks,
        )
    }

    @Test fun quickDeleteCallsTheCurrentHostOnceWithFifteenMinutes() {
        val minutes = mutableListOf<Int>()
        val registry = MenuRegistry(MenuHost().apply { clearData = { minutes += it } })
        val row = registry.actions(page).single()
        assertEquals(MenuIds.QuickDelete, row.id)
        assertEquals("Last 15 minutes", row.label)
        assertTrue(registry.perform(row.id, page))
        assertEquals(listOf(15), minutes)
        registry.host.clearData = null
        row.handler(page)
        assertFalse(registry.isAvailable(row.id, page))
        assertEquals(listOf(15), minutes)
    }

    @Test fun onlyVerifiedDirectHttpMediaAddressesCanBeCopied() {
        val clipboard = mutableListOf<String?>()
        val registry = MenuRegistry().apply { register(MenuIds.MediaCopyAddress) { clipboard += it.mediaUrl } }
        assertEquals(listOf(MenuIds.MediaCopyAddress), registry.ids(media))
        assertTrue(registry.perform(MenuIds.MediaCopyAddress, media))
        assertEquals(listOf(media.mediaUrl), clipboard)

        val blocked = listOf(
            media.copy(mediaSource = MenuMediaSource.STREAM),
            media.copy(mediaSource = MenuMediaSource.PROTECTED),
            media.copy(mediaSource = MenuMediaSource.UNKNOWN),
            media.copy(mediaUrl = "https://example.invalid/live.m3u8?file=lecture.mp4"),
            media.copy(mediaUrl = "https://example.invalid/chunk.m4s"),
            media.copy(mediaUrl = "blob:https://example.invalid/lecture.mp4"),
            media.copy(mediaUrl = "https://user:password@example.invalid/lecture.mp4"),
            media.copy(mediaUrl = "file:///lecture.mp4"),
            media.copy(mediaUrl = "javascript:lecture.mp4"),
            media.copy(mediaUrl = null),
        )
        blocked.forEach { context ->
            assertTrue(registry.ids(context).isEmpty())
            assertFalse(registry.perform(MenuIds.MediaCopyAddress, context))
        }
        assertEquals(listOf(media.mediaUrl), clipboard)
        assertEquals(MenuMediaSource.UNKNOWN, MenuMediaSource.fromUrl("https://example.invalid/CLIP.MP4?cache=1"))
        assertEquals(MenuMediaSource.UNKNOWN, MenuMediaSource.fromUrl("https://example.invalid/talk.ogg", "audio/ogg"))
        assertEquals(
            MenuMediaSource.DIRECT_FILE,
            MenuMediaSource.fromUrl(media.mediaUrl, "video/mp4", isVerifiedDirectFile = true),
        )
        assertEquals(
            MenuMediaSource.DIRECT_FILE,
            MenuMediaSource.fromUrl("https://example.invalid/media", isVerifiedDirectFile = true),
        )
        assertEquals(MenuMediaSource.STREAM, MenuMediaSource.fromUrl("https://example.invalid/manifest.mpd"))
        assertEquals(MenuMediaSource.STREAM, MenuMediaSource.fromUrl(media.mediaUrl, "application/vnd.apple.mpegurl; charset=utf-8"))
        assertEquals(
            MenuMediaSource.PROTECTED,
            MenuMediaSource.fromUrl(media.mediaUrl, isProtected = true, isVerifiedDirectFile = true),
        )
        assertEquals(MenuMediaSource.UNKNOWN, MenuMediaSource.fromUrl("https://example.invalid/unknown"))
        assertEquals(MenuMediaSource.UNKNOWN, MenuMediaSource.fromUrl(media.mediaUrl, "text/html"))
    }

    @Test fun aRenderedRowRechecksTheLiveRegistrationAndContextOnClick() {
        val registry = MenuRegistry()
        val calls = mutableListOf<String>()
        registry.host.askAbout = { calls += "old Companion" }
        val oldRow = registry.actions(selection).first { it.id == MenuIds.SelectionAsk }
        registry.host.askAbout = null
        assertFalse(oldRow.visible(selection))
        oldRow.handler(selection)
        assertTrue(calls.isEmpty())

        registry.host.askAbout = { calls += "attached Companion" }
        oldRow.handler(selection.copy(isPrivate = true))
        oldRow.handler(link)
        assertTrue(calls.isEmpty())
        oldRow.handler(selection)
        assertEquals(listOf("attached Companion"), calls)

        registry.register(MenuIds.Zoom, visible = { it.url == page.url }) { calls += "zoom" }
        val zoom = registry.actions(page).first { it.id == MenuIds.Zoom }
        assertFalse(zoom.visible(page.copy(url = "https://example.invalid/other")))
        registry.unregister(MenuIds.Zoom)
        zoom.handler(page)
        assertEquals(listOf("attached Companion"), calls)
    }

    @Test fun extensionsUseTheirGroupOrderAndRespectPrivateGroups() {
        val registry = fullRegistry()
        val calls = mutableListOf<String>()
        val localTool = MenuAction("example.page.local", MenuGroup.THIS_PAGE, "Local tool") { calls += "local" }
        val claudeTool = MenuAction("example.page.claude", MenuGroup.WITH_CLAUDE, "Claude tool") { calls += "Claude" }
        registry.register(MenuTarget.PAGE, localTool, privateAllowed = true)
        registry.register(MenuTarget.PAGE, claudeTool, privateAllowed = true)

        val ids = registry.ids(page)
        assertEquals(ids.indexOf(MenuIds.OpenInApp) + 1, ids.indexOf(localTool.id))
        assertEquals(ids.indexOf(MenuIds.WhatClaudeSaw) + 1, ids.indexOf(claudeTool.id))
        val private = page.copy(isPrivate = true)
        assertTrue(registry.perform(localTool.id, private))
        assertFalse(registry.perform(claudeTool.id, private))
        assertEquals(listOf("local"), calls)
        assertFalse(registry.isAvailable(localTool.id, selection))

        val rendered = registry.actions(page).single { it.id == localTool.id }
        registry.unregister(localTool.id)
        rendered.handler(page)
        assertEquals(listOf("local"), calls)
    }

    @Test fun linkedPageDataRemainsLiteralAndMiniPreviewSetsItsOwnMode() {
        val registry = MenuRegistry()
        val previews = mutableListOf<MenuMiniBrowserRequest>()
        val texts = mutableListOf<String?>()
        registry.host.openInMiniBrowser = { previews += it }
        registry.register(MenuIds.CopyLinkText) { texts += it.linkText }
        registry.register(MenuIds.OpenLinkNewTab) { error("Non-web links cannot be opened by this action") }
        val unsafe = link.copy(linkUrl = "javascript:alert(1)", linkText = "<a href=\"javascript:alert(1)\">literal</a>")

        assertEquals(listOf(MenuIds.CopyLinkText), registry.ids(unsafe))
        assertTrue(registry.perform(MenuIds.CopyLinkText, unsafe))
        assertEquals(listOf(unsafe.linkText), texts)
        assertTrue(registry.perform(MenuIds.OpenLinkInMiniBrowser, link))
        assertTrue(registry.perform(MenuIds.PreviewLink, link))
        assertEquals(listOf(MenuMiniBrowserRequest(link, false), MenuMiniBrowserRequest(link, true)), previews)
    }

    @Test fun privateProfileRowsRetainRestrictionsAndDispatchGroupAndImageToTheOpener() {
        val registry = fullRegistry()
        val calls = mutableListOf<Triple<String, Boolean, TabProfileKind>>()
        ProfileLinkActions.register(registry, object : ProfileLinkTarget {
            override fun openLink(url: String, inGroup: Boolean, kind: TabProfileKind, source: OpenSource) {
                assertEquals(OpenSource.LINK, source)
                calls += Triple(url, inGroup, kind)
            }
        }) { _, _ -> true }
        for (privateMode in listOf(false, true)) {
            val kind = if (privateMode) TabProfileKind.PRIVATE else TabProfileKind.PERSONAL
            val context = link.copy(isPrivate = privateMode)
            val rows = registry.actions(context)
            assertEquals(kind, rows.single { it.id == MenuIds.OpenLinkNewTab }.destination)
            assertEquals(kind, rows.single { it.id == MenuIds.OpenLinkInGroup }.destination)
            val imageContext = image.copy(isPrivate = privateMode)
            assertEquals(kind, registry.actions(imageContext).single { it.id == MenuIds.OpenImageNewTab }.destination)
            assertTrue(registry.perform(MenuIds.OpenLinkInGroup, context))
            assertTrue(registry.perform(MenuIds.OpenImageNewTab, imageContext))
            if (privateMode) {
                for (id in listOf(MenuIds.OpenLinkInMiniBrowser, MenuIds.PreviewLink, MenuIds.AskAboutLink, MenuIds.OpenLinkPrivateTab)) {
                    assertFalse(registry.isAvailable(id, context))
                    assertFalse(registry.perform(id, context))
                }
                assertFalse(registry.isAvailable(MenuIds.AskAboutImage, imageContext))
            }
        }
        assertEquals(listOf(
            Triple(checkNotNull(link.linkUrl), true, TabProfileKind.PERSONAL),
            Triple(checkNotNull(image.imageUrl), false, TabProfileKind.PERSONAL),
            Triple(checkNotNull(link.linkUrl), true, TabProfileKind.PRIVATE),
            Triple(checkNotNull(image.imageUrl), false, TabProfileKind.PRIVATE),
        ), calls)
    }

    private fun MenuRegistry.ids(context: MenuContext): List<String> = actions(context).map(MenuAction::id)

    private fun fullRegistry(): MenuRegistry = MenuRegistry(MenuHost().apply {
        makeCard = { }
        highlight = { }
        saveToLemma = { }
        openInMiniBrowser = { }
        askAbout = { }
        saveOptions = { }
        findImageSource = { }
        researchThis = { }
        watchWithClaude = { }
        letClaudeDrive = { }
        whatClaudeSaw = { }
        backToWorkspace = { }
        clearData = { }
    }).apply {
        listOf(
            MenuIds.Forward, MenuIds.Bookmark, MenuIds.DownloadPage, MenuIds.SiteInformation, MenuIds.Reload,
            MenuIds.NewTab, MenuIds.NewPrivateTab, MenuIds.Bookmarks, MenuIds.History, MenuIds.Downloads,
            MenuIds.ReadingList, MenuIds.RecentTabs, MenuIds.SharePage, MenuIds.FindInPage, MenuIds.PagePictureInPicture,
            MenuIds.PageTranslate, MenuIds.PageListen, MenuIds.ReaderView, MenuIds.Zoom, MenuIds.DesktopSite, MenuIds.Print,
            MenuIds.AddToHomeScreen, MenuIds.OpenInApp, MenuIds.DrawToAsk, MenuIds.PinnedAnswers,
            MenuIds.BrowsingMemories, MenuIds.DriveTasks, MenuIds.Settings, MenuIds.OpenLinkNewTab,
            MenuIds.OpenLinkInGroup, MenuIds.OpenLinkPrivateTab, MenuIds.CopyLink, MenuIds.CopyLinkText, MenuIds.ShareLink,
            MenuIds.DownloadLink, MenuIds.AddToReadingList, MenuIds.OpenImageNewTab, MenuIds.DownloadImage,
            MenuIds.CopyImage, MenuIds.ShareImage, MenuIds.SearchImage, MenuIds.MediaPictureInPicture,
            MenuIds.MediaSaveMoment, MenuIds.MediaCopyAddress, MenuIds.MediaLoop, MenuIds.MediaShowControls,
            MenuIds.SelectionCopy, MenuIds.SelectionSearch, MenuIds.SelectionTranslate, MenuIds.SelectionShare,
            MenuIds.SelectionSelectAll,
        ).forEach { id -> register(id) { } }
    }
}
