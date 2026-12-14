// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

import org.lemma.browser.shell.chrome.V12AlertBuilder
import android.app.Activity
import android.app.AlertDialog
import android.widget.Toast
import java.lang.ref.WeakReference
import org.lemma.browser.shell.R
import org.lemma.browser.shell.features.BrowserDownloads
import org.lemma.browser.shell.features.DownloadController
import org.lemma.browser.shell.features.DownloadFileAction
import org.lemma.browser.shell.features.DownloadRecord
import org.lemma.browser.shell.features.OwnerInteraction
import org.lemma.browser.shell.features.openWarning
import org.lemma.browser.shell.settings.BrowserDownloadSettings
import org.lemma.browser.shell.settings.BrowserPreferences
import org.mozilla.geckoview.WebResponse

/** Mini uses the Personal destination settings, download history and file actions. */
internal class MiniDownloads(
    private val activity: Activity,
    private val owner: OwnerInteraction,
    private val canInteract: () -> Boolean,
    private val onSaved: (DownloadRecord) -> Unit,
    fullDownloads: BrowserDownloads?,
) {
    private val destinations = BrowserDownloadSettings(activity, BrowserPreferences.from(activity), downloadOwner = owner)
    private val downloads = fullDownloads?.withOwner(activity, owner)
        ?: BrowserDownloads(activity, owner, privateMode = false, sourceSession = { null }, navigationRules = null)

    fun offer(response: WebResponse) {
        val recipient = WeakReference(this)
        val saved: (DownloadRecord) -> Unit = { record -> recipient.get()?.onSaved?.invoke(record) }
        if (!destinations.offer(response, saved, canInteract)) downloads.offer(response, saved)
    }

    fun open(record: DownloadRecord) {
        val controller = DownloadController.forContext(activity)
        fun openFile(riskAccepted: Boolean) {
            controller.perform(activity, record.id, DownloadFileAction.OPEN, riskAccepted) { opened ->
                if (!opened) Toast.makeText(activity, R.string.mini_open_download_failed, Toast.LENGTH_SHORT).show()
            }
        }
        val warning = record.openWarning(activity)
        if (warning == null) {
            openFile(false)
            return
        }
        val request = owner.begin {} ?: return
        request.show(V12AlertBuilder(activity)
            .setTitle(R.string.library_risky_file)
            .setMessage(warning)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.library_open_anyway) { _, _ -> request.finish { openFile(true) } }
            .create())
    }
}
