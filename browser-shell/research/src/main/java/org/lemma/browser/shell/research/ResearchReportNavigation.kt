// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.research

/** Report navigation belongs to the phone feature; only Reader's destination is host supplied. */
class ResearchReportNavigation(
    private val controller: ResearchRunController,
    private val reader: ResearchReaderHost,
    private val tabGroups: ResearchTabGroups,
    private val sites: ResearchSitePolicy,
) : ResearchReportHost {
    override fun openResearchReport(readerRef: String) {
        val progress = controller.progress() ?: return
        if (progress.state == ResearchState.DONE && progress.readerRef == readerRef) reader.openResearchReport(readerRef)
    }

    override fun openResearchSources(question: String, citedUrls: List<String>): Boolean {
        val progress = controller.progress() ?: return false
        if (progress.state != ResearchState.DONE || progress.request.question != question ||
            progress.citedUrls != citedUrls || citedUrls.isEmpty() || citedUrls.any { sites.sourceUrl(it) != it }
        ) return false
        // This is the owner's navigation of validated citations after the chat has finished.
        // It must remain available when the run's session approval has ended.
        val group = runCatching { tabGroups.createCitedGroup("Research · $question · sources", "purple", "claude") }
            .getOrNull() ?: return false
        if (runCatching { group.openSources(citedUrls) }.getOrDefault(false)) return true
        runCatching { group.close() }
        return false
    }
}
