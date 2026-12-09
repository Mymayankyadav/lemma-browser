// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.rules

import org.lemma.browser.rules.UnlistedOriginBlockReason.GRANT_INVALID
import org.lemma.browser.rules.UnlistedOriginBlockReason.NEVER_ASK
import org.lemma.browser.rules.UnlistedOriginBlockReason.NOT_LISTED
import java.nio.charset.StandardCharsets.US_ASCII
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.time.Clock
import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Base64
import java.util.Properties

internal object SiteGrantTest {
    private const val ISSUED_AT = 1_700_000_000L
    private const val NOW = ISSUED_AT + 120
    private const val APPROVAL_KEY_ID = "approval-b27-fixture"
    private val yaml = resource("site-rules.defaults.yaml").readText().withoutMediaSave()
    private val defaults = RuleDefaults.parse(yaml)
    private val changedDefaults = RuleDefaults.parse(yaml.replace("restricted.fixture.invalid", "other.fixture.invalid"))
    private val fixture = RuleRequest(
        "owner-b27-fixture", "phone-b27-fixture", "session-b27-fixture", "a".repeat(64),
        origin("https://reading.fixture.invalid:8443"), ActionClass.READ, Preset.STANDARD,
    )
    private val rulesKey = syntheticKey()
    private val approvalKey = syntheticKey()
    private val authority = authority(fixture)
    private val engine = RuleEngine(defaults, authority, at(NOW), passkeyEnabled = true)
    private val session = SiteGrant(
        "grant-session-01", fixture.ownerId, fixture.phoneId, fixture.origin, SiteGroup.REFERENCE,
        SiteGrantDuration.Session(fixture.sessionId), ISSUED_AT, ISSUED_AT + 86_400, defaults.revision,
    )
    private val persistent = session.copy(
        grantId = "grant-everyday-01",
        origin = origin("https://everyday.fixture.invalid"),
        group = SiteGroup.GENERAL,
        duration = SiteGrantDuration.UntilRevoked,
        expiresAtEpochSecond = 253_402_300_799L,
    )

    fun run() {
        canonicalVectors()
        signaturesAndEnrollment()
        everyFieldIsSigned()
        grantContextAndLifetime()
        clockOnlyForTimedProofs()
        malformedSignedClaims()
        groupAndStepPolicy()
        neverAskMatching()
        provenanceFaceSearchDefaults()
        neverAskOnlyRestrictsSiteGrantsNotInstalledPaymentPolicy()
        defaultsVersionsAndBounds()
        println("B27 site-grant vectors, refusals, step policy and never-ask defaults passed")
    }

    private fun canonicalVectors() {
        val vectors = Properties().apply { resource("b27-site-grant-v1.properties").openStream().use(::load) }
        val revision = "b".repeat(64)
        val approvalId = "approval-b27-vector"
        val pinned = checkNotNull(PhoneAuthority.fromPinnedKey(
            fixture.ownerId, fixture.phoneId, "rules-b27-vector", decode(vectors.getProperty("rules_spki_base64")),
        )?.withPinnedPasskey(approvalId, decode(vectors.getProperty("approval_spki_base64"))))
        check(SiteGrant.UNTIL_REVOKED_EXPIRES_AT_EPOCH_SECOND == persistent.expiresAtEpochSecond)

        for ((name, grant) in mapOf("session" to session, "until_revoked" to persistent)) {
            val claims = grant.copy(defaultsRevision = revision)
            val proof = SignedSiteGrant(
                claims,
                vectors.getProperty("${name}_rules_signature_base64"),
                vectors.getProperty("${name}_approval_signature_base64"),
            )
            val wire = decode(vectors.getProperty("${name}_statement_base64"))
            check(claims.signingBytes().contentEquals(wire)) { "$name rules statement bytes" }
            check(SiteGrant.fromSigningBytes(wire) == claims) { "$name canonical grant import" }
            check(SiteGrant.fromSigningBytes(wire.copyOf(wire.size - 1)) == null)
            check(SiteGrant.fromSigningBytes(wire.toString(US_ASCII).replaceFirst("\n${claims.issuedAtEpochSecond}\n",
                "\n0${claims.issuedAtEpochSecond}\n").toByteArray(US_ASCII)) == null)
            check(claims.approvalSigningBytes(approvalId).contentEquals(approvalFrame(approvalId, wire))) {
                "$name approval statement bytes"
            }
            check(pinned.verifies(proof, fixture.copy(origin = claims.origin), revision, NOW)) { "$name signatures" }
        }
    }

    private fun signaturesAndEnrollment() {
        val proof = sign(session)
        val otherKey = syntheticKey()
        val rulesOnly = checkNotNull(PhoneAuthority.fromPinnedKey(
            fixture.ownerId, fixture.phoneId, "rules-b27-fixture", rulesKey.public.encoded,
        ))
        for (pinned in listOf(null, rulesOnly, authority(fixture, approvalId = "other-approval-id"))) {
            blocked(GRANT_INVALID, grants = listOf(proof), engine = RuleEngine(defaults, pinned, at(NOW)))
        }

        for ((label, invalid) in mapOf(
            "forged rules signature" to proof.copy(signatureBase64 = signature(otherKey, session.signingBytes())),
            "forged approval signature" to proof.copy(passkeySignatureBase64 =
                signature(otherKey, session.approvalSigningBytes(APPROVAL_KEY_ID))),
            "rules signature only" to proof.copy(passkeySignatureBase64 = null),
            "approval signature only" to proof.copy(signatureBase64 = ""),
            "wrong approval domain" to proof.copy(passkeySignatureBase64 = signature(approvalKey, session.signingBytes())),
            "noncanonical base64" to proof.copy(signatureBase64 = "${proof.signatureBase64}\n"),
            "noncanonical DER" to proof.copy(signatureBase64 = Base64.getEncoder().encodeToString(
                decode(proof.signatureBase64) + byteArrayOf(0),
            )),
        )) {
            check(!authority.verifies(invalid, fixture, defaults.revision, NOW)) { label }
            blocked(GRANT_INVALID, grants = listOf(invalid))
        }
    }

    private fun everyFieldIsSigned() {
        val proof = sign(session)
        for ((field, claims) in mapOf(
            "grant ID" to session.copy(grantId = "another-grant"),
            "owner ID" to session.copy(ownerId = "other-owner"),
            "phone ID" to session.copy(phoneId = "other-phone"),
            "origin" to session.copy(origin = origin("https://another.fixture.invalid")),
            "group" to session.copy(group = SiteGroup.GENERAL),
            "duration" to session.copy(duration = SiteGrantDuration.UntilRevoked,
                expiresAtEpochSecond = SiteGrant.UNTIL_REVOKED_EXPIRES_AT_EPOCH_SECOND),
            "session ID" to session.copy(duration = SiteGrantDuration.Session("another-session")),
            "issue time" to session.copy(issuedAtEpochSecond = ISSUED_AT + 1),
            "expiry time" to session.copy(expiresAtEpochSecond = session.expiresAtEpochSecond - 1),
            "defaults revision" to session.copy(defaultsRevision = changedDefaults.revision),
        )) {
            // Match the changed claims to isolate the cryptographic check from the context checks.
            val request = fixture.copy(
                ownerId = claims.ownerId,
                phoneId = claims.phoneId,
                origin = claims.origin,
                sessionId = (claims.duration as? SiteGrantDuration.Session)?.sessionId ?: fixture.sessionId,
            )
            val installed = if (claims.defaultsRevision == defaults.revision) defaults else changedDefaults
            val pinned = authority(request)
            val tampered = proof.copy(statement = claims)
            check(!pinned.verifies(tampered, request, installed.revision, NOW)) { "Tampered $field" }
            blocked(GRANT_INVALID, request, listOf(tampered), RuleEngine(installed, pinned, at(NOW)))
        }
    }

    private fun grantContextAndLifetime() {
        val proof = sign(session)
        val grants = listOf(proof)
        blocked(NOT_LISTED)
        for (otherOrigin in listOf("https://reading.fixture.invalid", "https://sub.reading.fixture.invalid:8443")) {
            blocked(NOT_LISTED, fixture.copy(origin = origin(otherOrigin)), grants)
        }
        for (request in listOf(
            fixture.copy(ownerId = "other-owner"),
            fixture.copy(phoneId = "other-phone"),
            fixture.copy(sessionId = "other-session"),
        )) {
            blocked(GRANT_INVALID, request, grants)
            blocked(GRANT_INVALID, request, grants, RuleEngine(defaults, authority(request), at(NOW)))
        }
        blocked(GRANT_INVALID, grants = grants, engine = RuleEngine(changedDefaults, authority, at(NOW)))
        blocked(GRANT_INVALID, grants = grants, revoked = setOf(session.grantId))
        check(engine.evaluate(fixture, grants = grants, revokedGrantIds = setOf("unrelated-grant")) == Decision.SESSION_ONLY)
        check(engine.evaluate(fixture, grants = listOf(proof.copy(signatureBase64 = ""), proof)) == Decision.SESSION_ONLY)

        val persistentProof = sign(persistent)
        val newSession = fixture.copy(sessionId = "other-session", origin = persistent.origin)
        blocked(GRANT_INVALID, newSession, listOf(persistentProof), revoked = setOf(persistent.grantId))
        val later = RuleEngine(defaults, authority, at(ISSUED_AT + 172_800))
        check(later.evaluate(newSession, grants = listOf(persistentProof)) == Decision.SESSION_ONLY)

        for ((grant, request) in listOf(proof to fixture, persistentProof to newSession)) {
            val claims = grant.statement
            for ((time, allowed) in mapOf(
                claims.issuedAtEpochSecond - 1 to false,
                claims.issuedAtEpochSecond to true,
                claims.expiresAtEpochSecond - 1 to true,
                claims.expiresAtEpochSecond to false,
            )) {
                val timed = RuleEngine(defaults, authority, at(time))
                if (allowed) check(timed.evaluate(request, grants = listOf(grant)) == Decision.SESSION_ONLY)
                else blocked(GRANT_INVALID, request, listOf(grant), timed)
            }
        }
    }

    private fun clockOnlyForTimedProofs() {
        val engine = RuleEngine(defaults, authority, UnavailableClock(ZoneOffset.UTC))
        val listed = fixture.copy(origin = origin("https://reference.fixture.invalid"))
        check(engine.evaluate(listed) == Decision.SESSION_ONLY)
        blocked(NOT_LISTED, engine = engine)
        blocked(GRANT_INVALID, grants = listOf(sign(session)), engine = engine, revoked = setOf(session.grantId))

        val neverAsk = fixture.copy(origin = origin("https://never-ask.fixture.invalid"))
        blocked(NEVER_ASK, neverAsk, listOf(sign(session.copy(origin = neverAsk.origin))), engine)
    }

    private class UnavailableClock(private val zone: ZoneId) : Clock() {
        override fun getZone(): ZoneId = zone
        override fun withZone(zone: ZoneId): Clock = UnavailableClock(zone)
        override fun instant(): Instant = throw DateTimeException("The test clock is unavailable")
    }

    private fun malformedSignedClaims() {
        val proofWithMaxId = sign(session.copy(grantId = "z".repeat(61) + "9_-"))
        check(engine.evaluate(fixture, grants = listOf(proofWithMaxId)) == Decision.SESSION_ONLY)

        val badExpiry = session.expiresAtEpochSecond + 1
        for ((base, mutation) in listOf(
            session to Triple(session.copy(grantId = ""), 2, ""),
            session to Triple(session.copy(grantId = "x".repeat(65)), 2, "x".repeat(65)),
            session to Triple(session.copy(grantId = "Uppercase"), 2, "Uppercase"),
            session to Triple(session.copy(grantId = "with.dot"), 2, "with.dot"),
            session to Triple(session.copy(group = SiteGroup.TRANSACTION), 6, "transaction"),
            session to Triple(session.copy(issuedAtEpochSecond = -1), 9, "-1"),
            session to Triple(session.copy(expiresAtEpochSecond = badExpiry), 10, badExpiry.toString()),
            session to Triple(session.copy(expiresAtEpochSecond = ISSUED_AT), 10, ISSUED_AT.toString()),
            persistent to Triple(persistent.copy(expiresAtEpochSecond = persistent.expiresAtEpochSecond - 1),
                10, (persistent.expiresAtEpochSecond - 1).toString()),
        )) {
            val (claims, line, value) = mutation
            check(runCatching { claims.signingBytes() }.exceptionOrNull() is IllegalArgumentException)
            val lines = base.signingBytes().toString(US_ASCII).split('\n').toMutableList()
            lines[line - 1] = value
            val bytes = lines.joinToString("\n").toByteArray(US_ASCII)
            val proof = SignedSiteGrant(claims, signature(rulesKey, bytes),
                signature(approvalKey, approvalFrame(APPROVAL_KEY_ID, bytes)))
            blocked(GRANT_INVALID, fixture.copy(origin = claims.origin), listOf(proof))
        }
    }

    private fun groupAndStepPolicy() {
        val referenceGrant = listOf(sign(session))
        check(engine.evaluate(fixture, grants = referenceGrant) == Decision.SESSION_ONLY)
        blocked(null, fixture.copy(action = ActionClass.FIELD_EDIT), referenceGrant)

        val installed = fixture.copy(origin = origin("https://reference.fixture.invalid"), action = ActionClass.FIELD_EDIT)
        val attemptedRegroup = sign(persistent.copy(origin = installed.origin))
        check(authority.verifies(attemptedRegroup, installed, defaults.revision, NOW))
        blocked(null, installed, listOf(attemptedRegroup))
        val ordinary = installed.copy(origin = origin("https://general.fixture.invalid"))
        val attemptedDemotion = sign(session.copy(origin = ordinary.origin))
        check(engine.evaluate(ordinary, grants = listOf(attemptedDemotion)) == Decision.ASK_EVERY_TIME)

        val summary = "abc".toByteArray()
        val general = fixture.copy(origin = persistent.origin)
        val generalGrant = listOf(sign(persistent))
        val disabled = RuleEngine(defaults, authority, at(NOW))
        for (action in ActionClass.entries.filter { it.requiresPasskey }) {
            val request = general.copy(action = action)
            val result = engine.evaluateStep(request, summary, grants = generalGrant)
            check(result.decision == Decision.PASSKEY && result.blockedReason == null) { action }
            val binding = checkNotNull(result.passkey)
            check(binding.action == action && binding.origin == general.origin)
            check(binding.stepSummaryDigest == "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
            check(disabled.evaluateStep(request, summary, grants = generalGrant).decision == Decision.BLOCKED)
            check(engine.evaluateStep(request.copy(preset = Preset.READ_ONLY), summary, grants = generalGrant)
                .decision == Decision.BLOCKED)
            blocked(null, request, generalGrant)
        }
        for (action in listOf(ActionClass.PAYMENT, ActionClass.SENSITIVE_INPUT)) {
            check(engine.evaluateStep(general.copy(action = action), summary, grants = generalGrant)
                .decision == Decision.BLOCKED)
        }
        for (scope in RuleScope.entries) {
            val sessionId = if (scope == RuleScope.SESSION) general.sessionId else null
            val deny = ScopedRule(general.ownerId, general.origin, general.action, scope, sessionId, Decision.BLOCKED)
            check(engine.evaluate(general, siteRule = deny.takeIf { scope == RuleScope.SITE },
                sessionRule = deny.takeIf { scope == RuleScope.SESSION }, grants = generalGrant) == Decision.BLOCKED)
        }
    }

    private fun neverAskMatching() {
        for (name in listOf("never-ask.fixture.invalid", "sub.never-ask.fixture.invalid", "never-ask.fixture.invalid:8443")) {
            val request = fixture.copy(origin = origin("https://$name"))
            val grant = sign(session.copy(origin = request.origin))
            check(authority.verifies(grant, request, defaults.revision, NOW))
            check(!engine.requestable(request.origin)) { name }
            blocked(NEVER_ASK, request)
            blocked(NEVER_ASK, request, listOf(grant))
        }
        for (name in listOf("not-never-ask.fixture.invalid", "never-ask.fixture.invalid.other.invalid")) {
            val request = fixture.copy(origin = origin("https://$name"))
            check(engine.requestable(request.origin)) { name }
            check(engine.evaluate(request, grants = listOf(sign(session.copy(origin = request.origin)))) == Decision.SESSION_ONLY)
        }

        val overlappingYaml = yaml.replaceFirst("neverAsk:\n", "neverAsk:\n  - reference.fixture.invalid\n")
        val overlap = RuleEngine(RuleDefaults.parse(overlappingYaml))
        val installed = fixture.copy(origin = origin("https://reference.fixture.invalid"))
        check(!overlap.requestable(installed.origin))
        check(overlap.evaluate(installed) == Decision.SESSION_ONLY)
    }

    private fun provenanceFaceSearchDefaults() {
        val previous = RuleDefaults.parse(resource("site-rules-b27.defaults.yaml").readText())
        val previousEngine = RuleEngine(previous, authority, at(NOW))
        check(previous.revision != defaults.revision)
        val faceHosts = resource("b37-face-search-hosts.txt").readText().lineSequence().filter(String::isNotBlank).toList()
        check(faceHosts.containsAll(listOf("pimeyes.com", "facecheck.id")) && faceHosts.size == faceHosts.toSet().size)
        check(yaml.lineSequence().filter { it.startsWith("  - ") }.map { it.trim().removePrefix("- ") }.toSet() ==
            faceHosts.toSet() + setOf("never-ask.fixture.invalid", "restricted.fixture.invalid"))
        for (host in faceHosts) {
            for (name in listOf(host, "www.$host", "$host:8443")) {
                val request = fixture.copy(origin = origin("https://$name"))
                val earlier = sign(session.copy(origin = request.origin, defaultsRevision = previous.revision))
                val current = sign(session.copy(origin = request.origin))
                check(previousEngine.evaluate(request, grants = listOf(earlier)) == Decision.SESSION_ONLY)
                check(authority.verifies(current, request, defaults.revision, NOW))
                check(!engine.requestable(request.origin))
                blocked(NEVER_ASK, request, listOf(current, earlier))
            }
            check(engine.requestable(origin("https://$host.example.com")))
        }
        for (host in listOf("lens.google.com", "www.bing.com", "tineye.com", "yandex.com")) {
            check(previousEngine.requestable(origin("https://$host")) && engine.requestable(origin("https://$host")))
        }
    }

    private fun neverAskOnlyRestrictsSiteGrantsNotInstalledPaymentPolicy() {
        // Owner handover itself is mediated by B24, not by RuleEngine. Check that
        // adding never-ask cannot change installed transaction policy or grant payment authority.
        val gateway = origin("https://gateway.fixture.invalid")
        val hosted = origin("https://checkout.gateway.fixture.invalid:8443")
        val otherHosted = origin("https://other.gateway.fixture.invalid")
        val legacyYaml = yaml.withoutNeverAskSection().replaceFirst("version: 3", "version: 2")
        val installedYaml = legacyYaml + "  ${gateway.value}: transaction\n  ${hosted.value}: transaction\n"
        val neverAskYaml = "neverAsk:\n  - gateway.fixture.invalid\n"
        val legacy = RuleEngine(RuleDefaults.parse(installedYaml), authority, at(NOW), passkeyEnabled = true)
        val listedDefaults = RuleDefaults.parse(installedYaml.replaceFirst("version: 2", "version: 3") + neverAskYaml)
        val listed = RuleEngine(listedDefaults, authority, at(NOW), passkeyEnabled = true)
        val unlistedDefaults = RuleDefaults.parse(legacyYaml.replaceFirst("version: 2", "version: 3") + neverAskYaml)
        val unlisted = RuleEngine(unlistedDefaults, authority, at(NOW), passkeyEnabled = true)
        val summary = "synthetic payment boundary".toByteArray()

        for (target in listOf(gateway, hosted)) {
            check(legacy.requestable(target))
            check(!listed.requestable(target))
            val request = fixture.copy(origin = target)
            val proof = sign(persistent.copy(origin = target, defaultsRevision = listedDefaults.revision))
            check(authority.verifies(proof, request, listedDefaults.revision, NOW))
            // Every installed transaction policy decision, including passkey details,
            // must be unchanged by never-ask membership or a regrouping attempt.
            for (preset in Preset.entries) for (action in ActionClass.entries) {
                val step = request.copy(action = action, preset = preset)
                val before = legacy.evaluateStep(step, summary)
                val after = listed.evaluateStep(step, summary, grants = listOf(proof))
                check(after == before) {
                    "Never-ask changed installed ${target.value} ${preset.wireName} ${action.wireName}"
                }
                check(listed.evaluate(step, grants = listOf(proof)) == legacy.evaluate(step))
            }
            val navigation = request.copy(action = ActionClass.NAVIGATE)
            check(listed.evaluate(navigation) == Decision.ASK_EVERY_TIME)
            val siteBlock = ScopedRule(navigation.ownerId, target, navigation.action, RuleScope.SITE, null, Decision.BLOCKED)
            check(listed.evaluate(navigation, siteRule = siteBlock) == Decision.BLOCKED)
            check(listed.evaluateStep(request.copy(action = ActionClass.PAYMENT), summary).decision == Decision.BLOCKED)
        }

        // No installed group: even a genuine dual-signed grant cannot admit an
        // exact never-ask origin or a subdomain. AI payment remains fixed-blocked.
        for (target in listOf(gateway, hosted, otherHosted)) {
            val request = fixture.copy(origin = target, action = ActionClass.NAVIGATE)
            val proof = sign(persistent.copy(origin = target, defaultsRevision = unlistedDefaults.revision))
            check(authority.verifies(proof, request, unlistedDefaults.revision, NOW))
            check(!unlisted.requestable(target))
            blocked(NEVER_ASK, request, listOf(proof), unlisted)
            blocked(NEVER_ASK, request.copy(action = ActionClass.READ), listOf(proof), unlisted)
            blocked(null, request.copy(action = ActionClass.PAYMENT), listOf(proof), unlisted)
        }
        check(!listed.requestable(otherHosted))
        blocked(NEVER_ASK, fixture.copy(origin = otherHosted), engine = listed)

        // B24's HTTP loopback checkout and UPI intent cannot be RuleRequest origins.
        check(Origin.parse("http://localhost:8765") == null)
        check(Origin.parse("http://127.0.0.1:8765") == null)
        check(Origin.parse("upi://pay") == null)
    }

    private fun defaultsVersionsAndBounds() {
        val withoutNeverAsk = yaml.withoutNeverAskSection()
        val namesSection = withoutNeverAsk + "neverAsk:\n"
        val v2 = withoutNeverAsk.replaceFirst("version: 3", "version: 2")
        val denied = origin("https://never-ask.fixture.invalid")
        for (legacy in listOf(resource("site-rules-v1.fixture.yaml").readText(), v2)) {
            val legacyEngine = RuleEngine(RuleDefaults.parse(legacy))
            check(legacyEngine.requestable(denied))
            check(legacyEngine.evaluateStep(fixture.copy(origin = denied), null).blockedReason == NOT_LISTED)
            rejectDefaults(legacy + "neverAsk:\n  - never-ask.fixture.invalid\n")
        }
        check(!RuleEngine(RuleDefaults.parse(namesSection + "  - never-ask.fixture.invalid\n")).requestable(denied))
        for (invalid in listOf(
            withoutNeverAsk, namesSection,
            namesSection + "  - never-ask.fixture.invalid\n  - never-ask.fixture.invalid\n",
            yaml + "neverAsk:\n  - another.fixture.invalid\n",
            namesSection + "   - never-ask.fixture.invalid\n",
            namesSection + "  - ${"a".repeat(64)}.invalid\n",
        )) rejectDefaults(invalid)

        val boundaries = resource("never-ask-host-boundaries.tsv").readText().lineSequence().filter { it.isNotEmpty() }
        for (row in boundaries) {
            val (label, expectation, name) = row.split('\t', limit = 3)
            val result = runCatching { RuleDefaults.parse(namesSection + "  - $name\n") }
            if (expectation == "accept") {
                check(!RuleEngine(result.getOrThrow()).requestable(origin("https://sub.$name"))) { label }
            } else {
                check(result.exceptionOrNull() is IllegalArgumentException) { label }
            }
        }

        val longNames = (1..65).map { "${it.toString().padStart(2, '0')}${"a".repeat(61)}.${"b".repeat(63)}" +
            ".${"c".repeat(63)}.${"d".repeat(61)}" }
        check(longNames.all { it.length == 253 })
        val maximum = namesSection + longNames.take(64).joinToString("") { "  - $it\n" }
        check(!RuleEngine(RuleDefaults.parse(maximum)).requestable(origin("https://${longNames[63]}")))
        rejectDefaults(maximum + "  - ${longNames.last()}\n")
        rejectDefaults(namesSection + "  - ${longNames.first()}d\n")
    }

    private fun blocked(
        reason: UnlistedOriginBlockReason?,
        request: RuleRequest = fixture,
        grants: List<SignedSiteGrant> = emptyList(),
        engine: RuleEngine = this.engine,
        revoked: Set<String> = emptySet(),
    ) {
        val result = engine.evaluateStep(request, null, grants = grants, revokedGrantIds = revoked)
        check(result.decision == Decision.BLOCKED && result.passkey == null && result.blockedReason == reason) {
            "Expected blocked ($reason) for ${request.origin.value} ${request.action.wireName}, got $result"
        }
        check(engine.evaluate(request, grants = grants, revokedGrantIds = revoked) == Decision.BLOCKED)
    }

    private fun rejectDefaults(text: String) {
        check(runCatching { RuleDefaults.parse(text) }.exceptionOrNull() is IllegalArgumentException)
    }

    private fun resource(name: String) = checkNotNull(SiteGrantTest::class.java.getResource("/$name"))

    private fun origin(value: String): Origin = checkNotNull(Origin.parse(value))

    private fun at(epochSecond: Long): Clock = Clock.fixed(Instant.ofEpochSecond(epochSecond), ZoneOffset.UTC)

    private fun authority(request: RuleRequest, approvalId: String = APPROVAL_KEY_ID): PhoneAuthority =
        checkNotNull(PhoneAuthority.fromPinnedKey(request.ownerId, request.phoneId, "rules-b27-fixture", rulesKey.public.encoded)
            ?.withPinnedPasskey(approvalId, approvalKey.public.encoded))

    private fun sign(grant: SiteGrant): SignedSiteGrant = SignedSiteGrant(
        grant, signature(rulesKey, grant.signingBytes()), signature(approvalKey, grant.approvalSigningBytes(APPROVAL_KEY_ID)),
    )

    private fun approvalFrame(keyId: String, claims: ByteArray): ByteArray =
        "org.lemma.browser.rules/site-grant-approval/v1\n$keyId\n".toByteArray(US_ASCII) + claims

    private fun syntheticKey(): KeyPair = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec("secp256r1"))
        generateKeyPair()
    }

    private fun decode(encoded: String): ByteArray = Base64.getDecoder().decode(encoded)

    private fun signature(key: KeyPair, bytes: ByteArray): String = Signature.getInstance("SHA256withECDSA").run {
        initSign(key.private)
        update(bytes)
        Base64.getEncoder().encodeToString(sign())
    }
}
