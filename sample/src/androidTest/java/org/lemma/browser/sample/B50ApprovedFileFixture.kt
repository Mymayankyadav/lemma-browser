// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import org.lemma.browser.agent.DriveGuard
import org.lemma.browser.agent.DriveRuleInputs
import org.lemma.browser.agent.DriveRulePolicy
import org.lemma.browser.agent.GuardLease
import org.lemma.browser.agent.PageMapper
import org.lemma.browser.approvals.ApprovedFileAuthority
import org.lemma.browser.approvals.ApprovedFileClaim
import org.lemma.browser.approvals.ApprovedFileProposal
import org.lemma.browser.approvals.ApprovedFileStatus
import org.lemma.browser.approvals.DriveSetupPreset
import org.lemma.browser.approvals.DriveSetupRequest
import org.lemma.browser.approvals.GeckoDriveSeat
import org.lemma.browser.approvals.LemmaTokens
import org.lemma.browser.core.DriveRuntimeFixture
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Only the enrolled-device lookup and network permit are fixtures. The seat, mapper and HTTPS controls are real. */
internal object B50ApprovedFileFixture {
    class Authority : ApprovedFileAuthority {
        var request: ApprovedFileProposal? = null
        var claim: ApprovedFileClaim? = null
        /** Whether the Owner's live rules for this site allow an approved file. */
        var mayUpload = true
        override fun pending(requestRef: String) = request?.takeIf { it.requestRef == requestRef }
        override fun current(claimRef: String) = claim?.takeIf { it.claimRef == claimRef }
    }

    fun withSeat(
        activity: MainActivity, test: Instrumentation,
        guard: DriveGuard = DriveGuard {
            CompletableFuture.completedFuture(object : GuardLease {
                override fun finish() = CompletableFuture.completedFuture(true)
                override fun cancel() = Unit
            })
        },
        personalHandoff: ((String, GeckoSession, URI?) -> Unit)? = null,
        exercise: (GeckoDriveSeat, Authority) -> Unit,
    ) {
        val installed = CompletableFuture<WebExtension>()
        val runtime = test.onUi { DriveRuntimeFixture.runtime(activity) }
        test.onUi {
            PageMapper.install(runtime).accept({ installed.complete(checkNotNull(it)) },
                { installed.completeExceptionally(checkNotNull(it)) })
        }
        val extension = installed.get(90, TimeUnit.SECONDS)
        Bf4PasskeyTlsFixture().use { tls ->
            tls.verifyHandshake()
            val initial = tls.registerPage(URI("http://127.0.0.1:8765/b50-approved-file.html"))
            val origin = checkNotNull(Origin.parse(tls.origin.toString()))
            val defaults = checkNotNull(RuleDefaults::class.java.getResourceAsStream("/site-rules.defaults.yaml"))
                .bufferedReader().use { RuleDefaults.parse(it.readText() + "  ${origin.value}: general\n") }
            val request = RuleRequest("fixture-owner", "fixture-phone", "fixture-drive", defaults.revision, origin,
                ActionClass.READ, Preset.STANDARD)
            val authority = Authority()
            val policy = DriveRulePolicy(RuleEngine(defaults), inputs = { source, action ->
                DriveRuleInputs(request.copy(action = action), approvedInSetup = true).takeIf {
                    source == origin && (action == ActionClass.READ ||
                        authority.mayUpload && (action == ActionClass.UPLOAD || action == ActionClass.FIELD_EDIT))
                }
            }) { null }
            val ready = CompletableFuture<Unit>()
            val seat = test.onUi {
                GeckoDriveSeat(activity, runtime, extension, initial, LemmaTokens.warmPaper, policy, guard,
                    audit = {}, allowsUri = { it == initial }, receiveDownload = { false },
                    onTabSession = { _, session -> tls.attachCertificate(session, initial, "Application documents", ready) },
                    approvalAuthority = null, onStop = {}, paymentHandover = null, taskTabsEnabled = true,
                    personalHandoff = personalHandoff).also {
                    it.bindApprovedFiles(authority)
                    activity.setContentView(it.view)
                }
            }
            try {
                ready.get(30, TimeUnit.SECONDS)
                test.onUi {
                    seat.showSetup(DriveSetupRequest("Claude", initial.host, "Application documents",
                        listOf(DriveSetupPreset("fixture", "Fixture", emptyList())), "fixture")) { true }
                }
                b50Await(test, "the native Start control") {
                    seat.view.isAttachedToWindow && seat.view.hasWindowFocus() && b50Views(seat.view).any {
                        it.isShown && it.isEnabled && it.contentDescription == "Start Claude's drive session"
                    }
                }
                test.onUi {
                    check(b50Views(seat.view).single { it.contentDescription == "Start Claude's drive session" }.performClick())
                }
                b50Await(test, "the selected HTTPS task tab") { seat.taskTabState()?.origin == origin.value }
                exercise(seat, authority)
            } finally {
                test.onUi { seat.close() }
            }
        }
    }

    fun exercise(activity: MainActivity, test: Instrumentation) = withSeat(activity, test) { seat, device ->
        val tab = test.onUi { checkNotNull(seat.taskTabState()) }
        val data = "Application fixture".toByteArray()
        val hash = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
        val transcript = ApprovedFileProposal(
            "task", "fixture-drive", 1, "request-1", 1, "c".repeat(64), tab.current, tab.origin,
            "top", "transcript", "admissions", "document", 1, hash, "academic.txt", data.size.toLong(),
            "text/plain", System.currentTimeMillis() + 120_000,
        )
        fun classify(proposal: ApprovedFileProposal): ApprovedFileClaim {
            val policy = test.onUi {
                device.request = proposal
                device.claim = null
                seat.classifyFileProposal(proposal)
            }.get(35, TimeUnit.SECONDS)
            checkNotNull(policy) { "No native classification of the bound field" }
            check(policy.fieldKind == "file" && policy.formActionOrigin == tab.origin && policy.policyFacts.isEmpty())
            check(policy.requestRef == proposal.requestRef && policy.revision == proposal.revision && policy.digest == proposal.digest)
            return ApprovedFileClaim("claim-" + proposal.requestRef, proposal)
        }
        fun assign(claim: ApprovedFileClaim, actual: ApprovedFileClaim = claim): ApprovedFileStatus {
            val bytes = data.copyOf()
            val result = test.onUi {
                device.request = null
                device.claim = actual
                seat.assignApprovedFile(claim, bytes)
            }.get(35, TimeUnit.SECONDS)
            check(bytes.all { it == 0.toByte() })
            if (result.status == ApprovedFileStatus.CONFIRMED) {
                check(result.acknowledgement == "Transcript attached" && result.policy?.digest == claim.proposal.digest)
            } else check(result.acknowledgement == null)
            return result.status
        }
        fun events(expected: String) {
            val page = test.onUi { seat.read() }.get(20, TimeUnit.SECONDS).data
            check(page.getString("title") == expected && !page.toString().contains(transcript.name))
        }
        val claim = classify(transcript)
        check(assign(claim, claim.copy(proposal = transcript.copy(recipient = "another-office"))) == ApprovedFileStatus.FAILED)
        events("Application documents")
        // The site's rules are asked at the time of the effect.
        test.onUi { device.mayUpload = false }
        check(assign(claim) == ApprovedFileStatus.FAILED)
        events("Application documents")
        test.onUi { device.mayUpload = true }
        check(assign(claim) == ApprovedFileStatus.CONFIRMED)
        val confirmed = test.onUi { seat.reconcileApprovedFile(claim) }.get(35, TimeUnit.SECONDS)
        check(confirmed.status == ApprovedFileStatus.CONFIRMED && confirmed.acknowledgement == "Transcript attached")
        events("transcript input, transcript change")
        val essay = classify(transcript.copy(requestRef = "request-2", digest = "d".repeat(64), field = "essay"))
        check(assign(essay) == ApprovedFileStatus.UNCERTAIN)
        check(assign(essay) == ApprovedFileStatus.UNCERTAIN)
        check(test.onUi { seat.reconcileApprovedFile(essay) }.get(35, TimeUnit.SECONDS).status == ApprovedFileStatus.UNCERTAIN)
        events("transcript input, transcript change, essay input, essay change")
        test.onUi { seat.close() }
        val stopped = transcript.copy(requestRef = "request-3", digest = "e".repeat(64))
        check(assign(ApprovedFileClaim("stopped", stopped)) == ApprovedFileStatus.FAILED)
    }
}
