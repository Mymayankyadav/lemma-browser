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

internal fun String.withoutNeverAskSection(): String =
    replaceFirst(Regex("""(?m)^neverAsk:\n(?:  - [^\n]+\n)+"""), "")

internal fun String.withoutMediaSave(): String =
    replaceFirst("version: 4\n", "version: 3\n").replace(Regex("""(?m)^ +media\.save: [^\n]+\n"""), "")

object RuleEngineTest {
    private const val NOW = 1_700_000_000L
    private const val APPROVAL_KEY_ID = "approval-one"
    private val revision = "a".repeat(64)
    private val general = origin("https://general.fixture.invalid")
    private val reference = origin("https://reference.fixture.invalid")
    private val transaction = origin("https://transaction.fixture.invalid")
    private val fixture = RuleRequest("owner-one", "phone-one", "session-one", revision, general,
        ActionClass.FORM_SUBMIT, Preset.STANDARD)
    private val bundledYaml = checkNotNull(RuleEngineTest::class.java.getResource("/site-rules.defaults.yaml")).readText()
    private val defaults = RuleDefaults.bundled()
    private val engine = RuleEngine(defaults)
    private val clock = Clock.fixed(Instant.ofEpochSecond(NOW), ZoneOffset.UTC)
    private val approvalKey = syntheticKey()

    @JvmStatic
    fun main(args: Array<String>) {
        PolicyMatrixTest.run()
        stepBoundPasskey()
        scopeAndRequestRefusals()
        imageProvenancePermissions()
        malformedConfiguration()
        bundledDefaultsAcceptAppendedSites()
        configurationBounds()
        originBoundaries()
        phoneSignatures()
        passkeyRelaxations()
        A5B11InteropTest.run()
        SiteGrantTest.run()
        mediaSave()
        println("Policy matrix, tightening, step binding, defaults and dual-signature tests passed")
    }

    private fun imageProvenancePermissions() {
        val lookup = fixture.copy(action = ActionClass.READ, preset = Preset.READ_ONLY)
        for (host in listOf("lens.google.com", "www.google.com", "www.bing.com", "tineye.com", "yandex.com")) {
            val read = lookup.copy(origin = origin("https://$host"))
            check(engine.evaluate(read) == Decision.BLOCKED)
            check(engine.evaluateImageProviderRead(read) == Decision.SESSION_ONLY)
            check(engine.evaluateImageProviderRead(read, override(read, RuleScope.SITE, Decision.BLOCKED)) == Decision.BLOCKED)
            check(engine.evaluateImageProviderRead(read, sessionRule = override(read, RuleScope.SESSION, Decision.BLOCKED)) == Decision.BLOCKED)
            check(engine.evaluateImageProviderRead(read.copy(preset = Preset.STANDARD)) == Decision.BLOCKED)
            check(engine.evaluateImageProviderRead(read.copy(action = ActionClass.UPLOAD)) == Decision.BLOCKED)
        }
        for (host in listOf("other.example.com", "lens.google.com.example.com", "facecheck.id")) {
            check(engine.evaluateImageProviderRead(lookup.copy(origin = origin("https://$host"))) == Decision.BLOCKED)
        }
        val tap = fixture.copy(action = ActionClass.UPLOAD, origin = origin("https://lens.google.com"))
        check(engine.evaluate(tap) == Decision.BLOCKED)
        check(engine.evaluateLensUploadAfterTap(tap) == Decision.ASK_EVERY_TIME)
        check(engine.evaluateLensUploadAfterTap(tap, override(tap, RuleScope.SITE, Decision.BLOCKED)) == Decision.BLOCKED)
        check(engine.evaluateLensUploadAfterTap(tap, sessionRule = override(tap, RuleScope.SESSION, Decision.BLOCKED)) == Decision.BLOCKED)
        check(engine.evaluateLensUploadAfterTap(tap.copy(preset = Preset.READ_ONLY)) == Decision.BLOCKED)
        check(engine.evaluateLensUploadAfterTap(tap.copy(origin = origin("https://www.google.com"))) == Decision.BLOCKED)
        check(engine.evaluateLensUploadAfterTap(tap.copy(action = ActionClass.READ)) == Decision.BLOCKED)
        val denied = RuleEngine(RuleDefaults.parse(bundledYaml.replace("neverAsk:\n", "neverAsk:\n  - google.com\n")))
        check(denied.evaluateImageProviderRead(tap.copy(action = ActionClass.READ, preset = Preset.READ_ONLY)) == Decision.BLOCKED)
        check(denied.evaluateLensUploadAfterTap(tap) == Decision.BLOCKED)
    }

    private fun stepBoundPasskey() {
        val passkeyEngine = RuleEngine(defaults, passkeyEnabled = true)
        val request = fixture.copy(action = ActionClass.ORDER)
        val summary = "abc".toByteArray()
        val result = passkeyEngine.evaluateStep(request, summary)
        check(result.decision == Decision.PASSKEY)
        val binding = checkNotNull(result.passkey)
        check(binding.action == ActionClass.ORDER && binding.origin == general)
        check(binding.stepSummaryDigest == "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
        summary[0] = 'd'.code.toByte()
        check(passkeyEngine.evaluateStep(request, summary).passkey?.stepSummaryDigest != binding.stepSummaryDigest)
        check(passkeyEngine.evaluateStep(request.copy(origin = transaction), summary).passkey?.origin == transaction)
        check(passkeyEngine.evaluateStep(request.copy(action = ActionClass.SEND), summary).passkey?.action == ActionClass.SEND)

        check(passkeyEngine.evaluate(request) == Decision.BLOCKED)
        for (blocked in listOf(
            engine.evaluateStep(request, summary),
            passkeyEngine.evaluateStep(request, null),
            passkeyEngine.evaluateStep(request, ByteArray(0)),
            passkeyEngine.evaluateStep(request.copy(preset = Preset.READ_ONLY), summary),
            passkeyEngine.evaluateStep(request, summary, sessionRule = override(request, RuleScope.SESSION, Decision.BLOCKED)),
        )) check(blocked.decision == Decision.BLOCKED && blocked.passkey == null)
        val ordinary = passkeyEngine.evaluateStep(fixture, summary)
        check(ordinary.decision == Decision.ASK_EVERY_TIME && ordinary.passkey == null)
    }

    private fun originBoundaries() {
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
            val configuration = bundledYaml.replace(general.value, value)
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

    private fun scopeAndRequestRefusals() {
        check(engine.evaluate(null) == Decision.BLOCKED)
        for (unknown in listOf(
            "https://unknown.fixture.invalid",
            "https://sub.general.fixture.invalid",
            "https://general.fixture.invalid:8443",
        )) {
            check(engine.evaluate(fixture.copy(origin = origin(unknown))) == Decision.BLOCKED) {
                "Unconfigured exact origin $unknown must be blocked"
            }
        }

        val validSite = override(fixture, RuleScope.SITE, Decision.ALLOW)
        val validSession = override(fixture, RuleScope.SESSION, Decision.ALLOW)
        for (wrong in listOf(
            validSite.copy(ownerId = "owner-two"),
            validSite.copy(origin = reference),
            validSite.copy(action = ActionClass.DOWNLOAD),
            validSite.copy(sessionId = fixture.sessionId),
            validSite.copy(scope = RuleScope.SESSION),
        )) check(engine.evaluate(fixture, siteRule = wrong, sessionRule = validSession) == Decision.BLOCKED)

        for (wrong in listOf(
            validSession.copy(ownerId = "owner-two"),
            validSession.copy(origin = reference),
            validSession.copy(action = ActionClass.DOWNLOAD),
            validSession.copy(sessionId = null),
            validSession.copy(sessionId = "session-two"),
            validSession.copy(scope = RuleScope.SITE),
        )) check(engine.evaluate(fixture, siteRule = validSite, sessionRule = wrong) == Decision.BLOCKED)

        for (invalid in listOf(
            fixture.copy(ownerId = ""),
            fixture.copy(phoneId = "Phone One"),
            fixture.copy(sessionId = "x".repeat(65)),
            fixture.copy(policyRevision = "changed"),
        )) check(engine.evaluate(invalid) == Decision.BLOCKED)
    }

    private fun malformedConfiguration() {
        val yaml = bundledYaml
        check(RuleDefaults.parse(yaml).revision == defaults.revision)
        for (invalid in listOf(
            "",
            yaml.replaceFirst("version: 4", "version: 5"),
            yaml.replaceFirst("version: 4", "version: 04"),
            yaml.replaceFirst("version: 4", "version: 3"),
            yaml.replaceFirst("version: 4", "version: 1"),
            yaml.substringBefore("sites:\n"),
            yaml.replace("classDefaults:\n", "classDefaults:\nclassDefaults:\n"),
            yaml.replace("  read: session-only\n", ""),
            yaml.replace("  read: session-only", "  read: session-only\n  read: blocked"),
            yaml.replace("  read: session-only", "  read: disclosed"),
            yaml.replace("  read: session-only", "  transact: allow"),
            yaml.replace("  read: session-only", "  read: *shared"),
            yaml.replace("  read: session-only", "  read: &shared session-only"),
            yaml.replace("  read: session-only", "  read: !!str session-only"),
            yaml.replace("  read: session-only", "  read: null"),
            yaml.replace("  read: session-only", "  read: session-only # comment"),
            yaml.replace("  read: session-only", "  read: session-only "),
            yaml.replace("  read: session-only", "   read: session-only"),
            yaml.replace("  read: session-only", "\tread: session-only"),
            yaml.replaceFirst("  send: passkey", "  send: allow"),
            yaml.replaceFirst("  delete: passkey\n", ""),
            yaml.replace("  reference:", "  foreign:"),
            yaml.replace("  general:\n", "  general:\n  general:\n"),
            yaml.replace("  read-only:", "  permissive:"),
            yaml.replace("  read-only:\n", "  read-only:\n  read-only:\n"),
            yaml.replace("general.fixture.invalid: general", "general.fixture.invalid: external"),
            yaml.replace("  https://reference.fixture.invalid: reference", "  https://general.fixture.invalid: reference"),
            yaml.replace("https://general.fixture.invalid", "https://*.fixture.invalid"),
            yaml + "unknown:\n",
            yaml + "version: 1\n",
            yaml.replace("\n", "\r\n"),
            yaml + "# non-ASCII é\n",
        )) check(runCatching { RuleDefaults.parse(invalid) }.exceptionOrNull() is IllegalArgumentException)

        for (invalid in listOf(
            "http://general.fixture.invalid",
            "https://GENERAL.fixture.invalid",
            "https://general.fixture.invalid/",
            "https://general.fixture.invalid/path",
            "https://general.fixture.invalid?x=1",
            "https://general.fixture.invalid#x",
            "https://general.fixture.invalid\n",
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

    private fun bundledDefaultsAcceptAppendedSites() {
        val addedOrigin = origin("https://bf4-fixture.invalid")
        val extendedDefaults = RuleDefaults.parse(bundledYaml + "  ${addedOrigin.value}: general\n")
        check(extendedDefaults.groupFor(addedOrigin) == SiteGroup.GENERAL)
        check(!RuleEngine(extendedDefaults).requestable(origin("https://never-ask.fixture.invalid")))
    }

    private fun configurationBounds() {
        val sitesSection = bundledYaml.substringBefore("sites:\n") + "sites:\n"
        val siteEntries = (1..33).map { "  https://site-$it.fixture.invalid: general\n" }
        check(runCatching { RuleDefaults.parse(sitesSection) }.exceptionOrNull() is IllegalArgumentException)
        val oneSite = RuleDefaults.parse(sitesSection + siteEntries.first())
        check(oneSite.groupFor(origin("https://site-1.fixture.invalid")) == SiteGroup.GENERAL)
        val maxSites = RuleDefaults.parse(sitesSection + siteEntries.take(32).joinToString(""))
        check(maxSites.groupFor(origin("https://site-32.fixture.invalid")) == SiteGroup.GENERAL)
        check(runCatching { RuleDefaults.parse(sitesSection + siteEntries.joinToString("")) }
            .exceptionOrNull() is IllegalArgumentException)

        val version2 = bundledYaml.withoutMediaSave().withoutNeverAskSection().replaceFirst("version: 3", "version: 2")
        val commentPrefix = version2 + "# "
        val maxSize = commentPrefix + "x".repeat(16_384 - commentPrefix.length)
        check(RuleDefaults.parse(maxSize).groupFor(general) == SiteGroup.GENERAL)
        check(runCatching { RuleDefaults.parse(maxSize + "x") }.exceptionOrNull() is IllegalArgumentException)
    }

    private fun mediaSave() {
        val request = fixture.copy(action = ActionClass.MEDIA_SAVE)
        for (hostname in listOf("archive.org", "ia600000.us.archive.org", "commons.wikimedia.org",
            "nptel.ac.in", "ocw.mit.edu", "arxiv.org")) {
            check(engine.evaluate(request.copy(origin = origin("https://$hostname"))) == Decision.ASK_EVERY_TIME)
        }
        for (hostname in listOf("archive.org.example.invalid", "notarchive.org", "mit.edu", "media.example.invalid")) {
            val ordinary = request.copy(origin = origin("https://$hostname"))
            check(engine.evaluate(ordinary) == Decision.BLOCKED)
            check(engine.evaluate(ordinary, hasMediaLicenceHint = true) == Decision.ASK_EVERY_TIME)
        }
        val siteAllow = override(request, RuleScope.SITE, Decision.ALLOW)
        val sessionOff = override(request, RuleScope.SESSION, Decision.BLOCKED)
        val sessionAsk = override(request, RuleScope.SESSION, Decision.ASK_EVERY_TIME)
        check(engine.evaluate(request, siteRule = siteAllow) == Decision.BLOCKED)
        check(engine.evaluate(request, siteRule = siteAllow, hasMediaLicenceHint = true) == Decision.ASK_EVERY_TIME)
        check(engine.evaluate(request, siteRule = siteAllow.copy(decision = Decision.SESSION_ONLY),
            hasMediaLicenceHint = true) == Decision.BLOCKED)
        check(engine.evaluate(request, siteRule = siteAllow.copy(decision = Decision.PASSKEY),
            hasMediaLicenceHint = true) == Decision.BLOCKED)

        val phone = syntheticKey()
        val enrolled = checkNotNull(PhoneAuthority.fromPinnedKey(request.ownerId, request.phoneId, "key-one", phone.public.encoded))
        val unlocked = checkNotNull(enrolled.withPinnedPasskey(APPROVAL_KEY_ID, approvalKey.public.encoded))
        val signedEngine = RuleEngine(defaults, unlocked, clock)
        val statement = RelaxationStatement("key-one", request, defaults.revision,
            Decision.BLOCKED, Decision.ALLOW, NOW - 1, NOW + 15)
        val proof = sign(statement, phone)
        check(signedEngine.evaluate(request, siteRule = siteAllow, relaxation = proof) == Decision.ALLOW)
        check(signedEngine.evaluate(request, siteRule = siteAllow, relaxation = proof.copy(passkeySignatureBase64 = null)) ==
            Decision.BLOCKED)
        check(signedEngine.evaluate(request, siteRule = siteAllow, sessionRule = sessionOff, relaxation = proof) ==
            Decision.BLOCKED)
        check(signedEngine.evaluate(request, siteRule = siteAllow, sessionRule = sessionAsk, relaxation = proof) ==
            Decision.ASK_EVERY_TIME)
        val askProof = sign(statement.copy(from = Decision.ASK_EVERY_TIME), phone)
        check(signedEngine.evaluate(request, relaxation = askProof, hasMediaLicenceHint = true) == Decision.ALLOW)
        val readOnly = request.copy(preset = Preset.READ_ONLY)
        check(signedEngine.evaluate(readOnly, relaxation = sign(statement.copy(request = readOnly), phone)) == Decision.BLOCKED)
        val neverAsk = request.copy(origin = origin("https://sub.never-ask.fixture.invalid"))
        val neverAskProof = sign(statement.copy(request = neverAsk, from = Decision.ASK_EVERY_TIME), phone)
        check(signedEngine.evaluateStep(neverAsk, null, relaxation = neverAskProof, hasMediaLicenceHint = true).blockedReason ==
            UnlistedOriginBlockReason.NEVER_ASK)
        val installedNeverAsk = RuleDefaults.parse(bundledYaml + "  ${neverAsk.origin.value}: general\n")
        check(RuleEngine(installedNeverAsk).evaluate(neverAsk, hasMediaLicenceHint = true) == Decision.BLOCKED)
        val v3 = bundledYaml.withoutMediaSave()
        val archive = request.copy(origin = origin("https://archive.org"))
        val v2 = v3.withoutNeverAskSection().replaceFirst("version: 3", "version: 2")
        val v1 = checkNotNull(RuleEngineTest::class.java.getResource("/site-rules-v1.fixture.yaml")).readText()
        for (legacy in listOf(v1, v2, v3)) {
            check(RuleEngine(RuleDefaults.parse(legacy)).evaluate(archive, hasMediaLicenceHint = true) == Decision.BLOCKED)
        }
        val restricted = RuleDefaults.parse(bundledYaml.replaceFirst("    media.save: allow", "    media.save: blocked"))
        val unlisted = request.copy(origin = origin("https://unlisted.fixture.invalid"))
        val grant = SiteGrant("media-grant", unlisted.ownerId, unlisted.phoneId, unlisted.origin, SiteGroup.REFERENCE,
            SiteGrantDuration.Session(unlisted.sessionId), NOW - 1, NOW + 15, restricted.revision)
        val signedGrant = SignedSiteGrant(grant, signature(phone, grant.signingBytes()),
            signature(approvalKey, grant.approvalSigningBytes(APPROVAL_KEY_ID)))
        val granting = RuleEngine(restricted, unlocked, clock)
        check(granting.evaluate(unlisted, hasMediaLicenceHint = true) == Decision.ASK_EVERY_TIME)
        check(granting.evaluate(unlisted, grants = listOf(signedGrant), hasMediaLicenceHint = true) == Decision.BLOCKED)
        check(granting.evaluateStep(unlisted, null, grants = listOf(signedGrant), revokedGrantIds = setOf(grant.grantId),
            hasMediaLicenceHint = true).blockedReason == UnlistedOriginBlockReason.GRANT_INVALID)
        for (invalid in listOf(
            bundledYaml.replaceFirst("media.save: ask-every-time", "media.save: session-only"),
            bundledYaml.replaceFirst("  media.save: ask-every-time\n", ""),
            bundledYaml.replace("    media.save: blocked", "    media.save: allow"),
        )) check(runCatching { RuleDefaults.parse(invalid) }.exceptionOrNull() is IllegalArgumentException)
        println("B36 media-save defaults, scope, locked relaxation, and legacy revisions passed")
    }

    private fun phoneSignatures() {
        val phone = syntheticKey()
        val otherPhone = syntheticKey()
        val rulesAuthority = checkNotNull(PhoneAuthority.fromPinnedKey("owner-one", "phone-one", "key-one", phone.public.encoded))
        val authority = checkNotNull(rulesAuthority.withPinnedPasskey(APPROVAL_KEY_ID, approvalKey.public.encoded))
        check(PhoneAuthority.fromPinnedKey("owner-one", "phone-one", "key-one", byteArrayOf(1, 2)) == null)
        check(PhoneAuthority.fromPinnedKey("owner-one", "phone-one", "key-one", syntheticKey("secp384r1").public.encoded) == null)
        check(PhoneAuthority.fromPinnedKey("", "phone-one", "key-one", phone.public.encoded) == null)
        val signedEngine = RuleEngine(defaults, authority, clock)
        val statement = RelaxationStatement("key-one", fixture, defaults.revision,
            Decision.ASK_EVERY_TIME, Decision.ALLOW, NOW - 1, NOW + 15)
        val proof = sign(statement, phone)
        check(signedEngine.evaluate(fixture, relaxation = proof) == Decision.ALLOW)
        check(RuleEngine(defaults, clock = clock).evaluate(fixture, relaxation = proof) == Decision.BLOCKED)
        check(RuleEngine(defaults, rulesAuthority, clock).evaluate(fixture, relaxation = proof) == Decision.BLOCKED)
        for ((owner, device, keyId) in listOf(
            Triple("owner-two", "phone-one", "key-one"),
            Triple("owner-one", "phone-two", "key-one"),
            Triple("owner-one", "phone-one", "key-two"),
        )) {
            val other = PhoneAuthority.fromPinnedKey(owner, device, keyId, phone.public.encoded)
                ?.withPinnedPasskey(APPROVAL_KEY_ID, approvalKey.public.encoded)
            checkNotNull(other)
            check(RuleEngine(defaults, other, clock).evaluate(fixture, relaxation = proof) == Decision.BLOCKED)
        }
        check(signedEngine.evaluate(fixture) == Decision.ASK_EVERY_TIME)
        check(signedEngine.evaluate(fixture, siteRule = override(fixture, RuleScope.SITE, Decision.BLOCKED),
            relaxation = proof) == Decision.BLOCKED)
        check(signedEngine.evaluate(fixture, sessionRule = override(fixture, RuleScope.SESSION, Decision.SESSION_ONLY),
            relaxation = proof) == Decision.SESSION_ONLY)
        val changedDefaults = RuleDefaults.parse(bundledYaml + "# changed defaults revision\n")
        val updatedEngine = RuleEngine(changedDefaults, authority, clock)
        check(updatedEngine.evaluate(fixture) == Decision.ASK_EVERY_TIME)
        check(updatedEngine.evaluate(fixture, relaxation = proof) == Decision.BLOCKED)

        val maxLease = sign(statement.copy(issuedAtEpochSecond = NOW, expiresAtEpochSecond = NOW + 300), phone)
        check(signedEngine.evaluate(fixture, relaxation = maxLease) == Decision.ALLOW)
        for ((age, expected) in listOf(59L to Decision.ALLOW, 60L to Decision.BLOCKED)) {
            val later = Clock.fixed(Instant.ofEpochSecond(NOW + age), ZoneOffset.UTC)
            check(RuleEngine(defaults, authority, later).evaluate(fixture, relaxation = maxLease) == expected)
        }

        for (wrongRequest in listOf(
            fixture.copy(ownerId = "owner-two"),
            fixture.copy(phoneId = "phone-two"),
            fixture.copy(sessionId = "session-two"),
            fixture.copy(policyRevision = "b".repeat(64)),
            fixture.copy(action = ActionClass.FIELD_EDIT),
        )) check(signedEngine.evaluate(wrongRequest, relaxation = proof) == Decision.BLOCKED)

        val navigate = fixture.copy(action = ActionClass.NAVIGATE)
        val navigateStatement = statement.copy(request = navigate, from = Decision.SESSION_ONLY)
        val navigateProof = sign(navigateStatement, phone)
        check(signedEngine.evaluate(navigate, relaxation = navigateProof) == Decision.ALLOW)
        for (wrongRequest in listOf(navigate.copy(origin = reference), navigate.copy(preset = Preset.READ_ONLY))) {
            check(signedEngine.evaluate(wrongRequest) == Decision.SESSION_ONLY)
            check(signedEngine.evaluate(wrongRequest, relaxation = navigateProof) == Decision.BLOCKED)
        }
        val transactionRequest = navigate.copy(origin = transaction)
        val transactionProof = sign(navigateStatement.copy(request = transactionRequest), phone)
        check(signedEngine.evaluate(transactionRequest, relaxation = transactionProof) == Decision.ASK_EVERY_TIME)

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
            proof.copy(passkeySignatureBase64 = null),
            proof.copy(passkeySignatureBase64 = proof.signatureBase64),
            proof.copy(passkeySignatureBase64 = signature(approvalKey, statement.signingBytes())),
            proof.copy(passkeySignatureBase64 = signature(otherPhone, statement.approvalSigningBytes(APPROVAL_KEY_ID))),
            proof.copy(passkeySignatureBase64 = signature(approvalKey, statement.approvalSigningBytes("wrong-key"))),
            proof.copy(passkeySignatureBase64 = signature(approvalKey, statement.copy(to = Decision.SESSION_ONLY)
                .approvalSigningBytes(APPROVAL_KEY_ID))),
        )) check(signedEngine.evaluate(fixture, relaxation = invalid) == Decision.BLOCKED)

        check(rulesAuthority.withPinnedPasskey("key-one", approvalKey.public.encoded) == null)
        check(rulesAuthority.withPinnedPasskey(APPROVAL_KEY_ID, phone.public.encoded) == null)
        check(rulesAuthority.withPinnedPasskey(APPROVAL_KEY_ID, byteArrayOf(1, 2)) == null)
        val passkeyEngine = RuleEngine(defaults, authority, clock, passkeyEnabled = true)
        val summary = "Synthetic approval".toByteArray()
        for (fixed in listOf(ActionClass.PAYMENT, ActionClass.SENSITIVE_INPUT)) {
            val fixedRequest = fixture.copy(action = fixed)
            for (target in Decision.entries.filter { it != Decision.BLOCKED }) {
                val attempted = sign(statement.copy(request = fixedRequest, from = Decision.BLOCKED, to = target), phone)
                val result = passkeyEngine.evaluateStep(fixedRequest, summary, relaxation = attempted)
                check(result.decision == Decision.BLOCKED && result.passkey == null) {
                    "$fixed must refuse a signed relaxation to $target"
                }
            }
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
        check(statement.approvalSigningBytes(APPROVAL_KEY_ID).toString(Charsets.US_ASCII).split('\n') ==
            listOf("org.lemma.browser.rules/class-relaxation-approval/v1", APPROVAL_KEY_ID) + bytes)
        check(runCatching { statement.approvalSigningBytes("bad\nkey") }.exceptionOrNull() is IllegalArgumentException)
    }

    private fun passkeyRelaxations() {
        val phone = syntheticKey()
        val authority = checkNotNull(PhoneAuthority.fromPinnedKey("owner-one", "phone-one", "key-one", phone.public.encoded)
            ?.withPinnedPasskey(APPROVAL_KEY_ID, approvalKey.public.encoded))
        val summary = "Synthetic approval".toByteArray()
        val actions = listOf(ActionClass.ORDER, ActionClass.SEND, ActionClass.ACCOUNT_CREATE, ActionClass.DELETE,
            ActionClass.ACCOUNT_CHANGE, ActionClass.SECRET_FILL_CODE, ActionClass.SECRET_FILL_PASSWORD)
        for (action in actions) {
            val request = fixture.copy(action = action)
            val restricted = RuleDefaults.parse(bundledYaml.replaceFirst("  ${action.wireName}: passkey", "  ${action.wireName}: blocked"))
            val passkeyEngine = RuleEngine(restricted, authority, clock, passkeyEnabled = true)
            val statement = RelaxationStatement("key-one", request, restricted.revision,
                Decision.BLOCKED, Decision.PASSKEY, NOW - 1, NOW + 15)
            val approved = sign(statement, phone)
            check(passkeyEngine.evaluateStep(request, summary).decision == Decision.BLOCKED)
            check(passkeyEngine.evaluateStep(request, summary, relaxation = approved).decision == Decision.PASSKEY)
            for (preset in Preset.entries) {
                for (site in listOf(general, reference)) {
                    val scoped = request.copy(preset = preset, origin = site)
                    val scopedStatement = statement.copy(request = scoped)
                    val permitted = if (site == general && preset == Preset.STANDARD) Decision.PASSKEY else Decision.BLOCKED
                    check(passkeyEngine.evaluateStep(scoped, summary, relaxation = sign(scopedStatement, phone)).decision == permitted)
                    for (decision in listOf(Decision.ASK_EVERY_TIME, Decision.SESSION_ONLY, Decision.ALLOW)) {
                        val refused = sign(scopedStatement.copy(to = decision), phone)
                        check(passkeyEngine.evaluateStep(scoped, summary, relaxation = refused).decision == Decision.BLOCKED)
                    }
                }
            }
        }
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

    private fun sign(statement: RelaxationStatement, key: KeyPair): SignedRelaxation = SignedRelaxation(
        statement, signature(key, statement.signingBytes()), signature(approvalKey, statement.approvalSigningBytes(APPROVAL_KEY_ID)),
    )

    private fun signature(key: KeyPair, bytes: ByteArray): String {
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(key.private)
            update(bytes)
            sign()
        }
        return Base64.getEncoder().encodeToString(signature)
    }
}
