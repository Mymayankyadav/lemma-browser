// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.guard

import android.app.Instrumentation
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import java.io.File
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertFalse
import junit.framework.Assert.assertNotNull
import junit.framework.Assert.assertNull
import junit.framework.Assert.assertTrue

internal object Bb58Regressions {
    private val fallbackJournals = listOf("lemma-drive-audit.sqlite", "lemma-recipe-audit.sqlite",
        "lemma-drive-delivery.sqlite", "lemma-payment-delivery.sqlite")
    fun firstNativeWrite(instrumentation: Instrumentation) {
        val fixture = UUID.randomUUID().toString()
        val context = bb58Context(instrumentation.targetContext, fixture)
        val route = "first-$fixture"
        val delivered = LinkedBlockingQueue<NetworkDecision>()
        val destination = AuditDestination(route, NetworkAudit { delivered.add(it) })
        val endpoint = destination.endpoint(context)
        BoundFixture(instrumentation.targetContext, Bb58AuditFailureService::class.java, fixture).use { service ->
            service.exitAfter(Bb58AuditFailureService.FIRST_WRITE, Bundle().apply {
                putString("route", route)
                putBundle("audit", endpoint)
            })
        }
        val decision = delivered.poll(10, TimeUnit.SECONDS)
        assertNotNull("The first failed native append lost its denial when the guarded process exited", decision)
        assertEquals(NetworkAuditPhase.DENIAL, decision!!.phase)
        assertEquals("external-navigation", decision.reason)
        assertEquals("navigation", decision.source)
        NativeAuditJournal(context, "lemma-drive-audit.sqlite").use {
            assertNull("The fixture must fail its native append, not recover via a retry", it.first(route))
        }
    }

    fun interruptedExtensionWrite(instrumentation: Instrumentation, otherRoute: Boolean) {
        val fixture = UUID.randomUUID().toString()
        val context = bb58Context(instrumentation.targetContext, fixture)
        val route = "interrupted-$fixture"
        BoundFixture(instrumentation.targetContext, Bb58AuditFailureService::class.java, fixture).use { service ->
            service.exitAfter(Bb58AuditFailureService.OWNER_UNAVAILABLE, Bundle().apply {
                putString("route", route)
                putBoolean("otherRoute", otherRoute)
            })
        }
        val saved = NativeAuditJournal(context, "lemma-drive-audit.sqlite").use { it.first(route) }
        assertNotNull("A native denial must survive with no owner writer or committed profile write", saved)
        assertEquals("a".repeat(32) + "-1-d", saved!!.requestId)
        assertEquals("rule-block", saved.reason)
        assertEquals(NetworkAuditPhase.DENIAL, saved.phase)
        val delivered = LinkedBlockingQueue<NetworkDecision>()
        AuditDestination(route, NetworkAudit { delivered.add(it) }).resume(context)
        assertEquals("Resume must replay this route without configuring another guarded session",
            saved, delivered.poll(10, TimeUnit.SECONDS))
    }

    fun resumeFallbacks(instrumentation: Instrumentation) {
        val context = bb58Context(instrumentation.targetContext, UUID.randomUUID().toString())
        val route = "resume-${UUID.randomUUID()}"
        val other = "other-${UUID.randomUUID()}"
        val delivered = LinkedBlockingQueue<NetworkDecision>()
        val expected = fallbackJournals.map { name ->
            navigationDenial("1", "external-navigation").also { decision ->
                NativeAuditJournal(context, name).use {
                    it.append(route, decision)
                    it.append(other, decision)
                }
            }
        }
        AuditDestination(route, NetworkAudit { delivered.add(it) }).resume(context)
        assertEquals(expected.toSet(), expected.map { delivered.poll(10, TimeUnit.SECONDS) }.toSet())
        fallbackJournals.forEachIndexed { index, name ->
            NativeAuditJournal(context, name).use {
                assertNull(it.first(route))
                assertEquals("Resuming A must not drain B", expected[index], it.first(other))
            }
        }
        val later = navigationDenial("2", "navigation-closed")
        NativeAuditJournal(context, fallbackJournals.first()).use { it.append(route, later) }
        assertEquals("A resumed sink must also see a subsequent fallback commit",
            later, delivered.poll(10, TimeUnit.SECONDS))
        assertNull(delivered.poll())
    }

    fun duplicateReceipt(instrumentation: Instrumentation) {
        val context = bb58Context(instrumentation.targetContext, UUID.randomUUID().toString())
        val route = "duplicate-${UUID.randomUUID()}"
        val delivered = LinkedBlockingQueue<NetworkDecision>()
        val channel = AuditChannel(AuditDestination(route, NetworkAudit { delivered.add(it) }).endpoint(context))
        val decision = navigationDenial("1", "external-navigation")
        fun stage() {
            val receipt = CompletableFuture<Unit>()
            instrumentation.runOnMainSync {
                channel.stage(decision).accept({ receipt.complete(Unit) }, { receipt.completeExceptionally(checkNotNull(it)) })
            }
            receipt.get(10, TimeUnit.SECONDS)
        }
        stage()
        assertEquals(decision, delivered.poll(10, TimeUnit.SECONDS))
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        NativeAuditJournal(context, OWNER_AUDIT_JOURNAL).use { journal ->
            while (journal.first(route) != null && System.nanoTime() < deadline) Thread.sleep(10)
            assertNull("The first delivery must be removed before the delayed retry", journal.first(route))
        }
        stage()
        assertNull("The same durable denial ID was delivered twice", delivered.poll(1, TimeUnit.SECONDS))
    }

    fun receiptUpgrade(instrumentation: Instrumentation) {
        val context = bb58Context(instrumentation.targetContext, UUID.randomUUID().toString())
        val name = "upgrade.sqlite"
        val decision = NetworkDecision("1", "legacy-id", null, "navigation", null, null,
            NetworkAuditPhase.DENIAL, "external-navigation", 0)
        SQLiteDatabase.openOrCreateDatabase(File(context.noBackupFilesDir, name), null).use { db ->
            db.execSQL("CREATE TABLE audit_outbox (id INTEGER PRIMARY KEY, route TEXT NOT NULL, " +
                "epoch TEXT NOT NULL, request_id TEXT NOT NULL, method TEXT, source TEXT NOT NULL, " +
                "initiator TEXT, destination TEXT, reason TEXT NOT NULL, elapsed INTEGER NOT NULL, UNIQUE (route, request_id))")
            db.execSQL("CREATE INDEX audit_outbox_route ON audit_outbox (route, id)")
            db.execSQL("CREATE TABLE audit_checkpoint (id INTEGER PRIMARY KEY, route TEXT NOT NULL)")
            db.execSQL("INSERT INTO audit_checkpoint VALUES (1, 'original')")
            db.execSQL("INSERT INTO audit_outbox VALUES (1, 'original', '1', 'legacy-id', NULL, 'navigation', NULL, NULL, 'external-navigation', 0)")
            db.version = 3
        }
        NativeAuditJournal(context, name).use { journal ->
            assertEquals("original", journal.checkpoint())
            assertEquals(decision, journal.first("original"))
            journal.acknowledge("original", decision.requestId)
        }
        NativeAuditJournal(context, name).use { journal ->
            journal.append("original", decision)
            assertNull("Delivered IDs must remain deduplicated after reopening", journal.first("original"))
            journal.append("other", decision)
            assertEquals("Receipts belong to one route", decision, journal.first("other"))
        }
    }

    fun crossProcessRates(instrumentation: Instrumentation) {
        val fixture = UUID.randomUUID().toString()
        val context = bb58Context(instrumentation.targetContext, fixture)
        val now = 1_796_256_000_000L
        val day = Math.floorDiv(now, 86_400_000L)
        val daily = "https://daily.test"
        val interval = "https://interval.test"
        val preferences = context.getSharedPreferences("lemma.recipe-rates", Context.MODE_PRIVATE)
        assertTrue(preferences.edit().putString(daily, "$day,2,${now - 1_000}")
            .putString(interval, "$day,0,${now - 1_000}").commit())
        BoundFixture(instrumentation.targetContext, Bb58RateFixtureA::class.java, fixture).use { first ->
            BoundFixture(instrumentation.targetContext, Bb58RateFixtureB::class.java, fixture).use { second ->
                fun call(service: BoundFixture, command: Int, origin: String, time: Long = now) =
                    service.call(command, Bundle().apply { putString("origin", origin); putLong("now", time) })
                for (origin in listOf(daily, interval)) {
                    val a = call(first, Bb58RateFixtureService.WARM, origin)
                    val b = call(second, Bb58RateFixtureService.WARM, origin)
                    assertTrue(a.getInt("pid") != b.getInt("pid") && a.getInt("pid") != Process.myPid())
                    assertEquals(a.getInt("count"), b.getInt("count"))
                }
                for ((origin, expectedCount) in listOf(daily to 3, interval to 1)) {
                    val admitted = call(first, Bb58RateFixtureService.TAKE, origin)
                    assertTrue("The first caller must receive its remaining allowance: $admitted", admitted.getBoolean("taken"))
                    val refused = call(second, Bb58RateFixtureService.TAKE, origin)
                    assertFalse("A stale second process exceeded the combined quota", refused.getBoolean("taken"))
                    assertEquals("Lookup rate limit reached", refused.getString("failure"))
                    assertEquals(expectedCount, refused.getInt("count"))
                    assertEquals(now, refused.getLong("last"))
                }
                assertTrue(call(second, Bb58RateFixtureService.TAKE, interval, now + 1_000).getBoolean("taken"))
                assertTrue(call(second, Bb58RateFixtureService.TAKE, daily, now + 86_400_000).getBoolean("taken"))
            }
        }
    }

    private class BoundFixture(private val context: Context, type: Class<out Service>, fixture: String) :
        ServiceConnection, AutoCloseable {
        private val connected = CompletableFuture<Messenger>()
        private val died = CompletableFuture<Unit>()
        init {
            check(context.bindService(Intent(context, type).putExtra("fixture", fixture), this, Context.BIND_AUTO_CREATE))
        }
        override fun onServiceConnected(name: ComponentName, binder: IBinder) { connected.complete(Messenger(binder)) }
        override fun onServiceDisconnected(name: ComponentName) { died.complete(Unit) }
        override fun onBindingDied(name: ComponentName) { died.complete(Unit) }
        override fun onNullBinding(name: ComponentName) {
            connected.completeExceptionally(AssertionError("Fixture binding rejected"))
        }
        fun call(command: Int, data: Bundle): Bundle {
            val answer = CompletableFuture<Bundle>()
            val reply = Messenger(Handler(Looper.getMainLooper()) { message ->
                if (message.sendingUid == Process.myUid()) answer.complete(message.data)
                true
            })
            connected.get(10, TimeUnit.SECONDS).send(Message.obtain(null, command).apply { this.data = data; replyTo = reply })
            return answer.get(10, TimeUnit.SECONDS)
        }
        fun exitAfter(command: Int, data: Bundle) {
            connected.get(10, TimeUnit.SECONDS).send(Message.obtain(null, command).apply { this.data = data })
            died.get(10, TimeUnit.SECONDS)
        }
        override fun close() { context.unbindService(this) }
    }
}
