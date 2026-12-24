// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.lemma.browser.shell.profiles.TabProfileKind
import org.lemma.browser.core.R as Signs

/** Kotlin `by` does not forward Java interface default methods. Preserve every engine callback. */
internal fun <T : Any> menuDelegate(type: Class<T>, original: T, overrides: T): T {
    val implementations = overrides.javaClass.declaredMethods.filterNot { it.isSynthetic }
    return checkNotNull(type.cast(java.lang.reflect.Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { proxy, method, args ->
        when {
            method.name == "equals" && method.parameterTypes.contentEquals(arrayOf(Any::class.java)) -> proxy === args?.firstOrNull()
            method.name == "hashCode" && method.parameterCount == 0 -> System.identityHashCode(proxy)
            else -> {
                val replacement = implementations.firstOrNull { it.name == method.name && it.parameterTypes.contentEquals(method.parameterTypes) }
                try {
                    if (replacement != null) {
                        replacement.isAccessible = true
                        replacement.invoke(overrides, *(args ?: emptyArray()))
                    } else method.invoke(original, *(args ?: emptyArray()))
                } catch (error: java.lang.reflect.InvocationTargetException) {
                    throw error.targetException
                }
            }
        }
    }))
}

internal class MenuBookmarkState {
    var saved: Boolean? = null
        private set
    fun loaded(value: Boolean) { saved = value }
    fun requestedValue(): Boolean? = saved?.not()
}

/** A context event can open one sheet; subsequent state replies cannot rearm that gesture. */
internal class MenuGestureClaims<T> {
    private data class Claim(val token: String, var consumed: Boolean = false)
    private val current = mutableMapOf<T, Claim>()

    fun observe(source: T, token: String) {
        if (current[source]?.token != token) current[source] = Claim(token)
    }

    fun acceptsUpdate(source: T, token: String) = current[source]?.token == token
    fun canOpen(source: T, token: String) = current[source]?.let { it.token == token && !it.consumed } == true

    fun consume(source: T, token: String) {
        current[source]?.takeIf { it.token == token }?.consumed = true
    }

    fun forget(source: T) { current.remove(source) }
    fun clear() = current.clear()
}

/** Hold the original direct load until its session's menu delegate is bound. Only the latest load can proceed. */
internal class MenuInitialNavigation {
    private var pending: ((Boolean) -> Unit)? = null

    fun defer(decide: (Boolean) -> Unit) {
        val previous = pending
        pending = decide
        previous?.invoke(false)
    }

    fun finish(allow: Boolean) {
        val decision = pending
        pending = null
        decision?.invoke(allow)
    }
}

internal class MenuFocusHandoff(
    private val deadline: Long, private val accepted: () -> Unit, private val cancelled: () -> Unit,
) {
    private var finished = false
    /** True means the request has settled; it must not be retried or executed a second time. */
    fun advance(current: Boolean, focused: Boolean, now: Long): Boolean {
        if (finished) return true
        if (!current || now >= deadline) { finished = true; cancelled() }
        else if (focused) { finished = true; accepted() }
        return finished
    }
}

internal fun menuSameMediaElement(first: MenuContext, second: MenuContext): Boolean =
    !first.mediaElementId.isNullOrBlank() && first.mediaElementId == second.mediaElementId && first.url == second.url

internal fun menuCanEnterPictureInPicture(
    requested: String?, current: String?, elementFullscreen: Boolean, pageFullscreen: Boolean, currentPage: Boolean,
): Boolean = requested != null && requested == current && elementFullscreen && pageFullscreen && currentPage

/** No file is opened until the bounded prefix proves an allowed non-media resource. */
internal class MenuDownloadBuffer(
    private val url: String, private val mime: String, private val image: Boolean,
    private val open: () -> java.io.OutputStream,
) : AutoCloseable {
    private val prefix = java.io.ByteArrayOutputStream()
    private var sink: java.io.OutputStream? = null
    private var size = 0L
    private var failed = false

    fun write(bytes: ByteArray) {
        if (failed) throw java.io.IOException("Transfer rejected")
        size += bytes.size
        if (size > (if (image) 8 else 32) * 1024L * 1024L) {
            failed = true
            throw java.io.IOException("Transfer too large")
        }
        val output = sink
        if (output != null) output.write(bytes)
        else {
            prefix.write(bytes)
            if (prefix.size() >= 512) acceptPrefix()
        }
    }

    private fun acceptPrefix() {
        val buffered = prefix.toByteArray()
        if (!menuDownloadAllowed(url, mime, buffered.copyOf(minOf(buffered.size, 512)), image)) {
            failed = true
            prefix.reset()
            throw java.io.IOException("Unsupported or unverified media response")
        }
        val output = open()
        sink = output
        output.write(buffered)
        prefix.reset()
    }

    fun finish(): Boolean {
        if (failed || size == 0L) return false
        if (sink == null) acceptPrefix()
        sink?.flush()
        return true
    }

    override fun close() { prefix.reset(); sink?.close(); sink = null }
}

/** Context downloads do not double as an unverified media-save path. The regular download prompt still owns saving. */
internal fun menuDownloadAllowed(url: String, mime: String, prefix: ByteArray, image: Boolean): Boolean {
    if (!url.isMenuWebAddress() || prefix.isEmpty()) return false
    val type = mime.substringBefore(';').trim().lowercase()
    val path = parseMenuUri(url)?.path.orEmpty().lowercase()
    val text = prefix.toString(Charsets.ISO_8859_1)
    val start = text.removePrefix("\u00ef\u00bb\u00bf").trimStart('\uFEFF', ' ', '\r', '\n', '\t')
    val avif = type == "image/avif" && prefix.size >= 12 && text.substring(4, 8) == "ftyp" &&
        text.substring(8, 12) in setOf("avif", "avis")
    val container = prefix.size >= 8 && text.substring(4, 8) in setOf("ftyp", "moov", "mdat", "styp") ||
        text.startsWith("OggS") || text.startsWith("ID3") || text.startsWith("fLaC") ||
        text.startsWith("RIFF") && text.drop(8).startsWith("WAVE") ||
        prefix.size >= 4 && prefix.take(4).map { it.toInt() and 255 } == listOf(0x1a, 0x45, 0xdf, 0xa3)
    if (container && !avif || type.startsWith("audio/") || type.startsWith("video/") ||
        MenuMediaSource.fromUrl(url, type) == MenuMediaSource.STREAM ||
        Regex("\\.(mp4|m4a|m4v|mov|webm|wav|ogg|oga|ogv|mp3|aac|flac|wma|wmv|asf)$").containsMatchIn(path) ||
        start.startsWith("#EXTM3U", true) || Regex("<(?:[a-zA-Z0-9_]+:)?MPD(?:\\s|>)").containsMatchIn(start)
    ) return false
    val raster = text.startsWith("\u0089PNG\r\n\u001a\n") || text.startsWith("\u00ff\u00d8\u00ff") ||
        text.startsWith("GIF87a") || text.startsWith("GIF89a") ||
        text.startsWith("RIFF") && text.drop(8).startsWith("WEBP") || text.startsWith("BM")
    val svg = type == "image/svg+xml" && Regex("<svg(?:\\s|>)").containsMatchIn(start)
    if (image) return type.startsWith("image/") && (raster || avif || svg)
    // Recognize a gzip export by its DEFLATE header and reserved flags, even under a generic MIME type.
    val gzip = prefix.size >= 18 && text.startsWith("\u001f\u008b\u0008") && (prefix[3].toInt() and 0xe0) == 0
    if (raster || avif || svg || gzip || text.startsWith("%PDF-") || text.startsWith("PK\u0003\u0004")) return true
    // Unknown opaque binary is withheld, including mislabeled/protected containers.
    return (type.startsWith("text/") || type in setOf("application/json", "application/xml", "image/svg+xml", "application/octet-stream")) &&
        prefix.none { (it.toInt() and 255) < 32 && it.toInt() !in listOf(9, 10, 13) }
}

/** Peek in memory, then replay the prefix unchanged to the existing owner-confirmed save flow. */
internal fun menuCheckedDownloadBody(url: String, mime: String, input: java.io.InputStream): java.io.InputStream = try {
    val prefix = ByteArray(512)
    var size = 0
    while (size < prefix.size) {
        val count = input.read(prefix, size, prefix.size - size)
        if (count < 0) break
        if (count == 0) throw java.io.IOException("No download progress")
        size += count
    }
    val bytes = prefix.copyOf(size)
    if (!menuDownloadAllowed(url, mime, bytes, false)) throw java.io.IOException("Unverified media attachment")
    java.io.SequenceInputStream(java.io.ByteArrayInputStream(bytes), input)
} catch (failure: Exception) {
    runCatching { input.close() }
    throw failure
}

internal fun menuMediaTargetMatches(source: String?, fullscreenSource: String?, verifiedDocument: String?): Boolean =
    !source.isNullOrBlank() && source == (fullscreenSource ?: verifiedDocument)

internal fun menuMediaLoopDelayMillis(position: Double, duration: Double, rate: Double): Long? {
    if (!duration.isFinite() || duration <= 0 || !position.isFinite() || position < 0 || !rate.isFinite() || rate <= 0) {
        return null
    }
    val totalMillis = duration / rate * 1000.0
    val remainingMillis = (duration - position) / rate * 1000.0
    if (!totalMillis.isFinite() || remainingMillis >= Long.MAX_VALUE.toDouble()) return null
    // Submit the seek shortly before the media session signals an inactive end of playback.
    val leadMillis = minOf(75.0, totalMillis * 0.05)
    return (remainingMillis - leadMillis).coerceAtLeast(0.0).toLong()
}

/** The source of a menu request. Addresses and text contained in the context are page data. */
enum class MenuTarget { PAGE, LINK, IMAGE, MEDIA, SELECTION }

enum class MenuGroup {
    ICONS, TABS, YOUR_BROWSING, THIS_PAGE, WITH_CLAUDE, LEMMA, WORKSPACE, QUICK_DELETE, CONTEXT, SELECTION,
}

enum class MenuMediaKind { AUDIO, VIDEO }

enum class MenuMediaSource {
    DIRECT_FILE, STREAM, PROTECTED, UNKNOWN;

    internal fun canCopyAddress(address: String?): Boolean =
        this == DIRECT_FILE && fromUrl(address, isVerifiedDirectFile = true) == DIRECT_FILE

    companion object {
        private val streamExtensions = setOf("m3u", "m3u8", "mpd", "m4s", "cmfa", "cmfv", "ts", "ism", "isml")
        private val streamTypes = setOf(
            "application/dash+xml", "application/vnd.apple.mpegurl", "application/vnd.ms-sstr+xml",
            "application/x-mpegurl", "audio/mpegurl", "audio/x-mpegurl", "video/mp2t",
        )

        /** Direct-file access requires verified source metadata. A suffix or MIME type alone leaves it unknown. */
        fun fromUrl(
            url: String?,
            mimeType: String? = null,
            isProtected: Boolean = false,
            isVerifiedDirectFile: Boolean = false,
        ): MenuMediaSource {
            if (isProtected) return PROTECTED
            val uri = parseMenuUri(url) ?: return UNKNOWN
            val scheme = uri.scheme?.lowercase()
            val extension = uri.path?.substringAfterLast('/')?.substringAfterLast('.', "")?.lowercase()
            val type = mimeType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            if (scheme == "blob" || scheme == "mediasource" || scheme == "rtsp" || scheme == "rtmp" ||
                extension in streamExtensions || type in streamTypes
            ) return STREAM

            val directType = type.isEmpty() || type.startsWith("audio/") || type.startsWith("video/") ||
                type == "application/octet-stream" || type == "application/ogg"
            return if (isVerifiedDirectFile && uri.isMenuWebAddress() && directType) DIRECT_FILE else UNKNOWN
        }
    }
}

enum class MenuImageSearchProvider(val label: String) {
    GOOGLE_LENS("Google Lens"), BING("Bing"), TINEYE("TinEye"), YANDEX("Yandex");

    companion object {
        fun ordered(defaultProvider: MenuImageSearchProvider = GOOGLE_LENS): List<MenuImageSearchProvider> =
            listOf(defaultProvider) + entries.filter { it != defaultProvider }
    }
}

data class MenuContext(
    val target: MenuTarget,
    val isPrivate: Boolean,
    val url: String? = null,
    val title: String? = null,
    val linkUrl: String? = null,
    val linkText: String? = null,
    val imageUrl: String? = null,
    val mediaUrl: String? = null,
    val mediaSource: MenuMediaSource = MenuMediaSource.UNKNOWN,
    val quote: String? = null,
    val mediaPage: Boolean = false,
    val mediaPositionSeconds: Double? = null,
    val mediaKind: MenuMediaKind? = null,
    val bookmarkSaved: Boolean? = null,
    val targetToken: String? = null,
    val mediaElementId: String? = null,
)

/** The entire payload for Make a card and Highlight. */
data class MenuQuote(val quote: String, val url: String, val title: String)

enum class MenuAskIntent { ASK, EXPLAIN, DEFINE }

data class MenuAskRequest(val context: MenuContext, val intent: MenuAskIntent)

data class MenuMiniBrowserRequest(val context: MenuContext, val preview: Boolean)

/** Host callbacks belong to the owner UI thread. Set a callback to null to withdraw its rows. */
class MenuHost {
    var makeCard: ((MenuQuote) -> Unit)? = null
    var highlight: ((MenuQuote) -> Unit)? = null
    var saveToLemma: ((MenuContext) -> Unit)? = null
    var openInMiniBrowser: ((MenuMiniBrowserRequest) -> Unit)? = null
    var askAbout: ((MenuAskRequest) -> Unit)? = null
    internal var privateLine: () -> Boolean = { false }
    internal var privateCompanionAsk: ((MenuAskRequest) -> Unit)? = null
    internal var privateCompanionCanAsk: (MenuContext) -> Boolean = { false }
    var saveOptions: ((MenuContext) -> Unit)? = null
    var findImageSource: ((MenuContext) -> Unit)? = null
    var researchThis: ((MenuContext) -> Unit)? = null
    var watchWithClaude: ((MenuContext) -> Unit)? = null
    var letClaudeDrive: ((MenuContext) -> Unit)? = null
    var whatClaudeSaw: ((MenuContext) -> Unit)? = null
    var backToWorkspace: ((MenuContext) -> Unit)? = null

    /** The owner can supply verified media metadata when the engine identifies the source. */
    var classifyMedia: ((MenuContext) -> MenuMediaSource)? = null
    var defaultImageSearch: MenuImageSearchProvider = MenuImageSearchProvider.GOOGLE_LENS

    /** Receives the requested time range in minutes. The host owns data selection and confirmation. */
    var clearData: ((minutes: Int) -> Unit)? = null
}

data class MenuAction(
    val id: String,
    val group: MenuGroup,
    val label: String,
    val visible: (MenuContext) -> Boolean = { true },
    val handler: (MenuContext) -> Unit,
) {
    var destination: TabProfileKind? = null
        internal set
}

/** Stable IDs for the slots reserved by the browser menu. */
object MenuIds {
    const val OpenHere = "line.open-here"
    const val MediaFullscreen = "line.media-fullscreen"
    const val FillForm = "line.fillform"
    const val PutAside = "line.putaside"
    const val Follow = "line.follow"
    const val ResearchPage = "line.researchpage"
    const val Picture = "line.picture"
    const val HidePart = "line.hidepart"
    const val OpenFile = "line.openfile"
    const val TimeOnSites = "line.timeonsites"

    const val Forward = "page.forward"
    const val Bookmark = "page.bookmark"
    const val DownloadPage = "page.download"
    const val SiteInformation = "page.site-information"
    const val Reload = "page.reload"
    const val NewTab = "tab.new"
    const val NewPrivateTab = "tab.private"
    const val OpenPageInMiniBrowser = "tab.mini"
    const val Bookmarks = "browsing.bookmarks"
    const val History = "browsing.history"
    const val Downloads = "browsing.downloads"
    const val ReadingList = "browsing.reading-list"
    const val RecentTabs = "browsing.recent-tabs"
    const val SharePage = "page.share"
    const val FindInPage = "page.find"
    const val PagePictureInPicture = "page.picture-in-picture"
    const val PageTranslate = "page.translate"
    const val PageListen = "page.listen"
    const val ReaderView = "page.reader-view"
    const val Zoom = "page.zoom"
    const val DesktopSite = "page.desktop-site"
    const val Print = "page.print"
    const val AddToHomeScreen = "page.add-to-home-screen"
    const val OpenInApp = "page.open-in-app"
    const val AskAboutPage = "page.ask"
    const val DrawToAsk = "page.draw-to-ask"
    const val ResearchThis = "page.research"
    const val WatchWithClaude = "page.watch"
    const val LetClaudeDrive = "page.drive"
    const val PageSaveOptions = "page.save-options"
    const val WhatClaudeSaw = "page.what-claude-saw"
    const val PinnedAnswers = "lemma.pinned-answers"
    const val BrowsingMemories = "lemma.browsing-memories"
    const val DriveTasks = "lemma.drive-tasks"
    const val MoreTools = "page.more-tools"
    const val Settings = "lemma.settings"
    const val BackToWorkspace = "lemma.back-to-workspace"
    const val QuickDelete = "browsing.quick-delete"
    const val OpenLinkNewTab = "link.new-tab"
    const val OpenLinkInGroup = "link.new-tab-in-group"
    const val OpenLinkPrivateTab = "link.private-tab"
    const val OpenLinkPersonalTab = "link.personal-tab"
    const val OpenLinkInMiniBrowser = "link.mini"
    const val PreviewLink = "link.preview"
    const val CopyLink = "link.copy"
    const val CopyLinkText = "link.copy-text"
    const val ShareLink = "link.share"
    const val DownloadLink = "link.download"
    const val AskAboutLink = "link.ask"
    const val AddToReadingList = "link.add-to-reading-list"
    const val OpenImageNewTab = "image.new-tab"
    const val DownloadImage = "image.download"
    const val CopyImage = "image.copy"
    const val ShareImage = "image.share"
    const val SearchImage = "image.search"
    const val AskAboutImage = "image.ask"
    const val FindImageSource = "image.find-source"
    const val SaveToLemma = "image.save-to-lemma"
    const val MediaPictureInPicture = "media.picture-in-picture"
    const val AskAboutMoment = "media.ask-moment"
    const val MediaSaveMoment = "media.save-moment"
    const val MediaSaveOptions = "media.save-options"
    const val MediaCopyAddress = "media.copy-address"
    const val MediaLoop = "media.loop"
    const val MediaShowControls = "media.show-controls"
    const val SelectionCopy = "selection.copy"
    const val SelectionSearch = "selection.search"
    const val SelectionAsk = "selection.ask"
    const val SelectionExplain = "selection.explain"
    const val SelectionTranslate = "selection.translate"
    const val SelectionDefine = "selection.define"
    const val Highlight = "selection.highlight"
    const val MakeCard = "selection.make-card"
    const val SelectionShare = "selection.share"
    const val SelectionSelectAll = "selection.select-all"
}

/** Builds ordered rows from current owner capabilities and checks them again before dispatch. */
class MenuRegistry(val host: MenuHost = MenuHost()) {
    private val handlers = mutableMapOf<String, MenuBinding>()
    private val extensions = linkedMapOf<String, MenuExtension>()

    /** Supply a handler for a reserved slot that is not backed by a typed MenuHost callback. */
    fun register(id: String, visible: (MenuContext) -> Boolean = { true }, handler: (MenuContext) -> Unit) {
        val slot = knownMenuSlots[id]
        require(slot != null && slot.hook == null) { "Use a registered slot ID or its MenuHost callback: $id" }
        handlers[id] = MenuBinding(visible, handler)
    }

    /** Add a row after the reserved rows in the given group. Extensions are personal by default. */
    fun register(target: MenuTarget, action: MenuAction, privateAllowed: Boolean = false) {
        require(action.id.isNotBlank() && action.id !in knownMenuSlots && action.id != MenuIds.MoreTools) { "Invalid extension ID: ${action.id}" }
        require(menuSlots.getValue(target).any { it.group == action.group }) { "Invalid group for $target" }
        val privateGroup = target != MenuTarget.PAGE || action.group in privatePageGroups
        extensions[action.id] = MenuExtension(
            target,
            MenuSlot(action.id, action.group, action.label, privateAllowed && privateGroup, visible = action.visible),
        )
        handlers[action.id] = MenuBinding({ true }, action.handler)
    }

    fun unregister(id: String) {
        handlers.remove(id)
        extensions.remove(id)
    }

    /**
     * The rows offered for [context]. B44 (#87): a Menu never lists two rows with one label; a host or feature row
     * that repeats a reserved row's label (the host's own "Open in mini browser") is dropped and the reserved row stays.
     */
    fun actions(context: MenuContext): List<MenuAction> = slots(context.target).mapNotNull { slot ->
        if (resolve(slot, context) == null) return@mapNotNull null
        val group = when {
            context.isPrivate && slot.id == MenuIds.BackToWorkspace -> MenuGroup.WORKSPACE
            context.isPrivate && slot.id == MenuIds.AskAboutPage -> MenuGroup.THIS_PAGE
            else -> slot.group
        }
        val profileRows = handlers.containsKey(MenuIds.OpenLinkPersonalTab)
        val label = if (profileRows && slot.id == MenuIds.NewPrivateTab) "New Personal tab" else slot.label
        MenuAction(slot.id, group, label, { isAvailable(slot.id, it) }) { perform(slot.id, it) }.also {
            if (profileRows) it.destination = when (slot.id) {
                MenuIds.NewTab, MenuIds.OpenLinkPrivateTab -> TabProfileKind.PRIVATE
                MenuIds.NewPrivateTab, MenuIds.OpenLinkPersonalTab -> TabProfileKind.PERSONAL
                MenuIds.OpenLinkNewTab, MenuIds.OpenLinkInGroup, MenuIds.OpenImageNewTab ->
                    if (context.isPrivate) TabProfileKind.PRIVATE else TabProfileKind.PERSONAL
                else -> null
            }
        }
    }.distinctBy { it.label.trim().lowercase() }

    /** R19/v9-b08: apply the frame's selection order only for the v12 selection surface.
     * Other targets and the public, legacy one-argument API retain their registry order.
     * The existing selection renderer uses the same V12SelectionBar order.
     */
    internal fun actions(context: MenuContext, v12Look: Boolean): List<MenuAction> {
        val offered = actions(context)
        if (!v12Look || context.target != MenuTarget.SELECTION) return offered
        val byId = offered.associateBy(MenuAction::id)
        return V12SelectionBar.order(offered.map(MenuAction::id)).mapNotNull(byId::get)
    }

    fun isAvailable(id: String, context: MenuContext): Boolean =
        slots(context.target).firstOrNull { it.id == id }?.let { resolve(it, context) } != null

    fun perform(id: String, context: MenuContext): Boolean {
        val slot = slots(context.target).firstOrNull { it.id == id } ?: return false
        val handler = resolve(slot, context) ?: return false
        handler()
        return true
    }

    private fun slots(target: MenuTarget): List<MenuSlot> {
        val reserved = menuSlots.getValue(target)
        val added = extensions.values.filter { it.target == target }
        if (added.isEmpty()) return reserved
        return reserved.groupBy(MenuSlot::group).flatMap { (group, rows) ->
            rows + added.map(MenuExtension::slot).filter { it.group == group }
        }
    }

    private fun resolve(slot: MenuSlot, context: MenuContext): (() -> Unit)? {
        if (context.isPrivate && context.target == MenuTarget.LINK) {
            if (host.privateLine() && slot.id in setOf(MenuIds.DownloadLink, MenuIds.OpenLinkPersonalTab,
                    MenuIds.Bookmark, MenuIds.AddToReadingList, MenuIds.SaveToLemma)) return null
            if (slot.id == MenuIds.AskAboutLink && !host.privateLine()) return null
        }
        if (context.isPrivate && slot.id in setOf(MenuIds.AskAboutPage, MenuIds.SelectionAsk, MenuIds.AskAboutLink)) {
            if (!slot.visible(context) || !host.privateCompanionCanAsk(context)) return null
            return host.privateCompanionAsk?.bind(MenuAskRequest(context, MenuAskIntent.ASK))
        }
        if ((context.isPrivate && !slot.privateAllowed) || !slot.visible(context)) return null
        if (context.isPrivate && slot.id == MenuIds.OpenLinkPrivateTab && handlers.containsKey(MenuIds.OpenLinkPersonalTab)) return null
        slot.hook?.let { return host.resolve(it, context) }
        val binding = handlers[slot.id]?.takeIf { it.visible(context) } ?: return null
        return { binding.handler(context) }
    }
}

private data class MenuBinding(val visible: (MenuContext) -> Boolean, val handler: (MenuContext) -> Unit)

private data class MenuExtension(val target: MenuTarget, val slot: MenuSlot)

private data class MenuSlot(
    val id: String,
    val group: MenuGroup,
    val label: String,
    val privateAllowed: Boolean,
    val hook: MenuHook? = null,
    val visible: (MenuContext) -> Boolean = { true },
)

private enum class MenuHook {
    MAKE_CARD, HIGHLIGHT, SAVE_TO_LEMMA, OPEN_MINI, PREVIEW, ASK, EXPLAIN, DEFINE, SAVE_OPTIONS,
    FIND_IMAGE_SOURCE, RESEARCH, WATCH, DRIVE, WHAT_CLAUDE_SAW, BACK_TO_WORKSPACE, CLEAR_DATA,
}

private fun MenuHost.resolve(hook: MenuHook, context: MenuContext): (() -> Unit)? = when (hook) {
    MenuHook.MAKE_CARD -> makeCard?.bind(context.toQuote())
    MenuHook.HIGHLIGHT -> highlight?.bind(context.toQuote())
    MenuHook.SAVE_TO_LEMMA -> saveToLemma?.bind(context)
    MenuHook.OPEN_MINI -> openInMiniBrowser?.bind(MenuMiniBrowserRequest(context, preview = false))
    MenuHook.PREVIEW -> openInMiniBrowser?.bind(MenuMiniBrowserRequest(context, preview = true))
    MenuHook.ASK -> askAbout?.bind(MenuAskRequest(context, MenuAskIntent.ASK))
    MenuHook.EXPLAIN -> askAbout?.bind(MenuAskRequest(context, MenuAskIntent.EXPLAIN))
    MenuHook.DEFINE -> askAbout?.bind(MenuAskRequest(context, MenuAskIntent.DEFINE))
    MenuHook.SAVE_OPTIONS -> saveOptions?.bind(context)
    MenuHook.FIND_IMAGE_SOURCE -> findImageSource?.bind(context)
    MenuHook.RESEARCH -> researchThis?.bind(context)
    MenuHook.WATCH -> watchWithClaude?.bind(context)
    MenuHook.DRIVE -> letClaudeDrive?.bind(context)
    MenuHook.WHAT_CLAUDE_SAW -> whatClaudeSaw?.bind(context)
    MenuHook.BACK_TO_WORKSPACE -> backToWorkspace?.bind(context)
    MenuHook.CLEAR_DATA -> clearData?.bind(15)
}

private fun <Payload : Any> ((Payload) -> Unit).bind(payload: Payload?): (() -> Unit)? =
    payload?.let { { this(it) } }

private fun MenuContext.toQuote(): MenuQuote? {
    val text = quote?.takeUnless { it.isBlank() } ?: return null
    val address = url?.takeUnless { it.isBlank() } ?: return null
    return MenuQuote(text, address, title.orEmpty())
}

private fun parseMenuUri(url: String?): java.net.URI? = try {
    if (url.isNullOrBlank()) null else java.net.URI(url)
} catch (_: java.net.URISyntaxException) {
    null
}

private fun String?.isMenuWebAddress(): Boolean = parseMenuUri(this)?.isMenuWebAddress() == true

private fun java.net.URI.isMenuWebAddress(): Boolean =
    (scheme.equals("http", ignoreCase = true) || scheme.equals("https", ignoreCase = true)) &&
        !host.isNullOrBlank() && rawUserInfo == null

private class MenuSection(
    private val group: MenuGroup,
    private val privateAllowed: Boolean,
    private val rows: MutableList<MenuSlot>,
) {
    fun row(
        id: String,
        label: String,
        privateAllowed: Boolean = this.privateAllowed,
        hook: MenuHook? = null,
        visible: (MenuContext) -> Boolean = { true },
    ) {
        rows += MenuSlot(id, group, label, privateAllowed, hook, visible)
    }
}

private fun menuGroup(
    group: MenuGroup,
    privateAllowed: Boolean = true,
    rows: MenuSection.() -> Unit,
): List<MenuSlot> = buildList { MenuSection(group, privateAllowed, this).rows() }

private val privatePageGroups = setOf(MenuGroup.ICONS, MenuGroup.TABS, MenuGroup.THIS_PAGE)

private val menuSlots = mapOf(
    MenuTarget.PAGE to (
        menuGroup(MenuGroup.ICONS) {
            row(MenuIds.Forward, "Forward")
            row(MenuIds.Bookmark, "Bookmark")
            row(MenuIds.DownloadPage, "Download page")
            row(MenuIds.SiteInformation, "Site information")
            row(MenuIds.Reload, "Reload")
        } + menuGroup(MenuGroup.TABS) {
            row(MenuIds.NewTab, "New tab")
            row(MenuIds.NewPrivateTab, "New private tab")
            row(MenuIds.OpenPageInMiniBrowser, "Open in mini browser", privateAllowed = false, hook = MenuHook.OPEN_MINI) {
                it.url.isMenuWebAddress()
            }
        } + menuGroup(MenuGroup.YOUR_BROWSING, privateAllowed = false) {
            row(MenuIds.Bookmarks, "Bookmarks")
            row(MenuIds.History, "History")
            row(MenuIds.Downloads, "Downloads")
            row(MenuIds.ReadingList, "Reading list")
            row(MenuIds.RecentTabs, "Recent tabs")
        } + menuGroup(MenuGroup.THIS_PAGE) {
            row(MenuIds.SharePage, "Share…")
            row(MenuIds.FindInPage, "Find in page")
            row(MenuIds.PagePictureInPicture, "Picture-in-picture", privateAllowed = false)
            row(MenuIds.PageTranslate, "Translate…")
            row(MenuIds.PageListen, "Listen to this page")
            row(MenuIds.ReaderView, "Reader view")
            row(MenuIds.Zoom, "Zoom")
            row(MenuIds.Picture, "A picture of the page", privateAllowed = false)
            row(MenuIds.HidePart, "Hide a part of it")
            row(MenuIds.DesktopSite, "Desktop site")
            row(MenuIds.Print, "Print or save as PDF")
            row(MenuIds.AddToHomeScreen, "Add to Home screen", privateAllowed = false)
            row(MenuIds.OpenInApp, "Open in app")
        } + menuGroup(MenuGroup.WITH_CLAUDE, privateAllowed = false) {
            row(MenuIds.AskAboutPage, "Ask about this page", hook = MenuHook.ASK)
            row(MenuIds.DrawToAsk, "Draw to ask")
            row(MenuIds.ResearchThis, "Research this", hook = MenuHook.RESEARCH)
            row(MenuIds.WatchWithClaude, "Watch with Claude", hook = MenuHook.WATCH)
            row(MenuIds.LetClaudeDrive, "Let Claude drive", hook = MenuHook.DRIVE)
            row(MenuIds.PageSaveOptions, "Save options…", hook = MenuHook.SAVE_OPTIONS) { it.mediaPage }
            row(MenuIds.WhatClaudeSaw, "What Claude saw", hook = MenuHook.WHAT_CLAUDE_SAW)
        } + menuGroup(MenuGroup.LEMMA, privateAllowed = false) {
            row(MenuIds.PinnedAnswers, "Pinned answers")
            row(MenuIds.BrowsingMemories, "Browsing memories")
            row(MenuIds.DriveTasks, "Drive tasks")
            row(MenuIds.Settings, "Settings")
            row(MenuIds.BackToWorkspace, "Back to workspace", privateAllowed = true, hook = MenuHook.BACK_TO_WORKSPACE)
        } + menuGroup(MenuGroup.QUICK_DELETE, privateAllowed = false) {
            row(MenuIds.QuickDelete, "Last 15 minutes", hook = MenuHook.CLEAR_DATA)
        }
    ),
    MenuTarget.LINK to menuGroup(MenuGroup.CONTEXT) {
        row(MenuIds.OpenLinkNewTab, "Open in new tab") { it.linkUrl.isMenuWebAddress() }
        row(MenuIds.OpenLinkInGroup, "Open in new tab in group") { it.linkUrl.isMenuWebAddress() }
        row(MenuIds.OpenLinkPrivateTab, "Open in private tab") { it.linkUrl.isMenuWebAddress() }
        row(MenuIds.OpenLinkPersonalTab, "Open in Personal tab") { it.isPrivate && it.linkUrl.isMenuWebAddress() }
        row(MenuIds.OpenLinkInMiniBrowser, "Open in mini browser", privateAllowed = false, hook = MenuHook.OPEN_MINI) {
            it.linkUrl.isMenuWebAddress()
        }
        row(MenuIds.PreviewLink, "Preview", privateAllowed = false, hook = MenuHook.PREVIEW) { it.linkUrl.isMenuWebAddress() }
        row(MenuIds.CopyLink, "Copy link") { !it.linkUrl.isNullOrBlank() }
        row(MenuIds.CopyLinkText, "Copy link text") { !it.linkText.isNullOrBlank() }
        row(MenuIds.ShareLink, "Share link") { it.linkUrl.isMenuWebAddress() }
        row(MenuIds.DownloadLink, "Download link") { it.linkUrl.isMenuWebAddress() }
        row(MenuIds.AskAboutLink, "Ask about this link", privateAllowed = false, hook = MenuHook.ASK) {
            it.linkUrl.isMenuWebAddress()
        }
        row(MenuIds.AddToReadingList, "Add to Reading list", privateAllowed = false) { it.linkUrl.isMenuWebAddress() }
    },
    MenuTarget.IMAGE to menuGroup(MenuGroup.CONTEXT) {
        row(MenuIds.OpenImageNewTab, "Open image in new tab") { it.imageUrl.isMenuWebAddress() }
        row(MenuIds.DownloadImage, "Download image") { it.imageUrl.isMenuWebAddress() }
        row(MenuIds.CopyImage, "Copy image") { !it.imageUrl.isNullOrBlank() }
        row(MenuIds.ShareImage, "Share image") { !it.imageUrl.isNullOrBlank() }
        row(MenuIds.SearchImage, "Search with…") { it.imageUrl.isMenuWebAddress() }
        row(MenuIds.AskAboutImage, "Ask about this image", privateAllowed = false, hook = MenuHook.ASK) {
            it.imageUrl.isMenuWebAddress()
        }
        row(MenuIds.FindImageSource, "Find where this image comes from", privateAllowed = false, hook = MenuHook.FIND_IMAGE_SOURCE) {
            it.imageUrl.isMenuWebAddress()
        }
        row(MenuIds.SaveToLemma, "Save to Lemma", privateAllowed = false, hook = MenuHook.SAVE_TO_LEMMA) {
            !it.imageUrl.isNullOrBlank()
        }
    },
    MenuTarget.MEDIA to menuGroup(MenuGroup.CONTEXT) {
        row(MenuIds.MediaPictureInPicture, "Picture-in-picture")
        row(MenuIds.AskAboutMoment, "Ask about this moment", privateAllowed = false, hook = MenuHook.ASK)
        row(MenuIds.MediaSaveMoment, "Save this moment", privateAllowed = false)
        row(MenuIds.MediaSaveOptions, "Save options…", privateAllowed = false, hook = MenuHook.SAVE_OPTIONS)
        row(MenuIds.MediaCopyAddress, "Copy media address") { it.mediaSource.canCopyAddress(it.mediaUrl) }
        row(MenuIds.MediaLoop, "Loop")
        row(MenuIds.MediaShowControls, "Show controls")
    },
    MenuTarget.SELECTION to menuGroup(MenuGroup.SELECTION) {
        row(MenuIds.SelectionCopy, "Copy")
        row(MenuIds.SelectionSearch, "Search") { !it.quote.isNullOrBlank() }
        row(MenuIds.SelectionAsk, "Ask", privateAllowed = false, hook = MenuHook.ASK) { !it.quote.isNullOrBlank() }
        row(MenuIds.SelectionExplain, "Explain", privateAllowed = false, hook = MenuHook.EXPLAIN) { !it.quote.isNullOrBlank() }
        row(MenuIds.SelectionTranslate, "Translate") { !it.quote.isNullOrBlank() }
        row(MenuIds.SelectionDefine, "Define", privateAllowed = false, hook = MenuHook.DEFINE) { !it.quote.isNullOrBlank() }
        row(MenuIds.Highlight, "Highlight", privateAllowed = false, hook = MenuHook.HIGHLIGHT)
        row(MenuIds.MakeCard, "Make a card", privateAllowed = false, hook = MenuHook.MAKE_CARD)
        row(MenuIds.SelectionShare, "Share") { !it.quote.isNullOrBlank() }
        row(MenuIds.SelectionSelectAll, "Select all")
    },
)

private val knownMenuSlots = menuSlots.values.flatten().associateBy(MenuSlot::id)


/** B46D: the settled page overflow, retaining only actions the live registry offered.
 * Context menus and the flag-off registry keep their existing actions and order.
 */
internal object V12BrowserOverflow {
    val icons = listOf(MenuIds.Forward, MenuIds.Reload, MenuIds.Bookmark, MenuIds.DownloadPage)
    val rows = listOf(MenuIds.NewTab, MenuIds.NewPrivateTab, MenuIds.FindInPage, MenuIds.History,
        MenuIds.Downloads, MenuIds.SharePage, MenuIds.DesktopSite, MenuIds.Settings)

    val moreTools = listOf(MenuIds.Bookmarks, MenuIds.ReadingList, MenuIds.RecentTabs,
        MenuIds.OpenPageInMiniBrowser, MenuIds.PageTranslate, MenuIds.PageListen, MenuIds.ReaderView,
        MenuIds.PagePictureInPicture, MenuIds.Zoom, MenuIds.Print, MenuIds.AddToHomeScreen,
        MenuIds.OpenInApp, MenuIds.PinnedAnswers, MenuIds.BrowsingMemories, MenuIds.DriveTasks, MenuIds.QuickDelete)

    fun actions(offered: List<MenuAction>): List<MenuAction> {
        val shared = ordered(icons + rows, offered)
        // Only the live Private capability projects Ask into THIS_PAGE. Personal's
        // ordinary Ask stays in WITH_CLAUDE, outside the v12 overflow.
        val privateAsk = offered.singleOrNull { it.id == MenuIds.AskAboutPage && it.group == MenuGroup.THIS_PAGE }
        return if (privateAsk == null) shared else shared + privateAsk
    }

    fun moreActions(offered: List<MenuAction>): List<MenuAction> = ordered(moreTools, offered)

    /** The synthetic navigation row belongs to the sheet, not to the action registry. */
    fun pageOneIds(offered: List<MenuAction>): List<String> {
        val ids = actions(offered).map(MenuAction::id)
        if (moreActions(offered).isEmpty()) return ids
        return ids.filterNot { it == MenuIds.Settings } + MenuIds.MoreTools + ids.filter { it == MenuIds.Settings }
    }

    private fun ordered(ids: List<String>, offered: List<MenuAction>): List<MenuAction> {
        val byId = offered.filterNot { it.group == MenuGroup.WITH_CLAUDE }.associateBy(MenuAction::id)
        return ids.mapNotNull(byId::get)
    }
}

/** The page menu is a projection of existing capabilities. Only More has no provider of its own. */
internal object LineMenu {
    enum class Section { BUTTON, NEW, ROW, MORE }
    data class Item(val id: String, val section: Section, val label: Int, val icon: Int)

    private val items = listOf(
        Item(MenuIds.Forward, Section.BUTTON, R.string.line_menu_forward, Signs.drawable.line_icon_next),
        Item(MenuIds.Reload, Section.BUTTON, R.string.line_menu_reload, Signs.drawable.line_icon_reload),
        Item(MenuIds.Bookmark, Section.BUTTON, R.string.line_menu_bookmark, Signs.drawable.line_icon_star),
        Item(MenuIds.DownloadPage, Section.BUTTON, R.string.line_menu_download_page, Signs.drawable.line_icon_down2),
        Item(MenuIds.NewTab, Section.NEW, R.string.line_menu_new_tab, Signs.drawable.line_icon_plus),
        Item(MenuIds.NewPrivateTab, Section.NEW, R.string.line_menu_new_private_tab, Signs.drawable.line_icon_eyeoff),
        Item(MenuIds.FindInPage, Section.ROW, R.string.line_menu_find_in_page, Signs.drawable.line_icon_search),
        Item(MenuIds.ReaderView, Section.ROW, R.string.line_menu_reader_view, Signs.drawable.line_icon_book),
        Item(MenuIds.DrawToAsk, Section.ROW, R.string.line_menu_draw_to_ask, Signs.drawable.line_icon_pencil),
        Item(MenuIds.FillForm, Section.ROW, R.string.line_menu_fill_form, Signs.drawable.line_icon_point),
        Item(MenuIds.PutAside, Section.ROW, R.string.line_menu_put_aside, Signs.drawable.line_icon_aside),
        Item(MenuIds.SharePage, Section.ROW, R.string.line_menu_share_page, Signs.drawable.line_icon_share),
        Item(MenuIds.History, Section.ROW, R.string.line_menu_history, Signs.drawable.line_icon_clock),
        Item(MenuIds.SiteInformation, Section.ROW, R.string.line_menu_site_information, Signs.drawable.line_icon_lock),
        Item(MenuIds.MoreTools, Section.ROW, R.string.line_menu_more_tools, Signs.drawable.line_icon_more),
        Item(MenuIds.OpenPageInMiniBrowser, Section.MORE, R.string.line_menu_open_page_in_mini_browser, Signs.drawable.line_icon_mini),
        Item(MenuIds.PageListen, Section.MORE, R.string.line_menu_page_listen, Signs.drawable.line_icon_ear),
        Item(MenuIds.PageTranslate, Section.MORE, R.string.line_menu_page_translate, Signs.drawable.line_icon_translate),
        Item(MenuIds.Zoom, Section.MORE, R.string.line_menu_zoom, Signs.drawable.line_icon_type),
        Item(MenuIds.Follow, Section.MORE, R.string.line_menu_follow, Signs.drawable.line_icon_bell),
        Item(MenuIds.ResearchPage, Section.MORE, R.string.line_menu_research_page, Signs.drawable.line_icon_spark),
        Item(MenuIds.Picture, Section.MORE, R.string.line_menu_picture, Signs.drawable.line_icon_crop),
        Item(MenuIds.HidePart, Section.MORE, R.string.line_menu_hide_part, Signs.drawable.line_icon_eyeoff),
        Item(MenuIds.Print, Section.MORE, R.string.line_menu_print, Signs.drawable.line_icon_print),
        Item(MenuIds.AddToHomeScreen, Section.MORE, R.string.line_menu_add_to_home_screen, Signs.drawable.line_icon_homeplus),
        Item(MenuIds.PinnedAnswers, Section.MORE, R.string.line_menu_pinned_answers, Signs.drawable.line_icon_pin),
        Item(MenuIds.OpenFile, Section.MORE, R.string.line_menu_open_file, Signs.drawable.line_icon_file),
        Item(MenuIds.TimeOnSites, Section.MORE, R.string.line_menu_time_on_sites, Signs.drawable.line_icon_chart),
        Item(MenuIds.BrowsingMemories, Section.MORE, R.string.line_menu_browsing_memories, Signs.drawable.line_icon_eye),
        Item(MenuIds.Settings, Section.MORE, R.string.line_menu_settings, Signs.drawable.line_icon_tune),
        Item(MenuIds.QuickDelete, Section.MORE, R.string.line_menu_quick_delete, Signs.drawable.line_icon_trash),
    )

    fun rows(offered: Set<String>): List<Item> {
        val more = items.any { it.section == Section.MORE && it.id in offered }
        return items.filter { if (it.id == MenuIds.MoreTools) more else it.id in offered }
    }
}

/** No source address, title, page text, cookies, or selection are parameters of this operation. */
internal fun privateLinkWords(label: String?, address: String?): String? {
    val target = address?.takeIf { it.isMenuWebAddress() } ?: return null
    val uri = runCatching { java.net.URI(target) }.getOrNull() ?: return null
    if (uri.host == null || uri.rawUserInfo != null) return null
    val words = listOfNotNull(label?.takeIf { it.isNotBlank() && it != target }, target).joinToString("\n")
    return words.takeIf { it.codePointCount(0, it.length) <= 2_000 }
}
