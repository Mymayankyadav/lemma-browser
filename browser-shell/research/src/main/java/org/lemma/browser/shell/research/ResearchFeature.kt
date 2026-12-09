// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.research

import android.app.Activity
import android.content.pm.ApplicationInfo
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import org.lemma.browser.guard.AuditDestination
import org.lemma.browser.lookups.GuardedPublicResearchLookup
import org.lemma.browser.lookups.PublicResearchAccess
import org.lemma.browser.lookups.PublicResearchReader
import java.util.concurrent.CompletableFuture

/** Build distribution, not a user preference or a new remotely enabled flag. */
enum class ResearchDistribution { CANARY, STABLE }

/** The browser and Companion share one run, adapter and native Watch boundary. */
class ResearchFeature private constructor(
    activity: Activity,
    val controller: ResearchRunController,
    reportHost: ResearchReaderHost,
    tabGroups: ResearchTabGroups,
    sites: ResearchSitePolicy,
    suggestions: ResearchQuestionSuggester?,
    liveAvailable: () -> Boolean,
    private val favicon: (String) -> Drawable?,
) : AutoCloseable {
    private val navigation = ResearchReportNavigation(controller, reportHost, tabGroups, sites)
    val watchView = ResearchWatchView(activity, controller)
    private val browserContent = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    val browserProgress = ResearchProgressCard(activity, controller, navigation, favicon)
    private val setup = ResearchSetupSheet(activity, sites, suggestions, liveAvailable,
        afterStarted = watchView::completeStartHandoff) { request ->
        runCatching {
            watchView.refreshWatchState()
            val id = controller.start(request)
            val accepted = controller.progress()?.state != ResearchState.FAILED
            if (accepted && request.visibility == ResearchVisibility.VISIBLE) watchView.armStartHandoff(id)
            accepted
        }.getOrDefault(false)
    }
    val entryPoints = ResearchEntryPoints(sites) { seed ->
        watchView.cancelStartHandoff()
        setup.show(seed)
    }

    init {
        browserContent.addView(browserProgress)
        watchView.addView(ScrollView(activity).apply {
            isFillViewport = true
            addView(browserContent, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    fun register(hooks: ResearchHookRegistry) = entryPoints.register(hooks)
    fun addBrowserContent(content: View) = browserContent.addView(content)
    fun companionProgress(activity: Activity): ResearchProgressCard =
        ResearchProgressCard(activity, controller, navigation, favicon)
    fun setForeground(value: Boolean) = watchView.setForeground(value)
    fun setBubble(value: Boolean) = watchView.setBubble(value)
    fun observeProgress(listener: (ResearchProgress) -> Unit): AutoCloseable = controller.observe(listener)

    override fun close() {
        watchView.cancelStartHandoff()
        setup.dismiss()
        controller.close()
    }

    companion object {
        /**
         * One composition for the canary host and its device fixtures. Synthetic reads are accepted
         * only in a debuggable APK; both paths use this same adapter, Watch view, setup and cards.
         */
        fun install(
            activity: Activity,
            distribution: ResearchDistribution,
            privateHost: Boolean,
            audit: AuditDestination,
            access: PublicResearchAccess,
            ownerChat: ResearchContractHost,
            tabGroups: ResearchTabGroups,
            reportHost: ResearchReaderHost,
            suggestions: ResearchQuestionSuggester? = null,
            liveAvailable: () -> Boolean = { false },
            favicon: (String) -> Drawable? = { null },
            fixtureLookup: ResearchPageLookup? = null,
        ): ResearchFeature? {
            if (distribution != ResearchDistribution.CANARY || privateHost) return null
            require(fixtureLookup == null || activity.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
            val documents = GuardedPublicResearchLookup(activity, audit, access)
            fun readerForRun(reader: PublicResearchReader): ResearchPageLookup = object : ResearchPageLookup {
                override fun newRun() = readerForRun(documents.newRun())
                override fun read(url: String): CompletableFuture<ResearchDocument> {
                    val read = reader.read(url)
                    val mapped = CompletableFuture<ResearchDocument>()
                    read.whenComplete { document, failure ->
                        if (failure != null) mapped.completeExceptionally(failure)
                        else if (document == null) mapped.completeExceptionally(IllegalStateException("Missing research page"))
                        else mapped.complete(ResearchDocument(document.url, document.title, document.publicText,
                            document.favicon, document.elements))
                    }
                    mapped.whenComplete { _, _ -> if (mapped.isCancelled) read.cancel(false) }
                    return mapped
                }
            }
            val lookup = fixtureLookup ?: readerForRun(documents.newRun())
            val sites = ResearchSitePolicy.authorized(access)
            return ResearchFeature(activity, ResearchRunController(
                lookup, ResearchContractAdapter(ownerChat), AndroidResearchScheduler(), tabGroups, sites,
            ), reportHost, tabGroups, sites, suggestions, liveAvailable, favicon)
        }
    }
}
