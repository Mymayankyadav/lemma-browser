// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import org.lemma.browser.shell.companion.CompanionBrowser
import org.lemma.browser.shell.companion.CompanionHost
import org.lemma.browser.shell.companion.drive.*
import org.lemma.browser.shell.omnibox.BrowserChromePreferences

internal fun b50Views(view: View): Sequence<View> = sequence {
    yield(view)
    if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(b50Views(view.getChildAt(i)))
}
internal fun b50Labels(view: View) = b50Views(view).filterIsInstance<TextView>().map { it.text.toString() }.toList()
internal fun b50Button(view: View, label: String) = b50Views(view).filterIsInstance<Button>().single { it.text.toString() == label }
internal fun b50Context(base: Context, width: Int, font: Float): Context = base.createConfigurationContext(
    Configuration(base.resources.configuration).apply { screenWidthDp = width; smallestScreenWidthDp = width; fontScale = font })
internal fun b50Layout(view: View, width: Int) {
    val px = (view.resources.displayMetrics.density * width).toInt()
    view.measure(View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec((view.resources.displayMetrics.density * 700).toInt(), View.MeasureSpec.AT_MOST))
    view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    check(view.measuredWidth == px)
}
internal open class B50FixtureHost : DriveTaskHost {
    val task = DriveTaskRef("fixture-task")
    val decisions = mutableListOf<Triple<DecisionRef, Int, Boolean>>()
    val joins = mutableListOf<Pair<JoinRef, Boolean>>()
    val appointments = mutableListOf<Pair<NominationRef, Boolean>>()
    val cases = mutableListOf<CaseRef>()
    val local = mutableListOf<CaseRef>()
    val inbox = mutableListOf<DecisionRef>()
    val messages = mutableListOf<Triple<String, List<ParticipantRef>, String?>>()
    override fun createTask(draft: DriveTaskDraft, done: (DriveTaskRef?) -> Unit): Unit = error("Unexpected create")
    override fun stageFile(task: DriveTaskRef, uri: Uri, access: FileAccess, done: (StagedFile?) -> Unit) = error("Unexpected stage")
    override fun send(task: DriveTaskRef, text: String, to: List<ParticipantRef>, answerTo: String?) {
        check(task == this.task); messages += Triple(text, to, answerTo)
    }
    override fun decide(request: DecisionRef, revision: Int, allow: Boolean, done: (DecisionOutcome) -> Unit) {
        decisions += Triple(request, revision, allow); done(DecisionOutcome.ACCEPTED)
    }
    override fun confirmParticipant(join: JoinRef, allow: Boolean, done: (DecisionOutcome) -> Unit) {
        joins += join to allow; done(DecisionOutcome.ACCEPTED)
    }
    override fun revokeParticipant(participant: ParticipantRef): Unit = error("Unexpected revoke")
    override fun confirmAppointment(nomination: NominationRef, allow: Boolean, done: (DecisionOutcome) -> Unit) {
        appointments += nomination to allow; done(DecisionOutcome.ACCEPTED)
    }
    override fun releaseCase(case: CaseRef, done: (DecisionOutcome) -> Unit) {
        cases += case; done(DecisionOutcome.ACCEPTED)
    }
    override fun handleCaseMyself(case: CaseRef) { local += case }
    override fun openInInbox(request: DecisionRef) { inbox += request }
}

/** Mount the production task pane, including its periodic reads of the authenticated host. */
internal fun b50WithTask(
    test: Instrumentation,
    activity: MainActivity,
    host: B50FixtureHost,
    snapshot: () -> DriveTaskSnapshot,
    workflows: DriveWorkflowHost? = null,
    exercise: (CompanionBrowser) -> Unit,
) {
    val prefs = BrowserChromePreferences(activity)
    val previous = B34CompanionFixture.onUi(test) { prefs.v12Look.also { prefs.v12Look = true } }
    val binding = DriveTaskCompanionHost(host, snapshot, { error("Unexpected stop") },
        { error("Unexpected file chooser") }, {}, enabled = true)
    workflows?.let { binding.bindWorkflows(it) }
    var opened: CompanionBrowser? = null
    try {
        val wrapper = B34CompanionFixture.onUi(test) {
            activity.companion.close()
            CompanionBrowser.personal(activity, "about:blank", CompanionHost(driveTasks = binding)).also {
                opened = it
                activity.setContentView(it)
                it.open()
            }
        }
        exercise(wrapper)
    } finally {
        B34CompanionFixture.onUi(test) {
            try { opened?.close() } finally { prefs.v12Look = previous }
        }
    }
}

internal fun b50Await(test: Instrumentation, description: String, condition: () -> Boolean) {
    val deadline = SystemClock.elapsedRealtime() + 15_000
    do {
        if (B34CompanionFixture.onUi(test, condition)) return
        SystemClock.sleep(35)
    } while (SystemClock.elapsedRealtime() < deadline)
    error("Timed out awaiting $description")
}
