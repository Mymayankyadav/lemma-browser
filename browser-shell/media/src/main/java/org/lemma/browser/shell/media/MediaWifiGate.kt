// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.media

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.text.format.Formatter
import org.lemma.browser.approvals.look.LineButtons
import org.lemma.browser.approvals.look.LineSheet
import org.lemma.browser.approvals.look.LineTypes
import org.lemma.browser.approvals.look.lineWords
import org.lemma.browser.shell.R
import org.lemma.browser.shell.features.DownloadConnection
import org.lemma.browser.shell.features.DownloadNetwork
import org.lemma.browser.shell.features.DownloadWifiRule

/** A single Personal save. A retained answer must never release a later response. */
internal class MediaWifiGate(
    private val network: DownloadConnection,
    private val current: () -> Boolean,
    private val revalidate: ((Boolean) -> Unit) -> Unit,
    private val prompt: (Long?, () -> Unit, () -> Unit) -> Wait,
) : AutoCloseable {
    interface Wait : AutoCloseable { val open: Boolean }

    private val rule = DownloadWifiRule(true)
    private class Pending(val ready: (Boolean) -> Unit)
    private var pending: Pending? = null
    private var sheet: Wait? = null
    private var checking = false
    private var closed = false
    var waited = false
        private set
    var cancelled = false
        private set

    fun admit(total: Long?, copied: Long, hold: () -> Boolean, ready: (Boolean) -> Unit) {
        if (closed || pending != null || !current()) return ready(false)
        if (!rule.needsWifi(total, copied) || network.unmetered()) return ready(true)
        if (!hold()) return ready(false)
        waited = true
        val request = Pending(ready)
        pending = request
        sheet = prompt(total, {
            if (pending === request && sheet?.open == true && current() && rule.now()) changed()
        }, {
            if (pending === request) { cancelled = true; close() }
        })
        network.observe(true)
        changed()
    }

    fun changed() {
        val answer = pending ?: return
        if (!current() || sheet?.open != true) { cancelled = true; return close() }
        if (checking || !available()) return
        checking = true
        revalidate { live ->
            if (pending !== answer) return@revalidate
            checking = false
            if (!current() || sheet?.open != true) { cancelled = true; close() }
            else if (!live) close()
            else if (available()) finish(true)
        }
    }

    private fun available() = rule.ownerOverride || network.unmetered()

    private fun finish(approved: Boolean) {
        val answer = pending ?: return
        pending = null
        network.observe(false)
        sheet?.close()
        sheet = null
        answer.ready(approved)
    }

    override fun close() {
        closed = true
        finish(false)
    }
}

internal fun mediaWifiGate(
    activity: Activity,
    details: MediaDownloadDetails,
    current: () -> Boolean,
    revalidate: ((Boolean) -> Unit) -> Unit,
): MediaWifiGate {
    val main = Handler(Looper.getMainLooper())
    lateinit var gate: MediaWifiGate
    val connection = DownloadNetwork(activity.applicationContext) { main.post { gate.changed() } }
    gate = MediaWifiGate(connection, current, revalidate) { size, now, cancel ->
        val title = if (size == null) activity.getString(R.string.line_download_waits_wifi)
            else activity.getString(R.string.line_download_waits_wifi_size, Formatter.formatShortFileSize(activity, size))
        val go = LineButtons.button(activity, activity.getText(R.string.line_download_now)) { now() }
        val stop = LineButtons.button(activity, activity.getText(android.R.string.cancel), LineButtons.Style.SECOND) { cancel() }
        val sheet = LineSheet(activity, title, activity.lineWords(details.title, LineTypes.read),
            footer = LineButtons.pair(activity, go, stop))
        sheet.setOnDismissListener { cancel() }
        sheet.show()
        object : MediaWifiGate.Wait {
            override val open get() = sheet.acceptingInput
            override fun close() = sheet.dismiss()
        }
    }
    return gate
}
