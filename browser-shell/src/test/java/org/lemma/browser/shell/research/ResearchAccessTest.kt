// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.research

import org.junit.Assert.*
import org.junit.Test
import org.lemma.browser.lookups.PublicResearchAccess
import org.lemma.browser.lookups.PublicResearchRuleInputs
import org.lemma.browser.rules.*
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import java.util.concurrent.CompletableFuture

class ResearchAccessTest {
    @Test fun transactionUnlistedAndUnapprovedSourcesNeverReachTheReader() {
        val fixture = AccessFixture()
        val reads = mutableListOf<String>()
        fun read(url: String) = fixture.access.read(url) {
            reads += it
            CompletableFuture.completedFuture("Public text")
        }
        for (url in listOf("https://transaction.fixture.invalid/article", UNLISTED)) {
            assertTrue(read(url).isCompletedExceptionally)
        }
        fixture.approved = false
        assertTrue(read(REFERENCE).isCompletedExceptionally)
        assertTrue(reads.isEmpty())
        fixture.approved = true
        assertEquals("Public text", read(REFERENCE).join())
        assertEquals(listOf(REFERENCE), reads)
        for (action in listOf(ActionClass.READ, ActionClass.NAVIGATE)) {
            fixture.block = action
            assertTrue(read(REFERENCE).isCompletedExceptionally)
        }
        assertEquals(1, reads.size)
        assertFalse(ResearchSitePolicy.DEFAULT.canRead(REFERENCE))
    }

    @Test fun contextMismatchesAndRevokedDualSignedGrantsFailClosed() {
        val fixture = AccessFixture()
        assertFalse(fixture.access.allows(UNLISTED))
        fixture.grants = listOf(fixture.grant())
        assertTrue(fixture.access.allows(UNLISTED))
        fixture.revoked = setOf("research-grant")
        assertFalse(fixture.access.allows(UNLISTED))
        fixture.revoked = emptySet()
        fixture.mismatch = true
        assertFalse(fixture.access.allows(UNLISTED))
        assertFalse(fixture.access.allows(REFERENCE))
    }

    @Test fun queuedInFlightAndCachedSourcesRecheckCurrentAuthorization() {
        val fixture = AccessFixture()
        val reads = mutableListOf<CompletableFuture<ResearchDocument>>()
        val host = TestResearchHost()
        val controller = ResearchRunController(ResearchPageLookup {
            CompletableFuture<ResearchDocument>().also(reads::add)
        }, ResearchContractAdapter(host), TestResearchScheduler,
            ResearchTabGroups { _, _, _ -> error("Background only") }, ResearchSitePolicy.authorized(fixture.access))
        controller.start(ResearchRequest("Permissions", visibility = ResearchVisibility.BACKGROUND))
        val first = host.updates.addSource(REFERENCE)
        val second = host.updates.addSource("https://reference.fixture.invalid/queued")
        fixture.approved = false
        reads.single().complete(ResearchDocument(REFERENCE, "Reference", "Should be withheld"))
        assertNull(first.join())
        assertNull(second.join())
        assertEquals(1, reads.size)
        fixture.approved = true
        val cached = host.updates.addSource("https://reference.fixture.invalid/cached")
        reads.last().complete(ResearchDocument("https://reference.fixture.invalid/cached", "Reference", "Approved text"))
        assertNotNull(cached.join()?.publicText)
        fixture.approved = false
        assertNull(host.updates.addSource("https://reference.fixture.invalid/cached").join())
        assertFalse(controller.finish(REPORT, listOf("https://reference.fixture.invalid/cached")))

        fixture.approved = true
        val underlying = CompletableFuture<String>()
        val guarded = fixture.access.read(REFERENCE) { underlying }
        fixture.approved = false
        underlying.complete("Late private data")
        assertTrue(guarded.isCompletedExceptionally)
        fixture.approved = true
        val cancellable = CompletableFuture<String>()
        assertTrue(fixture.access.read(REFERENCE) { cancellable }.cancel(false))
        assertTrue(cancellable.isCancelled)
    }

    @Test fun undeclaredSameOriginGetCannotReachTheReaderOrChangeState() {
        val fixture = AccessFixture()
        var reads = 0
        var stateChanges = 0
        val undeclared = "https://reference.fixture.invalid/activate"
        val result = fixture.access.read(undeclared) { url ->
            reads++
            if (url == undeclared) stateChanges++
            CompletableFuture.completedFuture("HTML")
        }
        assertTrue(result.isCompletedExceptionally)
        assertEquals(0, reads)
        assertEquals(0, stateChanges)
        assertTrue(fixture.access.allows(REFERENCE))
    }

    @Test fun startingPageHooksRequireApprovalAndRevocationDoesNotSilentlyDropTheSeed() {
        val fixture = AccessFixture()
        val sites = ResearchSitePolicy.authorized(fixture.access)
        val seeds = mutableListOf<ResearchSetupSeed>()
        val hooks = ResearchEntryPoints(sites, seeds::add)
        val page = ResearchPageContext(false, REFERENCE)
        fixture.approved = false
        assertFalse(hooks.canResearchPage(page))
        assertFalse(hooks.onResearchThis(page))
        assertFalse(hooks.canGoDeeper(page))
        assertTrue(seeds.isEmpty())
        fixture.approved = true
        assertTrue(hooks.onResearchThis(page))
        val draft = ResearchSetupDraft(seeds.single(), sites)
        assertEquals(REFERENCE, draft.sourceUrl)
        val request = requireNotNull(draft.request("Question", emptyList(), ResearchDepth.QUICK,
            ResearchVisibility.BACKGROUND, ResearchStart.HAND_OFF))
        assertEquals(REFERENCE, sites.prepare(request).seedUrl)
        fixture.approved = false
        assertFalse(draft.sourceAvailable())
        assertNull(draft.request("Question", emptyList(), ResearchDepth.QUICK,
            ResearchVisibility.BACKGROUND, ResearchStart.HAND_OFF))
        assertTrue(runCatching { sites.prepare(request) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun completedSourcesRemainOwnerOpenableAfterChatApprovalEnds() {
        val fixture = AccessFixture()
        val sites = ResearchSitePolicy.authorized(fixture.access)
        val host = TestResearchHost()
        var reads = 0
        val opened = mutableListOf<String>()
        var groups = 0
        val tabGroups = ResearchTabGroups { _, _, _ ->
            groups++
            object : ResearchTabGroup {
                override fun open(url: String): ResearchTab = error("Completed citations are owner navigation")
                override fun openSources(urls: List<String>): Boolean = opened.addAll(urls)
                override fun close() = Unit
            }
        }
        val controller = ResearchRunController(ResearchPageLookup { url ->
            reads++
            CompletableFuture.completedFuture(ResearchDocument(url, "Reference", "Public evidence"))
        }, ResearchContractAdapter(host), TestResearchScheduler, tabGroups, sites)
        controller.start(ResearchRequest("Completed research", visibility = ResearchVisibility.BACKGROUND))
        host.updates.addSource(REFERENCE).join()
        assertTrue(controller.finish(REPORT, listOf(REFERENCE)))
        fixture.approved = false
        assertFalse(sites.canRead(REFERENCE))
        val navigation = ResearchReportNavigation(controller, ResearchReaderHost { }, tabGroups, sites)
        navigation.openResearchSources("Completed research", listOf(REFERENCE))
        navigation.openResearchSources("Completed research", listOf(UNLISTED))
        assertEquals(1, groups)
        assertEquals(listOf(REFERENCE), opened)
        assertEquals(1, reads)
    }

    private class AccessFixture {
        val defaults = RuleDefaults.bundled()
        private val rulesKey = key()
        private val approvalKey = key()
        private val authority = requireNotNull(PhoneAuthority.fromPinnedKey("owner", "phone", "rules", rulesKey.public.encoded)
            ?.withPinnedPasskey("approval", approvalKey.public.encoded))
        private val engine = RuleEngine(defaults, authority, Clock.fixed(Instant.ofEpochSecond(1_000), ZoneOffset.UTC))
        var approved = true
        var block: ActionClass? = null
        var mismatch = false
        var grants = emptyList<SignedSiteGrant>()
        var revoked = emptySet<String>()
        val access = PublicResearchAccess(engine, testResearchRoutes(REFERENCE, UNLISTED,
            "https://transaction.fixture.invalid/article", "https://reference.fixture.invalid/queued",
            "https://reference.fixture.invalid/cached")) { origin, action ->
            PublicResearchRuleInputs(
                RuleRequest("owner", "phone", if (mismatch && action == ActionClass.READ) "other-session" else "research",
                    defaults.revision, origin, action, Preset.READ_ONLY),
                site = if (block == action) ScopedRule("owner", origin, action, RuleScope.SITE, null, Decision.BLOCKED) else null,
                grants = grants, revokedGrantIds = revoked, approvedInSetup = approved,
            )
        }
        fun grant(): SignedSiteGrant {
            val grant = SiteGrant("research-grant", "owner", "phone", requireNotNull(Origin.parse("https://unlisted.fixture.invalid")),
                SiteGroup.REFERENCE, SiteGrantDuration.Session("research"), 900, 2_000, defaults.revision)
            return SignedSiteGrant(grant, sign(rulesKey, grant.signingBytes()),
                sign(approvalKey, grant.approvalSigningBytes("approval")))
        }
    }

    private companion object {
        const val REFERENCE = "https://reference.fixture.invalid/article"
        const val UNLISTED = "https://unlisted.fixture.invalid/article"
        const val REPORT = "00000000-0000-4000-8000-000000000038"
        fun key(): KeyPair = KeyPairGenerator.getInstance("EC").run {
            initialize(ECGenParameterSpec("secp256r1")); generateKeyPair()
        }
        fun sign(key: KeyPair, bytes: ByteArray): String = Signature.getInstance("SHA256withECDSA").run {
            initSign(key.private); update(bytes); Base64.getEncoder().encodeToString(sign())
        }
    }
}
