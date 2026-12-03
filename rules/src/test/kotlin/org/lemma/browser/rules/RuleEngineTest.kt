// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.rules

import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64

object RuleEngineTest {
    private const val NOW = 1_700_000_000L
    private val revision = "a".repeat(64)
    private val general = origin("https://general.fixture.invalid")
    private val reference = origin("https://reference.fixture.invalid")
    private val transaction = origin("https://transaction.fixture.invalid")
    private val fixture = RuleRequest("owner-one", "phone-one", "session-one", revision, general,
        ActionClass.FORM_SUBMIT, Preset.STANDARD)
    private val defaults = RuleDefaults.bundled()
    private val engine = RuleEngine(defaults)
    private val clock = Clock.fixed(Instant.ofEpochSecond(NOW), ZoneOffset.UTC)
    private val expectedClass = mapOf(
        ActionClass.NAVIGATE to Decision.SESSION_ONLY,
        ActionClass.READ to Decision.SESSION_ONLY,
        ActionClass.DOWNLOAD to Decision.BLOCKED,
        ActionClass.FIELD_EDIT to Decision.ASK_EVERY_TIME,
        ActionClass.FORM_SUBMIT to Decision.ASK_EVERY_TIME,
        ActionClass.UPLOAD to Decision.BLOCKED,
        ActionClass.SIGN_IN to Decision.BLOCKED,
        ActionClass.SENSITIVE_INPUT to Decision.BLOCKED,
        ActionClass.SEND to Decision.BLOCKED,
        ActionClass.ACCOUNT_CREATE to Decision.BLOCKED,
        ActionClass.ORDER to Decision.BLOCKED,
        ActionClass.PAYMENT to Decision.BLOCKED,
    )

    @JvmStatic
    fun main(args: Array<String>) {
        scopedDecisionTable()
        defaultsAndScopeRefusals()
        malformedConfiguration()
        originBoundaries()
        phoneSignatures()
        A5B11InteropTest.run()
        println("B11 PASS: 96 action/decision/scope rows, 192 combined tightening cases, defaults and phone refusals")
    }

    private fun originBoundaries() {
        val yaml = checkNotNull(RuleEngineTest::class.java.getResource("/site-rules.defaults.yaml")).readText()
        val cases = checkNotNull(RuleEngineTest::class.java.getResource("/site-origin-boundaries.tsv")).readText().lines()
            .filter { it.isNotEmpty() }
        check(cases.isNotEmpty())
        for (line in cases) {
            val (name, expectation, value) = line.split('\t', limit = 3)
            val accepted = when (expectation) {
                "accept" -> true
                "reject" -> false
                else -> error("Unknown boundary expectation for $name")
            }
            val parsed = Origin.parse(value)
            check((parsed != null) == accepted) { "Origin boundary: $name" }
            val configuration = yaml.replace(general.value, value)
            val result = runCatching { RuleDefaults.parse(configuration) }
            if (accepted) {
                check(result.getOrThrow().groupFor(checkNotNull(parsed)) == SiteGroup.GENERAL) {
                    "Accepted origin was not loaded: $name"
                }
            } else {
                check(result.exceptionOrNull() is IllegalArgumentException) { "Defaults boundary: $name" }
            }
        }
        println("B11 origin boundaries: ${cases.size} synthetic configurations")
    }

    private fun scopedDecisionTable() {
        check(expectedClass.keys == ActionClass.entries.toSet())
        for ((action, baseline) in expectedClass) {
            val request = fixture.copy(action = action)
            check(engine.evaluate(request) == baseline)
            for (decision in Decision.entries) {
                val site = override(request, RuleScope.SITE, decision)
                val session = override(request, RuleScope.SESSION, decision)
                check(engine.evaluate(request, siteRule = site) == minOf(baseline, decision))
                check(engine.evaluate(request, sessionRule = session) == minOf(baseline, decision))
                for (other in Decision.entries) {
                    val both = engine.evaluate(request, site, session.copy(decision = other))
                    check(both == minOf(baseline, decision, other))
                    check(both <= engine.evaluate(request, siteRule = site))
                    check(both <= engine.evaluate(request, sessionRule = session.copy(decision = other)))
                    check(both == engine.evaluate(request, site.copy(decision = other), session))
                }
            }
        }
    }

    private fun defaultsAndScopeRefusals() {
        val read = fixture.copy(action = ActionClass.READ)
        check(engine.evaluate(read.copy(origin = reference)) == Decision.SESSION_ONLY)
        check(engine.evaluate(read.copy(origin = transaction)) == Decision.ASK_EVERY_TIME)
        check(engine.evaluate(fixture.copy(origin = reference)) == Decision.BLOCKED)
        check(engine.evaluate(fixture.copy(origin = transaction)) == Decision.BLOCKED)
        check(engine.evaluate(fixture.copy(preset = Preset.READ_ONLY)) == Decision.BLOCKED)
        check(engine.evaluate(fixture.copy(origin = origin("https://unknown.fixture.invalid"))) == Decision.BLOCKED)
        check(engine.evaluate(null) == Decision.BLOCKED)

        val validSite = override(fixture, RuleScope.SITE, Decision.ALLOW)
        val validSession = override(fixture, RuleScope.SESSION, Decision.ALLOW)
        for (wrong in listOf(
            validSite.copy(ownerId = "owner-two"),
            validSite.copy(origin = reference),
            validSite.copy(action = ActionClass.DOWNLOAD),
            validSite.copy(sessionId = fixture.sessionId),
            validSite.copy(scope = RuleScope.SESSION),
        )) check(engine.evaluate(fixture, siteRule = wrong) == Decision.BLOCKED)

        for (wrong in listOf(
            validSession.copy(sessionId = null),
            validSession.copy(sessionId = "session-two"),
            validSession.copy(scope = RuleScope.SITE),
        )) check(engine.evaluate(fixture, sessionRule = wrong) == Decision.BLOCKED)

        for (invalid in listOf(
            fixture.copy(ownerId = ""),
            fixture.copy(phoneId = "Phone One"),
            fixture.copy(sessionId = "x".repeat(65)),
            fixture.copy(policyRevision = "changed"),
        )) check(engine.evaluate(invalid) == Decision.BLOCKED)
    }

    private fun malformedConfiguration() {
        val yaml = RuleEngineTest::class.java.getResource("/site-rules.defaults.yaml")!!.readText()
        check(RuleDefaults.parse(yaml).revision == defaults.revision)
        for (invalid in listOf(
            "",
            yaml.replace("version: 1", "version: 2"),
            yaml.replace("version: 1", "version: 01"),
            yaml.replace("  read: session-only\n", ""),
            yaml.replace("  read: session-only", "  read: session-only\n  read: blocked"),
            yaml.replace("  read: session-only", "  read: disclosed"),
            yaml.replace("  read: session-only", "  transact: allow"),
            yaml.replace("  read: session-only", "  read: *shared"),
            yaml.replace("  read: session-only", "  read: &shared session-only"),
            yaml.replace("  read: session-only", "  read: !!str session-only"),
            yaml.replace("  read: session-only", "  read: null"),
            yaml.replace("  read: session-only", "  read: session-only # comment"),
            yaml.replace("  read: session-only", "\tread: session-only"),
            yaml.replace("  send: blocked", "  send: allow"),
            yaml.replace("  reference:", "  foreign:"),
            yaml.replace("  read-only:", "  permissive:"),
            yaml.replace("general.fixture.invalid: general", "general.fixture.invalid: external"),
            yaml.replace("  https://reference.fixture.invalid: reference", "  https://general.fixture.invalid: reference"),
            yaml.replace("https://general.fixture.invalid", "https://*.fixture.invalid"),
            yaml + "unknown:\n",
            yaml + "version: 1\n",
            yaml.replace("\n", "\r\n"),
            yaml + "# " + "x".repeat(16_384),
        )) check(runCatching { RuleDefaults.parse(invalid) }.exceptionOrNull() is IllegalArgumentException)

        for (invalid in listOf(
            "http://general.fixture.invalid",
            "https://GENERAL.fixture.invalid",
            "https://general.fixture.invalid/",
            "https://general.fixture.invalid/path",
            "https://general.fixture.invalid?x=1",
            "https://general.fixture.invalid#x",
            "https://user@general.fixture.invalid",
            "https://general.fixture.invalid.",
            "https://general.fixture.invalid:443",
            "https://general.fixture.invalid:08443",
            "https://general.fixture.invalid:65536",
            "https://127.0.0.1",
            "https://localhost",
            "https://*.fixture.invalid",
        )) check(Origin.parse(invalid) == null)
        check(Origin.parse("https://general.fixture.invalid:8443") != null)
    }

    private fun phoneSignatures() {
        val phone = syntheticKey()
        val otherPhone = syntheticKey()
        val authority = checkNotNull(PhoneAuthority.fromPinnedKey("owner-one", "phone-one", "key-one", phone.public.encoded))
        check(PhoneAuthority.fromPinnedKey("owner-one", "phone-one", "key-one", byteArrayOf(1, 2)) == null)
        check(PhoneAuthority.fromPinnedKey("owner-one", "phone-one", "key-one", syntheticKey("secp384r1").public.encoded) == null)
        check(PhoneAuthority.fromPinnedKey("", "phone-one", "key-one", phone.public.encoded) == null)
        val signedEngine = RuleEngine(defaults, authority, clock)
        val statement = RelaxationStatement("key-one", fixture, defaults.revision,
            Decision.ASK_EVERY_TIME, Decision.ALLOW, NOW - 1, NOW + 15)
        val proof = sign(statement, phone)
        check(signedEngine.evaluate(fixture, relaxation = proof) == Decision.ALLOW)
        check(RuleEngine(defaults, clock = clock).evaluate(fixture, relaxation = proof) == Decision.BLOCKED)
        for ((owner, device, keyId) in listOf(
            Triple("owner-two", "phone-one", "key-one"),
            Triple("owner-one", "phone-two", "key-one"),
            Triple("owner-one", "phone-one", "key-two"),
        )) {
            val other = checkNotNull(PhoneAuthority.fromPinnedKey(owner, device, keyId, phone.public.encoded))
            check(RuleEngine(defaults, other, clock).evaluate(fixture, relaxation = proof) == Decision.BLOCKED)
        }
        check(signedEngine.evaluate(fixture) == Decision.ASK_EVERY_TIME)
        check(signedEngine.evaluate(fixture, siteRule = override(fixture, RuleScope.SITE, Decision.BLOCKED),
            relaxation = proof) == Decision.BLOCKED)
        check(signedEngine.evaluate(fixture, sessionRule = override(fixture, RuleScope.SESSION, Decision.SESSION_ONLY),
            relaxation = proof) == Decision.SESSION_ONLY)
        val maxLease = sign(statement.copy(issuedAtEpochSecond = NOW, expiresAtEpochSecond = NOW + 300), phone)
        check(signedEngine.evaluate(fixture, relaxation = maxLease) == Decision.ALLOW)

        for (wrongRequest in listOf(
            fixture.copy(ownerId = "owner-two"),
            fixture.copy(phoneId = "phone-two"),
            fixture.copy(sessionId = "session-two"),
            fixture.copy(policyRevision = "b".repeat(64)),
            fixture.copy(origin = reference),
            fixture.copy(action = ActionClass.FIELD_EDIT),
            fixture.copy(preset = Preset.READ_ONLY),
        )) check(signedEngine.evaluate(wrongRequest, relaxation = proof) == Decision.BLOCKED)

        for (invalid in listOf(
            sign(statement, otherPhone),
            sign(statement.copy(keyId = "key-two"), phone),
            sign(statement.copy(defaultsRevision = "b".repeat(64)), phone),
            sign(statement.copy(from = Decision.BLOCKED), phone),
            sign(statement.copy(to = Decision.ASK_EVERY_TIME), phone),
            sign(statement.copy(expiresAtEpochSecond = NOW), phone),
            sign(statement.copy(issuedAtEpochSecond = NOW + 1), phone),
            sign(statement.copy(issuedAtEpochSecond = NOW - 300), phone),
            sign(statement.copy(issuedAtEpochSecond = -1), phone),
            sign(statement.copy(expiresAtEpochSecond = Long.MAX_VALUE), phone),
            proof.copy(statement = statement.copy(to = Decision.SESSION_ONLY)),
            proof.copy(signatureBase64 = ""),
            proof.copy(signatureBase64 = "!".repeat(96)),
            proof.copy(signatureBase64 = Base64.getEncoder().encodeToString(ByteArray(70))),
        )) check(signedEngine.evaluate(fixture, relaxation = invalid) == Decision.BLOCKED)

        for (fixed in listOf(ActionClass.SEND, ActionClass.ACCOUNT_CREATE, ActionClass.ORDER,
            ActionClass.PAYMENT, ActionClass.SENSITIVE_INPUT)
        ) {
            val fixedRequest = fixture.copy(action = fixed)
            val attempted = sign(statement.copy(request = fixedRequest, from = Decision.BLOCKED), phone)
            check(signedEngine.evaluate(fixedRequest, relaxation = attempted) == Decision.BLOCKED)
        }

        val referenceRequest = fixture.copy(origin = reference)
        val referenceProof = sign(statement.copy(request = referenceRequest), phone)
        check(signedEngine.evaluate(referenceRequest, relaxation = referenceProof) == Decision.BLOCKED)
        val readOnlyRequest = fixture.copy(preset = Preset.READ_ONLY)
        val readOnlyProof = sign(statement.copy(request = readOnlyRequest), phone)
        check(signedEngine.evaluate(readOnlyRequest, relaxation = readOnlyProof) == Decision.BLOCKED)

        val bytes = statement.signingBytes().toString(Charsets.US_ASCII).split('\n')
        check(bytes == listOf(
            "org.lemma.browser.rules/class-relaxation/v1", "key-one", "owner-one", "phone-one",
            "session-one", revision, defaults.revision, general.value, "form.submit", "standard",
            "ask-every-time", "allow", "1699999999", "1700000015", "",
        ))
    }

    private fun override(request: RuleRequest, scope: RuleScope, decision: Decision) = ScopedRule(
        request.ownerId, request.origin, request.action, scope,
        if (scope == RuleScope.SESSION) request.sessionId else null, decision,
    )

    private fun origin(value: String): Origin = checkNotNull(Origin.parse(value))

    private fun syntheticKey(curve: String = "secp256r1"): KeyPair = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec(curve))
        generateKeyPair()
    }

    private fun sign(statement: RelaxationStatement, key: KeyPair): SignedRelaxation {
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(key.private)
            update(statement.signingBytes())
            sign()
        }
        return SignedRelaxation(statement, Base64.getEncoder().encodeToString(signature))
    }
}
