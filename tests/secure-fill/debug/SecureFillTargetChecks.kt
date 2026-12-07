// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.securefill

import org.lemma.browser.agent.DriveRuleInputs
import org.lemma.browser.agent.DriveRulePolicy
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.PreviewField
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.StepTarget
import org.lemma.browser.agent.TargetRect
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import java.net.URI

/** Compiles beside core internals; sample tests only invoke these debug-only checks. */
object SecureFillTargetChecks {
    private val page = URI("https://general.fixture.invalid/login")
    private val ref = ElementRef("123-456-789:1", "e2")
    private val frame = "{}".toByteArray()
    private val host = SecureFill(
        { _, _ -> error("Classification must precede the code source") },
        { _, _, _ -> error("Classification must precede the password manager") },
        { _, _ -> error("Classification must precede the sheet") },
        { _, _ -> error("Classification must precede the signer") },
        { _, _, _, _ -> false },
    )

    private fun policy(classify: (StepTarget) -> ActionClass?): DriveRulePolicy {
        val defaults = RuleDefaults.bundled()
        return DriveRulePolicy(RuleEngine(defaults, passkeyEnabled = true), { at, action ->
            DriveRuleInputs(RuleRequest("owner", "phone", "session", defaults.revision, at, action, Preset.STANDARD))
        }, classifyTarget = classify).withSecureFill(host)
    }

    private fun target() = StepTarget(
        ref, "textbox", "Verify sign in", "text", true, null, null, emptyList(), true,
        TargetRect(0f, 0f, 20f, 20f),
    )

    private fun context(target: StepTarget, kind: FillKind = FillKind.CODE) =
        StepContext(DriveStep.SecureFill(ref, kind), "t1", page, target = target)

    fun classificationUsesScreenedFieldAndFormEvidence() {
        val seen = mutableListOf<StepTarget>()
        val policy = policy { target ->
            seen += target
            when {
                target.type == "password" && target.name == "Approve purchase" &&
                    target.formMethod == "post" && target.destination?.path == "/checkout/confirm" &&
                    target.fields.any { it.name == "amount" && it.value == "42.00" && !it.masked } -> ActionClass.PAYMENT
                target.type == "text" && target.name == "Verify document upload" &&
                    target.formMethod == "post" && target.destination?.path == "/upload/confirm" &&
                    target.fields.any { it.name == "purpose" && it.value == "upload" && !it.masked } -> ActionClass.UPLOAD
                else -> ActionClass.SENSITIVE_INPUT
            }
        }
        val payment = target().copy(
            name = "Approve purchase", type = "password", destination = page.resolve("/checkout/confirm"), formMethod = "post",
            fields = listOf(PreviewField("authorization", "••••", true), PreviewField("amount", "42.00", false)),
        )
        val upload = target().copy(
            name = "Verify document upload", destination = page.resolve("/upload/confirm"), formMethod = "post",
            fields = listOf(PreviewField("code", "••••", true), PreviewField("purpose", "upload", false)),
        )
        check(policy.secureRule(context(payment, FillKind.PASSWORD), frame) == null)
        check(policy.secureRule(context(upload), frame) == null)
        val ordinary = target()
        check(policy.secureRule(context(ordinary), frame) != null)
        check(seen == listOf(payment, upload, ordinary))
        check(seen[0].fields.first().masked && seen[0].fields.first().value == "••••")
    }

    fun missingOrIncompleteClassificationEvidenceRefusesFill() {
        var classified = 0
        val policy = policy { classified++; ActionClass.SENSITIVE_INPUT }
        val ordinary = target()
        val invalid = listOf(
            ordinary.copy(type = ""), ordinary.copy(role = ""), ordinary.copy(previewComplete = false),
            ordinary.copy(formMethod = "post"),
            ordinary.copy(formMethod = "dialog", destination = page.resolve("/confirm")),
            ordinary.copy(formMethod = "post", destination = URI("https://foreign.fixture.invalid/confirm")),
        )
        for (target in invalid) check(policy.secureRule(context(target), frame) == null)
        check(classified == 0)
        check(policy.secureRule(context(ordinary.copy(formMethod = "post", destination = page.resolve("/confirm"))), frame) != null)
        check(classified == 1)
    }
}
