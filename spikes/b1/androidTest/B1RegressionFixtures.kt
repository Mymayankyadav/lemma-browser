// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.view.Display
import java.net.InetAddress
import java.net.Socket
import java.net.SocketException
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

internal object B1RegressionFixtures {
    @JvmStatic
    fun checkLockedScreenObservation() {
        check(B1LifecycleFixture.isScreenOffAndLocked(Display.STATE_OFF, locked = true))
        check(!B1LifecycleFixture.isScreenOffAndLocked(Display.STATE_OFF, locked = false))
        for (state in listOf(Display.STATE_ON, Display.STATE_DOZE, Display.STATE_DOZE_SUSPEND, Display.STATE_UNKNOWN)) {
            check(!B1LifecycleFixture.isScreenOffAndLocked(state, locked = true))
        }
    }

    @JvmStatic
    fun checkTaskOutcomes(instrumentation: Instrumentation) {
        val task = FutureTask {
            check(attemptB1TaskMove(stopped = true, interactive = true, locked = false) {
                error("A stopped fixture must not move a task")
            } == B1TaskMove.STOPPED)
            check(attemptB1TaskMove(stopped = false, interactive = true, locked = true) {
                error("A locked fixture must not move a task")
            } == B1TaskMove.DISPLAY_UNAVAILABLE)
            check(attemptB1TaskMove(stopped = false, interactive = false, locked = false) {
                error("A noninteractive device must not move a task")
            } == B1TaskMove.DISPLAY_UNAVAILABLE)
            check(attemptB1TaskMove(stopped = false, interactive = true, locked = false) {
                throw SecurityException("Synthetic task refusal")
            } == B1TaskMove.REFUSED)
            check(attemptB1TaskMove(stopped = false, interactive = true, locked = false) { false } == B1TaskMove.REFUSED)
            check(attemptB1TaskMove(stopped = false, interactive = true, locked = false) {
                throw IllegalStateException("Synthetic task unavailable")
            } == B1TaskMove.TASK_UNAVAILABLE)
            check(attemptB1TaskMove(stopped = false, interactive = true, locked = false) { true } == B1TaskMove.MOVED)
        }
        instrumentation.runOnMainSync(task)
        task.get()
    }

    @JvmStatic
    fun checkVanishedTask(instrumentation: Instrumentation) {
        val task = FutureTask {
            val expectedId = 17
            val seen = mutableListOf<String>()
            val candidates = listOf("no-info", "removed", "other", "owned")
            val found = findOwnedB1Task(candidates, expectedId) { candidate ->
                seen += candidate
                when (candidate) {
                    "no-info" -> null
                    "removed" -> throw IllegalArgumentException("Synthetic missing task info")
                    "other" -> 19
                    else -> expectedId
                }
            }
            check(found == "owned" && seen == candidates)

            var lookups = 0
            check(findOwnedB1Task(listOf("removed"), expectedId) {
                lookups++
                throw IllegalArgumentException("Synthetic removed owned task")
            } == null && lookups == 1)
            check(findOwnedB1Task<String>(null, expectedId) { error("No task list to inspect") } == null)

            var returns = 0
            check(attemptB1TaskReturn(stopped = false, interactive = true, locked = false) {
                returns++
                throw IllegalArgumentException("Synthetic task removed before return")
            } == B1TaskMove.TASK_UNAVAILABLE && returns == 1)
            check(attemptB1TaskReturn(stopped = true, interactive = true, locked = false) {
                error("A stopped fixture must not request return")
            } == B1TaskMove.STOPPED)
        }
        instrumentation.runOnMainSync(task)
        task.get()
    }

    @JvmStatic
    fun checkIncompleteRequest() {
        val reading = CountDownLatch(1)
        B1LoopbackPage("<p>Local fixture</p>".toByteArray(), readTimeoutMs = 30_000, onReadStarted = reading::countDown).use { page ->
            Socket(InetAddress.getByName("127.0.0.1"), URI(page.url).port).use { client ->
                client.soTimeout = 2000
                val partial = "GET /b1.html HTTP/1.1\r\nHost: 127.0.0.1\r\n"
                client.getOutputStream().apply { write(partial.toByteArray(Charsets.US_ASCII)); flush() }
                check(reading.await(2, TimeUnit.SECONDS)) { "The fixture did not accept the incomplete local request" }
                page.stop()
                page.close()
                val disconnected = try {
                    client.getInputStream().read() == -1
                } catch (_: SocketException) {
                    true  // Closing a socket with unread request bytes can reset the local connection.
                }
                check(disconnected) { "The incomplete request survived the fixture's bounded Stop" }
            }
        }
    }
}
