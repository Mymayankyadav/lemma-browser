// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.app.Activity
import android.app.Dialog
import android.text.format.Formatter
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12AlertBuilder

internal data class PrivateSaveDetails(val name: String, val bytes: Long?, val image: Boolean) {
    fun size(unknown: String, format: (Long) -> String): String = bytes?.takeIf { it >= 0 }?.let(format) ?: unknown
}

internal object PrivateSaveSheet {
    fun create(activity: Activity, details: PrivateSaveDetails, cancel: () -> Unit, save: () -> Unit): Dialog {
        val size = details.size(activity.getString(R.string.b49_unknown_size)) { Formatter.formatFileSize(activity, it) }
        val message = activity.getString(R.string.b49_save_details, details.name, size)
        return V12AlertBuilder(activity)
            .setTitle(R.string.b49_save_title)
            .setMessage(message)
            .setNegativeButton(android.R.string.cancel) { _, _ -> cancel() }
            .setPositiveButton(if (details.image) R.string.b49_save_image else R.string.b49_save_file) { _, _ -> save() }
            .create()
    }
}
