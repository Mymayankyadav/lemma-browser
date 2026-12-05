// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.Manifest.permission.CAMERA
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
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.View
import android.view.ViewTreeObserver
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors

/** Keeps platform picker and permission results independent of the enclosing browser activity. */
@Suppress("DEPRECATION")
class BrowserSystemActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
        if (resultCode != RESULT_OK || selection.isEmpty() || action == MediaStore.ACTION_IMAGE_CAPTURE) {
            deliver(resultCode == RESULT_OK)
        } else if (action == Intent.ACTION_OPEN_DOCUMENT_TREE) {
            val tree = selection.singleOrNull()?.takeIf(DocumentsContract::isTreeUri)
            val granted = tree != null && BrowserTreeGrants.acquire(this, tree)
            deliver(granted, if (granted) listOfNotNull(tree) else emptyList())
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

    private fun stage(uri: Uri): Uri {
        if (uri.scheme != "content") throw IOException("Invalid selection")
        val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
        val directory = File(cacheDir, "lemma-uploads/${UUID.randomUUID()}")
        if (!directory.mkdirs()) throw IOException("Could not stage selection")
        val destination = File(directory, safeFileName(name.orEmpty()))
        try {
            val input = contentResolver.openInputStream(uri) ?: throw IOException("Could not open selection")
            input.use { source -> destination.outputStream().use { source.copyTo(it) } }
            return Uri.fromFile(destination)
        } catch (error: Exception) {
            directory.deleteRecursively()
            throw error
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

    companion object {
        private const val PICK = 1
        private const val PERMISSION = 2
        private const val PICKER = "picker"
        private const val PERMISSIONS = "permissions"
        private const val RECEIVER = "receiver"
        private const val FILES = "files"
        private val uploads = Executors.newSingleThreadExecutor()

        internal fun removeUpload(uri: Uri) {
            if (uri.scheme != "file") return
            val directory = uri.path?.let { File(it).parentFile } ?: return
            if (directory.parentFile?.name == "lemma-uploads") directory.deleteRecursively()
        }

        internal fun pick(activity: Activity, picker: Intent, result: (Boolean, List<Uri>) -> Unit) =
            start(activity, Intent(activity, BrowserSystemActivity::class.java).putExtra(PICKER, picker), result)

        internal fun permit(activity: Activity, permissions: Array<String>, result: (Boolean) -> Unit) {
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
            start(activity, request) { accepted, _ -> result(accepted) }
        }

        private fun start(activity: Activity, request: Intent, result: (Boolean, List<Uri>) -> Unit) {
            val receiver = object : ResultReceiver(Handler(Looper.getMainLooper())) {
                override fun onReceiveResult(resultCode: Int, data: Bundle?) {
                    val files = data?.getParcelableArrayList<Uri>(FILES).orEmpty()
                    afterWindowFocus(activity) { ownerVisible -> result(ownerVisible && resultCode == RESULT_OK, files) }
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

        private fun afterWindowFocus(activity: Activity, ready: (Boolean) -> Unit) {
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
            else -> false
        }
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
