// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import android.widget.LinearLayout
import org.lemma.browser.approvals.look.*
import org.lemma.browser.shell.R
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.mozilla.geckoview.GeckoSession
import java.io.File
import java.util.UUID

/** Owns one prompt. Only the final Give action hands a readable path to this document. */
internal class LineFilePrompt(
    private val activity: Activity,
    private val session: GeckoSession,
    private val site: String,
    private val request: OwnerInteraction.Request,
    private val kinds: List<String>,
    private val types: List<String>,
    private val live: () -> Boolean,
    private val camera: ((File) -> Unit) -> Unit,
    private val confirm: (Uri) -> Boolean,
) {
    private val decor = activity.window.decorView
    private val host = decor.lineHost()
    private val page = host?.page
    private val services = host?.services
    private val photos = mutableListOf<File>()
    private var temporary: Uri? = null
    private var presented: LineSheet? = null
    private lateinit var rules: FileRules

    private fun current(): Boolean {
        val now = host?.page
        if (request.pending && live() && !activity.isFinishing && !activity.isDestroyed &&
            !activity.isInPictureInPictureMode && BrowserChromePreferences(activity).lineLook &&
            session.isOpen && !session.settings.usePrivateMode && decor.lineHost() === host &&
            host?.services === services && (host == null || (page != null && now != null && !now.isPrivate &&
                page.id == now.id && now.address == page.address && now.session === session))) return true
        request.cancel()
        return false
    }

    private fun discard(uri: Uri) {
        val file = uri.path?.let(::File)
        if (file?.parentFile?.name == "lemma-camera") file.delete()
        else BrowserSystemActivity.removeUpload(uri)
    }

    fun open(limit: (((Long?) -> Unit) -> Unit)?) {
        val retire = request.whenFinished
        request.whenFinished = {
            retire?.invoke()
            photos.forEach(File::delete)
            temporary?.let(::discard)
            presented = null
        }
        fun start(max: Long?) {
            if (!current()) return
            rules = FileRules(kinds, max)
            recent { show(it) }
        }
        if (limit == null) start(null) else limit(::start)
    }

    private fun recent(done: (List<AppFile>) -> Unit) {
        val query = services?.filesThatFit ?: return done(emptyList())
        var answered = false
        fun reply(rows: List<AppFile>) {
            if (answered) return
            answered = true
            if (!current()) return
            done(rows.asSequence().filter {
                it.uri.scheme == "content" && !it.uri.authority.isNullOrBlank() &&
                    (it.kind == "application/pdf" || it.kind.startsWith("image/")) &&
                    it.name.isNotBlank() && '/' !in it.name && '\\' !in it.name && it.size >= 0
            }.distinctBy { it.uri }.take(5).toList())
        }
        decor.postDelayed({ reply(emptyList()) }, 1200)
        query(listOf("application/pdf", "image/*"), null) { rows -> activity.runOnUiThread { reply(rows) } }
    }

    private fun act(sheet: LineSheet, action: () -> Unit) {
        if (sheet !== presented || !sheet.acceptingInput || sheet.window?.decorView?.hasWindowFocus() != true || !current()) return
        presented = null
        request.hide()
        action()
    }

    private fun show(files: List<AppFile>) {
        if (!current()) return
        lateinit var sheet: LineSheet
        sheet = FileChoices(activity, site, rules, files,
            phone = { act(sheet, ::phone) },
            scan = if (rules.accepts("Scan.pdf", "application/pdf")) ({ act(sheet, ::scan) }) else null,
            photo = if (types.any { it.startsWith("image/") } && rules.accepts("Photo.jpg", "image/jpeg")) ({
                act(sheet) { camera { chosen(Uri.fromFile(it), "image/jpeg") } }
            }) else null,
            give = { file -> act(sheet) { give(file) } },
            cancel = { act(sheet, request::cancel) },
        ).sheet()
        presented = sheet
        request.show(sheet)
    }

    private fun phone() {
        val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).apply {
            type = types.singleOrNull() ?: "*/*"
            if (types.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, types.toTypedArray())
        }
        BrowserSystemActivity.pick(activity, picker) { accepted, files ->
            if (!accepted || files.size != 1 || !current()) {
                files.forEach(BrowserSystemActivity::removeUpload)
                request.cancel()
            } else {
                val file = files.single()
                val extension = file.lastPathSegment.orEmpty().substringAfterLast('.', "").lowercase()
                chosen(file, MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream")
            }
        }
    }

    private fun scan(): Unit = camera { photo ->
        if (!current()) {
            photo.delete()
            return@camera
        }
        photos.add(photo)
        val count = photos.size
        lateinit var sheet: LineSheet
        val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        if (count < ScannedPaper.MAX_PAGES) {
            body.addView(LineButtons.button(activity, activity.getString(R.string.line_upload_add), LineButtons.Style.SECOND) {
                act(sheet) { scan() }
            })
        }
        val make = LineButtons.button(activity, activity.getString(R.string.line_upload_make)) { act(sheet, ::makePdf) }
        val cancel = LineButtons.button(activity, activity.getString(android.R.string.cancel), LineButtons.Style.SECOND) {
            act(sheet, request::cancel)
        }
        sheet = LineSheet(activity, activity.getString(R.string.line_upload_scan), body,
            activity.resources.getQuantityString(R.plurals.line_upload_count, count, count),
            LineButtons.pair(activity, cancel, make))
        presented = sheet
        request.show(sheet)
    }

    private fun makePdf() {
        val pages = photos.toList()
        val folder = File(activity.cacheDir, "lemma-uploads/${UUID.randomUUID()}")
        val file = File(folder, "Scan.pdf")
        Thread({
            val rendered = runCatching {
                check(folder.mkdirs())
                file.outputStream().use { ScannedPaper.write(pages, it) }
            }.isSuccess
            pages.forEach(File::delete)
            activity.runOnUiThread {
                photos.clear()
                if (rendered) chosen(Uri.fromFile(file), "application/pdf") else {
                    folder.deleteRecursively()
                    failed()
                }
            }
        }, "Scan paper").start()
    }

    private fun chosen(uri: Uri, type: String) {
        if (!current()) return discard(uri)
        temporary?.let(::discard)
        temporary = uri
        val file = File(requireNotNull(uri.path))
        show(listOf(AppFile(uri, file.name, type, file.length())))
    }

    private fun give(selected: AppFile) {
        if (!current()) return
        if (selected.uri == temporary) return deliver(selected.uri, selected)
        // The owner has chosen one row. Recheck the live shelf before reading any of its bytes.
        decor.post {
            if (!current()) return@post
            recent { offered ->
                val entry = offered.firstOrNull {
                    it.uri == selected.uri && it.kind == selected.kind && it.name == selected.name && it.size == selected.size
                }
                if (entry == null) failed() else BrowserSystemActivity.recentUpload(activity, entry) { copy ->
                    if (copy == null) failed() else deliver(copy, selected)
                }
            }
        }
    }

    private fun deliver(copy: Uri, selected: AppFile) {
        val file = copy.path?.let(::File)
        if (!current() || file == null || !file.isFile || file.length() != selected.size ||
            rules.check(file.name, selected.kind, file.length()) != Fit.OK) {
            discard(copy)
            return failed()
        }
        temporary = copy
        request.finish {
            if (confirm(copy)) temporary = null
        }
    }

    private fun failed() {
        if (current()) {
            host?.note(activity.getString(R.string.line_upload_failed))
            show(emptyList())
        }
    }
}
