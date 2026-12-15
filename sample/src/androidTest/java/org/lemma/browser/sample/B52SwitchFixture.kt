// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import org.lemma.browser.agent.*
import org.lemma.browser.agent.tabs.DriveTabProfile
import org.lemma.browser.approvals.PersonalDriveNotice
import java.net.URI
import java.net.ServerSocket
import java.net.InetAddress
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** A held native transport must not dispatch after Switch, while Stay leaves it untouched. */
class B52SwitchFixture : GuardedBrowserFixtureTest() {
    fun testStayKeepsPendingUploadAndSwitchCancelsWithoutSending() {
        val test = instrumentation
        val activity = getActivity()
        val gate = CompletableFuture<GuardLease>()
        val entered = CompletableFuture<Unit>()
        var hold = false
        var cancelled = 0
        var guardReleased = 0
        val lease = object : GuardLease {
            override fun finish(): CompletableFuture<Boolean> {
                guardReleased++
                return CompletableFuture.completedFuture(true)
            }
            override fun cancel() { cancelled++ }
        }
        UploadSite().use { site ->
        B48HardSitesFixture.Seat(activity, test, site.uri, setOf(site.uri.port), taskTabs = true,
            gate = { if (hold) { entered.complete(Unit); gate } else CompletableFuture.completedFuture(lease) },
            personalHandoff = { _, session, _ -> session.close() },
        ).use { seat ->
            seat.useTaskControls()
            seat.start()
            val before = test.onUi { checkNotNull(seat.browser.currentTabBinding()) }
            val map = seat.awaitMap { snapshot -> seat.entries(snapshot).any { it.optString("name") == "Send file" } }
            val click = DriveStep.Click(seat.ref(map, "Send file"))
            test.onUi { hold = true }
            val pending = test.onUi { seat.runner.runBound(listOf(BoundDriveStep(click, before))) }
            entered.get(10, TimeUnit.SECONDS)
            check(!pending.isDone)
            seat.tapPrivateMode()
            test.onUi {
                check(seat.modeLabels().contains("Cancel the pending upload request."))
                seat.chooseMode("Stay")
                check(seat.browser.currentTabBinding() == before)
                check(seat.runner.state.mode == DriveMode.DRIVING)
            }
            check(!pending.isDone && cancelled == 0 && guardReleased == 0 && site.uploads.get() == 0)
            seat.tapPrivateMode()
            test.onUi {
                seat.chooseMode("Switch")
                check(seat.browser.currentTabBinding()?.profile == DriveTabProfile.PERSONAL)
                check(seat.browser.currentTabBinding()?.tabVersion != before.tabVersion)
            }
            gate.complete(lease)
            check(pending.get(10, TimeUnit.SECONDS).single().outcome != StepOutcome.APPLIED)
            check(guardReleased == 0 && site.uploads.get() == 0) { "A cancelled pending transport sent a file" }
            // The held future delivers on the Android scheduler: drain that callback on
            // the owning UI thread before asserting the lease was cancelled.
            test.onUi { check(cancelled > 0) }
            test.onUi {
                check(seat.runner.giveBack())
                val stale = seat.runner.runBound(listOf(BoundDriveStep(click, before)))
                    .get(10, TimeUnit.SECONDS).single()
                check(stale.code == "stale_tab" && stale.outcome == StepOutcome.BLOCKED)
            }
        }
        }
    }

    fun testModeButtonRequiresPersonalHandoff() {
        val test = instrumentation
        UploadSite().use { site ->
            B48HardSitesFixture.Seat(getActivity(), test, site.uri, setOf(site.uri.port), taskTabs = true).use { seat ->
                seat.useTaskControls()
                seat.start()
                seat.checkModeUnavailable()
                test.onUi {
                    val source = checkNotNull(seat.browser.currentTabBinding())
                    seat.runner.pause(PauseReason.TAKE_OVER)
                    check(!seat.browser.openOwnerPersonalTab(source))
                    check(seat.browser.currentTabBinding() == source && seat.browser.tabs().size == 1)
                }
            }
        }
    }

    /** The form contains a synthetic File upload. Any POST is counted by the local device server. */
    private class UploadSite : AutoCloseable {
        private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val uri = URI("http://127.0.0.1:${server.localPort}/")
        val uploads = AtomicInteger()
        private val worker = thread(name = "B52 upload fixture", isDaemon = true) {
            while (!server.isClosed) {
                val client = try { server.accept() } catch (_: java.io.IOException) { break }
                client.use { socket ->
                    runCatching {
                        socket.soTimeout = 2000
                        val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                        val request = reader.readLine().orEmpty()
                        if (request.startsWith("POST /upload ")) uploads.incrementAndGet()
                        while (reader.readLine()?.isNotEmpty() == true) Unit
                        val html = """
                            <!doctype html><title>Upload fixture</title>
                            <form method="post" action="/upload" enctype="multipart/form-data">
                              <input id="attachment" type="file" name="attachment">
                              <button type="submit">Send file</button>
                            </form>
                            <p>File not sent</p>
                            <script>
                              const files = new DataTransfer();
                              files.items.add(new File(['synthetic fixture only'], 'application.txt', {type:'text/plain'}));
                              document.getElementById('attachment').files = files.files;
                            </script>
                        """.trimIndent().toByteArray(Charsets.UTF_8)
                        socket.getOutputStream().apply {
                            write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                                "Content-Length: ${html.size}\r\nConnection: close\r\n\r\n")
                                .toByteArray(Charsets.US_ASCII))
                            write(html)
                            flush()
                        }
                    }
                }
            }
        }

        override fun close() {
            server.close()
            worker.join(3000)
            check(!worker.isAlive)
        }
    }

    fun testSheetReadCardAndPersonalEndSummary() {
        val test = instrumentation
        test.runOnMainSync {
            for ((width, font) in listOf(320 to 1f, 800 to 1f, 320 to 2f)) {
                val context = b50Context(test.targetContext, width, font)
                var requested = 0
                val read = PersonalDriveNotice.readAccess(context, "https://fixture.invalid",
                    {}, { requested++ })
                b50Layout(read, width)
                check(b50Labels(read).containsAll(listOf(
                    "Read only", "After 15 minutes or Stop", "Screen lock required",
                    "Uses your Personal profile. Editing, uploads and submission are excluded.",
                )))
                b50Button(read, "Unlock to allow read").performClick()
                check(requested == 1)
                b50Button(read, "Unlock to allow read").performClick()
                check(requested == 1) { "A second press must not start another lock challenge" }
                val denied = PersonalDriveNotice.readAccess(context, "https://fixture.invalid",
                    {}, { requested++ })
                b50Button(denied, "Deny").performClick()
                b50Button(denied, "Unlock to allow read").performClick()
                check(requested == 1) { "Deny must retire this read request" }
                val unavailable = PersonalDriveNotice.readAccess(context, "https://fixture.invalid", {}, null)
                check(!b50Button(unavailable, "Unlock to allow read").isEnabled)
                val personal = org.lemma.browser.approvals.DriveGroupRow("t1", "1", DriveTabProfile.PERSONAL,
                    true, false, null, null)
                val end = org.lemma.browser.approvals.DriveEndSheet.view(context, 2, {}, {}, listOf(personal))
                b50Layout(end, width)
                check(b50Labels(end).containsAll(listOf(
                    "Your Personal application stays open.", "Personal 1 · Stays open in Personal · No Drive control",
                )))
            }
        }
    }
}
