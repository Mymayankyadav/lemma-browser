// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.provenance

import org.lemma.browser.shell.chrome.V12AlertBuilder
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.view.View
import org.lemma.browser.approvals.look.*
import org.lemma.browser.shell.companion.CompanionBrowser
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import android.net.Uri
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import java.util.concurrent.CompletableFuture
import org.lemma.browser.core.BrowserProvenanceImages
import org.lemma.browser.guard.AuditDestination
import org.lemma.browser.lookups.GuardedProvenance
import org.lemma.browser.lookups.ProvenanceInput
import org.lemma.browser.lookups.ProvenancePublisherPolicy
import org.lemma.browser.lookups.ProvenanceResult
import org.lemma.browser.lookups.ProvenanceRun
import org.lemma.browser.lookups.ProvenanceStart
import org.lemma.browser.lookups.allowsImageProvenancePage
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.MenuAction
import org.lemma.browser.shell.MenuContext
import org.lemma.browser.shell.MenuGroup
import org.lemma.browser.shell.MenuTarget
import org.lemma.browser.shell.ensureMenuExtension
import org.lemma.browser.shell.R

sealed interface ProvenanceSelection {
    data class Page(val context: MenuContext) : ProvenanceSelection
    data class File(val uri: Uri) : ProvenanceSelection
}

/** All owner-visible entries use the same run and per-run consent sheet. */
class BrowserProvenance(
    private val activity: Activity,
    private val browser: ManualTabView,
    private val newRun: (ProvenanceInput) -> ProvenanceRun,
    private val actions: ProvenanceActions,
) : AutoCloseable {
    private val images = BrowserProvenanceImages(activity, ::ensureMenuExtension)
    private val findImage: (MenuContext) -> Unit = { findSource(ProvenanceSelection.Page(it)) }
    private val line get() = BrowserChromePreferences(activity).lineLook
    private var dialog: Dialog? = null
    private var places: LineSheet? = null
    private var run: ProvenanceRun? = null
    private var reading: CompletableFuture<*>? = null
    private var generation = 0
    private var closed = false

    init {
        browser.menuHost.findImageSource = findImage
        browser.menuRegistry.register(MenuTarget.IMAGE, MenuAction(
            LOCAL_MENU_ID, MenuGroup.CONTEXT, activity.getString(R.string.provenance_menu_action),
            visible = { it.imageUrl == null && canAsk(it) }, handler = findImage,
        ))
    }

    fun findSource(selection: ProvenanceSelection) {
        when (selection) {
            is ProvenanceSelection.Page -> consult(selection.context)
            is ProvenanceSelection.File -> consultFile(selection.uri)
        }
    }

    private fun consultFile(uri: Uri) {
        val tab = browser.selectedPersonalTab() ?: return
        if (closed || uri.scheme != "content") return
        stop()
        val current = generation
        progress(R.string.provenance_reading)
        val request = ProvenanceImages.exif(activity, uri)
        reading = request
        request.whenComplete { value, _ -> activity.runOnUiThread {
            if (!current(current, tab)) return@runOnUiThread
            reading = null
            begin(ProvenanceInput(false, null, localImage = ProvenanceImages.localFile(activity, uri), exif = value),
                current, tab)
        } }
    }

    private fun canAsk(context: MenuContext): Boolean =
        !closed && !context.isPrivate && context.target == MenuTarget.IMAGE && context.targetToken != null &&
            allowsImageProvenancePage(context.url) && browser.selectedPersonalTab()?.address == context.url

    private fun consult(context: MenuContext) {
        if (!canAsk(context)) {
            if (!closed && !context.isPrivate && browser.selectedPersonalTab() != null) unavailable()
            return
        }
        val tab = browser.selectedPersonalTab() ?: return
        stop()
        val current = generation
        progress(R.string.provenance_reading)
        val request = images.read(context.targetToken, context.url, context.imageUrl) { current(current, tab) }
        reading = request
        request.whenComplete { image, _ -> activity.runOnUiThread {
            if (!current(current, tab)) return@runOnUiThread
            reading = null
            if (image == null) unavailable()
            else begin(ProvenanceInput(false, image.pageMap, image.imageAddress, image.localImage), current, tab)
        } }
    }

    private fun begin(input: ProvenanceInput, generation: Int, tab: ManualTabView.SelectedTab) {
        val lookup = try {
            newRun(input)
        } catch (_: RuntimeException) {
            unavailable()
            return
        }
        run = lookup
        lookup.start().whenComplete { start, _ -> activity.runOnUiThread {
            if (!current(generation, tab)) return@runOnUiThread
            when (start) {
                null, ProvenanceStart.Unavailable -> unavailable()
                is ProvenanceStart.Searching -> searching(start.result, generation, tab)
                is ProvenanceStart.AwaitingUpload -> {
                    val sheet = show(V12AlertBuilder(activity).setMessage(R.string.provenance_upload_message)
                        .setPositiveButton(R.string.provenance_upload) { _, _ ->
                            if (current(generation, tab)) lookup.approveUpload(start)?.let { searching(it, generation, tab) }
                        }
                        .setNegativeButton(R.string.provenance_skip_upload) { _, _ ->
                            if (current(generation, tab)) lookup.declineUpload(start)?.let { searching(it, generation, tab) }
                        })
                    sheet.window?.apply {
                        setGravity(Gravity.BOTTOM)
                        setLayout(MATCH_PARENT, WRAP_CONTENT)
                    }
                }
            }
        } }
    }

    private fun searching(
        search: CompletableFuture<ProvenanceResult>,
        generation: Int,
        tab: ManualTabView.SelectedTab,
    ) {
        progress(R.string.provenance_searching)
        search.whenComplete { result, _ -> activity.runOnUiThread {
            if (!current(generation, tab)) return@runOnUiThread
            if (result == null) unavailable()
            else show(V12AlertBuilder(activity).setTitle(R.string.provenance_title)
                .setView(ProvenanceCard(activity, result, actions).view())
                .setNegativeButton(R.string.provenance_close, null))
        } }
    }

    private fun current(generation: Int, tab: ManualTabView.SelectedTab) =
        !closed && this.generation == generation && browser.selectedPersonalTab() == tab &&
            !activity.isFinishing && !activity.isDestroyed

    private fun showLine(content: View, detail: CharSequence? = null): Dialog {
        dialog?.dismiss()
        val next = LineSheet(activity, activity.getText(R.string.provenance_title), content, detail)
        dialog = next
        next.setOnDismissListener { if (dialog === next) stop() }
        next.show()
        return next
    }

    private fun progress(message: Int): Dialog = if (line) showLine(LineRows.list(activity, listOf(
        LineRows.row(activity, activity.getText(android.R.string.cancel), onTap = ::stop),
    )), activity.getText(message)) else show(V12AlertBuilder(activity).setTitle(R.string.provenance_title)
        .setMessage(message).setNegativeButton(android.R.string.cancel) { _, _ -> stop() })

    private fun unavailable(): Dialog = if (line) showLine(LineRows.list(activity, listOf(
        LineRows.row(activity, activity.getText(R.string.provenance_close), onTap = ::stop),
    )), activity.getText(R.string.provenance_unavailable)) else show(V12AlertBuilder(activity).setTitle(R.string.provenance_title)
        .setMessage(R.string.provenance_unavailable).setNegativeButton(R.string.provenance_close, null))

    private fun show(builder: AlertDialog.Builder): AlertDialog {
        dialog?.dismiss()
        return builder.setOnCancelListener { stop() }.show().also {
            dialog = it
            it.getButton(AlertDialog.BUTTON_POSITIVE)?.isAllCaps = false
            it.getButton(AlertDialog.BUTTON_NEGATIVE)?.isAllCaps = false
        }
    }

    fun stop() {
        generation++
        reading?.cancel(false)
        reading = null
        run?.close()
        run = null
        places?.dismiss()
        places = null
        val active = dialog
        dialog = null
        active?.dismiss()
    }

    override fun close() {
        closed = true
        stop()
        if (browser.menuHost.findImageSource === findImage) browser.menuHost.findImageSource = null
        browser.menuRegistry.unregister(LOCAL_MENU_ID)
    }

    companion object {
        private const val LOCAL_MENU_ID = "image.provenance-local"

        fun install(
            activity: Activity, browser: ManualTabView, audit: AuditDestination, actions: ProvenanceActions,
            publisherPolicy: ProvenancePublisherPolicy? = null,
        ): BrowserProvenance = install(activity, browser, audit, actions) { publisherPolicy }

        fun install(
            activity: Activity, browser: ManualTabView, audit: AuditDestination, actions: ProvenanceActions,
            ownerRules: () -> ProvenancePublisherPolicy?,
        ): BrowserProvenance = BrowserProvenance(activity, browser, { input ->
            GuardedProvenance(activity, audit, ownerRules()).run(input)
        }, actions)
    }
}
