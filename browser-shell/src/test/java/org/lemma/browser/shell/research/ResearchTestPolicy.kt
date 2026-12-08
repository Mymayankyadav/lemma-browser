// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.research

import org.lemma.browser.lookups.PublicResearchAccess
import org.lemma.browser.lookups.PublicResearchRuleInputs
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest

/** Synthetic installed sites still pass through the real rules engine and exact session approval. */
internal fun testResearchSites(vararg origins: String): ResearchSitePolicy {
    val bundled = requireNotNull(RuleDefaults::class.java.getResourceAsStream("/site-rules.defaults.yaml"))
        .bufferedReader().use { it.readText() }
    val defaults = RuleDefaults.parse(bundled + origins.distinct().joinToString("") { "\n  $it: reference" } + "\n")
    return ResearchSitePolicy.authorized(PublicResearchAccess(RuleEngine(defaults)) { origin, action ->
        PublicResearchRuleInputs(RuleRequest("owner", "phone", "research", defaults.revision,
            origin, action, Preset.READ_ONLY), approvedInSetup = true)
    })
}

internal object TestResearchScheduler : ResearchScheduler {
    override fun nowMillis() = 0L
    override fun dispatch(action: () -> Unit) = action()
    override fun after(delayMillis: Long, action: () -> Unit) = AutoCloseable {}
}

internal open class TestResearchHost : ResearchContractHost {
    lateinit var updates: ResearchContractUpdates
    lateinit var snapshot: Map<String, Any>
    val added = mutableListOf<ResearchSourceRead>()
    val skipped = mutableListOf<String>()
    var starts = 0
    var resumes = 0
    override fun start(mode: ResearchStart, seedUrl: String?, run: Map<String, Any>, updates: ResearchContractUpdates) {
        this.updates = updates
        snapshot = run
        starts++
    }
    override fun pause(runId: String) = Unit
    override fun resume(runId: String) { resumes++ }
    override fun stop(runId: String) = Unit
    override fun sourceAdded(runId: String, source: ResearchSourceRead) { added += source }
    override fun siteSkipped(runId: String, origin: String) { skipped += origin }
}
