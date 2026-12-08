// SPDX-License-Identifier: MPL-2.0
@file:Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")

package org.lemma.browser.shell.settings

import android.app.Activity
import android.app.AlertDialog
import android.app.Fragment
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Context
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.view.View
import android.view.ViewTreeObserver
import android.webkit.URLUtil
import android.widget.Toast
import org.lemma.browser.shell.R
import org.lemma.browser.shell.features.BrowserDownloads
import org.lemma.browser.shell.features.OwnerInteraction
import org.lemma.browser.shell.features.safeFileName
import org.mozilla.geckoview.WebResponse
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.Executors

/** Personal download destinations and the platform picker for the owner-visible browser. */
internal class BrowserDownloadSettings(
    private val activity: Activity,
    private val preferences: BrowserPreferences,
    private val readerAvailable: () -> Boolean = { false },
    private val settingsWindow: () -> View? = { activity.window.decorView },
) : AutoCloseable {
    private var closed = false
    private val download = OwnerInteraction(secureDialogs = false) { canPresent() && activity.hasWindowFocus() }
    private val folder = OwnerInteraction(secureDialogs = false) { canPresent() && settingsWindow()?.hasWindowFocus() == true }
    private val app = activity.applicationContext
    private val resolver = app.contentResolver
    private val defaultLocation = BrowserPreferences.DownloadLocation.default

    val controls = DownloadsSettings(
        chooseLocation = ::chooseLocation,
        locationLabel = ::locationLabel,
        askWhereToSaveAvailable = true,
        pdfViewers = setOf(PdfViewer.ANDROID_VIEWER),
    )

    val opensPdfInAndroid: Boolean
        get() = effectivePdfViewer(preferences[BrowserPreferences.OpenPdfsIn], readerAvailable()) == PdfViewer.ANDROID_VIEWER

    /** Takes responsibility for configured destinations and owner-confirmed Android PDF viewing. */
    fun offer(response: WebResponse, stillSelected: () -> Boolean): Boolean {
        val location = preferences[BrowserPreferences.DownloadLocation]
        val ask = preferences[BrowserPreferences.AskWhereToSave]
        val mime = response.headers["Content-Type"]?.substringBefore(';')?.trim()
            ?.takeIf { it.contains('/') } ?: "application/octet-stream"
        val pdf = mime.equals("application/pdf", ignoreCase = true) && opensPdfInAndroid
        if (!pdf && !ask && location == defaultLocation) return false
        val body = response.body ?: return true
        if (!stillSelected()) {
            BrowserDownloads.discard(body)
            return true
        }
        val request = download.begin { BrowserDownloads.discard(body) } ?: return true
        val name = safeFileName(URLUtil.guessFileName(response.uri, response.headers["Content-Disposition"], mime))
        val tree = location.treeUri()
        val afterSave: ((Uri) -> Unit)? = if (pdf) { uri ->
            // A small PDF can finish saving before Android restores focus after the confirmation.
            if (canPresent() && stillSelected()) afterFocus(activity.window.decorView) { visible ->
                if (visible && canPresent() && stillSelected()) openPdf(uri)
            }
        } else null
        val description = if (pdf) activity.getString(R.string.b32_pdf_open_description, name)
            else if (ask) activity.getString(R.string.b32_download_choose_destination, name)
            else activity.getString(R.string.b32_download_save_to_folder, name, locationLabel(location))
        request.show(AlertDialog.Builder(activity)
            .setTitle(if (pdf) R.string.b32_pdf_open else R.string.browser_download)
            .setMessage(description)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(if (pdf) R.string.b32_pdf_save_open else R.string.browser_save) { _, _ ->
                when {
                    !stillSelected() -> request.cancel()
                    ask -> selectDestination(request, body, mime, name, tree, stillSelected, afterSave)
                    tree != null -> request.finish {
                        save(body, afterSave) { DocumentsContract.createDocument(resolver, tree.documentUri(), mime, name) }
                    }
                    pdf && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> request.finish {
                        savePdfToDownloads(body, name, checkNotNull(afterSave))
                    }
                    pdf -> selectDestination(request, body, mime, name, null, stillSelected, afterSave)
                    else -> {
                        request.cancel()
                        notify(R.string.b32_download_folder_unavailable)
                    }
                }
            }.create())
        return true
    }

    fun cancelDownload() = download.cancel()

    override fun close() {
        closed = true
        download.cancel()
        folder.cancel()
    }

    private fun selectDestination(
        request: OwnerInteraction.Request,
        body: InputStream,
        mime: String,
        name: String,
        tree: Uri?,
        stillSelected: () -> Boolean,
        afterSave: ((Uri) -> Unit)?,
    ) {
        request.hide()
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).apply {
            type = mime
            putExtra(Intent.EXTRA_TITLE, name)
            tree?.let { putExtra(DocumentsContract.EXTRA_INITIAL_URI, it.documentUri()) }
        }
        val launched = pick(activity.window.decorView, intent) { result, ownerVisible ->
            val target = result?.data?.takeIf { DocumentsContract.isDocumentUri(app, it) }
            if (target != null && ownerVisible && request.pending && stillSelected()) {
                request.finish { save(body, afterSave) { target } }
            } else {
                request.cancel()
                if (target != null) disk.execute { removeIncomplete(target) }
            }
        }
        if (!launched) {
            request.cancel()
            notify(R.string.b32_download_picker_unavailable)
        }
    }

    private fun chooseLocation(onChosen: (String) -> Unit) {
        val window = settingsWindow() ?: return
        val request = folder.begin {} ?: return
        request.show(AlertDialog.Builder(activity)
            .setTitle(R.string.b32_download_location)
            .setItems(arrayOf(defaultLocation, activity.getString(R.string.b32_download_choose_folder))) { _, index ->
                if (index == 0) request.finish { onChosen(defaultLocation) }
                else selectFolder(request, window, onChosen)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create())
    }

    private fun selectFolder(request: OwnerInteraction.Request, window: View, onChosen: (String) -> Unit) {
        request.hide()
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(URI_GRANTS or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        val launched = pick(window, intent) { result, ownerVisible ->
            val tree = result?.data?.takeIf { it.scheme == ContentResolver.SCHEME_CONTENT && DocumentsContract.isTreeUri(it) }
            if (!ownerVisible || !request.pending || tree == null) {
                request.cancel()
                return@pick
            }
            val flags = result.flags and URI_GRANTS
            val stored = flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0 && runCatching {
                resolver.takePersistableUriPermission(tree, flags)
            }.isSuccess
            if (!stored) {
                request.cancel()
                notify(R.string.b32_download_folder_unavailable)
                return@pick
            }
            disk.execute {
                val display = runCatching { folderName(tree) }.getOrDefault("")
                ui.post { request.finish { onChosen("$tree\t$display") } }
            }
        }
        if (!launched) {
            request.cancel()
            notify(R.string.b32_download_picker_unavailable)
        }
    }

    private fun locationLabel(value: String): String = when {
        value == defaultLocation -> defaultLocation
        value.treeUri() == null -> activity.getString(R.string.b32_download_folder_unavailable)
        else -> value.substringAfter('\t', "").ifBlank { activity.getString(R.string.b32_download_selected_folder) }
    }

    private fun folderName(tree: Uri): String {
        val name = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        return resolver.query(tree.documentUri(), name, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0).orEmpty() else ""
        }.orEmpty().replace(FOLDER_CONTROLS, " ").trim().take(80)
    }

    private fun String.treeUri(): Uri? = Uri.parse(substringBefore('\t')).takeIf {
        it.scheme == ContentResolver.SCHEME_CONTENT && DocumentsContract.isTreeUri(it)
    }

    private fun Uri.documentUri(): Uri = DocumentsContract.buildDocumentUriUsingTree(this, DocumentsContract.getTreeDocumentId(this))

    private fun save(body: InputStream, afterSave: ((Uri) -> Unit)? = null, destination: () -> Uri?) {
        disk.execute {
            var target: Uri? = null
            val saved = runCatching {
                body.use { input ->
                    val uri = destination() ?: throw IOException("Could not create download")
                    target = uri
                    val output = resolver.openOutputStream(uri, "wt") ?: throw IOException("Could not open download")
                    output.use { input.copyTo(it) }
                }
            }.isSuccess
            if (!saved) target?.let(::removeIncomplete)
            notify(if (saved) R.string.b32_download_saved else R.string.browser_download_failed)
            if (saved) target?.let { uri -> ui.post { afterSave?.invoke(uri) } }
        }
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.Q)
    private fun savePdfToDownloads(body: InputStream, name: String, afterSave: (Uri) -> Unit) {
        disk.execute {
            var target: Uri? = null
            val saved = runCatching {
                body.use { input ->
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, name)
                        put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }) ?: throw IOException("Could not create PDF download")
                    target = uri
                    val output = resolver.openOutputStream(uri) ?: throw IOException("Could not open PDF download")
                    output.use { input.copyTo(it) }
                    if (resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null) != 1) {
                        throw IOException("Could not publish PDF download")
                    }
                }
            }.isSuccess
            if (!saved) target?.let { runCatching { resolver.delete(it, null, null) } }
            notify(if (saved) R.string.b32_download_saved else R.string.browser_download_failed)
            if (saved) target?.let { uri -> ui.post { afterSave(uri) } }
        }
    }

    private fun openPdf(uri: Uri) {
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/pdf")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: ActivityNotFoundException) {
            notify(R.string.b32_pdf_no_viewer)
        } catch (_: SecurityException) {
            notify(R.string.b32_pdf_no_viewer)
        }
    }

    private fun removeIncomplete(uri: Uri) = runCatching { DocumentsContract.deleteDocument(resolver, uri) }

    private fun notify(label: Int) {
        ui.post { Toast.makeText(app, label, Toast.LENGTH_SHORT).show() }
    }

    private fun canPresent(): Boolean =
        !closed && !activity.isFinishing && !activity.isDestroyed && !activity.isInPictureInPictureMode

    private fun pick(window: View, intent: Intent, onResult: (Intent?, Boolean) -> Unit): Boolean {
        val manager = activity.fragmentManager
        if (!canPresent() || manager.isDestroyed || manager.isStateSaved) return false
        val picker = try {
            (manager.findFragmentByTag(PICKER_TAG) as? BrowserDownloadPicker) ?: BrowserDownloadPicker().also {
                manager.beginTransaction().add(it, PICKER_TAG).commitNow()
            }
        } catch (_: IllegalStateException) {
            return false
        }
        return picker.launch(intent) { result ->
            if (result == null) onResult(null, false)
            else afterFocus(window) { visible -> onResult(result, visible && canPresent()) }
        }
    }

    private fun afterFocus(window: View, complete: (Boolean) -> Unit) {
        if (!window.isAttachedToWindow || !canPresent()) {
            complete(false)
        } else if (window.hasWindowFocus()) {
            complete(true)
        } else {
            val listener = object : ViewTreeObserver.OnWindowFocusChangeListener, View.OnAttachStateChangeListener {
                override fun onWindowFocusChanged(focused: Boolean) { if (focused) finish(true) }
                override fun onViewAttachedToWindow(view: View) = Unit
                override fun onViewDetachedFromWindow(view: View) = finish(false)

                private fun finish(visible: Boolean) {
                    window.viewTreeObserver.removeOnWindowFocusChangeListener(this)
                    window.removeOnAttachStateChangeListener(this)
                    complete(visible)
                }
            }
            window.viewTreeObserver.addOnWindowFocusChangeListener(listener)
            window.addOnAttachStateChangeListener(listener)
        }
    }

    private companion object {
        const val PICKER_TAG = "lemma-browser-download-picker"
        const val URI_GRANTS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val FOLDER_CONTROLS = Regex("[\\p{Cc}\\p{Cf}]")
        val disk = Executors.newCachedThreadPool()
        val ui = Handler(Looper.getMainLooper())
    }
}

/** Forwards a single platform picker result to the browser activity that owns it. */
class BrowserDownloadPicker : Fragment() {
    private var callback: ((Intent?) -> Unit)? = null

    internal fun launch(intent: Intent, complete: (Intent?) -> Unit): Boolean {
        if (callback != null) return false
        callback = complete
        try {
            startActivityForResult(intent, PICK)
            return true
        } catch (_: ActivityNotFoundException) {
            callback = null
        } catch (_: SecurityException) {
            callback = null
        } catch (_: IllegalStateException) {
            callback = null
        }
        return false
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == PICK) deliver(data.takeIf { resultCode == Activity.RESULT_OK })
    }

    override fun onDestroy() {
        deliver(null)
        super.onDestroy()
    }

    private fun deliver(result: Intent?) {
        val pending = callback
        callback = null
        pending?.invoke(result)
    }

    private companion object { const val PICK = 1 }
}
