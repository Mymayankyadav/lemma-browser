// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Instrumentation
import android.app.KeyguardManager
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import org.lemma.browser.guard.AuditDestination
import org.lemma.browser.guard.NetworkAudit
import org.lemma.browser.shell.TabGroupColour
import org.lemma.browser.shell.research.*
import org.lemma.browser.shell.tabs.ResearchTabGroupsAdapter
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

/** Exercises the native Watch boundary on the device; no live account or site. */
internal object B38ResearchFixture {
    @JvmStatic
    fun run(activity: MainActivity, instrumentation: Instrumentation) {
        val loads = CopyOnWriteArrayList<CompletableFuture<ResearchDocument>>()
        val tabs = CopyOnWriteArrayList<FixtureTab>()
        val stops = CopyOnWriteArrayList<String>()
        lateinit var feature: ResearchFeature
        lateinit var controller: ResearchRunController
        lateinit var view: ResearchWatchView
        lateinit var browserContent: View
        val power = requireNotNull(activity.getSystemService(PowerManager::class.java))
        val keyguard = requireNotNull(activity.getSystemService(KeyguardManager::class.java))
        val automation = instrumentation.uiAutomation
        val accessibility = automation.serviceInfo
        val originalFlags = accessibility.flags
        var screenNeedsWake = false
        var starts = 0
        instrumentation.b38OnUi {
            browserContent = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
            val tray = activity.researchTabTray
            feature = checkNotNull(ResearchFeature.install(
                activity, ResearchDistribution.CANARY, privateHost = false,
                audit = AuditDestination("b38-device-fixture", NetworkAudit {}), access = b38FixtureAccess(activity),
                fixtureLookup = ResearchPageLookup { _ -> CompletableFuture<ResearchDocument>().also(loads::add) },
                ownerChat = object : ResearchContractHost {
                    override fun start(mode: ResearchStart, seedUrl: String?, run: Map<String, Any>, updates: ResearchContractUpdates) {
                        check(view.hasWindowFocus()) { "Started the chat before Watch regained focus" }
                        starts++
                        check(updates.setPhase(ResearchPhase.READING))
                        updates.addSource("https://reference.fixture.invalid/touch")
                    }
                    override fun pause(runId: String) = Unit
                    override fun resume(runId: String) = Unit
                    override fun stop(runId: String) { stops.add(runId) }
                    override fun sourceAdded(runId: String, source: ResearchSourceRead) = Unit
                    override fun siteSkipped(runId: String, origin: String) = Unit
                },
                tabGroups = ResearchTabGroupsAdapter(checkNotNull(tray.tabGroups), tray::releaseEmptyTabGroup) { group ->
                    check(group.name == "Research · Fixture research")
                    check(group.colour == TabGroupColour.PURPLE)
                    check(group.badge == "claude")
                    object : ResearchTabGroup {
                        override fun open(url: String): ResearchTab = FixtureTab().also(tabs::add)
                        override fun openSources(urls: List<String>) = tray.openTabGroupAddresses(group, urls)
                        override fun close() { tabs.forEach(FixtureTab::close) }
                    }
                }, reportHost = ResearchReaderHost {},
            ))
            controller = feature.controller
            view = feature.watchView
            // Companion mounts a separate card observing the same production run.
            feature.addBrowserContent(feature.companionProgress(activity))
            activity.setContentView(view)
            view.setForeground(true)
        }

        fun wakeAndUnlock() {
            instrumentation.runShell("input keyevent 224")
            instrumentation.runShell("wm dismiss-keyguard")
            waitFor("research focus after wake") {
                power.isInteractive && !keyguard.isKeyguardLocked && instrumentation.b38OnUi { view.hasWindowFocus() }
            }
            screenNeedsWake = false
        }

        try {
            waitFor("research surface focus") { instrumentation.b38OnUi { view.hasWindowFocus() } }
            instrumentation.b38OnUi {
                check(feature.entryPoints.onOmniboxSubmit("/research Fixture research", ResearchPageContext(false)))
            }
            waitFor("setup owns focus") { instrumentation.b38OnUi { !view.hasWindowFocus() } }
            check(instrumentation.b38OnUi { starts == 0 })
            accessibility.flags = accessibility.flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            automation.serviceInfo = accessibility
            waitFor("setup Start action") {
                val root = automation.rootInActiveWindow
                val button = root?.findAccessibilityNodeInfosByViewId("org.lemma.browser.sample:id/research_start_button")?.firstOrNull()
                button?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
            }
            waitFor("positive dismissal starts watched research") {
                instrumentation.b38OnUi { starts == 1 && controller.progress()?.state == ResearchState.RUNNING }
            }
            instrumentation.b38OnUi {
                check(loads.size == 1)
                val now = SystemClock.uptimeMillis()
                val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 8f, 8f, 0)
                try { view.dispatchTouchEvent(event) } finally { event.recycle() }
                check(controller.progress()?.state == ResearchState.PAUSED)
                check(loads.last().isCancelled)
                check(tabs.last().closed)

                view.refreshWatchState()
                check(controller.resume())
                controller.addSource("https://reference.fixture.invalid/bubble")
                view.setBubble(true)
                check(controller.progress()?.state == ResearchState.PAUSED)
                check(loads.last().isCancelled)
                check(!controller.resume())
                view.setBubble(false)
                check(controller.progress()?.state == ResearchState.PAUSED)
                check(controller.resume())

                controller.addSource("https://reference.fixture.invalid/leave")
                view.setForeground(false)
                check(controller.progress()?.state == ResearchState.PAUSED)
                check(loads.last().isCancelled)
                check(!controller.resume())
                view.setForeground(true)
                check(controller.progress()?.state == ResearchState.PAUSED)
                check(controller.resume())
                controller.addSource("https://reference.fixture.invalid/lock")
            }

            // A real screen-off broadcast exercises lock observation in the native view.
            screenNeedsWake = true
            instrumentation.runShell("input keyevent 223")
            waitFor("visible research pause on lock") {
                !power.isInteractive && instrumentation.b38OnUi { controller.progress()?.state == ResearchState.PAUSED }
            }
            instrumentation.b38OnUi {
                view.refreshWatchState()
                check(!controller.resume())
                check(loads.last().isCancelled)
            }
            wakeAndUnlock()
            instrumentation.b38OnUi {
                view.setForeground(true)
                view.refreshWatchState()
                check(controller.resume())
                controller.addSource("https://reference.fixture.invalid/stop")
                val before = SystemClock.elapsedRealtime()
                controller.stop()
                check(SystemClock.elapsedRealtime() - before < 2_000)
                check(controller.progress()?.state == ResearchState.STOPPED)
                check(loads.last().isCancelled && tabs.all { it.closed })
                check(stops.size == 1)
            }
        } finally {
            try {
                if (screenNeedsWake) wakeAndUnlock()
            } finally {
                accessibility.flags = originalFlags
                automation.serviceInfo = accessibility
                instrumentation.b38OnUi {
                    feature.close()
                    activity.setContentView(browserContent)
                }
            }
        }
        waitFor("restored browser focus") {
            power.isInteractive && !keyguard.isKeyguardLocked && instrumentation.b38OnUi {
                browserContent.isAttachedToWindow && activity.hasWindowFocus()
            }
        }
    }

    private class FixtureTab : ResearchTab {
        var closed = false
        override fun show(source: ResearchSource, publicText: String?) = Unit
        override fun close() { closed = true }
    }

    private fun waitFor(label: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 5_000
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < deadline) { "Timed out waiting for $label" }
            SystemClock.sleep(25)
        }
    }

    private fun Instrumentation.runShell(command: String) {
        ParcelFileDescriptor.AutoCloseInputStream(uiAutomation.executeShellCommand(command)).use { it.readBytes() }
    }
}

private fun <T> Instrumentation.b38OnUi(action: () -> T): T {
    val result = AtomicReference<T>()
    val failure = AtomicReference<Throwable>()
    runOnMainSync {
        try { result.set(action()) } catch (error: Throwable) { failure.set(error) }
    }
    failure.get()?.let { throw it }
    return result.get()
}
