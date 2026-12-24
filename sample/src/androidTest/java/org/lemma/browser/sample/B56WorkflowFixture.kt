// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.content.Context
import android.content.res.Configuration
import android.view.View
import android.widget.CheckBox
import android.widget.TextView
import java.util.concurrent.CompletableFuture
import org.lemma.browser.agent.AndroidDriveScheduler
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.DriveState
import org.lemma.browser.approvals.DriveChrome
import org.lemma.browser.approvals.LemmaTokens
import org.lemma.browser.shell.companion.DriveTaskHeaderState
import org.lemma.browser.shell.companion.drive.*
import org.lemma.browser.shell.profiles.TabProfileKind
import org.lemma.browser.shell.omnibox.BrowserChromePreferences

class B56WorkflowFixture : B56WorkflowContractTest()

/** Exercise the same mounted Companion as B50, including retained controls during live changes. */
internal object B56WorkflowSurface {
    fun exercise(activity: MainActivity, test: Instrumentation) {
        B34CompanionFixture.onUi(test) { layouts(test.targetContext) }
        val host = B50FixtureHost()
        val editor = B56Host()
        editor.selected = editor.selected.copy(captureWindow = "capture", ownerMayDraft = true)
        editor.historyItems = listOf(editor.item("one", 1), editor.item("two", 2),
            editor.item("secret", 3).copy(sensitive = true))
        val owner = editor.owner
        val task = DriveTaskSnapshot(host.task, "Application", DriveTaskHeaderState.Planning,
            sessionRef = owner.sessionRef, generation = owner.generation,
            liveTabs = listOf(DriveLiveTab(editor.tab.tabRef, TabProfileKind.PERSONAL,
                editor.tab.tabVersion.toInt(), "https://fixture.invalid")),
            participants = listOf(DriveParticipant(ParticipantRef(owner.participantId), "Main",
                ParticipantRole.MAIN, emptyList(), null)))
        B34CompanionFixture.onUi(test) { chrome(activity, host, task, editor) }
        var live = task
        b50WithTask(test, activity, host, { live }, workflows = editor) { wrapper ->
            fun awaitRun() = b50Await(test, "authenticated run") {
                wrapper.hasWindowFocus() && b50Labels(wrapper).any { it.contains("Run 18") }
            }
            awaitRun()
            val old = B34CompanionFixture.onUi(test) {
                val pause = b50Button(wrapper, "Pause run")
                live = task.copy(participants = emptyList())
                check(pause.performClick())
                check(editor.commands.isEmpty())
                live = task
                editor.selected = editor.selected.copy(revision = 2)
                pause
            }
            awaitRun()
            B34CompanionFixture.onUi(test) {
                old.performClick()
                check(editor.commands.isEmpty())
                check(b50Button(wrapper, "Create from history").performClick())
                val boxes = b50Views(wrapper).filterIsInstance<CheckBox>()
                    .filter { it.text.contains("Read selected value") }.toList()
                check(boxes.size == 2)
                val draft = b50Button(wrapper, "Draft routine")
                check(!draft.isEnabled)
                boxes.last().isChecked = true
                check(draft.isEnabled && draft.performClick())
                check(editor.drafts == listOf(listOf("two")))
                val open = b50Button(wrapper, "Open run")
                val stop = b50Button(wrapper, "Stop run")
                check(open.requestFocusFromTouch() && open.performClick())
                check(stop.requestFocusFromTouch())
                editor.opened.single()()
                check(open.hasFocus() && editor.selected.current == editor.binding)
                check(open.performClick())
                editor.onStop = {
                    editor.run = checkNotNull(editor.run).copy(revision = 2)
                    editor.opened.last()()
                }
                check(stop.performClick())
                open.performClick()
                stop.performClick()
                check(editor.commands == listOf("stop") && editor.opened.size == 2)
                check(host.decisions.isEmpty() && host.messages.isEmpty())
            }
            b50Await(test, "stopped run retired") { "Open run" !in b50Labels(wrapper) }
        }
    }

    private fun chrome(activity: MainActivity, host: B50FixtureHost, task: DriveTaskSnapshot, editor: B56Host) {
        val scheduler = AndroidDriveScheduler()
        val chrome = DriveChrome(activity, LemmaTokens.warmPaper, scheduler, {}, {}, {}, { _, _ -> false },
            { CompletableFuture.completedFuture(null) }, { CompletableFuture.completedFuture(null) })
        val page = View(activity)
        chrome.setBrowserView(page)
        val originalParent = checkNotNull(page.parent)
        val binding = DriveTaskCompanionHost(host, { task }, {}, {}, {}, enabled = true)
        binding.bindWorkflows(editor)
        chrome.update(DriveState(DriveMode.DRIVING), "Fixture", "Application", scheduler.nowMillis() + 60_000)
        for (session in listOf("other", editor.owner.sessionRef)) {
            val mounted = binding.mountWorkflowBar(chrome, host.task, session)
            val bar = b50Views(chrome).filterIsInstance<DriveWorkflowBar>().single()
            bar.refresh()
            check(("Open run" in b50Labels(chrome)) == (session == editor.owner.sessionRef))
            check("Create from history" !in b50Labels(chrome))
            mounted.close()
            check(page.parent === originalParent && bar.parent == null)
        }
        val preferences = BrowserChromePreferences(activity)
        val earlier = preferences.v12Look
        preferences.v12Look = true
        val line = preferences.lineLook
        val original = checkNotNull(editor.run)
        try {
            preferences.lineLook = true
            editor.run = original.copy(routineName = "Applications", runNumber = 3, startedBy = WorkflowStartedBy.YOU)
            binding.mountWorkflowBar(chrome, host.task, editor.owner.sessionRef).use {
                val bar = b50Views(chrome).filterIsInstance<DriveWorkflowBar>().single()
                fun labels(): List<String> {
                    bar.refresh()
                    return b50Views(bar).filterIsInstance<TextView>().map { it.text.toString() }.toList()
                }
                val full = labels()
                check("“Applications”, run 3, started by you" in full)
                check("Open the routine" in full && "Pause" in full && "Stop" in full)
                check(full.none { it.contains("Run 18") })
                editor.run = original.copy(runNumber = 3)
                check("run 3" in labels())
                editor.run = original
                check(labels().none { it.contains("run 3") || it.contains("Applications") || it.contains("started by") })
                editor.enabled = false
                check(labels().isEmpty() && bar.visibility == View.GONE)
            }
        } finally {
            editor.run = original
            editor.enabled = true
            preferences.lineLook = line
            preferences.v12Look = earlier
        }
        chrome.update(DriveState(DriveMode.STOPPED), "Fixture", "", 0L)
    }

    private fun layouts(base: Context) {
        val colors = mutableSetOf<Int>()
        for (mode in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
            val config = Configuration(base.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
            }
            for (scale in listOf(1f, 2f)) {
                val context = b50Context(base.createConfigurationContext(config), 320, scale)
                val editor = B56Host()
                val bar = DriveWorkflowBar(context, editor.link)
                editor.enabled = false
                bar.refresh()
                check(bar.visibility == View.GONE)
                editor.enabled = true
                bar.refresh()
                b50Layout(bar, 320)
                val status = b50Views(bar).filterIsInstance<TextView>().single { it.text.contains("Run 18") }
                check(status.text.contains("Read value") && status.text.contains("Waiting"))
                check(status.accessibilityLiveRegion == View.ACCESSIBILITY_LIVE_REGION_POLITE)
                check(status.contentDescription.toString() == status.text.toString())
                val layout = checkNotNull(status.layout)
                check(layout.lineCount > 0 && (0 until layout.lineCount).all { layout.getEllipsisCount(it) == 0 })
                colors += status.currentTextColor
                for (title in listOf("Stop run", "Open run", "Pause run")) {
                    val button = b50Button(bar, title)
                    check(button.minimumHeight >= (context.resources.displayMetrics.density * 48).toInt())
                }
                editor.pauseState()
                bar.refresh()
                check("Resume on this tab" in b50Labels(bar))
                editor.available = false
                bar.refresh()
                check(bar.visibility == View.GONE && bar.childCount == 0)
            }
        }
        check(colors.size == 2)
    }
}
