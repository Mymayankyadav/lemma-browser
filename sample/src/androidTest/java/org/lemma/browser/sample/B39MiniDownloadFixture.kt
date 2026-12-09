// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.provider.DocumentsContract
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.features.DownloadController
import org.lemma.browser.shell.features.DownloadFileAction
import org.lemma.browser.shell.features.DownloadState
import org.lemma.browser.shell.settings.BrowserPreferences
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

internal object B39MiniDownloadFixture {
    @JvmStatic fun verify(activity: MainActivity, instrumentation: Instrumentation) {
        val preferences = BrowserPreferences.from(activity)
        val ask = BrowserPreferences.AskWhereToSave
        val previous = preferences[ask]
        val downloads = DownloadController.forContext(activity)
        val name = "b39-${UUID.randomUUID()}.bin"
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
        val session = instrumentation.onUi {
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
            val shell = root.getChildAt(0) as ManualTabView
            checkNotNull(shell.personalTabForMini(checkNotNull(shell.selectedPersonalTab()).id)).session
        }
        instrumentation.addMonitor(monitor)
        try {
            instrumentation.onUi { preferences.set(ask, true) }
            val intent = B39TransferredTab(activity, instrumentation, session).use {
                control("Download fixture text", click = true)
                control("Download file?")
                assertEquals(null, picker.get())
                control("Save", click = true)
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
                control("Downloaded")
                control("Open", click = true)
                checkNotNull(opened.poll(8, TimeUnit.SECONDS)) { "Mini Open did not launch the saved document" }
            }
            val uri = checkNotNull(intent.data)
            assertTrue(DocumentsContract.isDocumentUri(activity, uri))
            assertEquals("application/octet-stream", intent.type)
            assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            val data = checkNotNull(activity.contentResolver.openInputStream(uri)).bufferedReader().use { it.readText() }
            assertEquals("Synthetic fixture file\n", data)

            B33DownloadFixture.verifyLibraryRow(activity, instrumentation, name)
            val row = downloads.records().single { it.name == name }
            assertEquals(DownloadState.COMPLETE, row.state)
            assertEquals(uri, downloads.fileUri(row))
        } finally {
            instrumentation.removeMonitor(monitor)
            instrumentation.onUi { preferences.set(ask, previous) }
            if (instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString()?.endsWith(".documentsui") == true) {
                instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            }
            downloads.records().filter { it.name == name }.forEach { row ->
                val deleted = LinkedBlockingQueue<Boolean>()
                downloads.perform(activity, row.id, DownloadFileAction.DELETE) { deleted.add(it) }
                assertEquals(true, deleted.poll(8, TimeUnit.SECONDS))
            }
        }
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
