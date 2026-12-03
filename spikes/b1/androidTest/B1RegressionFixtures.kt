// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import java.net.InetAddress
import java.net.Socket
import java.net.SocketException
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

internal object B1RegressionFixtures {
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
