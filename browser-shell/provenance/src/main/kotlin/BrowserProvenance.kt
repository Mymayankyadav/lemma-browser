// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.provenance

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.widget.Button
import android.widget.LinearLayout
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
import org.lemma.browser.shell.R

/** A canary host binds its existing menu and Companion actions to a single owner-scoped run. */
class BrowserProvenance(
    private val activity: Activity,
    private val browser: ManualTabView,
    private val newRun: (ProvenanceInput) -> ProvenanceRun,
    private val actions: ProvenanceActions,
) : AutoCloseable {
    private val images = BrowserProvenanceImages(activity)
    private val findImage: (MenuContext) -> Unit = ::fromLongPress
    private var dialog: AlertDialog? = null
    private var run: ProvenanceRun? = null
    private var reading: CompletableFuture<*>? = null
    private var generation = 0
    private var closed = false

    init {
        browser.menuHost.findImageSource = findImage
        browser.menuRegistry.register(MenuTarget.IMAGE, MenuAction(
            LOCAL_MENU_ID, MenuGroup.CONTEXT, activity.getString(R.string.provenance_title),
            visible = { it.imageUrl == null && canAsk(it) }, handler = ::fromLongPress,
        ))
        browser.menuRegistry.register(MenuTarget.IMAGE, MenuAction(
            COMPANION_MENU_ID, MenuGroup.CONTEXT, activity.getString(R.string.provenance_ask_image),
            visible = { browser.menuHost.askAbout == null && canAsk(it) }, handler = ::showImageSuggestion,
        ))
    }

    /** Companion Image suggestion and chip actions call these methods with their current selection. */
    fun showImageSuggestion(context: MenuContext) {
        if (!canAsk(context)) return
        stop()
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(Button(activity).apply {
                setText(R.string.provenance_image_chip)
                isAllCaps = false
                setOnClickListener { fromImageChip(context) }
            })
            addView(Button(activity).apply {
                setText(R.string.provenance_suggestion)
                isAllCaps = false
                setOnClickListener { fromImageSuggestion(context) }
            })
        }
        show(AlertDialog.Builder(activity).setTitle(R.string.provenance_ask_image).setView(row)
            .setNegativeButton(R.string.provenance_close, null))
    }

    fun fromImageSuggestion(context: MenuContext) = consult(context)
    fun fromImageChip(context: MenuContext) = consult(context)

    /** The Companion's gallery/screenshot picker supplies the local URI when its chip is invoked. */
    fun fromLocalImageChip(uri: Uri) {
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

    private fun fromLongPress(context: MenuContext) {
        if (canAsk(context)) consult(context)
        else if (!context.isPrivate && browser.selectedPersonalTab() != null) unavailable()
    }

    private fun canAsk(context: MenuContext): Boolean =
        !closed && !context.isPrivate && context.target == MenuTarget.IMAGE && context.targetToken != null &&
            allowsImageProvenancePage(context.url) && browser.selectedPersonalTab()?.address == context.url

    private fun consult(context: MenuContext) {
        if (!canAsk(context)) return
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
            else begin(ProvenanceInput(false, image.pageMap, image.publicImage, image.localImage), current, tab)
        } }
    }

    private fun begin(input: ProvenanceInput, generation: Int, tab: ManualTabView.SelectedTab) {
        val lookup = newRun(input)
        run = lookup
        when (val start = lookup.start()) {
            ProvenanceStart.Unavailable -> unavailable()
            is ProvenanceStart.Searching -> searching(start.result, generation, tab)
            is ProvenanceStart.AwaitingUpload -> show(AlertDialog.Builder(activity)
                .setMessage(R.string.provenance_upload_message)
                .setPositiveButton(R.string.provenance_upload) { _, _ ->
                    if (current(generation, tab)) lookup.approveUpload(start)?.let { searching(it, generation, tab) }
                }
                .setNegativeButton(R.string.provenance_skip_upload) { _, _ ->
                    if (current(generation, tab)) lookup.declineUpload(start)?.let { searching(it, generation, tab) }
                })
        }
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
            else show(AlertDialog.Builder(activity).setTitle(R.string.provenance_title)
                .setView(ProvenanceCard(activity, result, actions).view())
                .setNegativeButton(R.string.provenance_close, null))
        } }
    }

    private fun current(generation: Int, tab: ManualTabView.SelectedTab) =
        !closed && this.generation == generation && browser.selectedPersonalTab() == tab &&
            !activity.isFinishing && !activity.isDestroyed

    private fun progress(message: Int) = show(AlertDialog.Builder(activity).setTitle(R.string.provenance_title)
        .setMessage(message).setNegativeButton(android.R.string.cancel) { _, _ -> stop() })

    private fun unavailable() = show(AlertDialog.Builder(activity).setTitle(R.string.provenance_title)
        .setMessage(R.string.provenance_unavailable).setNegativeButton(R.string.provenance_close, null))

    private fun show(builder: AlertDialog.Builder) {
        dialog?.dismiss()
        dialog = builder.setOnCancelListener { stop() }.show().also {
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
        dialog?.dismiss()
        dialog = null
    }

    override fun close() {
        closed = true
        stop()
        if (browser.menuHost.findImageSource === findImage) browser.menuHost.findImageSource = null
        browser.menuRegistry.unregister(LOCAL_MENU_ID)
        browser.menuRegistry.unregister(COMPANION_MENU_ID)
    }

    companion object {
        private const val LOCAL_MENU_ID = "image.provenance-local"
        private const val COMPANION_MENU_ID = "image.provenance-companion"

        fun install(
            activity: Activity, browser: ManualTabView, audit: AuditDestination, actions: ProvenanceActions,
            publisherPolicy: ProvenancePublisherPolicy? = null,
        ): BrowserProvenance {
            val documents = GuardedProvenance(activity, audit, publisherPolicy)
            return BrowserProvenance(activity, browser, documents::run, actions)
        }
    }
}
