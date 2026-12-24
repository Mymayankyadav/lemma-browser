// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.media

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewTreeObserver
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.MenuAction
import org.lemma.browser.shell.MenuContext
import org.lemma.browser.shell.MenuGroup
import org.lemma.browser.shell.MenuIds
import org.lemma.browser.shell.MenuTarget
import org.lemma.browser.shell.R
import org.lemma.browser.shell.ensureMenuExtension
import org.lemma.browser.shell.companionMediaSeekPosition
import org.lemma.browser.shell.features.downloadSize
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import java.net.URI
import java.util.concurrent.Executors

/** Attach to the host's Personal browser on the UI thread and close before disposing of that view. */
class MediaSaveAttachment @JvmOverloads constructor(
    private val activity: Activity,
    private val browser: ManualTabView,
    hooks: MediaSaveHooks = MediaSaveHooks(),
) : AutoCloseable {
    private class Selection(val tab: ManualTabView.SelectedTab, val session: GeckoSession)

    private class Resume(val owner: Selection, val moment: MediaMoment)

    private val controller = MediaSaveController(activity, hooks)
    private val disk = Executors.newSingleThreadExecutor()
    private val downloads = MediaOwnerDownloads(activity, ::canPresent)
    private val handler = Handler(Looper.getMainLooper())
    private val connections = mutableMapOf<GeckoSession, MediaDocumentConnection>()
    private var extension: WebExtension? = null
    private var installing = false
    private var foreground = false
    private var closed = false
    private var active: GeckoSession? = null
    private var flow = 0L
    private var admission: MediaWifiGate? = null
    private var resume: Resume? = null
    private val refresh = Runnable(::update)
    private val layout = ViewTreeObserver.OnGlobalLayoutListener(::update)
    private val saveOptions: (MenuContext) -> Unit = { show(it) }
    private val previousSaveOptions = browser.menuHost.saveOptions
    private val videoSeek: (GeckoSession, String, Double, Boolean) -> Boolean = ::seekVideo

    init {
        browser.menuHost.saveOptions = saveOptions
        browser.pausedVideoSeek = videoSeek
        browser.menuRegistry.register(MenuIds.MediaSaveMoment) { context -> show(context, momentOnly = true) }
        browser.menuRegistry.register(MenuTarget.PAGE, MenuAction(
            INBOX, MenuGroup.LEMMA, activity.getString(R.string.browser_media_capture_inbox),
        ) { showCaptureInbox() })
        browser.menuRegistry.register(MenuTarget.PAGE, MenuAction(
            PAUSED_MEDIA, MenuGroup.WITH_CLAUDE, activity.getString(R.string.browser_media_save_options_menu),
            visible = { !it.mediaPage && hasMedia(it.url) },
        ) { context -> show(context) })
        browser.viewTreeObserver.addOnGlobalLayoutListener(layout)
    }

    /** Call when the Personal host starts or stops. */
    fun setForeground(visible: Boolean) {
        if (closed || foreground == visible) return
        foreground = visible
        update()
    }

    /** Entry point for the Companion's owner-initiated “How can I save this?” action. */
    fun showSaveOptions(): Boolean = show(null)

    fun showCaptureInbox() {
        val owner = selection() ?: return
        val stamp = beginFlow()
        controller.showInbox({ current(owner, stamp) }) { moment -> reopen(owner, moment) }
    }

    private fun show(context: MenuContext?, momentOnly: Boolean = false): Boolean {
        if (context?.isPrivate == true) return false
        val owner = selection() ?: return false
        val address = mediaDocumentAddress(owner.tab.address) ?: return false
        if (context != null && mediaDocumentAddress(context.url) != address) return false
        val connection = connections[owner.session] ?: return unavailable()
        val root = connection.root(address) ?: return unavailable()
        val token = context?.targetToken?.takeIf { context.target == MenuTarget.MEDIA }
        val frames = connection.frames().filter { !it.topLevel && (token != null || it.hasMedia) }
        val candidates = listOf(root) + if (token == null) frames.take(15) else frames
        val stamp = beginFlow()
        val revision = connection.revision
        val isCurrent = {
            current(owner, stamp) && connection.revision == revision && connection.root(address) === root
        }
        val documentsById = mutableMapOf<String, MediaDocumentConnection.Document>()
        val sizes = mutableMapOf<String, Long>()
        controller.show(MediaSavePage(address, context?.title ?: activity.title.toString(), isCurrent,
            { operation, parameters, receive ->
                if (operation == "b36-list") {
                    listMedia(connection, candidates, token, isCurrent, documentsById, receive)
                } else {
                    val id = parameters.optString("id")
                    val document = documentsById[id]
                    if (document == null || !isCurrent()) receive(null)
                    else connection.request(document, operation, parameters) { reply ->
                        val live = reply?.takeIf { isCurrent() && it.optBoolean("ok") }
                        if (operation == "b36-size") downloadSize(live)?.let { sizes[id] = it }
                        receive(live)
                        true
                    }
                }
            }, { parameters, details, authorized, destination ->
                val id = parameters.optString("id")
                val document = documentsById[id]
                if (document != null && connection.contains(document) && authorized()) {
                    download(connection, document, parameters, details, sizes[id], authorized, destination)
                }
            }, question = {
                if (isCurrent()) (browser.parent as? org.lemma.browser.shell.companion.CompanionBrowser)
                    ?.copyQuestion(owner.tab) else null
            }), momentOnly)
        return true
    }

    private fun listMedia(
        connection: MediaDocumentConnection,
        candidates: List<MediaDocumentConnection.Document>,
        token: String?,
        current: () -> Boolean,
        documentsById: MutableMap<String, MediaDocumentConnection.Document>,
        receive: (JSONObject?) -> Unit,
    ) {
        val found = mutableListOf<JSONObject>()
        var remaining = candidates.size
        for (document in candidates) {
            connection.request(document, "b36-list", JSONObject().put("token", token)) { reply ->
                val media = reply?.takeIf { current() && it.optBoolean("ok") }?.optJSONArray("media")
                for (index in 0 until minOf(media?.length() ?: 0, 16)) {
                    val entry = media?.optJSONObject(index) ?: continue
                    val id = entry.optString("id")
                    if (id.isEmpty() || id in documentsById || mediaDocumentAddress(entry.optString("frame")) != document.address) continue
                    documentsById[id] = document
                    found.add(entry)
                }
                if (--remaining == 0 && current()) {
                    val ordered = found.sortedByDescending { it.optBoolean("playing") }.take(16)
                    receive(JSONObject().put("media", JSONArray(ordered)))
                }
                true
            }
        }
    }

    private fun download(
        connection: MediaDocumentConnection,
        document: MediaDocumentConnection.Document,
        parameters: JSONObject,
        details: MediaDownloadDetails,
        directSize: Long?,
        authorized: () -> Boolean,
        destination: (URI) -> Boolean,
    ) {
        val documentAddress = document.address
        val keys = document.keyPermissionRevision
        val preferences = BrowserChromePreferences(activity)
        val line = preferences.lineLook
        val current = {
            connection.contains(document) && document.address == documentAddress && authorized() &&
                (!line || preferences.lineLook && document.keyPermissionRevision == keys)
        }
        val offered = parameters.has("index")
        fun revalidate(ready: (Boolean) -> Unit) {
            confirmLiveMedia(connection, document, parameters, details.soundOnly, current, ready)
        }
        val gate = if (line) mediaWifiGate(activity, details, current, ::revalidate) else null
        admission?.close()
        admission = gate
        fun failed() {
            if (!current() || gate?.cancelled == true) return
            if (gate?.waited == true) controller.failedWait(details.title) else unavailable()
        }
        fun start(approved: Boolean) {
            if (!current() || gate !== admission) return
            if (!approved) {
                admission = null
                failed()
                return
            }
            var request = -1L
            val transfer = MediaDownloadTransfer(activity, disk, details, offered, current, destination,
                gate, { connection.send(document, it) }) { response ->
                connection.forget(request)
                if (admission === gate) admission = null
                if (response != null) downloads.offer(response, details, current, ::revalidate)
                else failed()
            }
            if (gate != null) parameters.put("wifiGate", true)
            request = connection.request(document, if (offered) "b36-site-download" else "b36-download", parameters,
                timeoutMs = 0L) { reply ->
                if (reply == null) { transfer.cancel(); true } else transfer.receive(reply)
            }
            transfer.awaitFirstReply(request)
        }
        // An offered link can point to a different file. Its own response is checked before accepting content.
        if (gate != null && !offered && directSize != null) gate.admit(directSize, 0, { true }, ::start)
        else start(true)
    }

    private fun confirmLiveMedia(
        connection: MediaDocumentConnection,
        document: MediaDocumentConnection.Document,
        parameters: JSONObject,
        soundOnly: Boolean,
        current: () -> Boolean,
        ready: (Boolean) -> Unit,
    ) {
        // A grant permits the page to ask for media keys. Gecko still determines the state of this player.
        val beforeCheck = document.keyPermissionRevision
        val id = parameters.optString("id")
        val source = parameters.optString("source")
        val index = parameters.optInt("index", -1)
        connection.request(document, "b36-check", JSONObject().put("id", id).put("source", source)) { reply ->
            val media = reply?.takeIf { it.optBoolean("ok") }?.optJSONObject("media")
            ready(current() && document.keyPermissionRevision == beforeCheck && media != null &&
                media.optString("kind") == "DIRECT_FILE" && media.optString("id") == id && media.optString("source") == source &&
                (!soundOnly || media.optString("type") == "video") &&
                media.optString("licence") == parameters.optString("licence") &&
                (index < 0 || media.optJSONArray("links")?.optString(index) == parameters.optString("address")))
            true
        }
    }

    private fun hasMedia(url: String?): Boolean {
        val owner = selection() ?: return false
        val address = mediaDocumentAddress(url)?.takeIf { it == mediaDocumentAddress(owner.tab.address) } ?: return false
        val connection = connections[owner.session] ?: return false
        return connection.root(address) != null && connection.frames().any { it.hasMedia && (!it.topLevel || it.address == address) }
    }

    // The same authenticated Personal port used by Save this moment knows about
    // loaded players that have never played. Resolve only a single top-level video.
    private fun seekVideo(session: GeckoSession, address: String, seconds: Double, apply: Boolean): Boolean {
        if (closed || !foreground || !session.isOpen || session.settings.usePrivateMode) return false
        val connection = connections[session] ?: return false
        val root = connection.root(address) ?: return false
        val position = companionMediaSeekPosition(seconds, root.videoDuration, root.hasMedia) ?: return false
        if (!apply) return true
        val current = selection() ?: return false
        if (current.session !== session || current.tab.address != address) return false
        return connection.send(root, JSONObject().put("operation", "b47-video-seek")
            .put("address", address).put("seconds", position))
    }

    private fun reopen(owner: Selection, moment: MediaMoment) {
        if (mediaDocumentAddress(moment.pageUrl) == null || mediaDocumentAddress(moment.frameUrl) == null) return
        val pending = Resume(owner, moment)
        resume = pending
        handler.postDelayed({ if (resume === pending) { resume = null; if (canPresent()) unavailable() } }, 20_000L)
        if (mediaDocumentAddress(owner.tab.address) == mediaDocumentAddress(moment.pageUrl)) update()
        else owner.session.loadUri(moment.pageUrl)
    }

    private fun seekSavedMoment(owner: Selection, connection: MediaDocumentConnection) {
        val pending = resume ?: return
        if (pending.owner.session !== owner.session || pending.owner.tab.id != owner.tab.id) return
        val address = mediaDocumentAddress(owner.tab.address) ?: return
        val moment = pending.moment
        if (address != mediaDocumentAddress(moment.pageUrl)) return
        val root = connection.root(address) ?: return
        val frame = mediaDocumentAddress(moment.frameUrl)
        val document = (listOf(root) + connection.frames().filterNot { it.topLevel })
            .firstOrNull { it.address == frame && it.hasMedia } ?: return
        resume = null
        val stamp = flow
        connection.request(document, "b36-resume", moment.seekRequest()) { reply ->
            if (current(owner, stamp) && reply?.optBoolean("ok") != true) unavailable()
            true
        }
    }

    private fun canPresent() = foreground && !closed && browser.isShown && browser.windowVisibility == View.VISIBLE &&
        !activity.isFinishing && !activity.isDestroyed && !activity.isInPictureInPictureMode

    private fun selection(): Selection? {
        if (!canPresent() || !browser.isAttachedToWindow) return null
        val tab = browser.selectedPersonalTab() ?: return null
        val session = browser.selectedPersonalSession(tab) ?: return null
        return Selection(tab, session)
    }

    private fun current(owner: Selection, stamp: Long): Boolean {
        if (flow != stamp) return false
        val selected = selection() ?: return false
        return selected.session === owner.session && selected.tab == owner.tab
    }

    private fun beginFlow(): Long {
        resume = null
        invalidate()
        connections[active]?.release()
        return flow
    }

    private fun invalidate() {
        flow++
        admission?.close()
        admission = null
        controller.dismiss()
        downloads.cancel()
    }

    private fun update() {
        if (closed) return
        admission?.changed()
        val owner = selection()
        if (owner?.session !== active) {
            beginFlow()
            active = owner?.session
        }
        val retired = connections.keys.filterNot { it.isOpen }
        retired.forEach { connections.remove(it)?.close() }
        if (owner == null) return
        val installed = extension
        if (installed == null) {
            if (!installing) install(owner.session)
            return
        }
        val connection = connections.getOrPut(owner.session) {
            MediaDocumentConnection(owner.session, installed, navigationStarted = {
                if (active === owner.session) invalidate()
            }, videoLinks = { BrowserChromePreferences(activity).v12Look }, changed = {
                handler.removeCallbacks(refresh)
                handler.post(refresh)
            })
        }
        seekSavedMoment(owner, connection)
    }

    private fun install(session: GeckoSession) {
        installing = true
        ensureMenuExtension(session).accept({ installed ->
            installing = false
            extension = installed
            if (installed != null) update()
        }, { installing = false })
    }

    private fun unavailable(): Boolean {
        Toast.makeText(activity, R.string.browser_media_unavailable, Toast.LENGTH_SHORT).show()
        return false
    }

    override fun close() {
        if (closed) return
        closed = true
        beginFlow()
        browser.viewTreeObserver.removeOnGlobalLayoutListener(layout)
        if (browser.menuHost.saveOptions === saveOptions) browser.menuHost.saveOptions = previousSaveOptions
        if (browser.pausedVideoSeek === videoSeek) browser.pausedVideoSeek = null
        listOf(INBOX, PAUSED_MEDIA, MenuIds.MediaSaveMoment).forEach(browser.menuRegistry::unregister)
        connections.values.forEach(MediaDocumentConnection::close)
        connections.clear()
        handler.removeCallbacksAndMessages(null)
        controller.close()
        disk.shutdown()
    }

    private companion object {
        const val INBOX = "media.capture-inbox"
        const val PAUSED_MEDIA = "media.page-options"
    }
}
