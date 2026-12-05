// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.guard

import android.test.InstrumentationTestCase
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings

@Suppress("DEPRECATION")
class NetworkGuardDeviceTest : InstrumentationTestCase() {
    fun testLoopbackPostWaitsForKotlinAndStaysOffTheWire() {
        LoopbackFixture().use { fixture ->
            val audit = LinkedBlockingQueue<NetworkDecision>()
            val installed = CompletableFuture<GuardedDriveHost>()
            instrumentation.runOnMainSync {
                val context = instrumentation.targetContext
                val runtime = GeckoRuntime.create(context, GeckoRuntimeSettings.Builder()
                    .allowInsecureConnections(GeckoRuntimeSettings.ALLOW_ALL).build())
                GuardedDriveHost.install(context, runtime, NetworkAudit { audit.add(it) }).accept(
                    { host -> installed.complete(checkNotNull(host)) },
                    { error -> installed.completeExceptionally(checkNotNull(error)) },
                )
            }
            val host = installed.get(25, TimeUnit.SECONDS)
            val policy = DrivePolicy(
                RuleEngine(RuleDefaults.bundled()),
                RuleRequest(
                    "fixture-owner", "fixture-phone", "fixture-session", "a".repeat(64),
                    checkNotNull(Origin.parse("https://general.fixture.invalid")), ActionClass.FORM_SUBMIT, Preset.STANDARD,
                ),
            )

            repeat(2) {
                val opened = CompletableFuture<GuardedDrivePage>()
                instrumentation.runOnMainSync {
                    host.open(fixture.page, policy, {}).accept(
                        { page -> opened.complete(checkNotNull(page)) },
                        { error -> opened.completeExceptionally(checkNotNull(error)) },
                    )
                }
                val page = opened.get(25, TimeUnit.SECONDS)
                try {
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25)
                    val held = generateSequence {
                        val remaining = deadline - System.nanoTime()
                        if (remaining <= 0) null else audit.poll(remaining, TimeUnit.NANOSECONDS)
                    }.firstOrNull { it.method == "POST" }
                    assertNotNull("Fixture POST never reached the blocking listener", held)
                    checkNotNull(held)
                    assertEquals("Kotlin refused the HTTP fixture's unverified origin", "unattributed", held.reason)
                    assertFalse(held.allowed)
                    assertTrue("Native rule round trip: ${held.elapsedMs}ms", held.elapsedMs in 0L..599L)
                    assertEquals("The fixture must never receive the held POST", 0, fixture.posts.get())
                } finally {
                    instrumentation.runOnMainSync { page.close() }
                }
            }
        }
    }

    private class LoopbackFixture : AutoCloseable {
        private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val posts = AtomicInteger()
        val page = "http://127.0.0.1:${server.localPort}/trap"
        private val worker = thread(name = "B13 synthetic trap") {
            try {
                while (!server.isClosed) {
                    server.accept().use { socket ->
                        socket.soTimeout = 4_000
                        val request = socket.getInputStream().bufferedReader()
                        val line = request.readLine().orEmpty()
                        while (!request.readLine().isNullOrEmpty()) Unit
                        if (line.startsWith("POST ")) posts.incrementAndGet()
                        val body = if (line.startsWith("GET /trap ")) HTML else ""
                        val bytes = body.toByteArray()
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nCache-Control: no-store\r\n".toByteArray())
                            write("Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(bytes)
                            flush()
                        }
                    }
                }
            } catch (error: SocketException) {
                if (!server.isClosed) throw error
            }
        }

        override fun close() {
            server.close()
            worker.join(5_000L)
        }

        companion object {
            private const val HTML = """<!doctype html><meta charset="utf-8">
                <title>B13 synthetic trap</title><script>
                fetch('/write', {method: 'POST', body: 'fixture'}).catch(() => {});
                </script>"""
        }
    }
}
