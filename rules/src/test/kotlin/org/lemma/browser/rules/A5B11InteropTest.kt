// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.rules

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.US_ASCII
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import java.util.HexFormat
import java.util.Properties

/** Offline fixture for a candidate framing. Only the test source set contains it. */
internal object A5B11InteropTest {
    private const val NOW = 1_700_000_000L
    private const val VERSION = 1
    private const val RULES_PURPOSE = 2
    private const val MAX_PAYLOAD = 64 * 1024
    private const val SIGNATURE_ALGORITHM = "SHA256withECDSA"
    private val domain = "lemma.a5.local".toByteArray(US_ASCII)
    private val base64 = Base64.getEncoder()

    fun run() {
        val defaults = RuleDefaults.bundled()
        val request = RuleRequest("owner-a5-fixture", "phone-a5-fixture", "session-a5-fixture",
            "a".repeat(64), checkNotNull(Origin.parse("https://general.fixture.invalid")), ActionClass.READ, Preset.STANDARD)
        val statement = RelaxationStatement("key-a5-fixture", request, defaults.revision,
            Decision.SESSION_ONLY, Decision.ALLOW, NOW - 30, NOW + 60)
        val vector = Properties().apply {
            checkNotNull(A5B11InteropTest::class.java.getResourceAsStream("/a5-b11-rules-v1.properties")).use(::load)
        }
        val expectedFrame = HexFormat.of().parseHex(vector.getProperty("frame_hex"))
        val publicBytes = decodeCanonical(vector.getProperty("public_spki_base64"))
        val signature = decodeCanonical(vector.getProperty("signature_der_base64"))
        val publicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(publicBytes))
        val payload = statement.signingBytes()
        check(frame(payload).contentEquals(expectedFrame)) { "A5 framing or B11 canonical bytes changed" }
        check(verifies(publicKey, expectedFrame, signature)) { "The framed golden signature must verify in the fixture" }
        check(!verifies(publicKey, payload, signature)) { "A framed signature must not verify over the raw statement" }

        val frameFailures = mapOf(
            "domain" to expectedFrame.replacing(0, 'x'.code),
            "version" to expectedFrame.replacing(domain.size + 1, VERSION + 1),
            "purpose" to expectedFrame.replacing(domain.size + 2, 1),
            "length" to expectedFrame.copyOf().also { ByteBuffer.wrap(it).putInt(domain.size + 3, payload.size + 1) },
            "trailing byte" to (expectedFrame + byteArrayOf(0)),
            "truncated payload" to expectedFrame.copyOf(expectedFrame.size - 1),
        )
        for ((name, changedFrame) in frameFailures) {
            check(!verifies(publicKey, changedFrame, signature)) { "Framed $name change must refuse" }
        }
        check(!verifies(publicKey, expectedFrame, signature.copyOf(signature.size - 1)))
        check(frame(ByteArray(MAX_PAYLOAD)).size == MAX_PAYLOAD + domain.size + 7)
        check(runCatching { frame(ByteArray(MAX_PAYLOAD + 1)) }.exceptionOrNull() is IllegalArgumentException)

        val contextFailures = mapOf(
            "key ID" to statement.copy(keyId = "other-key-fixture"),
            "owner" to statement.copy(request = request.copy(ownerId = "other-owner-fixture")),
            "phone" to statement.copy(request = request.copy(phoneId = "other-phone-fixture")),
            "session" to statement.copy(request = request.copy(sessionId = "other-session-fixture")),
            "policy revision" to statement.copy(request = request.copy(policyRevision = "b".repeat(64))),
            "defaults revision" to statement.copy(defaultsRevision = "c".repeat(64)),
            "origin" to statement.copy(request = request.copy(origin = checkNotNull(Origin.parse("https://reference.fixture.invalid")))),
            "action" to statement.copy(request = request.copy(action = ActionClass.NAVIGATE)),
            "preset" to statement.copy(request = request.copy(preset = Preset.READ_ONLY)),
            "prior decision" to statement.copy(from = Decision.ASK_EVERY_TIME),
            "requested decision" to statement.copy(to = Decision.SESSION_ONLY),
            "issue time" to statement.copy(issuedAtEpochSecond = NOW - 31),
            "expiry" to statement.copy(expiresAtEpochSecond = NOW + 61),
        )
        for ((name, changed) in contextFailures) {
            check(!verifies(publicKey, frame(changed.signingBytes()), signature)) { "Framed $name change must refuse" }
        }

        val clock = Clock.fixed(Instant.ofEpochSecond(NOW), ZoneOffset.UTC)
        val framedAuthority = checkNotNull(PhoneAuthority.fromPinnedKey(request.ownerId, request.phoneId,
            statement.keyId, publicBytes))
        val framedProof = SignedRelaxation(statement, base64.encodeToString(signature))
        check(RuleEngine(defaults, framedAuthority, clock).evaluate(request, relaxation = framedProof) == Decision.BLOCKED)

        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(ECGenParameterSpec("secp256r1"))
        val differentKey = generator.generateKeyPair()
        check(!verifies(differentKey.public, expectedFrame, signature))
        val rawAuthority = checkNotNull(PhoneAuthority.fromPinnedKey(request.ownerId, request.phoneId,
            statement.keyId, differentKey.public.encoded))
        fun currentProof(claims: RelaxationStatement): SignedRelaxation {
            val signer = Signature.getInstance(SIGNATURE_ALGORITHM)
            signer.initSign(differentKey.private)
            signer.update(claims.signingBytes())
            return SignedRelaxation(claims, base64.encodeToString(signer.sign()))
        }
        val rawProof = currentProof(statement)
        val engine = RuleEngine(defaults, rawAuthority, clock)
        repeat(2) { check(engine.evaluate(request, relaxation = rawProof) == Decision.ALLOW) }
        check(engine.evaluate(request.copy(sessionId = "other-session-fixture"), relaxation = rawProof) == Decision.BLOCKED)
        check(engine.evaluate(request, siteRule = ScopedRule(request.ownerId, request.origin, request.action,
            RuleScope.SITE, null, Decision.BLOCKED), relaxation = rawProof) == Decision.BLOCKED)
        check(!rawAuthority.verifies(rawProof, request, defaults.revision, statement.from, statement.issuedAtEpochSecond - 1))
        check(!rawAuthority.verifies(rawProof, request, defaults.revision, statement.from, statement.expiresAtEpochSecond))
        val excessiveLifetime = currentProof(statement.copy(expiresAtEpochSecond = statement.issuedAtEpochSecond + 301))
        check(!rawAuthority.verifies(excessiveLifetime, request, defaults.revision, statement.from, NOW))
        println("A5/B11 fixture PASS: framed golden, ${frameFailures.size} encoding and ${contextFailures.size} context refusals, current verifier and replay bounds")
    }

    private fun frame(payload: ByteArray): ByteArray {
        require(payload.size <= MAX_PAYLOAD)
        return ByteBuffer.allocate(domain.size + 7 + payload.size)
            .put(domain).put(0).put(VERSION.toByte()).put(RULES_PURPOSE.toByte())
            .putInt(payload.size).put(payload).array()
    }

    private fun ByteArray.replacing(offset: Int, value: Int) = copyOf().apply { this[offset] = value.toByte() }

    private fun decodeCanonical(encoded: String): ByteArray =
        Base64.getDecoder().decode(encoded).also { check(base64.encodeToString(it) == encoded) }

    private fun verifies(key: PublicKey, bytes: ByteArray, signature: ByteArray): Boolean = try {
        Signature.getInstance(SIGNATURE_ALGORITHM).run {
            initVerify(key)
            update(bytes)
            verify(signature)
        }
    } catch (_: GeneralSecurityException) {
        false
    }
}
