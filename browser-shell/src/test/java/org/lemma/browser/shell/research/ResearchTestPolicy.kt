// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.research

import org.lemma.browser.lookups.PublicResearchAccess
import org.lemma.browser.lookups.PublicResearchRuleInputs
import org.lemma.browser.lookups.PublicResearchRecipeCall
import org.lemma.browser.lookups.PublicResearchReadRoutes
import org.lemma.browser.lookups.RecipeExtraction
import org.lemma.browser.lookups.SiteRecipe
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import java.net.URI

/** Synthetic installed sites still pass through the real rules engine and exact session approval. */
internal fun testResearchSites(vararg origins: String): ResearchSitePolicy {
    val bundled = requireNotNull(RuleDefaults::class.java.getResourceAsStream("/site-rules.defaults.yaml"))
        .bufferedReader().use { it.readText() }
    val defaults = RuleDefaults.parse(bundled + origins.distinct().joinToString("") { "\n  $it: reference" } + "\n")
    val sites = (origins.toList() + "https://reference.fixture.invalid").distinct()
    val paths = listOf("/", "/?q=report", "/a/~", "/article", "/guide", "/cached", "/other", "/trap", "/in-flight",
        "/waiting", "/while-hidden", "/queued-by-owner", "/queued", "/touch", "/bubble", "/left", "/locked",
        "/not_watching", "/malicious", "/product", "/weather", "/one", "/two", "/three", "/four", "/late",
        "/paused-queue", "/too-many", "/tree-survey") + (1..80).map { "/source-$it" }
    val routes = testResearchRoutes(*sites.flatMap { site -> paths.map { site + it } }.toTypedArray())
    return ResearchSitePolicy.authorized(PublicResearchAccess(RuleEngine(defaults), routes) { origin, action ->
        PublicResearchRuleInputs(RuleRequest("owner", "phone", "research", defaults.revision,
            origin, action, Preset.READ_ONLY), approvedInSetup = true)
    })
}

/** Each synthetic document has a fixed trusted B20 read declaration. Unlisted routes stay denied. */
internal fun testResearchRoutes(vararg urls: String): PublicResearchReadRoutes {
    val recipes = urls.distinct().mapIndexed { index, url ->
        val uri = URI.create(url)
        SiteRecipe("research-fixture-$index", "ai:public", "${uri.scheme}://${uri.rawAuthority}", url,
            extraction = RecipeExtraction(publicReadability = true))
    }
    val byUrl = recipes.associateBy(SiteRecipe::urlTemplate)
    return PublicResearchReadRoutes(recipes) { url -> byUrl[url]?.let { PublicResearchRecipeCall(it.id) } }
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
    var paused = false
    override fun start(mode: ResearchStart, seedUrl: String?, run: Map<String, Any>, updates: ResearchContractUpdates) {
        this.updates = updates
        snapshot = run
        starts++
        paused = false
    }
    override fun pause(runId: String) { paused = true }
    override fun resume(runId: String) { resumes++; paused = false }
    override fun stop(runId: String) = Unit
    override fun sourceAdded(runId: String, source: ResearchSourceRead) {
        check(!paused) { "The chat cannot receive sources while paused" }
        added += source
    }
    override fun siteSkipped(runId: String, origin: String) { skipped += origin }
}
