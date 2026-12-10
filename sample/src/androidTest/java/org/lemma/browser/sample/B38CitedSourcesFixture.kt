// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ListView
import android.widget.TextView
import androidx.room.Room
import org.lemma.browser.guard.AuditDestination
import org.lemma.browser.guard.NetworkAudit
import org.lemma.browser.shell.R
import org.lemma.browser.shell.TabGroupColour
import org.lemma.browser.shell.TabPreferences
import org.lemma.browser.shell.research.ResearchContractHost
import org.lemma.browser.shell.research.ResearchContractUpdates
import org.lemma.browser.shell.research.ResearchDepth
import org.lemma.browser.shell.research.ResearchDistribution
import org.lemma.browser.shell.research.ResearchDocument
import org.lemma.browser.shell.research.ResearchFeature
import org.lemma.browser.shell.research.ResearchPageLookup
import org.lemma.browser.shell.research.ResearchReaderHost
import org.lemma.browser.shell.research.ResearchRequest
import org.lemma.browser.shell.research.ResearchSourceRead
import org.lemma.browser.shell.research.ResearchSourceStatus
import org.lemma.browser.shell.research.ResearchStart
import org.lemma.browser.shell.research.ResearchState
import org.lemma.browser.shell.research.ResearchVisibility
import org.lemma.browser.shell.tabs.ResearchTabGroupsAdapter
import org.lemma.browser.shell.tabs.ResearchWatchTabs
import org.lemma.browser.shell.tabs.TabDatabase
import java.io.File
import java.util.concurrent.CompletableFuture

/** Opens completed reports through the native card and B29's Personal switcher. */
object B38CitedSourcesFixture {
    private const val QUESTION = "Which fixture records support the finding?"
    private const val GROUP_NAME = "Research · $QUESTION · sources"
    private const val CITATION_COUNT = 25
    private const val PERSONAL_CAPACITY = 24
    private const val REPORT_ID = "00000000-0000-4000-8000-000000000038"

    private enum class Scenario(val groupsEnabled: Boolean, val occupied: Int, val citationCount: Int) {
        OVERFLOW(true, PERSONAL_CAPACITY - 1, CITATION_COUNT),
        GROUPS_DISABLED(false, 1, 2),
        DISABLE_AFTER_OPEN(true, PERSONAL_CAPACITY - 2, 2),
        UNDO(true, PERSONAL_CAPACITY - 1, CITATION_COUNT),
        FULL_CAPACITY(true, PERSONAL_CAPACITY, CITATION_COUNT),
        STOPPED_REPORT(false, 1, 2),
    }

    @JvmStatic fun run(activity: MainActivity, instrumentation: Instrumentation, groupsEnabled: Boolean) =
        run(activity, instrumentation, if (groupsEnabled) Scenario.OVERFLOW else Scenario.GROUPS_DISABLED)

    @JvmStatic fun disableAfterOpen(activity: MainActivity, instrumentation: Instrumentation) =
        run(activity, instrumentation, Scenario.DISABLE_AFTER_OPEN)

    @JvmStatic fun closeAndUndo(activity: MainActivity, instrumentation: Instrumentation) =
        run(activity, instrumentation, Scenario.UNDO)

    @JvmStatic fun fullCapacity(activity: MainActivity, instrumentation: Instrumentation) =
        run(activity, instrumentation, Scenario.FULL_CAPACITY)

    @JvmStatic fun stoppedReport(activity: MainActivity, instrumentation: Instrumentation) =
        run(activity, instrumentation, Scenario.STOPPED_REPORT)

    private fun run(activity: MainActivity, instrumentation: Instrumentation, scenario: Scenario) {
        val groupsEnabled = scenario.groupsEnabled
        val citationCount = scenario.citationCount
        val stopped = scenario == Scenario.STOPPED_REPORT
        val fittingBatch = scenario == Scenario.DISABLE_AFTER_OPEN
        val paths = (1..citationCount).map { "cited-page-$it" }
        val references = paths.map { "https://reference.fixture.invalid/$it" }
        // The catalogue and book give the first and last URLs different document titles.
        val destinations = paths.mapIndexed { index, path ->
            val document = if (index == 0) "index.html" else "book.html"
            // Room deliberately redacts queries. This case verifies both persisted fitting tabs;
            // the overflow cases below still exercise query-bearing, live-only destinations.
            if (fittingBatch) "$CATALOGUE$document" else "$CATALOGUE$document?$path"
        }
        val tray = activity.researchTabTray
        val preferences = TabPreferences(activity)
        val previousGroupsPreference = preferences.tabGroupsEnabled
        val db = Room.databaseBuilder(activity, TabDatabase::class.java,
            File(activity.noBackupFilesDir, TabDatabase.FILE_NAME).absolutePath)
            .addMigrations(TabDatabase.MIGRATION_1_2).build()
        var feature: ResearchFeature? = null
        var fittingTabs = emptyMap<String, String?>()
        val openedReports = mutableListOf<String>()
        try {
            preferences.tabGroupsEnabled = groupsEnabled
            instrumentation.onUi {
                if (scenario.occupied > 1) {
                    val existing = checkNotNull(tray.tabGroups).create("Existing Personal pages", TabGroupColour.GREY)
                    val occupied = List(scenario.occupied - 1) { "${CATALOGUE}book.html?existing=$it" }
                    check(tray.openTabGroupAddresses(existing, occupied)) { "Could not seed the occupied Personal slots" }
                }

                val groups = ResearchTabGroupsAdapter(ResearchWatchTabs(activity), tray) { group, urls ->
                    check(urls == references) { "The report did not pass all validated citations to B29" }
                    val opened = tray.openTabGroupAddresses(group, destinations)
                    if (opened) activity.setContentView(activity.companion)
                    opened
                }
                val research = checkNotNull(ResearchFeature.install(
                    activity, ResearchDistribution.CANARY, privateHost = false,
                    audit = AuditDestination("b38-citations-device", NetworkAudit {}),
                    access = b38FixtureAccess(activity, paths), ownerChat = CompletedReport(references, stopped),
                    tabGroups = groups, reportHost = ResearchReaderHost { openedReports.add(it) },
                    fixtureLookup = ResearchPageLookup { url ->
                        CompletableFuture.completedFuture(ResearchDocument(url, "Public reference", "Fixture evidence"))
                    },
                ))
                feature = research
                activity.setContentView(research.watchView)
                val depth = if (citationCount > ResearchDepth.QUICK.pages) ResearchDepth.STANDARD else ResearchDepth.QUICK
                research.controller.start(ResearchRequest(
                    QUESTION, depth = depth, visibility = ResearchVisibility.BACKGROUND,
                ))
                val report = checkNotNull(research.controller.progress())
                val expectedState = if (stopped) ResearchState.STOPPED else ResearchState.DONE
                check(report.state == expectedState && report.citedUrls == references && report.readerRef == REPORT_ID) {
                    "The $expectedState report must retain all $citationCount validated citations and its Reader reference"
                }
            }
            val original = db.snapshot().tabs().associate { it.id to it.address }
            val expectedOccupied = scenario.occupied
            check(original.size == expectedOccupied) { "Expected $expectedOccupied occupied Personal slots" }

            instrumentation.onUi {
                if (stopped) {
                    val report = activity.findViewById<View>(R.id.research_report_button)
                    check(report.isShown && report.performClick()) { "A stopped run lost its Report ready shortcut" }
                    check(openedReports == listOf(REPORT_ID)) { "The stopped report did not reach Reader" }
                }
                val button = activity.findViewById<View>(R.id.research_open_sources_button)
                check(button.isShown && button.performClick()) { "Could not activate the completed report's sources" }
            }
            val group = db.snapshot().groups().single { it.name == GROUP_NAME }
            check(group.colour == TabGroupColour.PURPLE.name && group.badge == "claude")
            if (fittingBatch) {
                val opened = db.snapshot().tabs().associate { it.id to it.address }
                check(opened.size == original.size + citationCount && opened.filterKeys { it in original } == original)
                check((opened - original.keys).values.toSet() == destinations.toSet())
                fittingTabs = opened - original.keys
                preferences.tabGroupsEnabled = false
                instrumentation.onUi { tray.openTabSwitcher() }
                val lastCitation = fittingTabs.entries.single { it.value == destinations.last() }.key
                await("the last fitting citation's tab menu") {
                    instrumentation.onUi {
                        val tab = views(tray).singleOrNull { it.id == R.id.tab_switcher_tab && it.tag == lastCitation }
                            ?: return@onUi false
                        tab.requestRectangleOnScreen(Rect(0, 0, tab.width, tab.height), true)
                        tab.isShown && tab.performLongClick()
                    }
                }
                clickLabel(instrumentation, activity.getString(R.string.switcher_pin))
                check(db.snapshot().details().single { it.id == lastCitation }.pinned)
                openGroupPicker(activity, instrumentation, group.id)
            } else {
                check(db.snapshot().tabs().associate { it.id to it.address } == original) {
                    "Opening the citation list changed Personal tabs before a source was selected"
                }
            }

            if (scenario == Scenario.FULL_CAPACITY) {
                chooseCitation(activity, instrumentation, destinations, destinations.lastIndex)
                check(db.snapshot().tabs().associate { it.id to it.address } == original) {
                    "A full tray must not displace an existing Personal tab"
                }
                instrumentation.onUi {
                    check(views(tray).filterIsInstance<TextView>().any {
                        it.isShown && it.text.toString() == activity.getString(R.string.research_cited_tab_capacity)
                    }) { "The full-capacity boundary must explain how to free a slot" }
                    check(activity.findViewById<ListView>(R.id.research_cited_pages_list).isShown)
                }
                return
            }
            if (scenario == Scenario.UNDO) {
                clickLabel(instrumentation, activity.getString(R.string.research_back_to_tabs))
                closeAndUndoGroup(activity, instrumentation, db, group.id, original)
                openGroupPicker(activity, instrumentation, group.id)
            }

            chooseCitation(activity, instrumentation, destinations, destinations.lastIndex)
            await("the last citation in the real Personal browser") {
                instrumentation.onUi {
                    tray.selectedPersonalTab()?.address == destinations.last() &&
                        activity.title.toString() == "Sample book record"
                }
            }
            val expectedGroupSize = if (fittingBatch) citationCount else 1
            val viewer = assertGroupedSelection(db, group.id, original, expectedGroupSize)
            if (fittingBatch) {
                check(fittingTabs[viewer] == destinations.last())
                check(db.snapshot().tabs().associate { it.id to it.address } == original + fittingTabs) {
                    "Selecting an existing citation must preserve both fitting tabs"
                }
            }

            instrumentation.onUi { tray.openTabSwitcher() }
            if (scenario == Scenario.UNDO) {
                closeAndUndoGroup(activity, instrumentation, db, group.id, original)
            }
            openGroupPicker(activity, instrumentation, group.id)
            chooseCitation(activity, instrumentation, destinations, 0)
            val firstViewer = if (fittingBatch) fittingTabs.entries.single { it.value == destinations.first() }.key else viewer
            await("the first citation in its Personal tab") {
                instrumentation.onUi {
                    val selected = tray.selectedPersonalTab()
                    selected != null && selected.id == firstViewer && selected.address == destinations.first() &&
                        activity.title.toString() == "Lemma browser fixture"
                }
            }
            check(assertGroupedSelection(db, group.id, original, expectedGroupSize) == firstViewer)
            if (fittingBatch) check(db.snapshot().tabs().associate { it.id to it.address } == original + fittingTabs)
            check(preferences.tabGroupsEnabled == (groupsEnabled && !fittingBatch))
        } finally {
            try {
                instrumentation.onUi { feature?.close() }
            } finally {
                db.close()
                preferences.tabGroupsEnabled = previousGroupsPreference
            }
        }
    }

    private class CompletedReport(private val references: List<String>, private val stopped: Boolean) : ResearchContractHost {
        override fun start(mode: ResearchStart, seedUrl: String?, run: Map<String, Any>, updates: ResearchContractUpdates) {
            val sources = references.map { url ->
                check(updates.addSource(url).getNow(null)?.source?.status == ResearchSourceStatus.READ) {
                    "The fixture's citation was not approved and cached: $url"
                }
                mapOf("url" to url, "title" to "Public reference", "used_for" to "Cited evidence", "status" to "read",
                    "quotes" to listOf(mapOf("text" to "Fixture evidence", "fragment" to "#:~:text=Fixture%20evidence")))
            }
            check(updates.accept(run + mapOf("state" to if (stopped) "stopped" else "done", "sources" to sources,
                "report" to mapOf("reader_ref" to REPORT_ID, "format" to "markdown"))))
        }

        override fun pause(runId: String) = Unit
        override fun resume(runId: String) = Unit
        override fun stop(runId: String) = Unit
        override fun sourceAdded(runId: String, source: ResearchSourceRead) = Unit
        override fun siteSkipped(runId: String, origin: String) = Unit
    }

    private fun assertGroupedSelection(
        db: TabDatabase, groupId: String, original: Map<String, String?>, expectedGroupSize: Int,
    ): String {
        val snapshot = db.snapshot()
        val selected = checkNotNull(snapshot.status()).selected
        val tabs = snapshot.tabs().associate { it.id to it.address }
        check(tabs.size == original.size + expectedGroupSize && selected !in original &&
            tabs.filterKeys { it in original } == original) {
            "Opening a citation must preserve existing Personal tabs and reuse its group's slots"
        }
        val members = snapshot.details().filter { it.groupId == groupId }.map { it.id }
        check(members.size == expectedGroupSize && selected in members && members.none { it in original }) {
            "The selected Personal tab must be the actual B29 group member"
        }
        return selected
    }

    private fun openGroupPicker(activity: MainActivity, instrumentation: Instrumentation, groupId: String) {
        await("the cited group in the B29 switcher") {
            instrumentation.onUi {
                val name = views(activity.researchTabTray).singleOrNull {
                    it.id == R.id.tab_switcher_group && it.tag == groupId
                } ?: return@onUi false
                val card = name.parent?.parent as? View ?: return@onUi false
                val button = card.findViewById<View>(R.id.research_cited_pages_button)
                if (button == null || !button.isShown || !button.isLaidOut) return@onUi false
                button.requestRectangleOnScreen(Rect(0, 0, button.width, button.height), true)
                button.getGlobalVisibleRect(Rect()) && button.performClick()
            }
        }
    }

    private fun closeAndUndoGroup(
        activity: MainActivity, instrumentation: Instrumentation, db: TabDatabase,
        groupId: String, original: Map<String, String?>,
    ) {
        val before = db.snapshot().tabs().associate { it.id to it.address }
        await("the cited group's Close menu") {
            instrumentation.onUi {
                val card = views(activity.researchTabTray).singleOrNull {
                    it.id == R.id.tab_switcher_group && it.tag == groupId
                } ?: return@onUi false
                card.requestRectangleOnScreen(Rect(0, 0, card.width, card.height), true)
                card.isShown && card.performClick()
            }
        }
        clickLabel(instrumentation, activity.getString(R.string.switcher_close_group))
        check(db.snapshot().groups().none { it.id == groupId })
        check(db.snapshot().tabs().associate { it.id to it.address } == original)
        instrumentation.onUi {
            val undo = activity.findViewById<View>(R.id.tab_switcher_undo)
            check(undo.isShown && undo.performClick())
        }
        check(db.snapshot().groups().any { it.id == groupId })
        check(db.snapshot().tabs().associate { it.id to it.address } == before)
    }

    private fun clickLabel(instrumentation: Instrumentation, label: String) {
        await(label) {
            val root = instrumentation.uiAutomation.rootInActiveWindow ?: return@await false
            val queue = java.util.ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
            while (queue.isNotEmpty()) {
                val node = queue.removeFirst()
                if (node.isVisibleToUser && (node.text?.toString() == label || node.contentDescription?.toString() == label)) {
                    var target: AccessibilityNodeInfo? = node
                    repeat(4) {
                        if (target?.isClickable == true && target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) {
                            return@await true
                        }
                        target = target?.parent
                    }
                }
                for (index in 0 until node.childCount) node.getChild(index)?.let(queue::addLast)
            }
            false
        }
        instrumentation.waitForIdleSync()
    }

    private fun chooseCitation(activity: MainActivity, instrumentation: Instrumentation, addresses: List<String>, index: Int) {
        await("the B29 citation list") {
            instrumentation.onUi {
                val list = activity.findViewById<ListView>(R.id.research_cited_pages_list) ?: return@onUi false
                if (!list.isShown || !list.isLaidOut) return@onUi false
                val rendered = List(list.adapter.count) { list.adapter.getItem(it).toString() }
                check(rendered == addresses) { "The B29 picker must expose every citation in report order" }
                list.setSelection(index)
                true
            }
        }
        await("citation ${addresses[index]} in the B29 list") {
            instrumentation.onUi {
                val list = activity.findViewById<ListView>(R.id.research_cited_pages_list) ?: return@onUi false
                val child = list.getChildAt(index - list.firstVisiblePosition) ?: return@onUi false
                list.performItemClick(child, index, list.adapter.getItemId(index))
            }
        }
    }

    private fun views(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(views(view.getChildAt(index)))
    }

    private fun await(label: String, predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 8_000L
        while (!predicate()) {
            check(SystemClock.elapsedRealtime() < deadline) { "Timed out waiting for $label" }
            SystemClock.sleep(50)
        }
    }
}
