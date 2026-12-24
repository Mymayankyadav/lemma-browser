// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.app.Activity
import android.app.Dialog
import android.net.Uri
import android.view.View
import org.lemma.browser.approvals.look.*
import org.lemma.browser.shell.R
import org.lemma.browser.shell.omnibox.BrowserChromePreferences

/** One owner tap and at most one real receipt. A file intake may complete in the app instead. */
internal class PdfHandoff(private val current: () -> Boolean) {
    private var used = false
    private var answered = false

    fun give(send: ((Undo?) -> Unit) -> Unit, received: (Undo) -> Unit): Boolean {
        if (used || !current()) return false
        used = true
        send { receipt ->
            if (!answered) {
                answered = true
                if (receipt != null && current()) {
                    var withdrawn = false
                    received(Undo {
                        if (!withdrawn && current()) {
                            withdrawn = true
                            receipt.undo()
                        }
                    })
                }
            }
        }
        return true
    }
}

internal fun Activity.pdfTutor(
    preview: Dialog, record: DownloadRecord, file: Uri, rendered: () -> Boolean,
): View? {
    if (record.state != DownloadState.COMPLETE || !record.isPdf || record.risk != null ||
        file.scheme != "content" || file.authority.isNullOrBlank()) return null
    val host = window.decorView.lineHost() ?: return null
    val page = host.page?.takeUnless { it.isPrivate } ?: return null
    val services = host.services
    val give = services.giveToTutor ?: return null
    val shelf = DownloadController.forContext(this)
    val once = PdfHandoff {
        val live = host.page
        !isFinishing && !isDestroyed && !isInPictureInPictureMode &&
            BrowserChromePreferences(this).lineLook && window.decorView.lineHost() === host &&
            host.services === services && live != null && !live.isPrivate && live.id == page.id &&
            live.session === page.session && live.address == page.address &&
            shelf.records().any { it == record }
    }
    return LineButtons.button(this, getString(R.string.line_give_page), LineButtons.Style.SECOND) {
        if (preview.isShowing && preview.window?.decorView?.hasWindowFocus() == true && rendered()) {
            once.give({ answer ->
                preview.dismiss()
                // The file is the whole request. No page title, address or separate reading text.
                give(TutorNote(emptyList(), file = file)) { receipt -> runOnUiThread { answer(receipt) } }
            }) { receipt ->
                host.note(getString(R.string.line_tutor_done), getString(R.string.line_menu_undo)) { receipt.undo() }
            }
        }
    }
}
