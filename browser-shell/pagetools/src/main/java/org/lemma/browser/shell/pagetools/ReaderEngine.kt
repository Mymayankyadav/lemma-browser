// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import android.net.Uri
import org.json.JSONObject
import org.lemma.browser.shell.PortDrain
import org.lemma.browser.shell.retireWithSession
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import java.util.UUID
import java.util.WeakHashMap

internal class ReaderSource(
    private val session: GeckoSession,
    private val runtime: GeckoRuntime,
    private val privateMode: Boolean,
    private val drain: PortDrain<WebExtension.Port>,
    private val currentUrl: () -> String?,
    private val changed: () -> Unit,
) : AutoCloseable {
    private var extension: WebExtension? = null
    private var port: WebExtension.Port? = null
    private var closed = false
    private var readable = false
    private var reading: ((String?, Int, Boolean?) -> Unit)? = null
    private var requestId: String? = null
    private class Status(val address: String, val report: (Boolean) -> Unit) {
        var sent: String? = null
    }
    private var status: Status? = null
    private class PrintRequest(val id: String, val address: String, val reply: (PrintArticle?) -> Unit)
    private var print: PrintRequest? = null
    private class Limit(val id: String, val address: String, val reply: (Long?) -> Unit)
    private var limit: Limit? = null
    private class Hit(val id: String, val address: String, val reply: (Boolean) -> Unit)
    private var hit: Hit? = null
    private class PartReply(val id: String, val address: String, val receive: (JSONObject) -> Unit)
    private var part: PartReply? = null
    private var picture: PartReply? = null
    private var fields: PartReply? = null
    private var group: PartReply? = null
    private var mark: PartReply? = null
    val partPort: Any? get() = if (closed) null else matchingPort()
    val available get() = readable && matchingPort() != null

    fun install(): GeckoResult<Void> =
        readerExtension(runtime, privateMode).then { loaded ->
            if (!closed && session.isOpen && loaded != null) {
                extension = loaded
                session.webExtensionController.setMessageDelegate(loaded, object : WebExtension.MessageDelegate {
                    override fun onConnect(candidate: WebExtension.Port) {
                        val sender = candidate.sender
                        if (closed || sender.session !== session || sender.webExtension.id != EXTENSION_ID ||
                            !sender.isTopLevel || sender.environmentType != WebExtension.MessageSender.ENV_TYPE_CONTENT_SCRIPT ||
                            toolUrl(sender.url) == null) {
                            candidate.disconnect()
                            return
                        }
                        val awaiting = status?.takeIf { it.sent == null }
                        reset()
                        status = awaiting
                        port = candidate
                        drain.track(candidate)
                        candidate.setDelegate(object : WebExtension.PortDelegate {
                            override fun onPortMessage(message: Any, candidate: WebExtension.Port) {
                                if (candidate !== matchingPort()) return
                                val data = message as? JSONObject ?: return
                                if (data.optString("type") in listOf("groupText", "groupLine")) {
                                    val line = data.optString("type") == "groupLine"
                                    val active = (if (line) mark else group) ?: return
                                    if (privateMode || session.settings.usePrivateMode ||
                                        active.id != data.opt("id") || active.address != currentUrl() ||
                                        active.address != data.opt("url")) return
                                    if (line) mark = null else group = null
                                    active.receive(data)
                                } else if (data.optString("type") == "phoneBoxes") {
                                    val active = fields ?: return
                                    if (privateMode || session.settings.usePrivateMode || active.id != data.opt("id") ||
                                        active.address != currentUrl()) return
                                    active.receive(data)
                                } else if (data.optString("type") == "picturePosition") {
                                    val expected = picture ?: return
                                    if (privateMode || session.settings.usePrivateMode || expected.id != data.opt("id") ||
                                        expected.address != currentUrl()) return
                                    picture = null
                                    expected.receive(data)
                                } else if (data.optString("type") in setOf("partBox", "partHidden")) {
                                    val expected = part ?: return
                                    if (expected.id != data.opt("id") || expected.address != currentUrl()) return
                                    part = null
                                    expected.receive(data)
                                } else if (data.optString("type") == "documentPart") {
                                    val expected = hit ?: return
                                    if (expected.id != data.optString("id") || expected.address != currentUrl()) return
                                    hit = null
                                    expected.reply(data.opt("allowed") == true)
                                } else if (data.optString("type") == "fileLimit") {
                                    val request = limit ?: return
                                    if (privateMode || session.settings.usePrivateMode || request.id != data.opt("id") ||
                                        request.address != currentUrl() || request.address != data.opt("url")) return
                                    limit = null
                                    val size = data.opt("bytes") as? Number
                                    request.reply(size?.toLong()?.takeIf {
                                        it in 1..100_000_000_000_000L && it.toDouble() == size.toDouble()
                                    })
                                } else if (data.optString("type") == "printArticle") {
                                    val request = print ?: return
                                    if (privateMode || session.settings.usePrivateMode || request.id != data.opt("id") ||
                                        request.address != currentUrl() || request.address != data.opt("url")) return
                                    print = null
                                    request.reply(data.optJSONObject("reading")?.let(PrintArticle::read))
                                } else if (data.optString("type") == "missingPage") {
                                    val pending = status ?: return
                                    if (pending.sent == null || pending.sent != data.optString("id") ||
                                        pending.address != currentUrl()) return
                                    val short = data.opt("short") as? Boolean ?: return
                                    status = null
                                    pending.report(short)
                                } else if (data.optString("type") == "checkReaderState") {
                                    readable = data.optBoolean("readerable")
                                    if (readable) startReading()
                                    changed()
                                } else if (data.optString("type") == "reading" && !privateMode && !session.settings.usePrivateMode &&
                                    requestId != null && requestId == data.optString("id") && data.optString("url") == currentUrl()) {
                                    val percent = data.optInt("percent", -1)
                                    val words = data.opt("text") as? String
                                    if (percent in 0..100 && (words == null || words.length <= ARTICLE_LIMIT)) {
                                        reading?.invoke(words, percent, data.opt("scrolled") as? Boolean)
                                    }
                                }
                            }

                            override fun onDisconnect(candidate: WebExtension.Port) {
                                drain.disconnecting(candidate)
                                if (port === candidate) {
                                    port = null
                                    fields = null
                                    group = null
                                    mark = null
                                    picture = null
                                    part = null
                                    readable = false
                                    changed()
                                }
                            }
                        })
                        checkDocument()
                    }
                }, SOURCE_PORT)
            }
            GeckoResult.fromValue<Void>(null)
        }

    fun watchReading(update: ((String?, Int, Boolean?) -> Unit)?) {
        if (update === reading) return
        if (requestId != null) port?.postMessage(JSONObject().put("action", "forgetReading"))
        requestId = null
        reading = update?.takeIf { !closed && !privateMode && !session.settings.usePrivateMode }
        startReading()
    }

    private fun startReading() {
        if (closed || privateMode || !available || requestId != null || reading == null || session.settings.usePrivateMode) return
        val selected = matchingPort() ?: return
        val id = UUID.randomUUID().toString()
        requestId = id
        selected.postMessage(JSONObject().put("action", "readPosition").put("id", id)
            .put("url", currentUrl()).put("limit", ARTICLE_LIMIT))
    }

    /** Only a yes/no result leaves the visible document. Never send its text to native code. */
    fun classify(points: FloatArray, reply: (Boolean) -> Unit): Boolean {
        if (closed || points.size !in listOf(2, 4) || points.any { it !in 0f..1f }) return false
        val address = currentUrl() ?: return false
        val selected = matchingPort() ?: return false
        val request = Hit(UUID.randomUUID().toString(), address, reply)
        hit = request
        selected.postMessage(JSONObject().put("action", "documentPart").put("id", request.id)
            .put("url", address).put("points", org.json.JSONArray(points.toList())))
        return true
    }

    /** Hide-part replies are single-use and bound to the same verified top-level port and address. */
    fun movePicture(peer: Any, key: String, y: Double?, reply: ((JSONObject) -> Unit)? = null): Boolean {
        val selected = matchingPort()?.takeIf { it === peer && !closed && !privateMode && !session.settings.usePrivateMode }
            ?: return false
        val address = currentUrl() ?: return false
        val id = UUID.randomUUID().toString()
        picture = reply?.let { PartReply(id, address, it) }
        selected.postMessage(JSONObject().put("action", "pagePicture").put("id", id).put("url", address)
            .put("key", key).put("end", y == null).put("y", y))
        return true
    }

    fun sendPart(peer: Any, command: JSONObject, reply: ((JSONObject) -> Unit)? = null): Boolean {
        val selected = matchingPort()?.takeIf { it === peer && !closed } ?: return false
        val address = currentUrl() ?: return false
        val id = UUID.randomUUID().toString()
        part = reply?.let { PartReply(id, address, it) }
        selected.postMessage(command.put("action", "hidePart").put("id", id).put("url", address))
        return true
    }

    fun fileLimit(reply: (Long?) -> Unit) {
        val address = currentUrl()
        val selected = matchingPort()
        if (address == null || selected == null || closed || privateMode || session.settings.usePrivateMode) {
            return reply(null)
        }
        val request = Limit(UUID.randomUUID().toString(), address, reply)
        limit = request
        fun withoutSize() {
            if (limit === request) {
                limit = null
                reply(null)
            }
        }
        try {
            selected.postMessage(JSONObject().put("action", "fileLimit").put("id", request.id).put("url", address))
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ withoutSize() }, 350)
        } catch (_: RuntimeException) {
            withoutSize()
        }
    }

    /** A one-use reply to an explicit print request, scoped to this top-level document. */
    fun printArticle(address: String, reply: (PrintArticle?) -> Unit): AutoCloseable? {
        if (closed || privateMode || session.settings.usePrivateMode || address != currentUrl()) return null
        val selected = matchingPort() ?: return null
        val request = PrintRequest(UUID.randomUUID().toString(), address, reply)
        print = request
        try {
            selected.postMessage(JSONObject().put("action", "printArticle").put("id", request.id).put("url", address))
        } catch (_: IllegalStateException) {
            print = null
            return null
        }
        return AutoCloseable { if (print === request) print = null }
    }

    fun applyStyle(peer: Any, style: PageTextStyle): Boolean {
        val selected = matchingPort()?.takeIf { it === peer && !closed } ?: return false
        val address = currentUrl() ?: return false
        selected.postMessage(JSONObject().put("action", "pageStyle").put("url", address)
            .put("tone", style.tone.name).put("wider", style.wider))
        return true
    }

    fun inspectStatus(address: String, report: (Boolean) -> Unit) {
        if (closed || address != currentUrl()) return
        status = Status(address, report)
        sendStatusCheck()
    }

    private fun sendStatusCheck() {
        val pending = status ?: return
        if (pending.sent != null || pending.address != currentUrl()) return
        val selected = matchingPort() ?: return
        val id = UUID.randomUUID().toString()
        pending.sent = id
        selected.postMessage(JSONObject().put("action", "documentStatus").put("id", id).put("url", pending.address))
    }

    fun watchPhoneFields(peer: Any, colour: String, receive: (JSONObject) -> Unit): Boolean {
        if (privateMode || closed || session.settings.usePrivateMode) return false
        val selected = matchingPort()?.takeIf { it === peer } ?: return false
        val address = currentUrl() ?: return false
        val active = PartReply(UUID.randomUUID().toString(), address, receive)
        fields = active
        selected.postMessage(JSONObject().put("action", "phoneFields").put("command", "observe")
            .put("id", active.id).put("url", address).put("colour", colour))
        return true
    }

    fun phoneAction(peer: Any, command: String, revision: Int) {
        val active = fields ?: return
        val selected = port?.takeIf { it === peer } ?: return
        if (command == "retire") fields = null
        else if (closed || privateMode || session.settings.usePrivateMode || currentUrl() != active.address ||
            matchingPort() !== peer || command !in setOf("another", "next", "clear")) return
        selected.postMessage(JSONObject().put("action", "phoneFields").put("command", command)
            .put("id", active.id).put("url", active.address).put("revision", revision))
    }

    /** A one-use request on the exact top-level port of the temporary reading session. */
    fun readGroup(address: String, reply: (String?, Boolean, String) -> Unit): Boolean {
        val target = matchingPort() ?: return false
        if (closed || privateMode || session.settings.usePrivateMode || currentUrl() != address || group != null) return false
        val id = UUID.randomUUID().toString()
        group = PartReply(id, address) { data ->
            val text = (data.opt("text") as? String)?.takeIf { it.length <= ARTICLE_LIMIT }
            reply(text, data.opt("signIn") == true, id)
        }
        target.postMessage(JSONObject().put("action", "readGroup").put("id", id).put("url", address))
        return true
    }

    fun groupLine(address: String, id: String, words: String, reply: (List<Float>?) -> Unit): Boolean {
        val target = matchingPort() ?: return false
        if (closed || privateMode || session.settings.usePrivateMode || currentUrl() != address || mark != null ||
            words.length !in 1..96) return false
        mark = PartReply(id, address) { data ->
            val line = data.optJSONArray("line")?.takeIf { it.length() == 3 }
            reply(line?.let { List(3) { n -> it.optDouble(n).toFloat() } }?.takeIf { points ->
                points.all { it in 0f..1f } && points[0] < points[1]
            })
        }
        target.postMessage(JSONObject().put("action", "groupLine").put("id", id).put("url", address).put("words", words))
        return true
    }

    fun reset() {
        group = null
        mark = null
        limit = null
        fields = null
        picture = null
        part = null
        hit = null
        status = null
        print = null
        requestId = null
        readable = false
        val old = port
        port = null
        // Ask the same peer that handles pagehide, including when a navigation is cancelled.
        old?.retireWithSession(drain)
    }

    fun checkDocument() {
        sendStatusCheck()
        matchingPort()?.postMessage(JSONObject().put("action", "checkReaderState"))
    }

    fun prepare(): ReaderRequest? {
        if (!available) return null
        val selected = matchingPort() ?: return null
        val addon = extension ?: return null
        val source = currentUrl() ?: return null
        val id = UUID.randomUUID().toString()
        val internalPage = Uri.parse(addon.metaData.baseUrl).buildUpon()
            .appendPath("readerview.html").appendQueryParameter("url", source).appendQueryParameter("id", id).build()
        return ReaderRequest(addon, internalPage.toString()) {
            if (closed || matchingPort() !== selected) false
            else {
                selected.postMessage(JSONObject().put("action", "cachePage").put("id", id))
                true
            }
        }
    }

    private fun matchingPort(): WebExtension.Port? {
        val current = toolUrl(currentUrl()) ?: return null
        // Page start and the component's pagehide disconnect invalidate the port. A pushState URL
        // within that document keeps the same top-level port and its original sender URL.
        return port?.takeIf { candidate ->
            toolUrl(candidate.sender.url)?.let { sameOrigin(it, current) } == true
        }
    }

    override fun close() {
        closed = true
        reading = null
        reset()
        extension?.let { session.webExtensionController.setMessageDelegate(it, null, SOURCE_PORT) }
        extension = null
    }

    companion object {
        internal const val EXTENSION_ID = "reader@lemma.invalid"
        internal const val VIEW_PORT = "lemmaReaderView"
        private const val ARTICLE_LIMIT = 160_000
        private const val SOURCE_PORT = "mozacReaderview"
        private const val EXTENSION_ROOT = "resource://android/assets/extensions/lemma-reader/"
        private val installed = WeakHashMap<GeckoRuntime, GeckoResult<WebExtension>>()

        private fun readerExtension(runtime: GeckoRuntime, privateMode: Boolean): GeckoResult<WebExtension> =
            installed.getOrPut(runtime) {
                val controller = runtime.webExtensionController
                controller.ensureBuiltIn(EXTENSION_ROOT, EXTENSION_ID).then { extension ->
                    val loaded = checkNotNull(extension)
                    if (!privateMode || loaded.metaData.allowedInPrivateBrowsing) GeckoResult.fromValue(loaded)
                    else controller.setAllowedInPrivateBrowsing(loaded, true)
                }
            }
    }
}

internal class ReaderRequest(
    val extension: WebExtension,
    val viewerUrl: String,
    val cache: () -> Boolean,
)
