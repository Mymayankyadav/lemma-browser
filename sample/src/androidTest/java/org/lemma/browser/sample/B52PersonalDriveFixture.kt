// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import org.lemma.browser.agent.BoundDriveStep
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.PauseReason
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.StepSettlement
import org.lemma.browser.agent.tabs.DriveOpenSource
import org.lemma.browser.agent.tabs.DriveTabProfile
import org.lemma.browser.core.BrowserPage
import org.lemma.browser.core.ProfileManager
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Real Gecko sessions on one runtime: the Owner's Personal cookie is not a Drive capability. */
class B52PersonalDriveFixture : GuardedBrowserFixtureTest() {
    fun testPreparedOpenAndOwnerLongPressKeepSourcePage() {
        val test = instrumentation
        B49ProfilesFixture.RootPage().use { root ->
            val address = URI(root.address + "/read")
            val sessions = mutableMapOf<String, GeckoSession>()
            B48HardSitesFixture.Seat(getActivity(), test, address, setOf(address.port), taskTabs = true,
                personalHandoff = { _, session, _ -> session.close() },
                onTabSession = { ref, session -> sessions[ref] = session },
            ).use { seat ->
                seat.useTaskControls()
                seat.start()
                fun boundOpen(step: DriveStep.OpenTab) = test.onUi {
                    val source = checkNotNull(seat.browser.currentTabBinding())
                    seat.runner.runBound(listOf(BoundDriveStep(step, source)))
                }.get(30, TimeUnit.SECONDS).single().outcome
                check(boundOpen(DriveStep.OpenTab(address)) == StepOutcome.APPLIED)
                val opener = test.onUi { checkNotNull(seat.browser.currentTabBinding()) }
                check(opener.tabRef == "t2" && opener.profile == DriveTabProfile.PRIVATE)
                check(boundOpen(DriveStep.OpenTab(address, DriveOpenSource.LINK, opener.tabRef,
                    opener.tabVersion)) == StepOutcome.APPLIED)
                val prepared = checkNotNull(test.onUi { seat.browser.prepare(DriveStep.OpenTab(address)) }
                    .get(10, TimeUnit.SECONDS))
                test.onUi {
                    val source = checkNotNull(seat.browser.currentTabBinding())
                    check(source.tabRef == "t3" && source.profile == DriveTabProfile.PRIVATE)
                    val original = sessions.getValue(source.tabRef)
                    seat.openGroupRowInPersonal("3")
                    val tabs = seat.browser.tabs()
                    val retained = checkNotNull(tabs.single { it.id == source.tabRef }.identity)
                    val child = checkNotNull(tabs.single { it.selected }.identity)
                    check(tabs.size == 4 && child.binding.tabRef != source.tabRef)
                    check(retained.binding.profile == DriveTabProfile.PRIVATE)
                    check(original.isOpen && sessions.getValue(source.tabRef) === original)
                    check(child.binding.profile == DriveTabProfile.PERSONAL && child.openerRef == source.tabRef)
                    check(child.contextId != retained.contextId)
                    check(sessions.getValue(child.binding.tabRef).settings.contextId == child.contextId)
                }
                seat.awaitMap { it.optString("title") == "B49 root" }
                test.onUi {
                    // A completed opening can leave an ungranted child selected. Even while the
                    // runner owns the step, the child must produce no URL, title or content signal.
                    val settled = seat.browser.settle(prepared) { true }
                    check(settled.isDone && settled.join() == StepSettlement())
                    check(seat.runner.giveBack())
                }
                check(boundOpen(DriveStep.OpenTab(address)) == StepOutcome.BLOCKED) // no Personal read grant
                test.onUi {
                    seat.runner.pause(PauseReason.TAKE_OVER)
                    check(seat.browser.selectOwnerTab("t3"))
                }
                seat.awaitMap { it.optString("title") == "B49 root" }
            }
        }
    }

    fun testPersonalCookieIsSharedButPrivateIsolatedAndEndHandsOff() {
        val test = instrumentation
        val activity = getActivity()
        B49ProfilesFixture.RootPage().use { root ->
            // Seed exactly the container used by a real ordinary tab. An unnamed
            // GeckoSession on this runtime is a different cookie jar.
            val seeded = CompletableFuture<Boolean>()
            val ordinary = test.onUi {
                ProfileManager(activity).openPersonal(activity, root.address + "/seed", object : BrowserPage.Events {
                    override fun onTitle(title: String) = Unit
                    override fun onPageStop(success: Boolean) { seeded.complete(success) }
                })
            }
            try {
                check(seeded.get(30, TimeUnit.SECONDS)) { "The ordinary Personal session did not seed its cookie" }
                val ordinaryContext = test.onUi {
                    val session = checkNotNull((ordinary.view as GeckoView).session)
                    check(session.isOpen && !session.settings.usePrivateMode)
                    checkNotNull(session.settings.contextId)
                }
                val adopted = CompletableFuture<GeckoSession>()
                val sessions = mutableMapOf<String, GeckoSession>()
                val address = URI(root.address + "/read")
                B48HardSitesFixture.Seat(activity, test, address, setOf(address.port), taskTabs = true,
                    personalHandoff = { _, session, _ -> adopted.complete(session) },
                    onTabSession = { ref, session -> sessions[ref] = session },
                ).use { seat ->
                    seat.start()
                    // B49's status lives in an h1, which PageMapper correctly exposes as
                    // role=heading rather than B48's role=text helper.
                    fun storage(expected: String) = seat.awaitMap { page ->
                        seat.entries(page).any { element ->
                            element.optString("role") == "heading" && element.optString("name") == expected
                        }
                    }
                    storage("B49 cookie=no storage=no") // Drive starts Private
                    test.onUi {
                        seat.runner.pause(PauseReason.TAKE_OVER)
                        val before = checkNotNull(seat.browser.currentTabBinding())
                        check(before.profile == DriveTabProfile.PRIVATE)
                        check(seat.browser.switchOwnerProfile(before.tabRef, DriveTabProfile.PERSONAL))
                        val personal = checkNotNull(seat.browser.currentTabBinding())
                        check(personal.profile == DriveTabProfile.PERSONAL && personal.tabVersion > before.tabVersion)
                        val current = sessions.getValue(before.tabRef)
                        check(!current.settings.usePrivateMode && current.settings.contextId == ordinaryContext) {
                            "Drive Personal did not use the ordinary Personal session context"
                        }
                        current.loadUri(address.toASCIIString())
                    }
                    storage("B49 cookie=yes storage=yes")
                    test.onUi {
                        check(seat.browser.openOwnerPrivateTab(address))
                        check(seat.browser.currentTabBinding()?.profile == DriveTabProfile.PRIVATE)
                    }
                    storage("B49 cookie=no storage=no")
                    test.onUi { check(seat.browser.selectOwnerTab("t1")) }
                    storage("B49 cookie=yes storage=yes")
                    // A popup inherits the live opener's container. Its close must
                    // leave both the opener and the ordinary browser signed in.
                    B49DeviceControls.click(test, "Open B49 popup")
                    B49DeviceControls.visible(test, "B49 popup loaded")
                    val child = test.onUi {
                        val active = checkNotNull(seat.browser.currentTabBinding())
                        check(active.profile == DriveTabProfile.PERSONAL && active.tabRef != "t1")
                        check(sessions.getValue(active.tabRef).settings.contextId == ordinaryContext)
                        active.tabRef
                    }
                    B49DeviceControls.click(test, "Read this root")
                    storage("B49 cookie=yes storage=yes")
                    test.onUi {
                        check(seat.browser.closeOwnerTab(child))
                        check(seat.browser.currentTabBinding()?.tabRef == "t1")
                    }
                    storage("B49 cookie=yes storage=yes")
                    test.onUi { seat.runner.stop() }
                    val returned = adopted.get(30, TimeUnit.SECONDS)
                    check(test.onUi { returned.isOpen && seat.browser.tabs().isEmpty() })
                    check(test.onUi { returned === sessions.getValue("t1") && returned.settings.contextId == ordinaryContext })
                    check(test.onUi { seat.runner.state.mode == org.lemma.browser.agent.DriveMode.STOPPED })
                    // Ordinary Personal now owns the open session; retiring the Drive did not delete its data.
                    test.onUi { returned.close() }
                }
                // Re-read through the real ordinary browser after all Drive tabs
                // have closed. No Drive-owned reader is present at this point.
                test.onUi {
                    activity.setContentView(ordinary.view)
                    ordinary.navigate(address.toASCIIString())
                }
                B49DeviceControls.visible(test, "B49 cookie=yes storage=yes")
            } finally {
                test.onUi { ordinary.close() }
            }
        }
    }
}
