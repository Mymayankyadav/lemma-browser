// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.content.Context
import android.graphics.drawable.BitmapDrawable
import android.graphics.Color
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.view.View
import android.view.inspector.WindowInspector
import android.widget.ImageView
import android.widget.TextView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.companion.CompanionBrowser
import org.lemma.browser.shell.companion.CompanionHost
import org.lemma.browser.shell.companion.DriveTaskHeaderState
import org.lemma.browser.shell.companion.drive.*
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.profiles.TabProfileKind
import java.io.File
import java.time.Instant

/** Only the authenticated host is substituted. Use a local three-page file and the mounted task pane. */
class B69TaskFilesTest : GuardedBrowserFixtureTest() {
    private fun localFile(): File {
        val file = File.createTempFile("task-source", ".pdf", activity.cacheDir)
        val pdf = PdfDocument()
        try {
            for (n in 1..3) {
                val page = pdf.startPage(PdfDocument.PageInfo.Builder(96, 128, n).create())
                page.canvas.drawColor(if (n == 3) Color.BLUE else Color.WHITE)
                pdf.finishPage(page)
            }
            file.outputStream().use(pdf::writeTo)
        } finally { pdf.close() }
        return file
    }

    private fun read(file: File, page: Int): Int =
        PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)).use { pdf ->
            pdf.openPage(page - 1).use { it.index + 1 }
        }

    private fun action(root: View, label: String): View? =
        b50Views(root).filterIsInstance<TextView>().firstOrNull { it.isShown && it.text.toString() == label }?.let { text ->
            // LineSheet consumes background taps. Only a row or button with a listener is an action.
            generateSequence<View>(text) { it.parent as? View }.firstOrNull { it.isClickable && it.hasOnClickListeners() }
        }

    private fun decision(host: B50FixtureHost): Triple<DecisionRequest, DecisionRequest, DriveTaskSnapshot> {
        val tab = DriveLiveTab("t1", TabProfileKind.PERSONAL, 7, "https://fixture.invalid", "save", mapOf("file" to 5))
        val old = DecisionRequest(host.task, DecisionRef("review"), 1, "a".repeat(64), DecisionTier.SCREEN_LOCK,
            "Save", tab.ref, tab.profile, tab.version, tab.site, tab.field, "Notes", 4, null,
            Instant.now().plusSeconds(120), "Save a new version", false, DecisionEffect.SAVE,
            DecisionState.REPLACED, "file", "session", 2)
        val newer = old.copy(revision = 2, digest = "b".repeat(64), fileVersion = 5,
            state = DecisionState.WAITING, replacementRevision = null)
        val scope = DriveEventScope(host.task, 1, false, tab.ref, tab.profile, "session")
        val live = DriveTaskSnapshot(host.task, "Study", DriveTaskHeaderState.PausedDecisions(1), sessionRef = "session",
            liveTabs = listOf(tab), generation = 1, events = listOf(DriveTaskEvent.Decision(scope, old),
                DriveTaskEvent.Decision(scope.copy(sequence = 2), newer)))
        return Triple(old, newer, live)
    }

    fun testMissingProvidersOmitOnlyTheFileActions() {
        val test = instrumentation
        val owner = activity
        val host = B50FixtureHost()
        val (_, newer, live) = decision(host)
        val prefs = owner.getSharedPreferences(BrowserChromePreferences.FILE_NAME, Context.MODE_PRIVATE)
        val key = BrowserChromePreferences.KEY_LINE_LOOK
        val prior = prefs.all[key] as? Boolean
        prefs.edit().putBoolean(key, true).apply()
        try {
            b50WithTask(test, owner, host, { live }) { mounted ->
                val review = owner.getString(R.string.line_task_review_version, newer.revision)
                b50Await(test, "the replacement with no file providers") {
                    action(mounted, review) != null && action(mounted, "Unlock to save") != null
                }
                B34CompanionFixture.onUi(test) {
                    val labels = b50Labels(mounted)
                    check(owner.getString(R.string.line_task_compare_versions) !in labels)
                    check(owner.getString(R.string.line_task_files_sources) !in labels)
                    check(host.decisions.isEmpty())
                }
            }
        } finally {
            prefs.edit().apply { if (prior == null) remove(key) else putBoolean(key, prior) }.apply()
        }
    }

    fun testSourcedLineOpensItsPageAndComparisonUsesOnlyTheReplacement() {
        val test = instrumentation
        val owner = activity
        val prefs = owner.getSharedPreferences(BrowserChromePreferences.FILE_NAME, Context.MODE_PRIVATE)
        val keys = listOf(BrowserChromePreferences.KEY_V12_LOOK, BrowserChromePreferences.KEY_LINE_LOOK)
        val saved = prefs.all
        val host = B50FixtureHost()
        val (old, newer, original) = decision(host)
        val tab = original.liveTabs.single()
        var live = original
        val file = localFile()
        var opened = 0
        val rows = listOf(
            DriveSourceLine("Ask for a letter", "Guide.pdf", 3) { current, done ->
                check(current())
                opened++
                done(DriveFileVersion("Guide.pdf", 1, pdf =
                    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)))
            },
            DriveSourceLine("Check the date", "Notes.pdf", 5), DriveSourceLine("No source", "", 1),
        )
        val result = File.createTempFile("task-list", ".pdf", owner.cacheDir)
        var requests = 0
        var comparisons = 0
        var late: ((DriveVersionPair?) -> Unit)? = null
        val descriptors = mutableListOf<java.io.FileDescriptor>()
        fun local(version: Int, input: File): DriveFileVersion {
            val descriptor = ParcelFileDescriptor.open(input, ParcelFileDescriptor.MODE_READ_ONLY)
            descriptors += descriptor.fileDescriptor
            return DriveFileVersion("Notes", version, pdf = descriptor)
        }
        fun documents() = DriveVersionPair(local(4, file), local(5, result))
        val supplied = DriveTaskCompanionHost(host, { live }, { error("Unexpected Stop") },
            { error("Unexpected picker") }, {}, enabled = true,
            versionPair = { before, after, current, done ->
                check(before == old && after == newer && current())
                when (++comparisons) {
                    1 -> late = done
                    2 -> done(documents())
                    else -> done(DriveVersionPair(DriveFileVersion("Notes", 4, "Statement"),
                        DriveFileVersion("Notes", 5, "Statement\nLetter")))
                }
            },
            sourceList = { snapshot, current, done ->
                check(snapshot == live && current())
                requests++
                done(rows)
            })
        var browser: CompanionBrowser? = null
        fun focused() = WindowInspector.getGlobalWindowViews().singleOrNull { it.hasWindowFocus() }
        try {
            val wrapper = B34CompanionFixture.onUi(test) {
                owner.companion.close()
                prefs.edit().apply { keys.forEach { putBoolean(it, true) } }.apply()
                CompanionBrowser.personal(owner, "about:blank", CompanionHost(driveTasks = supplied)).also {
                    browser = it
                    owner.setContentView(it)
                    it.open()
                }
            }
            val sources = owner.getString(R.string.line_task_files_sources)
            val compare = owner.getString(R.string.line_task_compare_versions)
            b50Await(test, "both optional task file actions") {
                wrapper.hasWindowFocus() && action(wrapper, sources) != null && action(wrapper, compare) != null
            }
            B34CompanionFixture.onUi(test) {
                check(requests == 0 && comparisons == 0)
                check(checkNotNull(action(wrapper, sources)).performClick())
            }
            b50Await(test, "the host-supplied source list") {
                focused()?.let { action(it, rows.first().text) != null } == true
            }
            B34CompanionFixture.onUi(test) {
                val list = checkNotNull(focused())
                val labels = b50Labels(list)
                check(requests == 1 && "No source" !in labels && "Check the date" in labels)
                check(owner.getString(R.string.line_task_files_source, "Notes.pdf", 5) in labels)
                check(action(list, rows[1].text) == null) { "A source without a reader must have no open action" }
                check(action(list, owner.getString(R.string.line_task_files_pdf)) != null) { "Missing PDF action" }
                val line = checkNotNull(action(list, rows.first().text))
                check(line.performClick())
                line.performClick()
                check(opened == 1)
            }
            b50Await(test, "the supplied page of Guide.pdf") {
                val view = focused() ?: return@b50Await false
                val title = owner.getString(R.string.line_task_files_source, "Guide.pdf", 3)
                val image = b50Views(view).filterIsInstance<ImageView>().singleOrNull { it.contentDescription == title }
                val bitmap = (image?.drawable as? BitmapDrawable)?.bitmap ?: return@b50Await false
                bitmap.getPixel(bitmap.width / 2, bitmap.height / 2) == Color.BLUE
            }
            B34CompanionFixture.onUi(test) {
                check(checkNotNull(action(checkNotNull(focused()), owner.getString(R.string.line_task_files_back))).performClick())
                check(action(checkNotNull(focused()), rows.first().text) != null && requests == 1)
            }
            result.outputStream().use { TaskFileTarget.pdf(owner, rows, it) }
            check(read(result, 1) == 1)
            fun compareFiles() {
                b50Await(test, "back to the task") { wrapper.hasWindowFocus() && action(wrapper, compare) != null }
                B34CompanionFixture.onUi(test) { check(checkNotNull(action(wrapper, compare)).performClick()) }
            }
            fun closeSheet() {
                val close = owner.getString(org.lemma.browser.core.R.string.line_close)
                B34CompanionFixture.onUi(test) {
                    check(b50Views(checkNotNull(focused())).single {
                        it.isClickable && it.contentDescription?.toString() == close
                    }.performClick())
                }
                b50Await(test, "the focused task") { wrapper.hasWindowFocus() }
            }
            closeSheet()
            compareFiles()
            b50Await(test, "the pending comparison") { late != null }
            closeSheet()
            B34CompanionFixture.onUi(test) {
                checkNotNull(late)(documents())
                check(descriptors.size == 2 && descriptors.none { it.valid() })
            }
            compareFiles()
            b50Await(test, "both original PDF pages without text changes") {
                val labels = focused()?.let(::b50Labels).orEmpty()
                owner.getString(R.string.line_task_files_page, 1, 3) in labels &&
                    owner.getString(R.string.line_task_files_page, 1, 1) in labels && "+ Letter" !in labels
            }
            closeSheet()
            b50Await(test, "the released PDF descriptors") { descriptors.size == 4 && descriptors.none { it.valid() } }
            compareFiles()
            val save = owner.getString(R.string.line_task_files_save, 5)
            b50Await(test, "the new file version") { focused()?.let { action(it, save) != null } == true }
            B34CompanionFixture.onUi(test) {
                val sheet = checkNotNull(focused())
                check(comparisons == 3 && "+ Letter" in b50Labels(sheet) && host.decisions.isEmpty())
                val button = checkNotNull(action(sheet, save))
                check(button.performClick())
                button.performClick()
                check(host.decisions.single() == Triple(newer.ref, newer.revision, true))
                check(old.fileVersion == 4)
                live = live.copy(liveTabs = listOf(tab.copy(profile = TabProfileKind.PRIVATE)))
            }
            b50Await(test, "no Personal source action after a Private switch") {
                wrapper.hasWindowFocus() && action(wrapper, sources) == null && action(wrapper, compare) == null
            }
        } finally {
            file.delete()
            result.delete()
            B34CompanionFixture.onUi(test) {
                browser?.close()
                prefs.edit().apply {
                    keys.forEach { if (it in saved) putBoolean(it, saved[it] as Boolean) else remove(it) }
                }.apply()
            }
        }
    }
}
