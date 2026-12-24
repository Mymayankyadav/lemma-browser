// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import org.lemma.browser.agent.*
import org.lemma.browser.agent.tabs.DriveOpenSource
import org.lemma.browser.agent.tabs.DriveTabProfile
import org.lemma.browser.core.DriveRuntimeFixture
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class B50SwitchDuringActionFixture : GuardedBrowserFixtureTest() {
    fun testWorkflowObservationUsesTheGuardAndRetiresPendingReads() {
        B53ObservationFixture.run(activity, instrumentation)
    }

    fun testBoundOpenPreservesTheOpenerRefusalAndSharesOnlyTheNamedContext() {
        val test = instrumentation
        val uri = URI("http://127.0.0.1:8765/b50-stale-action.html")
        B48HardSitesFixture.Seat(activity, test, uri, setOf(8765), taskTabs = true).use { seat ->
            seat.start()
            val first = test.onUi { checkNotNull(seat.browser.currentTabBinding()) }
            test.onUi {
                seat.runner.pause(PauseReason.TAKE_OVER)
                check(seat.browser.openOwnerPrivateTab(uri))
            }
            seat.awaitText("Count 0")
            val initial = test.onUi { seat.browser.tabs() }
            val parent = checkNotNull(initial.single { !it.selected }.identity)
            val selected = checkNotNull(initial.single { it.selected }.identity)
            check(parent.binding.tabRef == first.tabRef && first.tabVersion < parent.binding.tabVersion)
            check(parent.contextId != selected.contextId)
            val link = DriveStep.OpenTab(uri, DriveOpenSource.LINK, first.tabRef, parent.binding.tabVersion)
            fun run(step: DriveStep.OpenTab) = test.onUi {
                seat.runner.runBound(listOf(BoundDriveStep(step, selected.binding)))
            }.get(10, TimeUnit.SECONDS).single()
            test.onUi { check(seat.runner.giveBack()) }
            for ((step, reason) in listOf(
                link.copy(openerRef = "missing") to "missing_opener",
                link.copy(openerVersion = first.tabVersion) to "stale_opener",
            )) {
                val denied = run(step)
                check(denied.code == reason && denied.outcome == StepOutcome.BLOCKED && denied.page == selected.binding)
                check(test.onUi { seat.browser.tabs() == initial })
            }
            val opened = run(link)
            check(opened.outcome == StepOutcome.APPLIED) {
                "Bound open returned ${opened.outcome}, code=${opened.code}, mode=${test.onUi { seat.runner.state.mode }}"
            }
            seat.awaitText("Count 0")
            val child = test.onUi { checkNotNull(seat.browser.tabs().single { it.selected }.identity) }
            check(opened.page == child.binding)
            check(child.binding.tabRef == "t3" && child.openerRef == first.tabRef && child.contextId == parent.contextId)
            // The command tab stays current while its nonselected opener disappears.
            test.onUi { seat.runner.pause(PauseReason.TAKE_OVER) }
            val prepared = checkNotNull(test.onUi { seat.browser.prepare(link) }.get(10, TimeUnit.SECONDS))
            val rejected = test.onUi {
                check(seat.browser.closeOwnerTab(first.tabRef))
                check(seat.browser.currentTabBinding() == child.binding)
                seat.browser.perform(prepared) { true }
            }.get(10, TimeUnit.SECONDS)
            check(!rejected)
            test.onUi {
                check(seat.browser.takeRefusal() == "missing_opener" && seat.browser.takeRefusal() == null)
                check(seat.browser.tabs().size == 2 && seat.browser.currentTabBinding() == child.binding)
            }
        }
    }

    fun testQueuedClickIsRetiredWhenOwnerSwitchesAndStopClosesTabs() {
        val test = instrumentation
        val activity = getActivity()
        val gate = CompletableFuture<GuardLease>()
        val entered = CompletableFuture<Unit>()
        var hold = false
        var cancelled = false
        val lease = object : GuardLease {
            override fun finish() = CompletableFuture.completedFuture(true)
            override fun cancel() { cancelled = true }
        }
        B48HardSitesFixture.Seat(activity, test, URI("http://127.0.0.1:8765/b50-stale-action.html"), setOf(8765),
            taskTabs = true, gate = { if (hold) { entered.complete(Unit); gate } else CompletableFuture.completedFuture(lease) }).use { seat ->
            seat.start()
            val old = test.onUi { checkNotNull(seat.browser.currentTabBinding()) }
            var lastPage: org.json.JSONObject? = null
            val map = try {
                seat.awaitMap { page ->
                    lastPage = page
                    seat.entries(page).any { it.optString("name") == "Add one" }
                }
            } catch (failure: AssertionError) {
                // Preserve the hard-site assertion; print the actual task-bound page and read outcome.
                val binding = test.onUi { seat.browser.currentTabBinding() }
                val mode = test.onUi { seat.runner.state.mode }
                val direct = runCatching {
                    test.onUi { seat.browser.read(PageRead(PageScope.PAGE)) }.get(10, TimeUnit.SECONDS).data.toString()
                }.fold({ it.take(3000) }, { "${it.javaClass.simpleName}: ${it.message}" })
                throw AssertionError(
                    "B50 task-bound stale-action map missing Add one; binding=$binding mode=$mode last=${lastPage?.toString()?.take(3000)} direct=$direct",
                    failure,
                )
            }
            check(seat.entry(map, "Add one").optString("role") == "button")
            check(seat.hasText(map, "Count 0"))
            val ref = seat.ref(map, "Add one")
            val storage = PrivateImageStorage(activity)
            val screenshot = seat.screenshot()
            check(old.profile == DriveTabProfile.PRIVATE && screenshot.jpeg.isNotEmpty())
            check(test.onUi { DriveRuntimeFixture.hasScreenshot(seat.browser, screenshot.ref) })
            storage.assertUnchanged("initial Private capture")
            test.onUi { hold = true }
            val pending = test.onUi { seat.runner.runBound(listOf(BoundDriveStep(DriveStep.Click(ref), old))) }
            // Wait for preparation to reach the queued guard. The incomplete gate cannot dispatch input.
            entered.get(10, TimeUnit.SECONDS)
            check(!pending.isDone)
            test.onUi {
                seat.runner.pause(PauseReason.TAKE_OVER)
                check(seat.browser.openOwnerPrivateTab())
                check(seat.browser.tabs().size == 2)
                check(seat.browser.tabs().map { it.identity?.contextId }.distinct().size == 2)
                check(seat.browser.selectOwnerTab(old.tabRef))
                gate.complete(lease)
            }
            check(pending.get(10, TimeUnit.SECONDS).single().outcome != StepOutcome.APPLIED)
            test.onUi { check(cancelled) }
            val returned = seat.awaitText("Count 0")
            check(seat.hasText(returned, "Count 0"))
            check(test.onUi { !org.lemma.browser.core.DriveRuntimeFixture.hasScreenshot(seat.browser, screenshot.ref) })
            storage.assertUnchanged("interrupted Private step")
            test.onUi { check(seat.runner.giveBack()) }
            val stale = test.onUi { seat.runner.runBound(listOf(BoundDriveStep(DriveStep.Click(ref), old))) }
                .get(10, TimeUnit.SECONDS).single()
            check(stale.code == "stale_tab" && stale.outcome == StepOutcome.BLOCKED)
            check(stale.page?.profile == DriveTabProfile.PRIVATE)
            // Prove the same target has a real effect with a *fresh* identity and guard.
            // The earlier Count 0 check is meaningful only if authorized input can increment it.
            test.onUi { hold = false }
            val fresh = test.onUi { checkNotNull(seat.browser.currentTabBinding()) }
            val active = seat.screenshot()
            check(fresh.profile == DriveTabProfile.PRIVATE && active.jpeg.isNotEmpty())
            storage.assertUnchanged("fresh Private capture")
            val live = seat.awaitMap { page -> seat.entries(page).any { it.optString("name") == "Add one" } }
            val applied = test.onUi {
                check(DriveRuntimeFixture.hasScreenshot(seat.browser, active.ref) && !active.pixels.isRecycled)
                seat.runner.runBound(listOf(BoundDriveStep(DriveStep.Click(seat.ref(live, "Add one")), fresh)))
            }.get(10, TimeUnit.SECONDS).single()
            check(applied.outcome == StepOutcome.APPLIED)
            check(applied.page?.profile == DriveTabProfile.PRIVATE)
            check(test.onUi { !DriveRuntimeFixture.hasScreenshot(seat.browser, active.ref) && active.pixels.isRecycled })
            // Check the completed step before any other owner action can clear the seat.
            storage.assertUnchanged("completed Private step before Stop")
            check(seat.hasText(seat.awaitText("Count 1"), "Count 1"))
            test.onUi {
                seat.runner.pause(PauseReason.TAKE_OVER)
                check(seat.browser.openOwnerPrivateTab(URI("http://127.0.0.1:8765/b50-stale-action.html")))
                seat.runner.stop()
                check(seat.browser.tabs().isEmpty())
            }
            // The capture is in memory only: there must not be a screenshot file with its opaque reference.
            check(activity.cacheDir.walkTopDown().none { it.isFile && it.name.contains(screenshot.ref.id) &&
                it.extension.lowercase() in setOf("jpg", "jpeg", "png") })
        }
    }

    /** The image-free fixture must not add or overwrite a stored image, even
     * under an unrelated or extensionless name. Never print file names or data.
     */
    private class PrivateImageStorage(activity: MainActivity) {
        private val roots = (listOf(activity.cacheDir, activity.filesDir, activity.noBackupFilesDir, activity.codeCacheDir) +
            activity.externalCacheDirs.filterNotNull() + activity.getExternalFilesDirs(null).filterNotNull()).distinct()
        private val before = images()

        fun assertUnchanged(stage: String) {
            check(images().all { (file, digest) -> before[file] == digest }) { "Image persisted during $stage" }
        }

        private fun images() = buildMap<File, List<Byte>> {
            for (root in roots) for (file in root.walkTopDown().onFail { directory, _ ->
                if (directory.exists()) error("Could not inspect app capture directory")
            }) {
                if (!file.isFile) continue
                try {
                    file.inputStream().buffered().use { stream ->
                        stream.mark(12)
                        val header = ByteArray(12)
                        val count = stream.read(header)
                        val image = file.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp") ||
                            (count >= 3 && header[0] == 0xff.toByte() && header[1] == 0xd8.toByte() && header[2] == 0xff.toByte()) ||
                            (count >= 4 && header[0] == 0x89.toByte() && String(header, 1, 3, Charsets.US_ASCII) == "PNG") ||
                            (count == 12 && String(header, 8, 4, Charsets.US_ASCII) == "WEBP")
                        if (image) {
                            stream.reset()
                            val hash = MessageDigest.getInstance("SHA-256")
                            val bytes = ByteArray(8192)
                            while (true) {
                                val length = stream.read(bytes)
                                if (length < 0) break
                                hash.update(bytes, 0, length)
                            }
                            put(file, hash.digest().toList())
                        }
                    }
                } catch (failure: IOException) {
                    // Gecko can delete temporary cache entries between listing and opening them.
                    if (failure !is FileNotFoundException || file.exists()) error("Could not inspect app capture storage")
                }
            }
        }
    }
}
