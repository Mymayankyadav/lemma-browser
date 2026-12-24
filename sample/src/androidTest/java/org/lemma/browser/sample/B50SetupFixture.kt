// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.view.inspector.WindowInspector
import org.lemma.browser.shell.companion.CompanionBrowser
import org.lemma.browser.shell.companion.CompanionHost
import org.lemma.browser.shell.companion.drive.DriveTaskCompanionHost
import org.lemma.browser.shell.companion.drive.DriveTaskSnapshot
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import org.lemma.browser.shell.companion.DriveTaskHeaderState
import org.lemma.browser.shell.companion.driveTaskHeader
import org.lemma.browser.shell.companion.drive.CaseRef
import org.lemma.browser.shell.companion.drive.DecisionOutcome
import org.lemma.browser.shell.companion.drive.DecisionRef
import org.lemma.browser.shell.companion.drive.DriveTaskDraft
import org.lemma.browser.shell.companion.drive.DriveTaskFile
import org.lemma.browser.shell.companion.drive.DriveTaskHost
import org.lemma.browser.shell.companion.drive.DriveTaskRef
import org.lemma.browser.shell.companion.drive.DriveTaskSetup
import org.lemma.browser.shell.companion.drive.FileAccess
import org.lemma.browser.shell.companion.drive.JoinRef
import org.lemma.browser.shell.companion.drive.NominationRef
import org.lemma.browser.shell.companion.drive.ParticipantRef
import org.lemma.browser.shell.companion.drive.ResearchReport
import org.lemma.browser.shell.companion.drive.ResearchReportCard
import org.lemma.browser.shell.companion.drive.StagedFile
import org.lemma.browser.shell.companion.drive.TaskFilesList
import java.time.Instant

/** Exercises the real native setup and header views with a synthetic trusted host. */
class B50SetupFixture : GuardedBrowserFixtureTest() {
    fun testCompanionRunAndAccessibleLayouts() {
        B56WorkflowSurface.exercise(getActivity(), instrumentation)
    }

    fun testApprovedFileOnBoundHttpsField() {
        B50ApprovedFileFixture.exercise(getActivity(), instrumentation)
    }

    fun testPreparationAndHeaderAtPhoneTabletAndLargeText() {
        for ((width, scale) in listOf(320 to 1f, 800 to 1f, 320 to 2f)) {
            val host = SetupHost()
            val result = mutableListOf<StagedFile>()
            lateinit var root: View
            lateinit var context: Context
            var created = 0
            var settings = 0
            instrumentation.runOnMainSync {
                val base = instrumentation.targetContext
                val config = Configuration(base.resources.configuration).apply {
                    screenWidthDp = width
                    smallestScreenWidthDp = width
                    fontScale = scale
                }
                context = base.createConfigurationContext(config)
                root = DriveTaskSetup.view(context, host, { callback ->
                    callback(DriveTaskFile(Uri.parse("content://fixture/transcript.pdf"), "transcript.pdf", 42))
                }, { settings++ }) { task, staged, failed ->
                    check(task == host.task && failed == 0)
                    result.addAll(staged)
                    created++
                }
                val widthPx = (width * context.resources.displayMetrics.density).toInt()
                root.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec((600 * context.resources.displayMetrics.density).toInt(), View.MeasureSpec.EXACTLY))
                root.layout(0, 0, root.measuredWidth, root.measuredHeight)
                check(root.measuredWidth == widthPx)
                check(labels(root).containsAll(listOf("New task", "TASK", "SHOW CLAUDE",
                    "Research in chat · Public brief only", "TEMPORARY FILES",
                    "Files expire in 24 hours. You decide what goes to each site.")))
                check(!button(root, "Create task").isEnabled)
                check(button(root, "View settings").performClick())
                check(settings == 1)
                descendants(root).filterIsInstance<EditText>().first().setText("a".repeat(501))
                check(!button(root, "Create task").isEnabled)
                descendants(root).filterIsInstance<EditText>().first().setText("Prepare application")
                descendants(root).filterIsInstance<EditText>().last().setText("Public sources only")
                check(button(root, "Add file or photo").performClick())
                check(host.drafts.isEmpty() && host.stages.isEmpty())
            }
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                check("transcript.pdf · 42 bytes" in labels(root))
                check(button(root, "Upload only").performClick())
                check(button(root, "Main can read").isEnabled)
                check(host.drafts.isEmpty() && host.stages.isEmpty())
                check(button(root, "Create task").performClick())
                check(!button(root, "Create task").isEnabled)
            }
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                check(host.drafts.single().goal == "Prepare application")
                check(host.drafts.single().publicBrief == "Public sources only")
                check(host.stages.single() == (host.task to FileAccess.MAIN_CAN_READ))
                check(created == 1 && result.size == 1)
                check(!button(root, "Create task").isEnabled)
                var stops = 0
                val header = driveTaskHeader(context, "Application", DriveTaskHeaderState.Planning) { stops++ }
                check(labels(header).containsAll(listOf("Application", "Planning · No active Drive session")))
                val stop = descendants(header).filterIsInstance<Button>().single()
                check(stop.performClick() && stops == 1 && !stop.isEnabled)
                val paused = driveTaskHeader(context, "Application", DriveTaskHeaderState.PausedTabs(4, 3)) { }
                check("Paused · 4 tabs · 3 private" in labels(paused))
                val decision = driveTaskHeader(context, "Application", DriveTaskHeaderState.PausedDecisions(1)) { }
                check("Paused · 1 decision waiting" in labels(decision))
                val report = ResearchReportCard.view(context, ResearchReport("Main", "Public brief", 20, 9))
                check(labels(report).containsAll(listOf("Reported sources 20 pages, 9 sites", "Drive tabs opened 0",
                    "Files sent to researcher None", "Source counts come from the chat. Lemma has not opened those pages.")))
                check("Saved by you · 23 hours left" in labels(TaskFilesList.view(context, result, host.now)))
                check(labels(TaskFilesList.view(context, result, host.now.plusSeconds(24 * 3600))).isEmpty())
            }
        }
    }

    fun testProductionCompanionMenuAndPlanningStop() {
        val test = instrumentation
        val activity = getActivity()
        val prefs = BrowserChromePreferences(activity)
        val old = B34CompanionFixture.onUi(test) { prefs.v12Look.also { prefs.v12Look = true } }
        var snapshot: DriveTaskSnapshot? = null
        var stopped: DriveTaskRef? = null
        var created = 0
        val host = object : B50FixtureHost() {
            override fun createTask(draft: DriveTaskDraft, done: (DriveTaskRef?) -> Unit) {
                check(draft.goal == "Prepare my application")
                created++
                snapshot = DriveTaskSnapshot(task, draft.title, DriveTaskHeaderState.Planning)
                done(task)
            }
        }
        val binding = DriveTaskCompanionHost(host, { snapshot }, { ref ->
            check(ref == host.task)
            stopped = ref
            snapshot = null
        }, { error("Unexpected file chooser") }, {}, enabled = true)
        // Include hidden descendants, as the live drawing and capture route does.
        fun attachment(root: View) = descendants(root).single { it.contentDescription == "Add context" }
        val wrapper = B34CompanionFixture.onUi(test) {
            check(attachment(activity.companion).isClickable)
            activity.companion.close()
            CompanionBrowser.personal(activity, "about:blank", CompanionHost(driveTasks = binding))
                .also { activity.setContentView(it); it.open() }
        }
        fun await(condition: () -> Boolean) = awaitTrue { B34CompanionFixture.onUi(test, condition) }
        try {
            await { described(wrapper, "Add context") != null }
            val add = B34CompanionFixture.onUi(test) {
                val control = attachment(wrapper)
                repeat(2) {
                    check(wrapper.hide())
                    check(attachment(wrapper) === control && !control.isShown)
                    wrapper.open()
                    check(attachment(wrapper) === control && control.isShown)
                }
                control
            }
            B34CompanionFixture.onUi(test) {
                check(checkNotNull(described(wrapper, "Add context")).performClick())
                check(created == 0)
            }
            chooseRoute { check(created == 0) }
            B34CompanionFixture.onUi(test) {
                val root = checkNotNull(setupRoot())
                descendants(root).filterIsInstance<EditText>().first().setText("Prepare my application")
                check(button(root, "Create task").performClick())
            }
            await { "Planning · No active Drive session" in labels(wrapper) && created == 1 }
            B34CompanionFixture.onUi(test) {
                check(attachment(wrapper) === add && !add.isShown)
                val stop = descendants(wrapper).filterIsInstance<Button>().single { it.isShown && it.text.toString() == "Stop" }
                check(stop.performClick() && stopped == host.task && snapshot == null)
            }
            await { "Planning · No active Drive session" !in labels(wrapper) }
            B34CompanionFixture.onUi(test) { check(attachment(wrapper) === add && add.isShown) }
        } finally {
            B34CompanionFixture.onUi(test) { wrapper.close(); prefs.v12Look = old }
        }
    }

    /** The file picker is another activity. It covers the sheet, and every other way of leaving still closes it. */
    fun testOnlyTheFilePickerKeepsTheNewTaskSheet() {
        val test = instrumentation
        val activity = getActivity()
        val prefs = BrowserChromePreferences(activity)
        val old = B34CompanionFixture.onUi(test) { prefs.v12Look.also { prefs.v12Look = true } }
        fun leave() = activity.startActivity(Intent(Settings.ACTION_SETTINGS))
        fun awaitAway() = awaitTrue { test.uiAutomation.rootInActiveWindow?.packageName?.toString() == "com.android.settings" }
        fun back() = test.uiAutomation.executeShellCommand("input keyevent KEYCODE_BACK").use { }
        var answer: ((DriveTaskFile?) -> Unit)? = null
        val binding = DriveTaskCompanionHost(B50FixtureHost(), { null }, { error("Unexpected stop") },
            { done -> answer = done; leave() }, {}, enabled = true)
        val wrapper = B34CompanionFixture.onUi(test) {
            activity.companion.close()
            CompanionBrowser.personal(activity, "about:blank", CompanionHost(driveTasks = binding))
                .also { activity.setContentView(it); it.open() }
        }
        fun openSheet(): View {
            awaitTrue { B34CompanionFixture.onUi(test) { described(wrapper, "Add context")?.performClick() == true } }
            chooseRoute {}
            return B34CompanionFixture.onUi(test) { checkNotNull(setupRoot()) }
        }
        try {
            val sheet = openSheet()
            B34CompanionFixture.onUi(test) {
                descendants(sheet).filterIsInstance<EditText>().first().setText("Prepare my application")
                check(button(sheet, "Add file or photo").performClick())
            }
            awaitAway()
            // The browser checks its visibility four times a second.
            SystemClock.sleep(1_000)
            B34CompanionFixture.onUi(test) {
                check(sheet.isAttachedToWindow)
                checkNotNull(answer)(DriveTaskFile(Uri.parse("content://fixture/transcript.pdf"), "transcript.pdf", 42))
            }
            back()
            awaitTrue { B34CompanionFixture.onUi(test) { sheet.hasWindowFocus() && "transcript.pdf · 42 bytes" in labels(sheet) } }
            SystemClock.sleep(1_000)
            B34CompanionFixture.onUi(test) {
                check(setupRoot() === sheet && button(sheet, "Create task").isEnabled)
                check(descendants(sheet).filterIsInstance<EditText>().first().text.toString() == "Prepare my application")
                leave()
            }
            awaitAway()
            awaitTrue { B34CompanionFixture.onUi(test) { !sheet.isAttachedToWindow } }
            back()
            awaitTrue { B34CompanionFixture.onUi(test) { activity.hasWindowFocus() } }
            check(B34CompanionFixture.onUi(test) { setupRoot() } == null)
        } finally {
            B34CompanionFixture.onUi(test) { wrapper.close(); prefs.v12Look = old }
        }
    }

    private fun awaitTrue(condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        do {
            if (condition()) return
            SystemClock.sleep(35)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Expected native task surface did not appear")
    }

    private fun chooseRoute(checked: () -> Unit) {
        val route = "Prepare a task or work in a tab"
        awaitTrue { B34CompanionFixture.onUi(instrumentation) { WindowInspector.getGlobalWindowViews().any { described(it, route) != null } } }
        B34CompanionFixture.onUi(instrumentation) {
            val row = WindowInspector.getGlobalWindowViews().firstNotNullOf { described(it, route) }
            check(row.performClick())
            checked()
        }
        awaitTrue { B34CompanionFixture.onUi(instrumentation) { setupRoot() != null } }
    }

    private fun described(root: View, label: String) =
        descendants(root).firstOrNull { it.isShown && it.isClickable && it.contentDescription?.toString() == label }
    private fun setupRoot() = WindowInspector.getGlobalWindowViews().firstOrNull { root ->
        descendants(root).filterIsInstance<Button>().any { it.isShown && it.text.toString() == "Create task" }
    }
    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }
    private fun labels(view: View) = descendants(view).filterIsInstance<TextView>().map { it.text.toString() }.toList()
    private fun button(view: View, text: String) = descendants(view).filterIsInstance<Button>().single { it.text.toString() == text }

    private class SetupHost : DriveTaskHost {
        val now = Instant.parse("2026-12-14T00:00:00Z")
        val task = DriveTaskRef("synthetic-task")
        val drafts = mutableListOf<DriveTaskDraft>()
        val stages = mutableListOf<Pair<DriveTaskRef, FileAccess>>()
        override fun createTask(draft: DriveTaskDraft, done: (DriveTaskRef?) -> Unit) {
            drafts.add(draft)
            done(task)
        }
        override fun stageFile(task: DriveTaskRef, uri: Uri, access: FileAccess, done: (StagedFile?) -> Unit) {
            check(uri == Uri.parse("content://fixture/transcript.pdf"))
            stages.add(task to access)
            done(StagedFile("file-1", "transcript.pdf", 1, 42, access, "you", now.plusSeconds(23 * 3600)))
        }
        override fun send(task: DriveTaskRef, text: String, to: List<ParticipantRef>, answerTo: String?) = error("Unexpected send")
        override fun decide(request: DecisionRef, revision: Int, allow: Boolean, done: (DecisionOutcome) -> Unit) = error("Unexpected decision")
        override fun confirmParticipant(join: JoinRef, allow: Boolean, done: (DecisionOutcome) -> Unit) = error("Unexpected join")
        override fun revokeParticipant(participant: ParticipantRef) = error("Unexpected revoke")
        override fun confirmAppointment(nomination: NominationRef, allow: Boolean, done: (DecisionOutcome) -> Unit) = error("Unexpected appointment")
        override fun releaseCase(case: CaseRef, done: (DecisionOutcome) -> Unit) = error("Unexpected case")
        override fun handleCaseMyself(case: CaseRef) = error("Unexpected case")
        override fun openInInbox(request: DecisionRef) = error("Unexpected Inbox")
    }
}
