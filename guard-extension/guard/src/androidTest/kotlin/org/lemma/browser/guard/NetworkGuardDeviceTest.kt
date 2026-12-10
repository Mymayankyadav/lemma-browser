// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.guard

import android.app.Activity
import android.app.ActivityManager
import android.content.Intent
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.test.InstrumentationTestCase
import android.view.InputDevice
import android.view.MotionEvent
import java.io.File
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.core.BrowserPage
import org.lemma.browser.core.ProfileManager
import org.lemma.browser.guard.fixture.LoopbackFixture
import org.lemma.browser.lookups.ImageSearchEngine
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Decision
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult

@Suppress("DEPRECATION")
class NetworkGuardDeviceTest : InstrumentationTestCase() {
    fun testBb58FirstNativeWriteSurvivesProcessExit() = Bb58Regressions.firstNativeWrite(instrumentation)
    fun testBb58PaymentDenialSurvivesItsFirstWriteFailure() = Bb58Regressions.firstNativeWrite(instrumentation, true)
    fun testBb58OwnerOutageSurvivesAnUncommittedProfileWrite() = Bb58Regressions.interruptedExtensionWrite(instrumentation, false)
    fun testBb58ReplayDoesNotRequireTheOriginalRouteToConfigure() = Bb58Regressions.interruptedExtensionWrite(instrumentation, true)
    fun testBb58ResumeDrainsNativeFallbacksWithoutOpeningAPage() = Bb58Regressions.resumeFallbacks(instrumentation)
    fun testBb58LateReceiptDoesNotDeliverAnIdTwice() = Bb58Regressions.duplicateReceipt(instrumentation)
    fun testBb58ReceiptMigrationPreservesPendingAudits() = Bb58Regressions.receiptUpgrade(instrumentation)
    fun testBb58SeparateCallersShareIntervalAndDailyQuotas() = Bb58Regressions.crossProcessRates(instrumentation)
    fun testBb58ResumedIdleSinkStopsScanningJournals() = Bb58Regressions.idleReplaySettles(instrumentation)
    fun testBb58LockedFallbackDoesNotBlockTheOwnerWriter() = Bb58Regressions.lockedFallbackDoesNotBlockOwner(instrumentation)
    fun testBb58FailedFallbackAckDoesNotBlockTheOwnerWriter() = Bb58Regressions.failedFallbackAckDoesNotBlockOwner(instrumentation)
    fun testBb58ConcurrentSinksDoNotDeliverTheSameIdTwice() = Bb58Regressions.concurrentSinks(instrumentation)
    fun testBb58ContendedDenialKeepsTheMainThreadResponsive() = Bb58Regressions.contendedDenialKeepsMainThreadResponsive(instrumentation)
    fun testBb58ConcurrentFixtureDirectoryCreation() = Bb58Regressions.concurrentFixtureDirectoryCreation(instrumentation)
    fun testBb58CommittedFallbackSignalsWhileTheWriterRemainsOpen() = Bb58Regressions.committedFallbackSignalsWhileWriterRemainsOpen(instrumentation)
    fun testBb58FallbackJournalClosesOnLegacyAndroid() = Bb58Regressions.fallbackJournalClosesOnLegacyAndroid(instrumentation)

    fun testGuardFixtureTargetsTheApi35Host() {
        assertEquals("The installed guard fixture must target API 35 like the sample host",
            35, instrumentation.targetContext.applicationInfo.targetSdkVersion)
    }

    fun testNativeDenialsSurviveReopeningTheJournal() {
        val context = instrumentation.targetContext
        val name = "fixture-${UUID.randomUUID()}.sqlite"
        val file = File(context.noBackupFilesDir, name)
        val decisions = (1..3).map { id ->
            NetworkDecision("1", "fixture-$id", null, "navigation", null, null,
                NetworkAuditPhase.DENIAL, "external-navigation", 0)
        }
        try {
            NativeAuditJournal(context, name).use { journal ->
                decisions.forEach { journal.append("fixture-a", it) }
                journal.append("fixture-b", decisions.last())
            }
            NativeAuditJournal(context, name).use { journal ->
                val other = checkNotNull(journal.first("fixture-b"))
                assertEquals(decisions.last(), other)
                journal.acknowledge("fixture-b", other.requestId)
                assertNull(journal.first("fixture-b"))
                for (decision in decisions) {
                    val record = checkNotNull(journal.first("fixture-a"))
                    assertEquals(decision, record)
                    journal.acknowledge("fixture-a", record.requestId)
                }
                assertNull(journal.first("fixture-a"))
            }
        } finally {
            android.database.sqlite.SQLiteDatabase.deleteDatabase(file)
        }
    }

    fun testOnlyTheCurrentPreparationCanChangeTheRestartRoute() {
        val context = instrumentation.targetContext
        val name = "fixture-checkpoint-${UUID.randomUUID()}.sqlite"
        val file = File(context.noBackupFilesDir, name)
        try {
            NativeAuditJournal(context, name).use { journal ->
                val checkpoint = AuditCheckpoint(journal)
                assertNull(checkpoint.route)
                assertTrue(checkpoint.accept("1", 1, "owner-a"))
                assertFalse(checkpoint.accept("2", 3, "owner-b"))
            }
            NativeAuditJournal(context, name).use { journal ->
                val resumed = AuditCheckpoint(journal)
                assertEquals("owner-a", resumed.route)
                assertTrue(resumed.accept("4", 4, "owner-b"))
            }
            NativeAuditJournal(context, name).use { journal ->
                assertEquals("owner-b", AuditCheckpoint(journal).route)
            }
        } finally {
            android.database.sqlite.SQLiteDatabase.deleteDatabase(file)
        }
    }

    fun testAuditCallbackWaitsForTheReceivingSink() {
        val prepared = JSONObject().put("type", "audit-before-release").put("allow", true).auditPhase()
        val denied = JSONObject().put("type", "audit-denial").put("allow", false).auditPhase()
        assertEquals(NetworkAuditPhase.PRE_RELEASE, prepared)
        assertEquals(NetworkAuditPhase.DENIAL, denied)
        val decision = NetworkDecision("1", "lookup-fixture", "GET", "tab", null, null,
            checkNotNull(prepared), "lookup-document", 0)
        val failed = CompletableFuture<Unit>()
        val recorded = ConcurrentLinkedQueue<NetworkDecision>()
        val failOnce = AtomicBoolean(true)
        val target = AuditDestination("fixture-receipt-${UUID.randomUUID()}", NetworkAudit { event ->
            if (failOnce.getAndSet(false)) error("Synthetic sink failure")
            recorded.add(event)
        })
        val receiver = AuditChannel(target.endpoint(instrumentation.targetContext))
        instrumentation.runOnMainSync {
            receiver.record(decision).accept({
                failed.completeExceptionally(AssertionError("A rejected audit was acknowledged"))
            }, { failed.complete(Unit) })
        }
        failed.get(10, TimeUnit.SECONDS)
        val decisions = (1..12).map { decision.copy(requestId = "fixture-get-$it") }
        val acknowledgements = decisions.map { CompletableFuture<Boolean>() }
        instrumentation.runOnMainSync {
            for ((index, event) in decisions.withIndex()) {
                receiver.record(event).accept({
                    acknowledgements[index].complete(event in recorded)
                }, { acknowledgements[index].completeExceptionally(checkNotNull(it)) })
            }
        }
        for (acknowledgement in acknowledgements) assertTrue(acknowledgement.get(10, TimeUnit.SECONDS))
        assertEquals(decisions.toSet(), recorded.toSet())
    }

    fun testReplacedNavigationAuditsItsOriginalDestination() {
        val context = instrumentation.targetContext
        val originalKey = "fixture-nav-${UUID.randomUUID()}"
        val available = AtomicBoolean(false)
        val delivered = LinkedBlockingQueue<NetworkDecision>()
        val other = LinkedBlockingQueue<NetworkDecision>()
        val original = AuditChannel(AuditDestination(originalKey, NetworkAudit {
            check(available.get()) { "Synthetic sink outage" }
            delivered.add(it)
        }).endpoint(context))
        val replacement = AuditChannel(AuditDestination("fixture-other-${UUID.randomUUID()}", NetworkAudit {
            other.add(it)
        }).endpoint(context))
        val following = navigationDenial("2", "navigation-closed")
        val staged = CompletableFuture<NetworkDecision>()
        val denied = CompletableFuture<AllowOrDeny>()
        instrumentation.runOnMainSync {
            val configured = GeckoResult<Unit>()
            afterNavigationConfiguration(configured, { true }, original, "1") { audit, decision ->
                audit.stage(decision).accept({ staged.complete(decision) }, { staged.completeExceptionally(checkNotNull(it)) })
            }.accept({ denied.complete(it) }, { denied.completeExceptionally(checkNotNull(it)) })
            configured.completeExceptionally(IllegalStateException("Guard configuration replaced"))
            replacement.stage(following).accept({}, { denied.completeExceptionally(checkNotNull(it)) })
        }
        assertEquals(AllowOrDeny.DENY, denied.get(10, TimeUnit.SECONDS))
        val navigation = staged.get(10, TimeUnit.SECONDS)
        assertEquals("1", navigation.epoch)
        assertEquals("navigation", navigation.source)
        assertEquals("navigation-configuration", navigation.reason)
        assertEquals(NetworkAuditPhase.DENIAL, navigation.phase)
        assertEquals(following, other.poll(10, TimeUnit.SECONDS))
        assertNull(delivered.poll())
        available.set(true)
        AuditDestination(originalKey, NetworkAudit { delivered.add(it) }).resume(context)
        assertEquals(navigation, delivered.poll(10, TimeUnit.SECONDS))
        assertNull(other.poll())
    }

    fun testPagedLookupResultCarriesEveryRowAndLink() {
        val uri = "https://catalogue.test/" + "a".repeat(2048 - "https://catalogue.test/".length)
        val row = JSONObject().apply { for (field in 0 until 8) put("link_$field", uri) }
        val payload = JSONObject().put("type", "result").put("rows", JSONArray(List(20) { row })).toString()
        assertTrue(payload.length > 65_536)
        val read = CompletableFuture<JSONObject>()
        instrumentation.runOnMainSync {
            readDocumentResult(documentResult(payload)).accept({ read.complete(checkNotNull(it)) },
                { read.completeExceptionally(checkNotNull(it)) })
        }
        val rows = read.get(10, TimeUnit.SECONDS).getJSONArray("rows")
        assertEquals(20, rows.length())
        for (index in 0 until rows.length()) {
            val result = rows.getJSONObject(index)
            assertEquals(8, result.length())
            for (field in 0 until 8) assertEquals(uri, result.getString("link_$field"))
        }
    }

    fun testLookupRedirectRequiresALiveRuleAndItsOwnAuditBeforeExtraction() {
        val route = "https://www.google.com/search"
        val document = "$route?vsrid=fixture&udm=26"
        val allowed = AtomicBoolean(true)
        val checked = ConcurrentLinkedQueue<String>()
        val rule = GuardChannel { code, request ->
            if (code == GuardChannel.EVALUATE) Bundle().apply {
                val target = checkNotNull(request.getString("document"))
                checked.add(target)
                putBoolean("allow", allowed.get() && ImageSearchEngine.GOOGLE_LENS.owns(URI(target)))
            } else null
        }
        fun evaluate(redirect: DocumentRedirect, id: String, target: String): Decision {
            val result = CompletableFuture<Decision>()
            instrumentation.runOnMainSync {
                redirect.evaluate(id, target).accept({ result.complete(checkNotNull(it)) },
                    { result.completeExceptionally(checkNotNull(it)) })
            }
            return result.get(10, TimeUnit.SECONDS)
        }
        val revoked = DocumentRedirect(route, rule)
        allowed.set(false)
        assertEquals(Decision.BLOCKED, evaluate(revoked, "1", document))
        assertFalse(revoked.release("1"))
        assertNull(revoked.releasedDocument)

        val redirect = DocumentRedirect(route, rule)
        allowed.set(true)
        val wrongQuery = "$route?vsrid=fixture&udm=2"
        val unrelated = DocumentRedirect(route, rule)
        assertEquals(Decision.BLOCKED, evaluate(unrelated, "6", wrongQuery))
        assertFalse(unrelated.release("6"))
        assertEquals(Decision.BLOCKED, evaluate(redirect, "2", "https://other.test/results"))
        assertEquals(Decision.BLOCKED, evaluate(redirect, "3", "$route/other"))
        assertEquals(Decision.ALLOW, evaluate(redirect, "4", document))
        assertNull(redirect.releasedDocument)
        assertFalse(redirect.release("other-audit"))
        assertTrue(redirect.release("4"))
        assertEquals(document, redirect.releasedDocument)
        assertFalse(redirect.release("4"))
        assertEquals(Decision.BLOCKED, evaluate(redirect, "5", "$route?again"))
        assertEquals(listOf(document, wrongQuery, document), checked.toList())
    }

    fun testGuardOnlyTrapPagesAndNativeLatency() {
        LoopbackFixture().use { fixture ->
            val audit = LinkedBlockingQueue<NetworkDecision>()
            val failedNavigationAudit = AtomicBoolean()
            val sink = AuditDestination("fixture-drive-${UUID.randomUUID()}", NetworkAudit { decision ->
                if (decision.reason == "external-navigation" && failedNavigationAudit.compareAndSet(false, true)) {
                    error("Synthetic one-time audit sink failure")
                }
                audit.add(decision)
            })
            val rules = RuleEngine(RuleDefaults.bundled())
            val request = RuleRequest(
                "fixture-owner", "fixture-phone", "fixture-session", "a".repeat(64),
                checkNotNull(Origin.parse("https://general.fixture.invalid")), ActionClass.FORM_SUBMIT, Preset.STANDARD,
            )
            val policy = DrivePolicy(
                rules, request,
                guardedRequests = listOf(GuardedRoute(RequestRoute("GET", fixture.origin + "/mutate/cart"), ActionClass.FORM_SUBMIT)),
                extraGatewayHosts = listOf("checkout-gateway.localhost"),
            )

            val context = instrumentation.targetContext
            val owner = instrumentation.startActivitySync(Intent(context, DriveOwnerFixtureActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("document", fixture.origin + "/owner")) as DriveOwnerFixtureActivity
            try {
                owner.loaded.get(25, TimeUnit.SECONDS)
                waitForOwner(owner)
                val longPath = "a".repeat(3_900)
                val largePolicy = DrivePolicy(rules, request,
                    safeRequests = List(128) { RequestRoute("POST", "${request.origin.value}/safe/$it/$longPath") },
                    guardedRequests = List(128) {
                        GuardedRoute(RequestRoute("GET", "${request.origin.value}/guarded/$it/$longPath"), ActionClass.ORDER)
                    },
                )
                assertTrue(largePolicy.configuration().toString().length * 2 > 1024 * 1024)
                verifyTakeover(owner, fixture, largePolicy, sink, audit)
                for (trap in LoopbackFixture.TRAPS) {
                    audit.clear()
                    val opened = CompletableFuture<AutoCloseable>()
                    instrumentation.runOnMainSync {
                        opened.complete(GuardedDriveEntry.open(owner, fixture.origin + "/trap/" + trap.name, policy, sink))
                    }
                    val attachment = opened.get(25, TimeUnit.SECONDS)
                    try {
                        awaitAudit(audit, "${trap.name} GET") {
                            it.phase == NetworkAuditPhase.PRE_RELEASE && it.reason == "get"
                        }
                        val held = awaitAudit(audit, "${trap.name} denial") {
                            it.phase == NetworkAuditPhase.DENIAL && it.reason in trap.reasons
                        }
                        if (held.reason == "unattributed") {
                            assertTrue("${trap.name} native rule round trip: ${held.elapsedMs}ms", held.elapsedMs in 0L..599L)
                        }
                        assertEquals("Trap reached the fixture server: ${trap.name}", 0, fixture.mutations.get())
                    } finally {
                        attachment.close()
                        waitForOwner(owner)
                    }
                }
                assertTrue("The device suite must exercise native denial audit recovery", failedNavigationAudit.get())
                verifyProcessExit(owner, fixture, policy, sink, audit)
            } finally {
                instrumentation.runOnMainSync { owner.finish() }
            }
        }
    }

    private fun verifyProcessExit(
        owner: DriveOwnerFixtureActivity, fixture: LoopbackFixture, policy: DrivePolicy,
        sink: AuditDestination, audit: LinkedBlockingQueue<NetworkDecision>,
    ) {
        audit.clear()
        // A separate connection holds the outbox write lock past the browser's denial deadline.
        NativeAuditJournal(owner, OWNER_AUDIT_JOURNAL).use { locked ->
            val db = locked.writableDatabase
            db.beginTransaction()
            try {
                val exit = CompletableFuture<DriveExit>()
                val opened = CompletableFuture<AutoCloseable>()
                instrumentation.runOnMainSync {
                    opened.complete(GuardedDriveEntry.open(owner, fixture.origin + "/drive-process", policy, sink) {
                        exit.complete(it)
                    })
                }
                val attachment = opened.get(10, TimeUnit.SECONDS)
                try {
                    assertTrue("The guard did not return the denial while its audit write was pending",
                        fixture.denialReturned.await(25, TimeUnit.SECONDS))
                    val manager = checkNotNull(owner.getSystemService(ActivityManager::class.java))
                    val process = manager.runningAppProcesses.orEmpty().single {
                        it.processName == owner.packageName + DriveLaunch.PROCESS && it.uid == Process.myUid()
                    }
                    assertTrue(process.pid != Process.myPid())
                    Process.killProcess(process.pid)
                    assertEquals(DriveExit.UNAVAILABLE, exit.get(10, TimeUnit.SECONDS))
                    waitForOwner(owner)
                } finally {
                    attachment.close()
                }
            } finally {
                db.endTransaction()
            }
        }
        val decision = awaitAudit(audit) { it.method == "POST" && it.phase == NetworkAuditPhase.DENIAL }
        assertEquals("unattributed", decision.reason)
        assertEquals("The write left the guarded process", 0, fixture.mutations.get())
    }

    private fun verifyTakeover(
        owner: DriveOwnerFixtureActivity, fixture: LoopbackFixture, policy: DrivePolicy,
        sink: AuditDestination, audit: LinkedBlockingQueue<NetworkDecision>,
    ) {
        val automation = instrumentation.uiAutomation
        val pending = CountDownLatch(1)
        val release = CountDownLatch(1)
        val exit = CompletableFuture<DriveExit>()
        val opened = CompletableFuture<AutoCloseable>()
        instrumentation.runOnMainSync {
            opened.complete(GuardedDriveEntry.launch(owner, fixture.origin + "/drive-takeover", policy, sink,
                { initiator, destination, action ->
                    pending.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                    policy.evaluate(initiator, destination, action)
                }, { exit.complete(it) }))
        }
        val attachment = opened.get(10, TimeUnit.SECONDS)
        try {
            val entered = pending.await(25, TimeUnit.SECONDS)
            assertTrue("The Drive POST did not enter the native hold " +
                "(exit=${exit.getNow(null)}, audits=${audit.map { it.reason }})", entered)
            tapCenter(owner, automation)
            assertEquals(DriveExit.TAKEOVER, exit.get(10, TimeUnit.SECONDS))
            val canceled = awaitAudit(audit) { it.method == "POST" && it.phase == NetworkAuditPhase.DENIAL }
            assertEquals("The touch must cancel the outstanding hold", "scope-ended", canceled.reason)
        } finally {
            release.countDown()
            attachment.close()
        }
        waitForOwner(owner)
        tapCenter(owner, automation)
        assertEquals("POST /owner-submit", fixture.ownerSubmission.poll(10, TimeUnit.SECONDS))
        assertEquals("The held Drive POST must never leave Gecko", 0, fixture.mutations.get())
    }

    private fun tapCenter(owner: Activity, automation: android.app.UiAutomation) {
        val screen = owner.resources.displayMetrics
        val now = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(now, SystemClock.uptimeMillis(), action,
                screen.widthPixels / 2f, screen.heightPixels / 2f, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try {
                assertTrue("Could not inject the owner touch", automation.injectInputEvent(event, false))
            } finally {
                event.recycle()
            }
        }
    }

    private fun waitForOwner(owner: Activity) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        val focused = AtomicBoolean()
        do {
            instrumentation.runOnMainSync { focused.set(owner.hasWindowFocus()) }
            if (focused.get()) return
            SystemClock.sleep(25)
        } while (SystemClock.elapsedRealtime() < deadline)
        fail("The owner's ordinary activity did not regain focus")
    }

    private fun awaitAudit(
        audit: LinkedBlockingQueue<NetworkDecision>, expected: String = "Drive decision",
        matches: (NetworkDecision) -> Boolean,
    ): NetworkDecision {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25)
        var lastReason: String? = null
        while (true) {
            val decision = audit.poll((deadline - System.nanoTime()).coerceAtLeast(0), TimeUnit.NANOSECONDS)
                ?: throw AssertionError("The expected $expected did not reach the audit (last reason=$lastReason)")
            if (matches(decision)) return decision
            lastReason = decision.reason
        }
    }
}

class DriveOwnerFixtureActivity : Activity() {
    val loaded = CompletableFuture<Unit>()
    private lateinit var page: BrowserPage

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        page = ProfileManager(this).openPersonal(this, checkNotNull(intent.getStringExtra("document"))) {
            if (it == "Owner guard fixture") loaded.complete(Unit)
        }
        setContentView(page.view)
    }

    override fun onDestroy() {
        if (::page.isInitialized) page.close()
        super.onDestroy()
    }
}
