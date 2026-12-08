// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.research

import android.app.Activity
import android.graphics.drawable.Drawable
import org.lemma.browser.guard.AuditDestination
import org.lemma.browser.lookups.GuardedPublicResearchLookup
import java.util.concurrent.CompletableFuture

/** Build distribution, not a user preference or a new remotely enabled flag. */
enum class ResearchDistribution { CANARY, STABLE }

/**
 * Phone host integration for B38. The host supplies the owner's chat transport,
 * B29 tab-group binding, Reader navigation and current never-ask policy. Both
 * browser and Companion render the same controller; core can observe its
 * ResearchProgress without gaining page contents or report-writing authority.
 */
class ResearchFeature private constructor(
    activity: Activity,
    val controller: ResearchRunController,
    private val reportHost: ResearchReportHost,
    sites: ResearchSitePolicy,
    suggestions: ResearchQuestionSuggester?,
    liveAvailable: () -> Boolean,
    private val favicon: (String) -> Drawable?,
) : AutoCloseable {
    private val setup = ResearchSetupSheet(activity, sites, suggestions, liveAvailable) { request ->
        runCatching { controller.start(request); true }.getOrDefault(false)
    }
    val entryPoints = ResearchEntryPoints(sites) { seed -> setup.show(seed) }

    fun register(hooks: ResearchHookRegistry) = entryPoints.register(hooks)

    fun browserProgress(activity: Activity): ResearchProgressCard =
        ResearchProgressCard(activity, controller, reportHost, favicon)

    fun companionProgress(activity: Activity): ResearchProgressCard =
        ResearchProgressCard(activity, controller, reportHost, favicon)

    fun observeProgress(listener: (ResearchProgress) -> Unit): AutoCloseable = controller.observe(listener)

    override fun close() {
        setup.dismiss()
        controller.close()
    }

    companion object {
        /** Production construction always uses the existing audited B20 reader. */
        fun install(
            activity: Activity,
            distribution: ResearchDistribution,
            privateHost: Boolean,
            audit: AuditDestination,
            ownerChat: ResearchContractHost,
            tabGroups: ResearchTabGroups,
            reportHost: ResearchReportHost,
            sites: ResearchSitePolicy = ResearchSitePolicy.DEFAULT,
            suggestions: ResearchQuestionSuggester? = null,
            liveAvailable: () -> Boolean = { false },
            favicon: (String) -> Drawable? = { null },
        ): ResearchFeature? {
            if (distribution != ResearchDistribution.CANARY || privateHost) return null
            val documents = GuardedPublicResearchLookup(activity, audit)
            val lookup = ResearchPageLookup { url ->
                val read = documents.read(url)
                val mapped = CompletableFuture<ResearchDocument>()
                read.whenComplete { document, failure ->
                    if (failure != null) mapped.completeExceptionally(failure)
                    else if (document == null) mapped.completeExceptionally(IllegalStateException("Missing research page"))
                    else mapped.complete(ResearchDocument(document.url, document.title, document.publicText,
                        document.favicon, document.elements))
                }
                mapped.whenComplete { _, _ -> if (mapped.isCancelled) read.cancel(false) }
                mapped
            }
            return ResearchFeature(activity, ResearchRunController(
                lookup, ResearchContractAdapter(ownerChat), AndroidResearchScheduler(), tabGroups, sites,
            ), reportHost, sites, suggestions, liveAvailable, favicon)
        }
    }
}
