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
import android.os.FileObserver
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertFalse
import junit.framework.Assert.assertNotNull
import junit.framework.Assert.assertNull
import junit.framework.Assert.assertTrue
import org.mozilla.gecko.util.GeckoBundle

internal object Bb58Regressions {
    private val fallbackJournals = listOf("lemma-drive-audit.sqlite", "lemma-recipe-audit.sqlite",
        "lemma-drive-delivery.sqlite", "lemma-payment-delivery.sqlite", "lemma-research-audit.sqlite", "lemma-provenance-audit.sqlite")
    fun firstNativeWrite(instrumentation: Instrumentation, payment: Boolean = false) {
        val fixture = UUID.randomUUID().toString()
        val context = bb58Context(instrumentation.targetContext, fixture)
        val route = "first-$fixture"
        val delivered = LinkedBlockingQueue<NetworkDecision>()
        val destination = AuditDestination(route, NetworkAudit { delivered.add(it) })
        val endpoint = destination.endpoint(context)
        BoundFixture(instrumentation.targetContext, Bb58AuditFailureService::class.java, fixture).use { service ->
            val result = service.exitAfter(if (payment) Bb58AuditFailureService.PAYMENT_FIRST_WRITE
                else Bb58AuditFailureService.FIRST_WRITE, Bundle().apply {
                putString("route", route)
                putBundle("audit", endpoint)
            })
            assertFalse("A failed durable payment audit must not grant the handoff", result.getBoolean("handoff"))
        }
        val decision = delivered.poll(10, TimeUnit.SECONDS)
        assertNotNull("The first failed native append lost its denial when the guarded process exited", decision)
        assertEquals(NetworkAuditPhase.DENIAL, decision!!.phase)
        assertEquals(if (payment) "payment-gateway" else "external-navigation", decision.reason)
        assertEquals("navigation", decision.source)
        assertNull(decision.method)
        assertNull(decision.initiator)
        assertNull(decision.destination)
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
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                while (it.first(route) != null && System.nanoTime() < deadline) Thread.sleep(10)
                assertNull(it.first(route))
                assertEquals("Resuming A must not drain B", expected[index], it.first(other))
            }
        }
        val later = navigationDenial("2", "navigation-closed")
        NativeAuditJournal(context, fallbackJournals.first()).use {
            it.append(route, later)
            assertEquals("A resumed sink must see a later commit while its writer remains open",
                later, delivered.poll(10, TimeUnit.SECONDS))
            assertTrue(it.writableDatabase.isOpen)
        }
        assertNull(delivered.poll())
    }

    @Suppress("DEPRECATION")
    fun committedFallbackSignalsWhileWriterRemainsOpen(instrumentation: Instrumentation) {
        val context = bb58Context(instrumentation.targetContext, UUID.randomUUID().toString())
        val name = fallbackJournals.first()
        val route = "signal-${UUID.randomUUID()}"
        val decision = navigationDenial("1", "external-navigation")
        NativeAuditJournal(context, name).use { writer ->
            writer.setWriteAheadLoggingEnabled(true)
            writer.writableDatabase
            val pulse = File(context.noBackupFilesDir, "$name-pulse")
            FileOutputStream(pulse, true).use { }
            SQLiteDatabase.openDatabase(File(context.noBackupFilesDir, name).absolutePath,
                null, SQLiteDatabase.OPEN_READONLY).use { reader ->
                val committed = CompletableFuture<String?>()
                val observer = object : FileObserver(pulse.absolutePath, FileObserver.CLOSE_WRITE) {
                    override fun onEvent(event: Int, path: String?) {
                        if (event and FileObserver.CLOSE_WRITE == 0) return
                        try {
                            reader.rawQuery("SELECT request_id FROM audit_outbox WHERE route = ?", arrayOf(route)).use {
                                committed.complete(if (it.moveToFirst()) it.getString(0) else null)
                            }
                        } catch (failure: RuntimeException) { committed.completeExceptionally(failure) }
                    }
                }
                observer.startWatching()
                try {
                    writer.append(route, decision)
                    assertEquals("The explicit wakeup must expose the committed row to another connection",
                        decision.requestId, committed.get(10, TimeUnit.SECONDS))
                    assertTrue(writer.writableDatabase.isOpen)
                } finally { observer.stopWatching() }
            }
        }
    }

    fun fallbackJournalClosesOnLegacyAndroid(instrumentation: Instrumentation) {
        assertTrue("API 26–28 requires the journal itself to implement AutoCloseable",
            NativeAuditJournal::class.java.interfaces.any { AutoCloseable::class.java.isAssignableFrom(it) })
        val context = bb58Context(instrumentation.targetContext, UUID.randomUUID().toString())
        val journal = NativeAuditJournal(context, "legacy-close.sqlite")
        val db = journal.writableDatabase
        (journal as AutoCloseable).close()
        assertFalse(db.isOpen)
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

    @Suppress("DEPRECATION")
    fun idleReplaySettles(instrumentation: Instrumentation) {
        val context = bb58Context(instrumentation.targetContext, UUID.randomUUID().toString())
        val route = "idle-${UUID.randomUUID()}"
        val delivered = LinkedBlockingQueue<NetworkDecision>()
        val decision = navigationDenial("1", "external-navigation")
        val name = fallbackJournals.first()
        NativeAuditJournal(context, name).use {
            it.setWriteAheadLoggingEnabled(true)
            assertEquals("wal", it.writableDatabase.rawQuery("PRAGMA journal_mode", null).use { mode ->
                check(mode.moveToFirst())
                mode.getString(0)
            })
            it.append(route, decision)
        }
        val closes = AtomicInteger()
        // Watch the file inode, independently of the production directory watch.
        // Android replaces observers that register the same inode in one process.
        val databaseFile = File(context.noBackupFilesDir, name)
        val observer = object : FileObserver(databaseFile.absolutePath, FileObserver.CLOSE_WRITE) {
            override fun onEvent(event: Int, path: String?) {
                if (event and FileObserver.CLOSE_WRITE != 0) closes.incrementAndGet()
            }
        }
        observer.startWatching()
        try {
            // No bytes change: this is a positive control for the close counter.
            FileOutputStream(databaseFile, true).use { }
            val observedBy = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (closes.get() == 0 && System.nanoTime() < observedBy) Thread.sleep(10)
            assertTrue("The independent close observer must see its positive control", closes.get() > 0)
            AuditDestination(route, NetworkAudit { delivered.add(it) }).resume(context)
            assertEquals(decision, delivered.poll(10, TimeUnit.SECONDS))
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            var previous = -1
            var stable = 0
            while (stable < 3 && System.nanoTime() < deadline) {
                Thread.sleep(200)
                val current = closes.get()
                stable = if (current == previous) stable + 1 else 0
                previous = current
            }
            assertTrue("An idle receiver kept reopening its fallback journal (${closes.get()} closes)", stable == 3)
        } finally {
            observer.stopWatching()
        }
    }

    fun lockedFallbackDoesNotBlockOwner(instrumentation: Instrumentation) {
        val context = bb58Context(instrumentation.targetContext, UUID.randomUUID().toString())
        val route = "locked-${UUID.randomUUID()}"
        val delivered = LinkedBlockingQueue<NetworkDecision>()
        NativeAuditJournal(context, fallbackJournals.first()).use { fallback ->
            val db = fallback.writableDatabase
            db.beginTransaction()
            try {
                val channel = AuditChannel(AuditDestination(route, NetworkAudit { delivered.add(it) }).endpoint(context))
                val decision = navigationDenial("1", "external-navigation")
                val receipt = CompletableFuture<Unit>()
                instrumentation.runOnMainSync {
                    channel.stage(decision).accept({ receipt.complete(Unit) }, { receipt.completeExceptionally(checkNotNull(it)) })
                }
                receipt.get(10, TimeUnit.SECONDS)
                assertEquals("An unrelated locked guard DB blocked the healthy owner outbox",
                    decision, delivered.poll(10, TimeUnit.SECONDS))
            } finally {
                db.endTransaction()
            }
        }
    }

    fun contendedDenialKeepsMainThreadResponsive(instrumentation: Instrumentation) {
        val context = bb58Context(instrumentation.targetContext, UUID.randomUUID().toString())
        val route = "responsive-${UUID.randomUUID()}"
        val delivered = LinkedBlockingQueue<NetworkDecision>()
        val endpoint = AuditDestination(route, NetworkAudit { delivered.add(it) }).endpoint(context)
        val journal = NativeAuditJournal(context, fallbackJournals.first())
        journal.setWriteAheadLoggingEnabled(true)
        lateinit var guard: NetworkGuard
        instrumentation.runOnMainSync { guard = bb58Guard(journal, AuditChannel(endpoint)) }
        SQLiteDatabase.openDatabase(File(context.noBackupFilesDir, fallbackJournals.first()).absolutePath,
            null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING).use { blocker ->
            blocker.beginTransaction()
            try {
                val returned = CompletableFuture<Long>()
                val stored = CompletableFuture<Boolean>()
                val main = Handler(Looper.getMainLooper())
                main.post {
                    val started = System.nanoTime()
                    val response = bb58Denial(guard, route)
                    returned.complete(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started))
                    response.accept({ stored.complete((it as GeckoBundle).getBoolean("stored")) },
                        { stored.completeExceptionally(checkNotNull(it)) })
                }
                assertTrue("The denial waited on SQLite beyond the guard's existing hold budget",
                    returned.get(2, TimeUnit.SECONDS) < 600)
                assertTrue("The independent owner must durably acknowledge before the local lock is released",
                    stored.get(2, TimeUnit.SECONDS))
                assertNotNull(delivered.poll(2, TimeUnit.SECONDS))
                // Cover the owner-receipt acknowledgment and scheduled native
                // retry too, with the same SQLite writer still holding its lock.
                repeat(2) {
                    val stopped = CompletableFuture<Unit>()
                    main.post { guard.stop().accept({}, {}); stopped.complete(Unit) }
                    stopped.get(600, TimeUnit.MILLISECONDS)
                    Thread.sleep(350)
                }
            } finally {
                blocker.endTransaction()
            }
        }
    }

    fun concurrentFixtureDirectoryCreation(instrumentation: Instrumentation) {
        val directory = File(instrumentation.targetContext.noBackupFilesDir, "bb58-${UUID.randomUUID()}")
        val reachedMkdir = CyclicBarrier(2)
        val threads = Executors.newFixedThreadPool(2)
        try {
            // Both callers must observe the absent directory before either
            // creates it. The actual mkdir and subsequent checks use the disk.
            val callers = List(2) {
                threads.submit<File> {
                    bb58Directory(object : File(directory.absolutePath) {
                        override fun mkdir(): Boolean {
                            reachedMkdir.await(10, TimeUnit.SECONDS)
                            return super.mkdir()
                        }
                    })
                }
            }
            callers.forEach { assertTrue(it.get(10, TimeUnit.SECONDS).isDirectory) }
        } finally {
            threads.shutdownNow()
            directory.delete()
        }
    }

    fun failedFallbackAckDoesNotBlockOwner(instrumentation: Instrumentation) {
        val context = bb58Context(instrumentation.targetContext, UUID.randomUUID().toString())
        val route = "ack-failure-${UUID.randomUUID()}"
        val delivered = LinkedBlockingQueue<NetworkDecision>()
        val fallbackDecision = navigationDenial("1", "external-navigation")
        val ownerDecision = navigationDenial("2", "navigation-closed")
        NativeAuditJournal(context, fallbackJournals.first()).use { fallback ->
            fallback.append(route, fallbackDecision)
            fallback.writableDatabase.execSQL("CREATE TRIGGER fail_ack BEFORE DELETE ON audit_outbox " +
                "BEGIN SELECT RAISE(ABORT, 'synthetic fallback ack failure'); END")
            try {
                val channel = AuditChannel(AuditDestination(route, NetworkAudit { delivered.add(it) }).endpoint(context))
                val receipt = CompletableFuture<Unit>()
                instrumentation.runOnMainSync {
                    channel.stage(ownerDecision).accept({ receipt.complete(Unit) }, { receipt.completeExceptionally(checkNotNull(it)) })
                }
                receipt.get(10, TimeUnit.SECONDS)
                assertEquals(setOf(ownerDecision, fallbackDecision),
                    List(2) { delivered.poll(10, TimeUnit.SECONDS) }.toSet())
                assertEquals(fallbackDecision, fallback.first(route))
            } finally {
                fallback.writableDatabase.execSQL("DROP TRIGGER fail_ack")
            }
        }
    }

    fun concurrentSinks(instrumentation: Instrumentation) {
        val fixture = UUID.randomUUID().toString()
        val context = bb58Context(instrumentation.targetContext, fixture)
        val route = "shared-${UUID.randomUUID()}"
        val events = LinkedBlockingQueue<Bundle>()
        val decision = navigationDenial("1", "external-navigation")
        BoundFixture(instrumentation.targetContext, Bb58SinkFixtureA::class.java, fixture).use { first ->
            BoundFixture(instrumentation.targetContext, Bb58SinkFixtureB::class.java, fixture).use { second ->
                val registration = Bundle().apply { putString("route", route) }
                first.observe(Bb58SinkFixtureService.REGISTER, registration, events)
                second.observe(Bb58SinkFixtureService.REGISTER, registration, events)
                val registrations = List(2) { checkNotNull(events.poll(10, TimeUnit.SECONDS)) }
                assertTrue(registrations.all { it.getString("kind") == "control" })
                assertEquals(2, registrations.map { it.getInt("pid") }.toSet().size)
                try {
                    NativeAuditJournal(context, fallbackJournals.first()).use { it.append(route, decision) }
                    val firstDelivery = checkNotNull(events.poll(10, TimeUnit.SECONDS))
                    assertEquals("delivered", firstDelivery.getString("kind"))
                    assertEquals(decision.requestId, firstDelivery.getString("requestId"))
                    assertNull("Two resumed processes concurrently delivered one logical denial",
                        events.poll(1, TimeUnit.SECONDS))
                } finally {
                    first.call(Bb58SinkFixtureService.RELEASE, Bundle())
                    second.call(Bb58SinkFixtureService.RELEASE, Bundle())
                }
                assertNull("The competing process delivered again after the first receipt",
                    events.poll(1, TimeUnit.SECONDS))
            }
        }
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
            // A second process can enter these callbacks with the version it
            // observed before the first process acquired the migration lock.
            val db = journal.writableDatabase
            db.beginTransaction()
            try {
                journal.onUpgrade(db, 3, 4)
                journal.onCreate(db)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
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
                    val warmed = LinkedBlockingQueue<Bundle>()
                    val data = Bundle().apply { putString("origin", origin); putLong("now", now) }
                    first.observe(Bb58RateFixtureService.WARM, data, warmed)
                    second.observe(Bb58RateFixtureService.WARM, data, warmed)
                    val a = checkNotNull(warmed.poll(10, TimeUnit.SECONDS))
                    val b = checkNotNull(warmed.poll(10, TimeUnit.SECONDS))
                    assertTrue(a.getInt("pid") != b.getInt("pid") && a.getInt("pid") != Process.myPid())
                    assertEquals(a.getInt("count"), b.getInt("count"))
                }
                for ((origin, expectedCount) in listOf(daily to 3, interval to 1)) {
                    val admitted = call(first, Bb58RateFixtureService.TAKE, origin)
                    assertTrue("The first caller must receive its remaining allowance: $admitted", admitted.getBoolean("taken"))
                    val refused = call(second, Bb58RateFixtureService.TAKE, origin,
                        if (origin == daily) now + 1_000 else now)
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
        fun observe(command: Int, data: Bundle, events: LinkedBlockingQueue<Bundle>) {
            val reply = Messenger(Handler(Looper.getMainLooper()) { message ->
                if (message.sendingUid == Process.myUid()) events.add(message.data)
                true
            })
            connected.get(10, TimeUnit.SECONDS).send(Message.obtain(null, command).apply { this.data = data; replyTo = reply })
        }
        fun exitAfter(command: Int, data: Bundle): Bundle {
            val events = LinkedBlockingQueue<Bundle>()
            observe(command, data, events)
            died.get(10, TimeUnit.SECONDS)
            return checkNotNull(events.poll(10, TimeUnit.SECONDS)) { "The fixture exited before executing the denial" }
        }
        override fun close() { context.unbindService(this) }
    }
}
