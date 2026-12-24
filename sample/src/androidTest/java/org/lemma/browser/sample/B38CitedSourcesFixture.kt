// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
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

    @JvmStatic fun run(activity: MainActivity, instrumentation: Instrumentation, groupsEnabled: Boolean) {
        val citationCount = if (groupsEnabled) CITATION_COUNT else 2
        val paths = (1..citationCount).map { "cited-page-$it" }
        val references = paths.map { "https://reference.fixture.invalid/$it" }
        // The catalogue and book give the first and last URLs different document titles.
        val destinations = paths.mapIndexed { index, path ->
            val document = if (index == 0) "index.html" else "book.html"
            "$CATALOGUE$document?$path"
        }
        val tray = activity.researchTabTray
        val preferences = TabPreferences(activity)
        val previousGroupsPreference = preferences.tabGroupsEnabled
        val db = Room.databaseBuilder(activity, TabDatabase::class.java,
            File(activity.noBackupFilesDir, TabDatabase.FILE_NAME).absolutePath)
            .addMigrations(TabDatabase.MIGRATION_1_2, TabDatabase.MIGRATION_2_3, TabDatabase.MIGRATION_3_4).build()
        var feature: ResearchFeature? = null
        try {
            preferences.tabGroupsEnabled = groupsEnabled
            instrumentation.onUi {
                if (groupsEnabled) {
                    val existing = checkNotNull(tray.tabGroups).create("Existing Personal pages", TabGroupColour.GREY)
                    val occupied = List(PERSONAL_CAPACITY - 2) { "${CATALOGUE}book.html?existing=$it" }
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
                    access = b38FixtureAccess(activity, paths), ownerChat = CompletedReport(references),
                    tabGroups = groups, reportHost = ResearchReaderHost {},
                    fixtureLookup = ResearchPageLookup { url ->
                        CompletableFuture.completedFuture(ResearchDocument(url, "Public reference", "Fixture evidence"))
                    },
                ))
                feature = research
                activity.setContentView(research.watchView)
                val depth = if (groupsEnabled) ResearchDepth.STANDARD else ResearchDepth.QUICK
                research.controller.start(ResearchRequest(
                    QUESTION, depth = depth, visibility = ResearchVisibility.BACKGROUND,
                ))
                val report = checkNotNull(research.controller.progress())
                check(report.state == ResearchState.DONE && report.citedUrls == references) {
                    "The completed report must contain all $citationCount validated citations"
                }
            }
            val original = db.snapshot().tabs().associate { it.id to it.address }
            val expectedOccupied = if (groupsEnabled) PERSONAL_CAPACITY - 1 else 1
            check(original.size == expectedOccupied) { "Expected $expectedOccupied occupied Personal slots" }

            instrumentation.onUi {
                val button = activity.findViewById<View>(R.id.research_open_sources_button)
                check(button.isShown && button.performClick()) { "Could not activate the completed report's sources" }
            }
            val group = db.snapshot().groups().single { it.name == GROUP_NAME }
            check(group.colour == TabGroupColour.PURPLE.name && group.badge == "claude")
            check(db.snapshot().tabs().associate { it.id to it.address } == original) {
                "Opening the citation list changed Personal tabs before a source was selected"
            }

            chooseCitation(activity, instrumentation, destinations, destinations.lastIndex)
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
                    val button = tray.findViewById<View>(R.id.research_cited_pages_button)
                    if (card == null || button == null || !button.isShown || !button.isLaidOut) return@onUi false
                    button.requestRectangleOnScreen(Rect(0, 0, button.width, button.height), true)
                    button.getGlobalVisibleRect(Rect()) && button.performClick()
                }
            }
            chooseCitation(activity, instrumentation, destinations, 0)
            await("the first citation in the same Personal tab") {
                instrumentation.onUi {
                    val selected = tray.selectedPersonalTab()
                    selected != null && selected.id == viewer && selected.address == destinations.first() &&
                        activity.title.toString() == "Lemma browser fixture"
                }
            }
            check(assertGroupedSelection(db, group.id, original) == viewer)
            check(preferences.tabGroupsEnabled == groupsEnabled)
        } finally {
            try {
                instrumentation.onUi { feature?.close() }
            } finally {
                db.close()
                preferences.tabGroupsEnabled = previousGroupsPreference
            }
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
        check(tabs.size == original.size + 1 && selected !in original && tabs - selected == original) {
            "Opening a citation must use one slot without displacing an existing Personal tab"
        }
        check(snapshot.details().filter { it.groupId == groupId }.map { it.id } == listOf(selected)) {
            "The selected Personal tab must be the actual B29 group member"
        }
        return selected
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
