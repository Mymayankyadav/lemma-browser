// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.Manifest.permission.POST_NOTIFICATIONS
import android.app.ActivityOptions
import android.app.Instrumentation
import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertNotNull
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.R
import org.lemma.browser.shell.features.DownloadController
import org.lemma.browser.shell.features.DownloadFileAction
import org.lemma.browser.shell.features.DownloadRecord
import org.lemma.browser.shell.features.DownloadState
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

object B33DownloadFixture {
    @JvmStatic fun pauseAndResume(activity: MainActivity, instrumentation: Instrumentation) {
        val automation = instrumentation.uiAutomation
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            automation.grantRuntimePermission(activity.packageName, POST_NOTIFICATIONS)
        }
        val manager = activity.getSystemService(NotificationManager::class.java)
        val downloads = DownloadController.forContext(activity)
        ThrottledResponse().use { server ->
            fun row() = downloads.records().firstOrNull { it.name == server.filename }
            var finished: DownloadRecord? = null
            try {
                instrumentation.runOnMainSync {
                    val address = activity.findViewById<EditText>(R.id.browser_address)
                    address.setText(server.address)
                    address.onEditorAction(EditorInfo.IME_ACTION_GO)
                }
                control(activity, instrumentation, "Download throttled fixture", click = true)
                control(activity, instrumentation, "Download file?")
                control(activity, instrumentation, "Save", click = true)
                await("First bytes reached the download row") {
                    row()?.let { it.state == DownloadState.DOWNLOADING && it.bytesDownloaded > 0 } == true
                }
                control(activity, instrumentation, "Menu", click = true)
                control(activity, instrumentation, "Downloads", click = true)
                control(activity, instrumentation, "Downloading")
                control(activity, instrumentation, "Cancel")

                val notification = { manager.activeNotifications.firstOrNull {
                    it.notification.extras.getString(Notification.EXTRA_TITLE) == server.filename
                }?.notification }
                await("Running notification has Pause and Cancel") {
                    notification()?.actions?.map { it.title.toString().lowercase() } == listOf("pause", "cancel")
                }
                control(activity, instrumentation, "Pause", click = true)
                await("Download paused") { row()?.state == DownloadState.PAUSED }
                control(activity, instrumentation, "Paused")
                control(activity, instrumentation, "Resume")
                val pausedBytes = checkNotNull(row()).bytesDownloaded
                assertTrue("Some bytes completed before the pause", pausedBytes in 1 until server.body.size.toLong())

                server.sendWhilePaused.countDown()
                assertTrue("The server sent more bytes while the reader was paused", server.sentWhilePaused.await(8, TimeUnit.SECONDS))
                assertEquals(DownloadState.PAUSED, row()?.state)
                assertEquals("Paused byte count", pausedBytes, row()?.bytesDownloaded)

                await("Paused notification has Resume and Cancel") {
                    notification()?.actions?.map { it.title.toString().lowercase() } == listOf("resume", "cancel")
                }
                val resume = checkNotNull(notification()).actions.first().actionIntent
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val options = ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED,
                    )
                    resume.send(activity, 0, null, null, null, null, options.toBundle())
                } else resume.send()
                await("Resumed download advanced past the paused offset") {
                    row()?.let { it.state == DownloadState.DOWNLOADING && it.bytesDownloaded > pausedBytes } == true
                }
                control(activity, instrumentation, "Pause")
                server.sendRest.countDown()
                await("Download completed") { row()?.state == DownloadState.COMPLETE }
                finished = checkNotNull(row())
                assertEquals(server.body.size.toLong(), finished.bytesDownloaded)
                assertEquals(server.body.size.toLong(), finished.totalBytes)
                assertEquals("127.0.0.1", finished.sourceHost)
                val uri = downloads.fileUri(finished)
                assertNotNull(uri)
                val stored = activity.contentResolver.openInputStream(checkNotNull(uri))?.use { it.readBytes() }
                assertTrue("The published file exactly matches the throttled response", stored?.contentEquals(server.body) == true)
                await("The running notification is gone") { notification() == null }
            } finally {
                val record = finished ?: row()
                if (record != null) {
                    if (record.state == DownloadState.COMPLETE) {
                        val deleted = LinkedBlockingQueue<Boolean>()
                        downloads.perform(activity, record.id, DownloadFileAction.DELETE) { deleted.add(it) }
                        assertEquals(true, deleted.poll(10, TimeUnit.SECONDS))
                    } else {
                        downloads.cancel(record.id)
                        downloads.remove(record.id) { }
                    }
                }
            }
        }
    }

    private fun control(activity: MainActivity, instrumentation: Instrumentation, label: String, click: Boolean = false) {
        await("Accessible control: $label") {
            val root = instrumentation.uiAutomation.rootInActiveWindow ?: return@await false
            if (root.packageName?.toString() != activity.packageName) return@await false
            val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
            repeat(192) {
                val node = queue.pollFirst() ?: return@await false
                val summary = node.contentDescription?.toString()
                val matches = node.text?.toString().equals(label, ignoreCase = true) ||
                    summary.equals(label, ignoreCase = true) || !click && summary?.lineSequence()?.any {
                        it.equals(label, ignoreCase = true) || it.startsWith("$label · ", ignoreCase = true)
                    } == true
                if (node.isVisibleToUser && matches && (!click || clickNode(node))) return@await true
                repeat(node.childCount.coerceAtMost(192 - queue.size)) { index ->
                    node.getChild(index)?.let(queue::addLast)
                }
            }
            false
        }
    }

    private fun clickNode(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        repeat(4) {
            val candidate = current ?: return false
            val actionable = candidate.isClickable ||
                AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK in candidate.actionList
            if (actionable && candidate.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            current = candidate.parent
        }
        return false
    }

    private fun await(description: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        do {
            if (condition()) return
            SystemClock.sleep(80)
        } while (SystemClock.elapsedRealtime() < deadline)
        assertTrue(description, false)
    }

    private class ThrottledResponse : AutoCloseable {
        private val listener = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        private val workers = Executors.newCachedThreadPool()
        val filename = "lemma-b33-${UUID.randomUUID()}.bin"
        val address = "http://127.0.0.1:${listener.localPort}/"
        val body = ByteArray(48 * CHUNK) { ((it * 31) xor (it ushr 8)).toByte() }
        val sendWhilePaused = CountDownLatch(1)
        val sentWhilePaused = CountDownLatch(1)
        val sendRest = CountDownLatch(1)

        init {
            workers.execute {
                while (!listener.isClosed) {
                    val connection = try { listener.accept() } catch (_: IOException) { break }
                    try {
                        workers.execute { connection.use { runCatching { respond(it) } } }
                    } catch (_: RejectedExecutionException) {
                        connection.close()
                    }
                }
            }
        }

        private fun respond(client: Socket) {
            client.soTimeout = 5_000
            val request = client.getInputStream().bufferedReader()
            val path = request.readLine()?.split(' ')?.getOrNull(1) ?: return
            while (!request.readLine().isNullOrEmpty()) {
                // Consume the request headers before writing the response.
            }
            val output = client.getOutputStream()
            if (path == "/$filename") {
                output.write(("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\n" +
                    "Content-Disposition: attachment; filename=$filename\r\nContent-Length: ${body.size}\r\n" +
                    "Cache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray())
                for (index in 0 until 48) {
                    when (index) {
                        12 -> if (!sendWhilePaused.await(25, TimeUnit.SECONDS)) return
                        27 -> {
                            sentWhilePaused.countDown()
                            if (!sendRest.await(25, TimeUnit.SECONDS)) return
                        }
                    }
                    output.write(body, index * CHUNK, CHUNK)
                    output.flush()
                    Thread.sleep(110)
                }
            } else if (path == "/") {
                val page = ("<!doctype html><title>Throttled download fixture</title>" +
                    "<a href=\"/$filename\" download>Download throttled fixture</a>").toByteArray()
                output.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html;charset=utf-8\r\n" +
                    "Content-Length: ${page.size}\r\nConnection: close\r\n\r\n").toByteArray())
                output.write(page)
            } else {
                output.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            }
        }

        override fun close() {
            listener.close()
            workers.shutdownNow()
        }

        private companion object {
            const val CHUNK = 16 * 1024
        }
    }
}
