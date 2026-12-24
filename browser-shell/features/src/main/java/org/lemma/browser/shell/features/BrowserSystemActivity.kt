// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.Manifest.permission.CAMERA
import android.Manifest.permission.POST_NOTIFICATIONS
import android.Manifest.permission.RECORD_AUDIO
import android.Manifest.permission.WRITE_EXTERNAL_STORAGE
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.View
import android.view.ViewTreeObserver
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Keeps platform picker and permission results independent of the enclosing browser activity. */
@Suppress("DEPRECATION")
class BrowserSystemActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (DownloadNotifications.dispatch(this, intent) || SiteNotices.dispatch(this, intent)) {
            finish()
            return
        }
        if (savedInstanceState != null) return
        val picker = intent.getParcelableExtra<Intent>(PICKER)
        val permissions = intent.getStringArrayExtra(PERMISSIONS)
        try {
            when {
                picker != null -> startActivityForResult(picker, PICK)
                !permissions.isNullOrEmpty() && permissions.all(::browserPermission) ->
                    requestPermissions(permissions, PERMISSION)
                else -> deliver(false)
            }
        } catch (_: ActivityNotFoundException) {
            deliver(false)
        } catch (_: SecurityException) {
            deliver(false)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK) return
        val selection = data?.clipData?.let { clip ->
            List(clip.itemCount) { clip.getItemAt(it).uri }.filterNotNull()
        } ?: listOfNotNull(data?.data)
        val action = intent.getParcelableExtra<Intent>(PICKER)?.action
        if (intent.getBooleanExtra(DOCUMENT_PICKER, false)) {
            val uri = selection.singleOrNull()?.takeIf { resultCode == RESULT_OK && it.scheme == "content" }
            if (uri == null) deliver(false) else deliverDocument(uri)
            return
        }
        if (resultCode != RESULT_OK || selection.isEmpty() || action == MediaStore.ACTION_IMAGE_CAPTURE) {
            deliver(resultCode == RESULT_OK)
        } else {
            // Gecko's FilePrompt needs readable file paths. SAF providers can serve streams without a path.
            uploads.execute {
                val staged = mutableListOf<Uri>()
                val copied = runCatching { selection.forEach { staged.add(stage(it)) } }.isSuccess
                if (!copied) staged.forEach { removeUpload(it) }
                runOnUiThread { deliver(copied, if (copied) staged else emptyList()) }
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grants: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grants)
        if (requestCode == PERMISSION) deliver(permissionsGranted(permissions, grants))
    }

    private fun deliver(accepted: Boolean, files: List<Uri> = emptyList()) {
        val recipient = intent.getParcelableExtra<ResultReceiver>(RECEIVER)
        finish()
        recipient?.send(
            if (accepted) RESULT_OK else RESULT_CANCELED,
            Bundle().apply { putParcelableArrayList(FILES, ArrayList(files)) },
        )
    }

    private fun deliverDocument(uri: Uri) {
        val recipient = intent.getParcelableExtra<ResultReceiver>(RECEIVER)
        if (recipient == null) {
            finish()
            return
        }
        // The picker grants this activity access. Keep its URI grant alive during the caller's I/O.
        val release = object : ResultReceiver(Handler(Looper.getMainLooper())) {
            override fun onReceiveResult(resultCode: Int, resultData: Bundle?) { finish() }
        }
        recipient.send(RESULT_OK, Bundle().apply {
            putParcelable(DOCUMENT, uri)
            putParcelable(RELEASE_DOCUMENT, release)
        })
    }

    companion object {
        private const val PICK = 1
        private const val PERMISSION = 2
        private const val PICKER = "picker"
        private const val PERMISSIONS = "permissions"
        private const val RECEIVER = "receiver"
        private const val FILES = "files"
        private const val DOCUMENT = "document"
        private const val DOCUMENT_PICKER = "document-picker"
        private const val RELEASE_DOCUMENT = "release-document"
        private val uploads = Executors.newSingleThreadExecutor()

        private fun android.content.Context.stage(uri: Uri, expected: Long? = null): Uri {
            if (uri.scheme != "content") throw IOException("Invalid selection")
            val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
            val directory = File(cacheDir, "lemma-uploads/${UUID.randomUUID()}")
            if (!directory.mkdirs()) throw IOException("Could not stage selection")
            val destination = File(directory, safeFileName(name.orEmpty()))
            try {
                val input = contentResolver.openInputStream(uri) ?: throw IOException("Could not open selection")
                val copied = input.use { source -> destination.outputStream().use { out ->
                    if (expected == null) source.copyTo(out) else {
                        val bytes = ByteArray(DEFAULT_BUFFER_SIZE)
                        var total = 0L
                        while (true) {
                            val count = source.read(bytes)
                            if (count < 0) break
                            total += count
                            if (total > expected) throw IOException("File changed")
                            out.write(bytes, 0, count)
                        }
                        total
                    }
                } }
                if (expected != null && copied != expected) throw IOException("File changed")
                return Uri.fromFile(destination)
            } catch (error: Exception) {
                directory.deleteRecursively()
                throw error
            }
        }

        /** Use the normal upload directory only after the owner picked a specific recent file. */
        internal fun recentUpload(
            activity: Activity, file: org.lemma.browser.approvals.look.AppFile, receive: (Uri?) -> Unit,
        ) {
            uploads.execute {
                val copy = runCatching {
                    val resolver = activity.contentResolver
                    require(file.uri.scheme == "content" && resolver.getType(file.uri) == file.kind)
                    resolver.query(file.uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
                        require(it.moveToFirst() && !it.isNull(0) && it.getLong(0) == file.size)
                    }
                    activity.stage(file.uri, file.size)
                }.getOrNull()
                activity.runOnUiThread { receive(copy) }
            }
        }

        internal fun removeUpload(uri: Uri) {
            if (uri.scheme != "file") return
            val directory = uri.path?.let { File(it).parentFile } ?: return
            if (directory.parentFile?.name == "lemma-uploads") directory.deleteRecursively()
        }

        @JvmName("pick")
        internal fun pick(activity: Activity, picker: Intent, result: (Boolean, List<Uri>) -> Unit) =
            start(activity, Intent(activity, BrowserSystemActivity::class.java).putExtra(PICKER, picker), result = result)

        /** The caller closes the selection when it has finished reading or writing its stream. */
        @JvmName("pickDocument")
        internal fun pickDocument(activity: Activity, picker: Intent, result: (DocumentSelection?) -> Unit) {
            require(documentAction(picker.action))
            val request = Intent(activity, BrowserSystemActivity::class.java)
                .putExtra(PICKER, Intent(picker).addCategory(Intent.CATEGORY_OPENABLE))
                .putExtra(DOCUMENT_PICKER, true)
            val receiver = object : ResultReceiver(Handler(Looper.getMainLooper())) {
                override fun onReceiveResult(resultCode: Int, data: Bundle?) {
                    val uri = data?.getParcelable<Uri>(DOCUMENT)
                    val release = data?.getParcelable<ResultReceiver>(RELEASE_DOCUMENT)
                    val selection = if (resultCode == RESULT_OK && uri != null && release != null) {
                        DocumentSelection(uri, release)
                    } else null
                    if (activity.isFinishing || activity.isDestroyed) {
                        selection?.close()
                        result(null)
                    } else {
                        try {
                            result(selection)
                        } catch (error: Exception) {
                            selection?.close()
                            throw error
                        }
                    }
                }
            }
            try {
                activity.startActivity(request.putExtra(RECEIVER, receiver))
            } catch (_: ActivityNotFoundException) {
                result(null)
            } catch (_: SecurityException) {
                result(null)
            }
        }

        internal fun permit(
            activity: Activity,
            permissions: Array<String>,
            waitForFocus: Boolean = true,
            result: (Boolean) -> Unit,
        ) {
            if (permissions.isEmpty()) {
                result(true)
                return
            }
            if (!permissions.all(::browserPermission)) {
                result(false)
                return
            }
            if (permissionsGranted(permissions, permissions.map(activity::checkSelfPermission).toIntArray())) {
                result(true)
                return
            }
            val request = Intent(activity, BrowserSystemActivity::class.java).putExtra(PERMISSIONS, permissions)
            start(activity, request, waitForFocus) { accepted, _ -> result(accepted) }
        }

        private fun start(
            activity: Activity,
            request: Intent,
            waitForFocus: Boolean = true,
            result: (Boolean, List<Uri>) -> Unit,
        ) {
            val receiver = object : ResultReceiver(Handler(Looper.getMainLooper())) {
                override fun onReceiveResult(resultCode: Int, data: Bundle?) {
                    val files = data?.getParcelableArrayList<Uri>(FILES).orEmpty()
                    if (waitForFocus) {
                        afterWindowFocus(activity) { ownerVisible -> result(ownerVisible && resultCode == RESULT_OK, files) }
                    } else {
                        result(!activity.isFinishing && !activity.isDestroyed && resultCode == RESULT_OK, files)
                    }
                }
            }
            try {
                activity.startActivity(request.putExtra(RECEIVER, receiver))
            } catch (_: ActivityNotFoundException) {
                result(false, emptyList())
            } catch (_: SecurityException) {
                result(false, emptyList())
            }
        }

        internal fun afterWindowFocus(activity: Activity, ready: (Boolean) -> Unit) {
            if (activity.isFinishing || activity.isDestroyed) {
                ready(false)
                return
            }
            if (activity.hasWindowFocus()) {
                ready(true)
                return
            }
            val view = activity.window.decorView
            if (!view.isAttachedToWindow) {
                ready(false)
                return
            }
            val listener = object : ViewTreeObserver.OnWindowFocusChangeListener, View.OnAttachStateChangeListener {
                override fun onWindowFocusChanged(focused: Boolean) { if (focused) finish(true) }
                override fun onViewAttachedToWindow(view: View) = Unit
                override fun onViewDetachedFromWindow(view: View) = finish(false)
                private fun finish(visible: Boolean) {
                    view.viewTreeObserver.removeOnWindowFocusChangeListener(this)
                    view.removeOnAttachStateChangeListener(this)
                    ready(visible)
                }
            }
            view.viewTreeObserver.addOnWindowFocusChangeListener(listener)
            view.addOnAttachStateChangeListener(listener)
        }

        private fun browserPermission(value: String): Boolean = when (value) {
            ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION, CAMERA, RECORD_AUDIO -> true
            WRITE_EXTERNAL_STORAGE -> Build.VERSION.SDK_INT <= Build.VERSION_CODES.P
            POST_NOTIFICATIONS -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
            else -> false
        }

        private fun documentAction(action: String?): Boolean =
            action == Intent.ACTION_OPEN_DOCUMENT || action == Intent.ACTION_CREATE_DOCUMENT
    }
}

internal class DocumentSelection(val uri: Uri, private val release: ResultReceiver) : AutoCloseable {
    private val closed = AtomicBoolean()

    override fun close() {
        if (closed.compareAndSet(false, true)) release.send(Activity.RESULT_OK, null)
    }
}

internal fun permissionsGranted(permissions: Array<String>, grants: IntArray): Boolean {
    if (permissions.isEmpty() || permissions.size != grants.size) return false
    val coarse = permissions.indexOf(ACCESS_COARSE_LOCATION)
    val approximateGranted = coarse >= 0 && grants[coarse] == PERMISSION_GRANTED
    return permissions.indices.all { index ->
        grants[index] == PERMISSION_GRANTED || (permissions[index] == ACCESS_FINE_LOCATION && approximateGranted)
    }
}
