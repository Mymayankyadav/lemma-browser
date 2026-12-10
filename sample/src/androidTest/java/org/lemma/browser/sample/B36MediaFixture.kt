// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.annotation.TargetApi
import android.app.Instrumentation
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import org.json.JSONObject
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.MenuContext
import org.lemma.browser.shell.MenuTarget
import org.lemma.browser.shell.features.DownloadController
import org.lemma.browser.shell.features.DownloadFileAction
import org.lemma.browser.shell.features.DownloadState
import org.lemma.browser.shell.media.MediaTranscript
import org.lemma.browser.shell.R as ShellR
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** S-7 against the same owner menus and Gecko transport as the sample app. */
@TargetApi(Build.VERSION_CODES.Q)
object B36MediaFixture {
    @JvmStatic
    fun run(activity: MainActivity, instrumentation: Instrumentation) {
        val browser = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ManualTabView
        val captions = LinkedBlockingQueue<MediaTranscript>()
        instrumentation.runOnMainSync { activity.mediaSaveHooks.notes = { captions.offer(it) } }
        Bf4PasskeyTlsFixture().use { tls ->
            val pages = linkedMapOf(
                "direct-off" to "B36 direct Off",
                "hls" to "B36 HLS",
                "dash" to "B36 DASH",
                "mse" to "B36 MSE",
                "eme" to "B36 EME encrypted",
                "direct-ask" to "B36 direct Ask",
            )
            val urls = pages.keys.associateWith { tls.registerMediaResource("b36/$it.html") }
            for (name in listOf("direct.mp4", "protected.mp4", "playlist.m3u8", "manifest.mpd", "captions.vtt")) {
                tls.registerMediaResource("b36/$name")
            }
            val first = urls.getValue("direct-off")
            val ready = CompletableFuture<Unit>()
            instrumentation.runOnMainSync {
                val gecko = descendants(browser).filterIsInstance<GeckoView>().single { it.isShown }
                tls.attachCertificate(checkNotNull(gecko.session), first, pages.getValue("direct-off"), ready)
                navigate(activity, first)
            }
            ready.get(25, TimeUnit.SECONDS)
            for ((id, title) in pages) {
                val url = urls.getValue(id)
                if (url != first) instrumentation.runOnMainSync { navigate(activity, url) }
                await("fixture $id to load") { titleIs(activity, instrumentation, title) }
                // The native sheet snapshots the actions when opened. A page title can arrive before
                // the separate media-presence message, especially for a player that has never played.
                await("Save options capability for $id") {
                    var available = false
                    instrumentation.runOnMainSync {
                        val address = browser.selectedPersonalTab()?.address
                        if (address == url.toASCIIString()) {
                            val context = MenuContext(MenuTarget.PAGE, isPrivate = false, url = address)
                            available = browser.menuRegistry.actions(context).any { it.label == "Save options…" }
                        }
                    }
                    available
                }
                openOptions(activity, instrumentation, id)
                val why = activity.getString(ShellR.string.browser_media_why)
                val direct = activity.getString(ShellR.string.browser_media_save_video_file)
                val offered = activity.getString(ShellR.string.browser_media_site_download)
                if (id == "direct-ask") {
                    check(has(instrumentation, offered)) { "The licensed fixture's download link was missing" }
                    verifyAskAndDownload(activity, instrumentation, direct, tls.origin.toASCIIString())
                    openOptions(activity, instrumentation, "direct-ask captions after download")
                    click(instrumentation, "Save captions as text")
                    val transcript = checkNotNull(captions.poll(12, TimeUnit.SECONDS))
                    check(transcript.pageUrl == url.toASCIIString())
                    check(transcript.text.contains("[00:00] Synthetic lecture caption") &&
                        transcript.text.contains("[00:02] Second fixture cue"))
                    verifyCapture(activity, instrumentation, first)
                } else {
                    check(!has(instrumentation, direct) && !has(instrumentation, offered)) { "Save row leaked on $id" }
                    if (id == "direct-off") {
                        check(!has(instrumentation, why))
                        B30MenuFixture.clickDialogButton(instrumentation, activity.getString(android.R.string.cancel))
                    } else {
                        click(instrumentation, why)
                        await("the protected explanation on $id") {
                            has(instrumentation, activity.getString(ShellR.string.browser_media_stream_explanation))
                        }
                        B30MenuFixture.clickDialogButton(instrumentation, activity.getString(android.R.string.ok))
                    }
                }
            }
        }
    }

    private fun verifyAskAndDownload(activity: MainActivity, instrumentation: Instrumentation, direct: String, origin: String) {
        val ask = activity.getString(ShellR.string.browser_media_confirm_save)
        val save = activity.getString(ShellR.string.browser_save)
        click(instrumentation, direct)
        await("the first Ask confirmation") { has(instrumentation, ask) }
        B30MenuFixture.clickDialogButton(instrumentation, activity.getString(android.R.string.cancel))
        openOptions(activity, instrumentation, "direct-ask after cancelling the first confirmation")
        click(instrumentation, direct)
        await("a second independent Ask confirmation") { has(instrumentation, ask) }
        B30MenuFixture.clickDialogButton(instrumentation, save)
        await("the Android download warning") { has(instrumentation, activity.getString(ShellR.string.browser_download)) }
        val licence = activity.getString(ShellR.string.browser_media_licence_cc)
        val warning = activity.getString(ShellR.string.browser_download_description, "Synthetic lecture.mp4")
        check(has(instrumentation, "$warning\nSynthetic lecture\n$origin\n$licence"))
        val directory = File(activity.noBackupFilesDir, "media-downloads")
        val existing = directory.listFiles().orEmpty().toSet()
        val downloads = DownloadController.forContext(activity)
        val previousIds = downloads.records().map { it.id }.toSet()
        B30MenuFixture.clickDialogButton(instrumentation, save)
        var entry: File? = null
        var saved: Uri? = null
        var savedName: String? = null
        try {
            B33DownloadFixture.allowNotificationsIfRequested(activity, instrumentation)
            await("the published file and its provenance") {
                val file = directory.listFiles { it.extension == "json" }.orEmpty().singleOrNull { it !in existing }
                    ?: return@await false
                entry = file
                val metadata = JSONObject(file.readText())
                check(metadata.getString("title") == "Synthetic lecture")
                check(metadata.getString("source_origin") == origin && metadata.getString("page_origin") == origin)
                check(metadata.getString("licence_hint") == licence)
                val uri = Uri.parse(metadata.getString("saved"))
                saved = uri
                val columns = arrayOf(MediaStore.Downloads.IS_PENDING, MediaStore.Downloads.MIME_TYPE, MediaStore.Downloads.DISPLAY_NAME)
                activity.contentResolver.query(uri, columns, null, null, null)?.use {
                    if (!it.moveToFirst() || it.getInt(0) != 0) false
                    else {
                        check(it.getString(1) == "video/mp4" && it.getString(2).endsWith(".mp4"))
                        savedName = it.getString(2)
                        true
                    }
                } == true
            }
            val payload = checkNotNull(activity.contentResolver.openInputStream(checkNotNull(saved))).use { it.readBytes() }
            val digest = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
            check(digest == "3ff0b4c303378650e45f514dba2e9db9545731cbd9f06698577134970e320eac")
            val uri = checkNotNull(saved)
            val name = checkNotNull(savedName)
            await("the same published file in the Downloads index") {
                downloads.records().any { row ->
                    row.id !in previousIds && row.state == DownloadState.COMPLETE && row.name == name &&
                        downloads.fileUri(row) == uri
                }
            }
            openMenuItem(instrumentation, activity.getString(ShellR.string.library_downloads))
            val complete = activity.getString(ShellR.string.library_complete)
            await("the completed $name row in Library Downloads") {
                visibleNodes(instrumentation).any { node ->
                    val lines = node.contentDescription?.toString()?.lines().orEmpty()
                    lines.firstOrNull() == name && lines.lastOrNull() == complete
                }
            }
            click(instrumentation, activity.getString(ShellR.string.library_back))
        } finally {
            try {
                saved?.let { uri ->
                    val row = downloads.records().firstOrNull { it.id !in previousIds && downloads.fileUri(it) == uri }
                    if (row == null) activity.contentResolver.delete(uri, null, null)
                    else {
                        val deleted = CompletableFuture<Boolean>()
                        downloads.perform(activity, row.id, DownloadFileAction.DELETE) { deleted.complete(it) }
                        check(deleted.get(10, TimeUnit.SECONDS)) { "Could not remove the fixture download" }
                    }
                }
            } finally {
                entry?.delete()
            }
        }
    }

    private fun verifyCapture(activity: MainActivity, instrumentation: Instrumentation, first: URI) {
        val directory = File(activity.noBackupFilesDir, "media-capture-inbox")
        val previous = directory.listFiles().orEmpty().toSet()
        try {
            click(instrumentation, "Seek to two seconds")
            await("the player to seek to two seconds") {
                titleIs(activity, instrumentation, "B36 direct Ask at two seconds")
            }
            openOptions(activity, instrumentation, "direct-ask after seeking to two seconds")
            click(instrumentation, "Save this moment")
            await("the captured moment on disk") {
                directory.listFiles { file -> file.extension == "json" && file !in previous }.orEmpty().isNotEmpty()
            }
            instrumentation.runOnMainSync { navigate(activity, first) }
            await("navigation away from the saved moment") { titleIs(activity, instrumentation, "B36 direct Off") }
            openMenuItem(instrumentation, "Capture inbox")
            click(instrumentation, "Synthetic lecture · 00:02")
            await("the reopened player to resume at two seconds") {
                titleIs(activity, instrumentation, "B36 direct Ask at two seconds")
            }
        } finally {
            directory.listFiles { file -> file.extension == "json" && file !in previous }.orEmpty().forEach(File::delete)
        }
    }

    private fun navigate(activity: MainActivity, uri: URI) {
        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        (content.getChildAt(0) as ManualTabView).openOmnibox()
        val address = activity.findViewById<EditText>(ShellR.id.browser_address)
        address.setText(uri.toASCIIString())
        address.onEditorAction(EditorInfo.IME_ACTION_GO)
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }

    private fun titleIs(activity: MainActivity, instrumentation: Instrumentation, title: String): Boolean {
        var matches = false
        instrumentation.runOnMainSync { matches = activity.title.toString() == title }
        return matches
    }

    private fun openOptions(activity: MainActivity, instrumentation: Instrumentation, stage: String) {
        lateinit var observation: MediaMenuObservation
        instrumentation.runOnMainSync { observation = MediaMenuObservation(activity) }
        try {
            openMenuItem(instrumentation, "Save options…")
            await("the media Save options sheet on $stage") { has(instrumentation, "Save this moment") }
        } catch (failure: IllegalStateException) {
            val labels = B30MenuFixture.visibleControlLabels(instrumentation)
            var state = ""
            instrumentation.runOnMainSync { state = observation.describe() }
            throw IllegalStateException("${failure.message}. $state. Visible controls: $labels", failure)
        } finally {
            instrumentation.runOnMainSync { observation.close() }
        }
    }

    /** Observe the native request without issuing a command or warming the document's actor. UI thread only. */
    private class MediaMenuObservation(activity: MainActivity) : AutoCloseable {
        private val browser = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ManualTabView
        private val session = descendants(browser).filterIsInstance<GeckoView>().single { it.isShown }.session
        private val attachment = field(activity, "mediaSave")
        private val connection = (field(attachment, "connections") as? Map<*, *>)?.get(session)
        private val before = state()
        private val restores = mutableListOf<() -> Unit>()
        private val replies = mutableListOf<String>()

        init {
            val documents = (field(connection, "documents") as? Map<*, *>)?.values.orEmpty()
            for (document in documents) {
                val port = field(document, "port") as? WebExtension.Port ?: continue
                val original = field(port, "delegate") as? WebExtension.PortDelegate ?: continue
                val observer = object : WebExtension.PortDelegate {
                    override fun onPortMessage(message: Any, port: WebExtension.Port) {
                        original.onPortMessage(message, port)
                        val data = (message as? String)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return
                        if (data.optString("type") != "reply") return
                        val media = data.optJSONArray("media")
                        val entries = (0 until (media?.length() ?: 0)).map { index ->
                            val item = media?.optJSONObject(index)
                            "${item?.optString("type")}/${item?.optString("kind")}/frameMatches=${item?.optString("frame") == field(document, "address")}"
                        }
                        val stage = when (val value = data.optString("stage")) {
                            "actor-unregistered", "missing-tab-context", "missing-sender-frame", "missing-frame-global",
                            "unexpected-child-response", "wrong-child-extension", "wrong-child-request", "missing-extension-child",
                            "missing-child-document", "private-document-guard", "missing-content-context", "missing-content-sandbox",
                            "registration-failed", "bind-failed", "bound" -> value
                            else -> "unreported"
                        }
                        replies.add("request=${data.optLong("request")}, ok=${data.optBoolean("ok")}, " +
                            "reason=${data.optString("reason")}, stage=$stage, setup=${data.optString("setup").take(250)}, " +
                            "existing=${data.optString("existing").take(250)}, error=${data.optString("error")}, " +
                            "line=${data.optString("line")}, entries=$entries")
                    }

                    override fun onDisconnect(port: WebExtension.Port) {
                        port.setDelegate(original)
                        original.onDisconnect(port)
                        replies.add("disconnected")
                    }
                }
                port.setDelegate(observer)
                restores.add { if (field(port, "delegate") === observer) port.setDelegate(original) }
            }
        }

        private fun state() = "url=${browser.selectedPersonalTab()?.address}, selected=${field(attachment, "active") === session}, " +
            "flow=${field(attachment, "flow")}, revision=${field(connection, "revision")}, requests=${field(connection, "nextRequest")}"

        fun describe() = "Media before=[$before] after=[${state()}] observedPorts=${restores.size} replies=$replies"

        override fun close() = restores.forEach { it() }

        private fun field(owner: Any?, name: String): Any? = owner?.let {
            it.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(it)
        }
    }

    private fun openMenuItem(instrumentation: Instrumentation, label: String) {
        click(instrumentation, "Menu")
        B30MenuFixture.clickPageMenuItem(instrumentation, label)
    }

    private fun has(instrumentation: Instrumentation, label: String): Boolean = any(instrumentation, label) { true }

    private fun click(instrumentation: Instrumentation, label: String) = await("click $label") {
        any(instrumentation, label) { node ->
            var item: AccessibilityNodeInfo? = node
            while (item != null) {
                if (item.isClickable) return@any item.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                item = item.parent
            }
            false
        }
    }

    private fun any(instrumentation: Instrumentation, label: String, predicate: (AccessibilityNodeInfo) -> Boolean): Boolean =
        visibleNodes(instrumentation).any {
            (it.text?.toString() == label || it.contentDescription?.toString() == label) && predicate(it)
        }

    private fun visibleNodes(instrumentation: Instrumentation): Sequence<AccessibilityNodeInfo> = sequence {
        // Gecko exposes the page's seek button as a virtual child. Native text searches skip it.
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return@sequence
        val pending = ArrayDeque<AccessibilityNodeInfo>()
        pending.add(root)
        while (pending.isNotEmpty()) {
            val node = pending.removeFirst()
            if (node.isVisibleToUser) yield(node)
            for (index in 0 until node.childCount) node.getChild(index)?.let(pending::addLast)
        }
    }

    private fun await(description: String, detect: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 12_000
        do {
            if (detect()) return
            SystemClock.sleep(40)
        } while (SystemClock.uptimeMillis() < end)
        error("Timed out waiting for $description")
    }
}
