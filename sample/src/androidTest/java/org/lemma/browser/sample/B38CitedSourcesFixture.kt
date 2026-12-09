// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.room.Room
import org.lemma.browser.guard.AuditDestination
import org.lemma.browser.guard.NetworkAudit
import org.lemma.browser.shell.R
import org.lemma.browser.shell.TabGroupColour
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

/** Opens a completed Standard report through the native card and B29's Personal switcher. */
object B38CitedSourcesFixture {
    private const val QUESTION = "Which fixture records support the finding?"
    private const val GROUP_NAME = "Research · $QUESTION · sources"
    private const val CITATION_COUNT = 25
    private const val PERSONAL_CAPACITY = 24

    @JvmStatic fun run(activity: MainActivity, instrumentation: Instrumentation) {
        val paths = (1..CITATION_COUNT).map { "cited-page-$it" }
        val references = paths.map { "https://reference.fixture.invalid/$it" }
        // The catalogue and book give the first and last URLs different document titles.
        val destinations = paths.mapIndexed { index, path ->
            val document = if (index == 0) "index.html" else "book.html"
            "$CATALOGUE$document?$path"
        }
        val tray = activity.researchTabTray
        val db = Room.databaseBuilder(activity, TabDatabase::class.java,
            File(activity.noBackupFilesDir, TabDatabase.FILE_NAME).absolutePath)
            .addMigrations(TabDatabase.MIGRATION_1_2).build()
        var feature: ResearchFeature? = null
        try {
            instrumentation.onUi {
                val existing = checkNotNull(tray.tabGroups).create("Existing Personal pages", TabGroupColour.GREY)
                val occupied = List(PERSONAL_CAPACITY - 2) { "${CATALOGUE}book.html?existing=$it" }
                check(tray.openTabGroupAddresses(existing, occupied)) { "Could not seed the occupied Personal slots" }

                val groups = ResearchTabGroupsAdapter(ResearchWatchTabs(activity), tray) { group, urls ->
                    check(urls == references) { "The report did not pass all validated citations to B29" }
                    val opened = tray.openTabGroupAddresses(group, destinations)
                    if (opened) activity.setContentView(tray)
                    opened
                }
                val research = checkNotNull(ResearchFeature.install(
                    activity, ResearchDistribution.CANARY, privateHost = false,
                    audit = AuditDestination("b38-citations-device", NetworkAudit {}),
                    access = b38FixtureAccess(activity, paths), ownerChat = CompletedReport(references),
                    tabGroups = groups, reportHost = ResearchReaderHost {},
                    fixtureLookup = ResearchPageLookup { url ->
                        CompletableFuture.completedFuture(ResearchDocument(url, "Public reference", "Fixture evidence"))
                    },
                ))
                feature = research
                activity.setContentView(research.watchView)
                research.controller.start(ResearchRequest(
                    QUESTION, depth = ResearchDepth.STANDARD, visibility = ResearchVisibility.BACKGROUND,
                ))
                val report = checkNotNull(research.controller.progress())
                check(report.state == ResearchState.DONE && report.citedUrls == references) {
                    "The completed report must contain all $CITATION_COUNT validated citations"
                }
            }
            val original = db.snapshot().tabs().associate { it.id to it.address }
            check(original.size == PERSONAL_CAPACITY - 1) { "The test requires one unoccupied Personal slot" }

            instrumentation.onUi {
                val button = activity.findViewById<View>(R.id.research_open_sources_button)
                check(button.isShown && button.performClick()) { "Could not activate the completed report's sources" }
            }
            val group = db.snapshot().groups().single { it.name == GROUP_NAME }
            check(group.colour == TabGroupColour.PURPLE.name && group.badge == "claude")
            check(db.snapshot().tabs().associate { it.id to it.address } == original) {
                "Opening the citation list changed Personal tabs before a source was selected"
            }

            chooseCitation(instrumentation, destinations.last())
            await("the last citation in the real Personal browser") {
                instrumentation.onUi {
                    tray.selectedPersonalTab()?.address == destinations.last() &&
                        activity.title.toString() == "Sample book record"
                }
            }
            val viewer = assertGroupedSelection(db, group.id, original)

            instrumentation.onUi { tray.openTabSwitcher() }
            await("the cited group in the B29 switcher") {
                instrumentation.onUi {
                    val card = views(tray).singleOrNull { it.id == R.id.tab_switcher_group && it.tag == group.id }
                    if (card == null || !card.isShown || !card.isLaidOut) return@onUi false
                    card.requestRectangleOnScreen(Rect(0, 0, card.width, card.height), true)
                    card.getGlobalVisibleRect(Rect()) && card.performClick()
                }
            }
            await("the group's Cited pages action") {
                val root = instrumentation.uiAutomation.rootInActiveWindow ?: return@await false
                root.clickText("Cited pages")
            }
            chooseCitation(instrumentation, destinations.first())
            await("the first citation in the same Personal tab") {
                instrumentation.onUi {
                    val selected = tray.selectedPersonalTab()
                    selected != null && selected.id == viewer && selected.address == destinations.first() &&
                        activity.title.toString() == "Lemma browser fixture"
                }
            }
            check(assertGroupedSelection(db, group.id, original) == viewer)
        } finally {
            try { instrumentation.onUi { feature?.close() } } finally { db.close() }
        }
    }

    private class CompletedReport(private val references: List<String>) : ResearchContractHost {
        override fun start(mode: ResearchStart, seedUrl: String?, run: Map<String, Any>, updates: ResearchContractUpdates) {
            val sources = references.map { url ->
                check(updates.addSource(url).getNow(null)?.source?.status == ResearchSourceStatus.READ) {
                    "The fixture's citation was not approved and cached: $url"
                }
                mapOf("url" to url, "title" to "Public reference", "used_for" to "Cited evidence", "status" to "read",
                    "quotes" to listOf(mapOf("text" to "Fixture evidence", "fragment" to "#:~:text=Fixture%20evidence")))
            }
            check(updates.accept(run + mapOf("state" to "done", "sources" to sources,
                "report" to mapOf("reader_ref" to "00000000-0000-4000-8000-000000000038", "format" to "markdown"))))
        }

        override fun pause(runId: String) = Unit
        override fun resume(runId: String) = Unit
        override fun stop(runId: String) = Unit
        override fun sourceAdded(runId: String, source: ResearchSourceRead) = Unit
        override fun siteSkipped(runId: String, origin: String) = Unit
    }

    private fun assertGroupedSelection(db: TabDatabase, groupId: String, original: Map<String, String?>): String {
        val snapshot = db.snapshot()
        val selected = checkNotNull(snapshot.status()).selected
        val tabs = snapshot.tabs().associate { it.id to it.address }
        check(tabs.size == PERSONAL_CAPACITY && selected !in original && tabs - selected == original) {
            "Opening a citation must use one slot without displacing an existing Personal tab"
        }
        check(snapshot.details().filter { it.groupId == groupId }.map { it.id } == listOf(selected)) {
            "The selected Personal tab must be the actual B29 group member"
        }
        return selected
    }

    private fun chooseCitation(instrumentation: Instrumentation, address: String) {
        await("citation $address in the $CITATION_COUNT-row list") {
            val root = instrumentation.uiAutomation.rootInActiveWindow ?: return@await false
            val list = accessibilityNodes(root).firstOrNull { it.collectionInfo?.rowCount == CITATION_COUNT }
                ?: return@await false
            if (list.clickText(address)) return@await true
            list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            false
        }
    }

    private fun AccessibilityNodeInfo.clickText(text: String): Boolean =
        findAccessibilityNodeInfosByText(text).any { node ->
            node.isVisibleToUser && node.text?.toString() == text &&
                generateSequence(node) { it.parent }.firstOrNull { it.isClickable }
                    ?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }

    private fun accessibilityNodes(node: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
        yield(node)
        for (index in 0 until node.childCount) node.getChild(index)?.let { yieldAll(accessibilityNodes(it)) }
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
