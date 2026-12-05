// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.rules

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.US_ASCII
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import java.util.HexFormat
import java.util.Properties

/** Synthetic cross-consumer vector and runtime refusals for the A5 rules signature contract. */
internal object A5B11InteropTest {
    private const val NOW = 1_700_000_000L
    private const val SIGNATURE_ALGORITHM = "SHA256withECDSA"
    private const val APPROVAL_KEY_ID = "approval-a5-fixture"
    private val base64 = Base64.getEncoder()
    private val approvalKey = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec("secp256r1"))
        generateKeyPair()
    }

    fun run() {
        val vector = Properties().apply {
            checkNotNull(A5B11InteropTest::class.java.getResourceAsStream("/a5-b11-rules-v1.properties")).use(::load)
        }
        val expectedStatement = decodeCanonical(vector.getProperty("statement_base64"))
        val publicBytes = decodeCanonical(vector.getProperty("public_spki_base64"))
        val signature = decodeCanonical(vector.getProperty("signature_der_base64"))
        val publicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(publicBytes)) as ECPublicKey
        val keyId = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(publicBytes))

        val legacy = checkNotNull(A5B11InteropTest::class.java.getResource("/site-rules-v1.fixture.yaml")).readText()
        val defaults = RuleDefaults.parse(legacy)
        val request = RuleRequest(
            "owner-a5-fixture", "phone-a5-fixture", "session-a5-fixture", "a".repeat(64),
            checkNotNull(Origin.parse("https://general.fixture.invalid")), ActionClass.READ, Preset.STANDARD,
        )
        val statement = RelaxationStatement(
            keyId, request, defaults.revision, Decision.SESSION_ONLY, Decision.ALLOW, NOW - 30, NOW + 60,
        )
        check(statement.signingBytes().contentEquals(expectedStatement)) { "The A5 and B11 canonical statements must agree" }
        check(verifies(publicKey, expectedStatement, signature)) { "The shared golden signature must verify" }

        val authority = checkNotNull(PhoneAuthority.fromPinnedKey(request.ownerId, request.phoneId, statement.keyId, publicBytes)
            ?.withPinnedPasskey(APPROVAL_KEY_ID, approvalKey.public.encoded))
        val legacyProof = SignedRelaxation(statement, base64.encodeToString(signature))
        val proof = withApproval(legacyProof)
        val engine = RuleEngine(defaults, authority, at(NOW))
        check(engine.evaluate(request) == Decision.SESSION_ONLY)
        check(engine.evaluate(request, relaxation = legacyProof) == Decision.BLOCKED)
        check(RuleEngine(RuleDefaults.bundled(), authority, at(NOW)).evaluate(request, relaxation = proof) == Decision.BLOCKED)
        for (action in listOf(ActionClass.DELETE, ActionClass.ACCOUNT_CHANGE, ActionClass.SECRET_FILL_CODE,
            ActionClass.SECRET_FILL_PASSWORD)
        ) {
            val result = RuleEngine(defaults, passkeyEnabled = true).evaluateStep(request.copy(action = action), "Step".toByteArray())
            check(result.decision == Decision.BLOCKED)
        }
        repeat(2) {
            check(engine.evaluate(request, relaxation = proof) == Decision.ALLOW) {
                "Golden proof must elevate the runtime decision"
            }
        }
        val siteBlock = ScopedRule(request.ownerId, request.origin, request.action, RuleScope.SITE, null, Decision.BLOCKED)
        check(engine.evaluate(request, siteRule = siteBlock, relaxation = proof) == Decision.BLOCKED)

        for ((time, expected) in listOf(
            statement.issuedAtEpochSecond - 1 to Decision.BLOCKED,
            statement.issuedAtEpochSecond to Decision.ALLOW,
            statement.issuedAtEpochSecond + 59 to Decision.ALLOW,
            statement.issuedAtEpochSecond + 60 to Decision.BLOCKED,
            statement.expiresAtEpochSecond to Decision.BLOCKED,
        )) {
            check(RuleEngine(defaults, authority, at(time)).evaluate(request, relaxation = proof) == expected)
        }

        val syntheticKey = KeyPairGenerator.getInstance("EC").run {
            initialize(ECGenParameterSpec("secp256r1"))
            generateKeyPair()
        }
        val syntheticAuthority = checkNotNull(
            PhoneAuthority.fromPinnedKey(request.ownerId, request.phoneId, statement.keyId, syntheticKey.public.encoded)
                ?.withPinnedPasskey(APPROVAL_KEY_ID, approvalKey.public.encoded),
        )
        val syntheticEngine = RuleEngine(defaults, syntheticAuthority, at(NOW))
        check(syntheticEngine.evaluate(request, relaxation = proof) == Decision.BLOCKED) {
            "A different pinned key must refuse"
        }
        val syntheticProof = sign(statement, syntheticKey.private, expectedStatement)
        check(syntheticEngine.evaluate(request, relaxation = syntheticProof) == Decision.ALLOW)
        statementEncodingRefusals(syntheticEngine, statement, syntheticKey.private, expectedStatement)
        val overlong = statement.copy(expiresAtEpochSecond = statement.issuedAtEpochSecond + 301)
        check(syntheticEngine.evaluate(request, relaxation = sign(overlong, syntheticKey.private)) == Decision.BLOCKED)

        contextRefusals(engine, proof, publicKey, signature)
        signatureRefusals(engine, proof, publicKey, signature)
        publicKeyRefusals(statement, publicBytes)
        println("A5/B11 PASS: golden runtime decision, canonical statement, context, signature, key and lifetime checks")
    }

    private fun statementEncodingRefusals(
        engine: RuleEngine,
        statement: RelaxationStatement,
        key: PrivateKey,
        payload: ByteArray,
    ) {
        val formerRulesFrame = a5Frame(payload, purpose = 2)
        val text = payload.toString(US_ASCII)
        val failures = mapOf(
            "wrong statement domain" to payload.replacing(0, 'x'.code),
            "wrong statement version" to payload.replacing(text.indexOf('\n') - 1, '2'.code),
            "former A5 rules frame" to formerRulesFrame,
            "A5 device-result frame" to a5Frame(payload, purpose = 1),
            "double framing" to a5Frame(formerRulesFrame, purpose = 2),
            "trailing byte" to (payload + byteArrayOf(0)),
            "missing final LF" to payload.copyOf(payload.size - 1),
            "CRLF statement" to text.replace("\n", "\r\n").toByteArray(US_ASCII),
            "noncanonical decimal issue time" to text.replace(
                "\n${statement.issuedAtEpochSecond}\n", "\n0${statement.issuedAtEpochSecond}\n",
            ).toByteArray(US_ASCII),
        )
        for ((name, changedBytes) in failures) {
            val proof = sign(statement, key, changedBytes)
            check(engine.evaluate(statement.request, relaxation = proof) == Decision.BLOCKED) { "Signed $name must refuse" }
        }
    }

    private fun a5Frame(payload: ByteArray, purpose: Byte): ByteArray {
        val domain = "lemma.a5.local".toByteArray(US_ASCII)
        return ByteBuffer.allocate(domain.size + 7 + payload.size)
            .put(domain).put(0).put(1).put(purpose).putInt(payload.size).put(payload).array()
    }

    private fun contextRefusals(engine: RuleEngine, proof: SignedRelaxation, publicKey: PublicKey, signature: ByteArray) {
        val statement = proof.statement
        val request = statement.request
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
            check(!verifies(publicKey, changed.signingBytes(), signature)) { "Golden signature must bind $name" }
            check(engine.evaluate(changed.request, relaxation = proof.copy(statement = changed)) == Decision.BLOCKED) {
                "Tampered $name must refuse"
            }
            if (changed.request != request) {
                check(engine.evaluate(changed.request, relaxation = proof) == Decision.BLOCKED) {
                    "Replay with different $name must refuse"
                }
            }
        }
        for (invalid in listOf(
            statement.copy(keyId = "key\ninjected"),
            statement.copy(request = request.copy(ownerId = "tést")),
            statement.copy(request = request.copy(sessionId = "x".repeat(65))),
            statement.copy(defaultsRevision = "A".repeat(64)),
        )) {
            check(runCatching { invalid.signingBytes() }.exceptionOrNull() is IllegalArgumentException)
            check(engine.evaluate(invalid.request, relaxation = proof.copy(statement = invalid)) == Decision.BLOCKED)
        }
    }

    private fun signatureRefusals(engine: RuleEngine, proof: SignedRelaxation, key: ECPublicKey, signature: ByteArray) {
        val rEnd = 4 + signature[3].toInt()
        val r = signature.copyOfRange(4, rEnd)
        val s = signature.copyOfRange(rEnd + 2, signature.size)
        val order = key.params.order
        val derFailures = mapOf(
            "truncated DER" to signature.copyOf(signature.size - 1),
            "trailing data" to (signature.replacing(1, signature.size - 1) + byteArrayOf(0)),
            "long-form sequence length" to (byteArrayOf(0x30, 0x81.toByte(), signature[1]) + signature.copyOfRange(2, signature.size)),
            "wrong INTEGER tag" to signature.replacing(rEnd, 0x04),
            "redundant leading zero" to derSignature(byteArrayOf(0) + r, s),
            "negative scalar" to derSignature(r.replacing(0, r[0].toInt() or 0x80), s),
            "zero scalar" to derSignature(byteArrayOf(0), s),
            "scalar equal to curve order" to derSignature(r, order.toByteArray()),
            "scalar above curve order" to derSignature((order + BigInteger.ONE).toByteArray(), s),
            "P1363 encoding" to (r.copyOfRange(r.size - 32, r.size) + s.copyOfRange(s.size - 32, s.size)),
            "tampered signature" to signature.replacing(signature.lastIndex, signature.last().toInt() xor 1),
        ).mapValues { base64.encodeToString(it.value) }
        val encoded = proof.signatureBase64
        val paddingIndex = encoded.indexOf('=')
        check(paddingIndex > 0)
        val lastDataIndex = paddingIndex - 1
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val alternatePadBits = encoded.replaceRange(lastDataIndex, lastDataIndex + 1,
            alphabet[alphabet.indexOf(encoded[lastDataIndex]) + 1].toString())
        check(Base64.getDecoder().decode(alternatePadBits).contentEquals(signature))
        val urlSafe = Base64.getUrlEncoder().encodeToString(signature)
        check(urlSafe != encoded)
        val base64Failures = mapOf(
            "missing Base64 padding" to encoded.trimEnd('='),
            "alternate Base64 pad bits" to alternatePadBits,
            "Base64 whitespace" to (encoded + "\n"),
            "URL-safe alphabet" to urlSafe,
        )
        for ((name, invalid) in derFailures + base64Failures) {
            check(engine.evaluate(proof.statement.request, relaxation = proof.copy(signatureBase64 = invalid)) == Decision.BLOCKED) {
                "$name must refuse"
            }
        }
        // A5 accepts both mathematically valid s values when each is encoded in canonical DER.
        val otherS = (order - BigInteger(1, s)).toByteArray()
        val otherProof = proof.copy(signatureBase64 = base64.encodeToString(derSignature(r, otherS)))
        check(engine.evaluate(proof.statement.request, relaxation = otherProof) == Decision.ALLOW)
    }

    private fun publicKeyRefusals(statement: RelaxationStatement, spki: ByteArray) {
        val request = statement.request
        val malformedKeys = mapOf(
            "truncated SPKI" to spki.copyOf(spki.size - 1),
            "trailing SPKI data" to (spki + byteArrayOf(0)),
            "long-form SPKI length" to (byteArrayOf(0x30, 0x81.toByte(), spki[1]) + spki.copyOfRange(2, spki.size)),
            "wrong named curve" to spki.replacing(22, 0x08),
            "nonzero BIT STRING padding" to spki.replacing(25, 1),
            "off-curve point" to spki.copyOf().apply { fill(0, fromIndex = 27) },
            "out-of-range point coordinate" to spki.copyOf().apply { fill(-1, fromIndex = 27, toIndex = 59) },
        )
        for ((name, invalid) in malformedKeys) {
            check(PhoneAuthority.fromPinnedKey(request.ownerId, request.phoneId, statement.keyId, invalid) == null) {
                "$name must refuse"
            }
        }
    }

    private fun derSignature(r: ByteArray, s: ByteArray): ByteArray =
        byteArrayOf(0x30, (r.size + s.size + 4).toByte(), 0x02, r.size.toByte()) + r +
            byteArrayOf(0x02, s.size.toByte()) + s

    private fun ByteArray.replacing(offset: Int, value: Int) = copyOf().apply { this[offset] = value.toByte() }

    private fun decodeCanonical(encoded: String): ByteArray =
        Base64.getDecoder().decode(encoded).also { check(base64.encodeToString(it) == encoded) }

    private fun verifies(key: PublicKey, bytes: ByteArray, signature: ByteArray): Boolean =
        Signature.getInstance(SIGNATURE_ALGORITHM).run {
            initVerify(key)
            update(bytes)
            verify(signature)
        }

    private fun sign(
        statement: RelaxationStatement,
        key: PrivateKey,
        bytes: ByteArray = statement.signingBytes(),
    ): SignedRelaxation {
        return withApproval(SignedRelaxation(statement, signBytes(key, bytes)))
    }

    private fun withApproval(proof: SignedRelaxation): SignedRelaxation = proof.copy(
        passkeySignatureBase64 = signBytes(approvalKey.private, proof.statement.approvalSigningBytes(APPROVAL_KEY_ID)),
    )

    private fun signBytes(key: PrivateKey, bytes: ByteArray): String {
        val signature = Signature.getInstance(SIGNATURE_ALGORITHM).run {
            initSign(key)
            update(bytes)
            sign()
        }
        return base64.encodeToString(signature)
    }

    private fun at(epochSecond: Long): Clock = Clock.fixed(Instant.ofEpochSecond(epochSecond), ZoneOffset.UTC)
}
