// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.Manifest.permission.POST_NOTIFICATIONS
import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.features.DownloadController
import org.lemma.browser.shell.features.DownloadFileAction
import org.lemma.browser.shell.features.DownloadState
import org.lemma.browser.shell.settings.BrowserPreferences
import java.net.URI
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

internal object B39MiniDownloadFixture {
    @JvmStatic fun verify(activity: MainActivity, instrumentation: Instrumentation) {
        val preferences = BrowserPreferences.from(activity)
        val ask = BrowserPreferences.AskWhereToSave
        val location = BrowserPreferences.DownloadLocation
        val previousAsk = preferences[ask]
        val previousLocation = preferences[location]
        val downloads = DownloadController.forContext(activity)
        val existing = downloads.records().mapTo(hashSetOf()) { it.id }
        val started = System.currentTimeMillis()
        val pickedName = "b39-${UUID.randomUUID()}.bin"
        val picker = AtomicReference<Intent>()
        val opened = LinkedBlockingQueue<Intent>()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action == Intent.ACTION_CREATE_DOCUMENT) picker.set(Intent(intent))
                if (intent.action != Intent.ACTION_VIEW || intent.data?.scheme != "content") return null
                opened.add(Intent(intent))
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        fun control(label: String, click: Boolean = false) = B33DownloadFixture.control(activity, instrumentation, label, click)
        fun openedFrom(surface: String): Intent {
            val intent = checkNotNull(opened.poll(8, TimeUnit.SECONDS)) { "$surface did not launch the saved file" }
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertEquals("application/octet-stream", intent.type)
            assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            return intent
        }
        val (session, source) = instrumentation.onUi {
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
            val shell = root.getChildAt(0) as ManualTabView
            val selected = checkNotNull(shell.selectedPersonalTab())
            val tab = checkNotNull(shell.personalTabForMini(selected.id))
            tab.session to URI(selected.address).resolve("/b9/download").toString()
        }
        fun fixtureRows() = downloads.records().filter {
            it.id !in existing && it.createdAtMillis >= started && it.matchesSource(source)
        }
        instrumentation.addMonitor(monitor)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                instrumentation.uiAutomation.grantRuntimePermission(activity.packageName, POST_NOTIFICATIONS)
            }
            instrumentation.onUi { preferences.set(location, location.default) }
            val saved = B39TransferredTab(activity, instrumentation, session).use {
                listOf(false, true).map { askForDestination ->
                    instrumentation.onUi { preferences.set(ask, askForDestination) }
                    control("Download fixture text", click = true)
                    control("Download file?")
                    assertEquals(null, picker.get())
                    control("Save", click = true)
                    if (askForDestination) chooseDestination(instrumentation, picker, pickedName)
                    control("Downloaded")
                    control("Open", click = true)
                    val uri = checkNotNull(openedFrom("Mini snackbar").data)
                    if (askForDestination) {
                        assertTrue(DocumentsContract.isDocumentUri(activity, uri))
                    } else {
                        assertEquals(null, picker.get())
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) assertEquals(MediaStore.AUTHORITY, uri.authority)
                    }
                    val data = checkNotNull(activity.contentResolver.openInputStream(uri)).bufferedReader().use { it.readText() }
                    assertEquals("Synthetic fixture file\n", data)
                    val row = fixtureRows().single { downloads.fileUri(it) == uri }
                    assertEquals(DownloadState.COMPLETE, row.state)
                    if (askForDestination) assertEquals(pickedName, row.name)
                    else assertTrue(row.name.startsWith("lemma-fixture"))
                    row to uri
                }
            }
            B33DownloadFixture.openDownloads(activity, instrumentation)
            for ((row, uri) in saved) {
                B33DownloadFixture.verifyLibraryRow(activity, instrumentation, row.name)
                assertEquals("Library row and mini snackbar open the same file", uri, openedFrom("Library row").data)
            }
        } finally {
            instrumentation.removeMonitor(monitor)
            instrumentation.onUi {
                preferences.set(ask, previousAsk)
                preferences.set(location, previousLocation)
            }
            if (instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString()?.endsWith(".documentsui") == true) {
                instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            }
            fixtureRows().forEach { row ->
                val deleted = LinkedBlockingQueue<Boolean>()
                if (row.state == DownloadState.COMPLETE) {
                    downloads.perform(activity, row.id, DownloadFileAction.DELETE) { deleted.add(it) }
                } else {
                    downloads.cancel(row.id)
                    downloads.remove(row.id) { deleted.add(it.isSuccess) }
                }
                assertEquals(true, deleted.poll(8, TimeUnit.SECONDS))
            }
        }
    }

    private fun chooseDestination(instrumentation: Instrumentation, picker: AtomicReference<Intent>, name: String) {
        val fileName = pickerControl(instrumentation) {
            it.isEditable && it.text?.toString()?.startsWith("lemma-fixture") == true
        }
        val request = checkNotNull(picker.get())
        assertEquals("application/octet-stream", request.type)
        assertTrue(request.hasCategory(Intent.CATEGORY_OPENABLE))
        assertTrue(fileName.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, name)
        }))
        val save = pickerControl(instrumentation) {
            it.isClickable && (it.text?.toString().equals("Save", true) || it.contentDescription?.toString().equals("Save", true))
        }
        assertTrue(save.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    /** Wait for a control in Android's real Create document window. */
    private fun pickerControl(instrumentation: Instrumentation, matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        val deadline = SystemClock.uptimeMillis() + 8_000
        while (SystemClock.uptimeMillis() < deadline) {
            val root = instrumentation.uiAutomation.rootInActiveWindow
            if (root?.packageName?.toString()?.endsWith(".documentsui") == true) {
                val nodes = ArrayDeque<AccessibilityNodeInfo>()
                nodes.add(root)
                while (nodes.isNotEmpty()) {
                    val node = nodes.removeFirst()
                    if (node.isVisibleToUser && matches(node)) return node
                    repeat(node.childCount) { node.getChild(it)?.let(nodes::addLast) }
                }
            }
            SystemClock.sleep(50)
        }
        error("Could not find the requested control in the Android destination picker")
    }
}
