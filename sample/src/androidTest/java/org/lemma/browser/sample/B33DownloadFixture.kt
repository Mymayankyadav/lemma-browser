// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.Manifest.permission.POST_NOTIFICATIONS
import android.accessibilityservice.AccessibilityService
import android.app.ActivityOptions
import android.app.Instrumentation
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertFalse
import junit.framework.Assert.assertNotNull
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.BrowserNavigationRules
import org.lemma.browser.shell.features.DownloadController
import org.lemma.browser.shell.features.DownloadFileAction
import org.lemma.browser.shell.features.DownloadRecord
import org.lemma.browser.shell.features.DownloadState
import org.lemma.browser.shell.features.B33DownloadTestHooks
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.history.ReadingListEntry
import org.lemma.browser.shell.library.ClearDataRange
import org.lemma.browser.shell.library.ClearDataResult
import org.lemma.browser.shell.library.ClearDataType
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebResponse
import java.io.FilterInputStream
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
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

object B33DownloadFixture {
    @JvmStatic @JvmOverloads fun retryAfterReadFailure(activity: MainActivity, instrumentation: Instrumentation,
        blob: Boolean, inline: Boolean = false, redirect: Boolean = false,
    ) {
        val downloads = DownloadController.forContext(activity)
        val existing = downloads.records().mapTo(hashSetOf()) { it.id }
        var original: GeckoSession.ContentDelegate? = null
        var session: GeckoSession? = null
        val replayedBlob = AtomicReference<String>()
        ThrottledResponse(failFirstRequest = !blob, inlineDownload = inline, redirectRetry = redirect).use { server ->
            fun row() = downloads.records().firstOrNull { it.id !in existing }
            try {
                navigate(activity, instrumentation, server.address)
                control(activity, instrumentation, if (blob) "Download blob fixture" else "Download throttled fixture")
                if (blob) instrumentation.runOnMainSync {
                    val browser = checkNotNull(findGecko(activity.window.decorView)?.session)
                    val delegate = checkNotNull(browser.contentDelegate)
                    session = browser
                    original = delegate
                    browser.contentDelegate = object : GeckoSession.ContentDelegate by delegate {
                        override fun onExternalResponse(current: GeckoSession, response: WebResponse) {
                            if (!response.uri.startsWith("blob:")) {
                                delegate.onExternalResponse(current, response)
                                return
                            }
                            current.contentDelegate = delegate
                            val fault = object : FilterInputStream(checkNotNull(response.body)) {
                                private var delivered = false
                                override fun read(): Int = throw IOException("Synthetic interrupted blob")
                                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                                    if (delivered) throw IOException("Synthetic interrupted blob")
                                    delivered = true
                                    return super.read(buffer, offset, minOf(length, 512))
                                }
                            }
                            val replacement = WebResponse.Builder(response.uri).statusCode(response.statusCode)
                                .redirected(response.redirected).isSecure(response.isSecure)
                                .requestExternalApp(response.requestExternalApp).skipConfirmation(response.skipConfirmation)
                                .body(fault)
                            response.headers.forEach { (name, value) -> replacement.header(name, value) }
                            response.certificate?.let { replacement.certificate(it) }
                            delegate.onExternalResponse(current, replacement.build())
                        }
                    }
                }
                control(activity, instrumentation, if (blob) "Download blob fixture" else "Download throttled fixture", click = true)
                control(activity, instrumentation, "Download file?")
                prepareFirstNotificationRequest(activity, instrumentation)
                control(activity, instrumentation, "Save", click = true)
                allowNotificationsIfRequested(activity, instrumentation)
                await("The synthetic first read failed") { row()?.state == DownloadState.FAILED }
                val failed = checkNotNull(row())
                assertTrue("Failed source offers Retry", failed.canRetry)
                if (blob) instrumentation.runOnMainSync {
                    val creator = checkNotNull(session)
                    val delegate = checkNotNull(original)
                    creator.contentDelegate = object : GeckoSession.ContentDelegate by delegate {
                        override fun onExternalResponse(current: GeckoSession, response: WebResponse) {
                            if (current === creator && response.uri.startsWith("blob:")) replayedBlob.set(response.uri)
                            delegate.onExternalResponse(current, response)
                        }
                    }
                }
                openDownloads(activity, instrumentation)
                if (redirect) {
                    val initialDenials = blockAddress(activity, instrumentation, server.fileAddress)
                    control(activity, instrumentation, "Retry", click = true)
                    await("The current site rule denied the initial Retry URL") { initialDenials.get() > 0 }
                    await("Blocked Retry returns to Failed") { row()?.state == DownloadState.FAILED }
                    assertEquals("The blocked initial URL received no replay request", 1, server.requests.get())

                    val redirectDenials = blockAddress(activity, instrumentation, server.redirectAddress)
                    control(activity, instrumentation, "Retry", click = true)
                    await("The current site rule denied the anchored Retry redirect") { redirectDenials.get() > 0 }
                    await("Blocked redirect returns to Failed") { row()?.state == DownloadState.FAILED }
                    assertEquals("The allowed initial URL received the replay", 2, server.requests.get())
                    assertEquals("The blocked redirect received no HTTP request", 0, server.redirectedRequests.get())
                    instrumentation.runOnMainSync { shell(activity).setNavigationRules(null) }
                }
                control(activity, instrumentation, "Retry", click = true)
                await("Retry completes the same download row") { row()?.let { it.id == failed.id && it.state == DownloadState.COMPLETE } == true }
                val saved = checkNotNull(row())
                val uri = checkNotNull(downloads.fileUri(saved))
                val bytes = activity.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                assertTrue("Retry saved the complete original bytes", bytes?.contentEquals(server.body) == true)
                if (blob) {
                    assertTrue("The creator session delivered the exact replay attempt",
                        replayedBlob.get()?.substringAfter('#', "")?.startsWith("lemma-download-") == true)
                } else {
                    assertEquals("All delivered requests use the browser's cookie container",
                        if (redirect) 3 else 2, server.authenticatedRequests.get())
                }
                if (redirect) {
                    assertEquals("The authorized redirect received exactly one request", 1, server.redirectedRequests.get())
                    assertEquals("localhost", saved.sourceHost)
                    assertTrue("The redirected response is identified as an APK", saved.name.endsWith(".apk"))
                    control(activity, instrumentation, saved.name, click = true)
                    control(activity, instrumentation, activity.getString(R.string.library_risky_file))
                    control(activity, instrumentation, activity.getString(R.string.library_item_details,
                        activity.getString(R.string.library_risk_apk), "localhost"))
                    control(activity, instrumentation, "Cancel", click = true)
                }
            } finally {
                instrumentation.runOnMainSync {
                    if (redirect) shell(activity).setNavigationRules(null)
                    session?.let { if (it.isOpen) it.contentDelegate = original }
                }
                row()?.let { record ->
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

    @JvmStatic fun retryOfflinePdf(activity: MainActivity, instrumentation: Instrumentation) {
        val downloads = DownloadController.forContext(activity)
        val store = HistoryStore.personal(activity)
        ThrottledResponse().use { server ->
            val address = server.address + "#offline-${UUID.randomUUID()}"
            val title = "Offline PDF retry fixture"
            fun row() = downloads.records().firstOrNull { it.matchesSource(address) && it.isPdf }
            fun entries(): List<ReadingListEntry> {
                val result = LinkedBlockingQueue<List<ReadingListEntry>>()
                store.readingList(false, address) { result.add(it.getOrThrow()) }
                return checkNotNull(result.poll(10, TimeUnit.SECONDS))
            }
            try {
                navigate(activity, instrumentation, address)
                control(activity, instrumentation, "Download throttled fixture")
                assertTrue("The page starts outside Reading list", entries().isEmpty())
                instrumentation.runOnMainSync { B33DownloadTestHooks.enqueueFailedPdf(downloads, address, title) }
                await("The original offline PDF save failed") { row()?.state == DownloadState.FAILED }
                val failedId = checkNotNull(row()).id
                assertTrue("A failed first save did not create a broken Reading list entry", entries().isEmpty())
                openDownloads(activity, instrumentation)
                allowNotificationsIfRequested(activity, instrumentation)
                control(activity, instrumentation, "Retry", click = true)
                await("PDF regeneration completes the same download") {
                    row()?.let { it.id == failedId && it.state == DownloadState.COMPLETE } == true
                }
                val entry = entries().single()
                assertEquals(address, entry.address)
                assertEquals(title, entry.title)
                val offline = Uri.parse(checkNotNull(entry.offlineCopyUri))
                val prefix = activity.contentResolver.openInputStream(offline)!!.use { input ->
                    val bytes = ByteArray(5)
                    var count = 0
                    while (count < bytes.size) {
                        val read = input.read(bytes, count, bytes.size - count)
                        if (read < 0) break
                        count += read
                    }
                    String(bytes, Charsets.US_ASCII)
                }
                assertEquals("The linked offline copy is a readable PDF", "%PDF-", prefix)
            } finally {
                row()?.let { record ->
                    if (record.state == DownloadState.COMPLETE) {
                        val deleted = LinkedBlockingQueue<Boolean>()
                        downloads.perform(activity, record.id, DownloadFileAction.DELETE) { deleted.add(it) }
                        assertEquals(true, deleted.poll(10, TimeUnit.SECONDS))
                    } else {
                        downloads.cancel(record.id)
                        downloads.remove(record.id) { }
                    }
                }
                val removed = LinkedBlockingQueue<Boolean>()
                store.removeReadingList(address) { removed.add(it.isSuccess) }
                assertEquals(true, removed.poll(10, TimeUnit.SECONDS))
            }
        }
    }

    private fun findGecko(view: View): GeckoView? {
        if (view is GeckoView) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) findGecko(view.getChildAt(index))?.let { return it }
        return null
    }

    @JvmStatic @JvmOverloads fun pauseAndResume(activity: MainActivity, instrumentation: Instrumentation,
        useRange: Boolean = true,
        blockResumeRedirect: Boolean = false,
    ) {
        val manager = activity.getSystemService(NotificationManager::class.java)
        val downloads = DownloadController.forContext(activity)
        ThrottledResponse(redirectRetry = blockResumeRedirect, rangeSupported = useRange, replaceOnRestart = !useRange).use { server ->
            fun row() = downloads.records().firstOrNull { it.name == server.filename }
            var finished: DownloadRecord? = null
            try {
                navigate(activity, instrumentation, server.address)
                control(activity, instrumentation, "Download throttled fixture", click = true)
                control(activity, instrumentation, "Download file?")
                control(activity, instrumentation, "Save", click = true)
                // Do not pregrant permission: a fresh install must request it from Save itself.
                allowNotificationsIfRequested(activity, instrumentation)
                await("First bytes reached the download row") {
                    row()?.let { it.state == DownloadState.DOWNLOADING && it.bytesDownloaded > 0 } == true
                }
                val notification = { manager.activeNotifications.firstOrNull {
                    it.notification.extras.getString(Notification.EXTRA_TITLE) == server.filename
                }?.notification }
                await("Running notification has Pause and Cancel") {
                    notification()?.actions?.map { it.title.toString().lowercase() } == listOf("pause", "cancel")
                }
                // Notification controls must exist before the owner ever opens Downloads.
                openDownloads(activity, instrumentation)
                control(activity, instrumentation, "Downloading")
                control(activity, instrumentation, "Cancel")
                control(activity, instrumentation, "Pause", click = true)
                await("Download paused") { row()?.state == DownloadState.PAUSED }
                control(activity, instrumentation, "Paused")
                control(activity, instrumentation, "Resume")
                val pausedBytes = checkNotNull(row()).bytesDownloaded
                assertTrue("Some bytes completed before the pause", pausedBytes in 1 until server.body.size.toLong())

                server.sendWhilePaused.countDown()
                assertTrue("Pause closed the original HTTP transfer", server.firstResponseClosed.await(8, TimeUnit.SECONDS))
                assertEquals(DownloadState.PAUSED, row()?.state)
                assertEquals("Paused byte count", pausedBytes, row()?.bytesDownloaded)

                await("Paused notification has Resume and Cancel") {
                    notification()?.actions?.map { it.title.toString().lowercase() } == listOf("resume", "cancel")
                }
                val redirectDenials = if (blockResumeRedirect) blockAddress(activity, instrumentation, server.redirectAddress)
                    else null
                val resume = checkNotNull(notification()).actions.first().actionIntent
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val options = ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED,
                    )
                    resume.send(activity, 0, null, null, null, null, options.toBundle())
                } else resume.send()
                if (redirectDenials != null) {
                    await("The current site rule denied the notification Resume redirect") { redirectDenials.get() > 0 }
                    await("Blocked notification Resume ends the transfer") { row()?.state == DownloadState.FAILED }
                    assertEquals("The blocked redirect received no HTTP request", 0, server.redirectedRequests.get())
                    assertEquals("A policy denial stops the ranged replay without a restart", 2, server.requests.get())
                    assertEquals("bytes=$pausedBytes-", server.resumeRange.get())
                    assertEquals(server.validator, server.resumeValidator.get())
                    return@use
                }
                await("Resumed download advanced past the paused offset") {
                    row()?.let { it.state == DownloadState.DOWNLOADING && it.bytesDownloaded > pausedBytes } == true
                }
                if (useRange) {
                    assertEquals("bytes=$pausedBytes-", server.resumeRange.get())
                    assertEquals(server.validator, server.resumeValidator.get())
                } else {
                    control(activity, instrumentation, "Restarted")
                    await("The notification also reports the restart") {
                        notification()?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString() == "Restarted"
                    }
                    assertEquals(null, server.resumeRange.get())
                    assertEquals(null, server.resumeValidator.get())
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
                assertTrue("The published file exactly matches the resumed representation",
                    stored?.contentEquals(server.completedBody) == true)
                assertEquals("Resume issued one new request", 2, server.requests.get())
                await("The running notification is gone") { notification() == null }
                if (!useRange) return@use
                control(activity, instrumentation, activity.getString(R.string.library_row_options, server.filename), click = true)
                control(activity, instrumentation, "Remove from list", click = true)
                await("The completed download was removed from its row menu") { row() == null }
                assertTrue("Removing a row preserves its file", activity.contentResolver.openInputStream(checkNotNull(uri))?.use {
                    it.readBytes().contentEquals(server.completedBody)
                } == true)
                control(activity, instrumentation, "Undo", click = true)
                val completedId = checkNotNull(finished).id
                await("Undo restored the completed download row") { row()?.id == completedId }
            } finally {
                if (blockResumeRedirect) instrumentation.runOnMainSync { shell(activity).setNavigationRules(null) }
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

    @JvmStatic fun downloadAfterClearingHistory(activity: MainActivity, instrumentation: Instrumentation) {
        val manager = activity.getSystemService(NotificationManager::class.java)
        val downloads = DownloadController.forContext(activity)
        val permissionGranted = manager.areNotificationsEnabled()
        if (permissionGranted) {
            manager.createNotificationChannel(NotificationChannel(DOWNLOAD_CHANNEL,
                activity.getString(R.string.browser_downloads_channel), NotificationManager.IMPORTANCE_LOW))
        }
        val restoreChannel = permissionGranted &&
            manager.getNotificationChannel(DOWNLOAD_CHANNEL).importance != NotificationManager.IMPORTANCE_NONE
        try {
            if (restoreChannel) setDownloadChannelEnabled(activity, instrumentation, manager, enabled = false)
            ThrottledResponse().use { server ->
                fun row() = downloads.records().firstOrNull { it.name == server.filename }
                fun savedFile(): Uri? {
                    val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
                    return activity.contentResolver.query(collection, arrayOf(MediaStore.Downloads._ID),
                        "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.IS_PENDING} = 0",
                        arrayOf(server.filename), null)?.use {
                        if (it.moveToFirst()) ContentUris.withAppendedId(collection, it.getLong(0)) else null
                    }
                }
                try {
                    navigate(activity, instrumentation, server.address)
                    control(activity, instrumentation, "Download throttled fixture", click = true)
                    control(activity, instrumentation, "Download file?")
                    prepareFirstNotificationRequest(activity, instrumentation)
                    control(activity, instrumentation, "Save", click = true)
                    if (!permissionGranted) {
                        respondToNotificationRequest(instrumentation, allow = false)
                        assertTrue("Notification permission remains denied", !manager.areNotificationsEnabled())
                    }
                    await("First bytes reached the download") {
                        row()?.let { it.state == DownloadState.DOWNLOADING && it.bytesDownloaded > 0 } == true
                    }
                    openDownloads(activity, instrumentation)
                    control(activity, instrumentation, "Pause", click = true)
                    await("Download paused") { row()?.state == DownloadState.PAUSED }
                    val paused = checkNotNull(row())

                    val deletion = LinkedBlockingQueue<Result<ClearDataResult>>()
                    instrumentation.runOnMainSync {
                        val browser = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ManualTabView
                        browser.clearData(ClearDataRange.LAST_15_MINUTES, setOf(ClearDataType.DOWNLOADS)) { deletion.add(it) }
                    }
                    val deleted = checkNotNull(deletion.poll(10, TimeUnit.SECONDS)).getOrThrow()
                    assertEquals(setOf(ClearDataType.DOWNLOADS), deleted.cleared)
                    assertTrue(deleted.removedRows.getValue(ClearDataType.DOWNLOADS) >= 1)
                    assertTrue("No notification can provide the controls for this transfer", manager.activeNotifications.none {
                        it.notification.extras.getString(Notification.EXTRA_TITLE) == server.filename
                    })
                    assertEquals("The paused row survives only as a live transfer", paused.id, row()?.id)
                    control(activity, instrumentation, "Cancel")
                    server.sendWhilePaused.countDown()
                    server.sendRest.countDown()
                    control(activity, instrumentation, "Resume", click = true)

                    await("The download finished and its cleared history stayed empty") { row() == null && savedFile() != null }
                    val bytes = activity.contentResolver.openInputStream(checkNotNull(savedFile()))?.use { it.readBytes() }
                    assertTrue("Resume saved every byte of the attachment", bytes?.contentEquals(server.body) == true)
                } finally {
                    row()?.let { record ->
                        downloads.cancel(record.id)
                        downloads.remove(record.id) { }
                    }
                    savedFile()?.let { activity.contentResolver.delete(it, null, null) }
                }
            }
        } finally {
            if (restoreChannel) {
                setDownloadChannelEnabled(activity, instrumentation, manager, enabled = true)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !permissionGranted) {
                // The controller asks once per process. Other fixtures still need notification actions.
                instrumentation.uiAutomation.grantRuntimePermission(activity.packageName, POST_NOTIFICATIONS)
            }
        }
    }

    @JvmStatic fun saveOneUsePostAttachment(activity: MainActivity, instrumentation: Instrumentation) {
        val manager = activity.getSystemService(NotificationManager::class.java)
        val downloads = DownloadController.forContext(activity)
        ThrottledResponse(postOnly = true).use { server ->
            fun row() = downloads.records().firstOrNull { it.name == server.filename }
            try {
                navigate(activity, instrumentation, server.address)
                control(activity, instrumentation, "Download POST fixture", click = true)
                control(activity, instrumentation, "Download file?")
                control(activity, instrumentation, "Save", click = true)
                allowNotificationsIfRequested(activity, instrumentation)
                await("The original POST is downloading") {
                    row()?.let { it.state == DownloadState.DOWNLOADING && it.bytesDownloaded > 0 } == true
                }
                await("The one-use notification only offers Cancel") {
                    val task = manager.activeNotifications.firstOrNull {
                        it.notification.extras.getString(Notification.EXTRA_TITLE) == server.filename
                    }
                    task?.notification?.actions?.map { it.title.toString().lowercase() } == listOf("cancel")
                }
                openDownloads(activity, instrumentation)
                control(activity, instrumentation, "Cancel")
                assertFalse("The one-use row offers no Pause", findControl(instrumentation, "Pause", false, activity.packageName))
                control(activity, instrumentation, activity.getString(R.string.library_row_options, server.filename), click = true)
                control(activity, instrumentation, "Cancel")
                assertFalse("The one-use row menu offers no Pause",
                    findControl(instrumentation, "Pause", false, activity.packageName))
                assertTrue(instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                server.sendWhilePaused.countDown()
                server.sendRest.countDown()
                await("The one-use POST attachment completed") { row()?.state == DownloadState.COMPLETE }
                val uri = checkNotNull(downloads.fileUri(checkNotNull(row())))
                val bytes = activity.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                assertTrue("B9 saved the original response from the POST", bytes?.contentEquals(server.body) == true)
                assertEquals("The one-use export received only its original request", 1, server.requests.get())
            } finally {
                row()?.let { record ->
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

    private fun setDownloadChannelEnabled(activity: MainActivity, instrumentation: Instrumentation,
        manager: NotificationManager, enabled: Boolean,
    ) {
        fun channelEnabled() = manager.getNotificationChannel(DOWNLOAD_CHANNEL).importance != NotificationManager.IMPORTANCE_NONE
        if (channelEnabled() == enabled) return
        instrumentation.runOnMainSync {
            activity.startActivity(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, DOWNLOAD_CHANNEL))
        }
        control(activity, instrumentation, "Show notifications", click = true, ownerPackage = "com.android.settings")
        await("The operating system changed the download channel") { channelEnabled() == enabled }
        assertTrue(instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
        await("Returned to the sample browser") {
            instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == activity.packageName
        }
    }

    /** Model the first Save on a fresh install when another fixture left the sample permission denied. */
    @JvmStatic fun prepareFirstNotificationRequest(activity: MainActivity, instrumentation: Instrumentation) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            activity.checkSelfPermission(POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        val command = "pm clear-permission-flags --user current ${activity.packageName} $POST_NOTIFICATIONS user-set user-fixed"
        val output = ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText().trim() }
        check(output.isEmpty()) { "Could not reset the sample notification decision: $output" }
        instrumentation.runOnMainSync {
            B33DownloadTestHooks.resetNotificationRequest(DownloadController.forContext(activity))
        }
    }

    @JvmStatic fun allowNotificationsIfRequested(activity: MainActivity, instrumentation: Instrumentation) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            activity.checkSelfPermission(POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        respondToNotificationRequest(instrumentation, allow = true)
        await("Notification permission accepted") {
            activity.checkSelfPermission(POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun respondToNotificationRequest(instrumentation: Instrumentation, allow: Boolean) {
        val label = if (allow) "Allow" else "Don't allow"
        val button = if (allow) "permission_allow_button" else "permission_deny_button"
        await("Save requested notification permission") {
            val root = instrumentation.uiAutomation.rootInActiveWindow ?: return@await false
            if (root.packageName?.toString()?.contains("permissioncontroller") != true) return@await false
            val nodes = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
            repeat(128) {
                val node = nodes.pollFirst() ?: return@await false
                val matches = node.viewIdResourceName?.endsWith(":id/$button") == true || node.text?.toString() == label
                if (node.isVisibleToUser && matches && clickNode(node)) return@await true
                repeat(node.childCount.coerceAtMost(128 - nodes.size)) { index ->
                    node.getChild(index)?.let(nodes::addLast)
                }
            }
            false
        }
    }

    private fun navigate(activity: MainActivity, instrumentation: Instrumentation, address: String) {
        instrumentation.runOnMainSync {
            shell(activity).openOmnibox()
            activity.findViewById<EditText>(R.id.browser_address).apply {
                setText(address)
                onEditorAction(EditorInfo.IME_ACTION_GO)
            }
        }
    }

    private fun shell(activity: MainActivity): ManualTabView =
        activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ManualTabView

    private fun blockAddress(activity: MainActivity, instrumentation: Instrumentation, blocked: String): AtomicInteger {
        val denials = AtomicInteger()
        instrumentation.runOnMainSync {
            shell(activity).setNavigationRules(BrowserNavigationRules { address ->
                if (address != blocked) null else {
                    denials.incrementAndGet()
                    "Fixture site rule"
                }
            })
        }
        return denials
    }

    internal fun openDownloads(activity: MainActivity, instrumentation: Instrumentation) {
        control(activity, instrumentation, "Menu", click = true)
        B30MenuFixture.clickPageMenuItem(instrumentation, activity.getString(R.string.library_downloads))
    }

    fun verifyLibraryRow(activity: MainActivity, instrumentation: Instrumentation, name: String) {
        val complete = activity.getString(R.string.library_complete)
        await("Tap the completed Library download: $name") {
            val root = instrumentation.uiAutomation.rootInActiveWindow ?: return@await false
            root.packageName?.toString() == activity.packageName && root.findAccessibilityNodeInfosByText(name).any { row ->
                val summary = row.contentDescription?.toString()?.lines().orEmpty()
                row.isVisibleToUser && row.isClickable && summary.firstOrNull() == name && summary.lastOrNull() == complete &&
                    row.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
        }
    }

    fun control(activity: MainActivity, instrumentation: Instrumentation, label: String, click: Boolean = false,
        ownerPackage: String = activity.packageName,
    ) {
        await("Accessible control: $label") { findControl(instrumentation, label, click, ownerPackage) }
    }

    private fun findControl(instrumentation: Instrumentation, label: String, click: Boolean, ownerPackage: String): Boolean {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return false
        if (root.packageName?.toString() != ownerPackage) return false
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        repeat(192) {
            val node = queue.pollFirst() ?: return false
            val summary = node.contentDescription?.toString()
            val text = node.text?.toString()
            val matches = text.equals(label, ignoreCase = true) || summary.equals(label, ignoreCase = true) ||
                !click && listOfNotNull(summary, text).any { value -> value.lineSequence().any {
                    it.equals(label, ignoreCase = true) || it.startsWith("$label · ", ignoreCase = true)
                } }
            if (node.isVisibleToUser && matches && (!click || clickNode(node))) return true
            repeat(node.childCount.coerceAtMost(192 - queue.size)) { index ->
                node.getChild(index)?.let(queue::addLast)
            }
        }
        return false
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

    private class ThrottledResponse(private val failFirstRequest: Boolean = false,
        private val inlineDownload: Boolean = false, private val redirectRetry: Boolean = false,
        private val postOnly: Boolean = false,
        private val rangeSupported: Boolean = false,
        replaceOnRestart: Boolean = false,
    ) : AutoCloseable {
        private val listener = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        private val workers = Executors.newCachedThreadPool()
        val filename = "lemma-b33-${UUID.randomUUID()}." + if (inlineDownload) "txt" else "bin"
        private val path = "/b33/${UUID.randomUUID()}/"
        val address = "http://127.0.0.1:${listener.localPort}$path"
        val fileAddress = address + filename
        val redirectAddress = "http://localhost:${listener.localPort}/redirected.apk"
        val body = ByteArray(48 * CHUNK) { ((it * 31) xor (it ushr 8)).toByte() }
        val completedBody = if (replaceOnRestart) body.copyOf().apply { this[0] = 93 } else body
        val validator = "\"lemma-fixture-v1\""
        val resumeRange = AtomicReference<String?>()
        val resumeValidator = AtomicReference<String?>()
        val sendWhilePaused = CountDownLatch(1)
        val firstResponseClosed = CountDownLatch(1)
        val sendRest = CountDownLatch(1)
        val authenticatedRequests = AtomicInteger()
        val requests = AtomicInteger()
        val redirectedRequests = AtomicInteger()
        private val cookie = "lemma_b33_${UUID.randomUUID().toString().replace('-', '_')}=allowed"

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
            val requestLine = request.readLine()?.split(' ') ?: return
            val target = requestLine.getOrNull(1) ?: return
            val headers = mutableListOf<String>()
            while (true) {
                val header = request.readLine()
                if (header.isNullOrEmpty()) break
                headers.add(header)
            }
            val output = client.getOutputStream()
            if (target == "$path$filename") {
                val number = requests.incrementAndGet()
                if (postOnly && (requestLine[0] != "POST" || number != 1)) {
                    output.write(("HTTP/1.1 405 Method Not Allowed\r\nAllow: POST\r\n" +
                        "Content-Length: 0\r\nConnection: close\r\n\r\n").toByteArray())
                    return
                }
                val attempt = if (failFirstRequest) {
                    if (headers.none { it.startsWith("Cookie:", ignoreCase = true) && it.contains(cookie) }) {
                        output.write("HTTP/1.1 401 Unauthorized\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        return
                    }
                    authenticatedRequests.incrementAndGet()
                } else 0
                fun header(name: String) = headers.firstOrNull { it.substringBefore(':').equals(name, ignoreCase = true) }
                    ?.substringAfter(':')?.trim()
                val requestedRange = header("Range")
                val ifRange = header("If-Range")
                if (number > 1) {
                    resumeRange.set(requestedRange)
                    resumeValidator.set(ifRange)
                    if (redirectRetry) {
                        output.write(("HTTP/1.1 302 Found\r\nLocation: $redirectAddress\r\n" +
                            "Content-Length: 0\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray())
                        return
                    }
                }
                val offset = if (rangeSupported && ifRange == validator) {
                    requestedRange?.removePrefix("bytes=")?.removeSuffix("-")?.toIntOrNull()
                        ?.takeIf { it in 1 until body.size } ?: 0
                } else 0
                val data = if (number == 1) body else completedBody
                val status = if (offset > 0) "206 Partial Content" else "200 OK"
                output.write(("HTTP/1.1 $status\r\nContent-Type: " +
                    (if (inlineDownload) "text/plain" else "application/octet-stream") + "\r\n" +
                    (if (inlineDownload) "" else "Content-Disposition: attachment; filename=$filename\r\n") +
                    (if (rangeSupported) "Accept-Ranges: bytes\r\nETag: $validator\r\n" else "") +
                    (if (postOnly) "X-Lemma-Verified-Download-Get: GET\r\n" else "") +
                    (if (offset > 0) "Content-Range: bytes $offset-${body.lastIndex}/${body.size}\r\n" else "") +
                    "Content-Length: ${body.size - offset}\r\n" +
                    "Cache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray())
                if (failFirstRequest) {
                    output.write(body, 0, if (attempt == 1) CHUNK else body.size)
                    output.flush()
                    return
                }
                try {
                    var position = offset
                    while (position < data.size) {
                        if (number == 1 && position >= 12 * CHUNK && !sendWhilePaused.await(25, TimeUnit.SECONDS)) return
                        if (position >= 27 * CHUNK && !sendRest.await(25, TimeUnit.SECONDS)) return
                        val size = minOf(CHUNK, data.size - position)
                        output.write(data, position, size)
                        output.flush()
                        position += size
                        if (position < 12 * CHUNK) Thread.sleep(35)
                        // Leave time for a persisted progress checkpoint before the second gate.
                        if (number > 1 && position in 25 * CHUNK until 26 * CHUNK) Thread.sleep(800)
                    }
                } finally { if (number == 1) firstResponseClosed.countDown() }
            } else if (target == path) {
                val download = if (postOnly) {
                    "<form action=\"$path$filename\" method=\"post\"><button type=\"submit\">Download POST fixture</button></form>"
                } else "<a href=\"$path$filename\" download>Download throttled fixture</a>"
                val page = ("<!doctype html><title>Throttled download fixture</title>" +
                    download +
                    "<p><a id=blob download=\"$filename\">Download blob fixture</a>" +
                    "<script>const bytes=new Uint8Array(${body.size});for(let i=0;i<bytes.length;i++){bytes[i]=(i*31)^(i>>>8);}" +
                    "document.getElementById('blob').href=URL.createObjectURL(new Blob([bytes],{type:'text/plain'}));</script>").toByteArray()
                output.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html;charset=utf-8\r\n" +
                    (if (failFirstRequest) "Set-Cookie: $cookie; Path=$path; SameSite=Lax\r\n" else "") +
                    "Content-Length: ${page.size}\r\nConnection: close\r\n\r\n").toByteArray())
                output.write(page)
            } else if (target == "/redirected.apk") {
                redirectedRequests.incrementAndGet()
                output.write(("HTTP/1.1 200 OK\r\nContent-Type: application/vnd.android.package-archive\r\n" +
                    "Content-Disposition: attachment; filename=redirected.apk\r\nContent-Length: ${body.size}\r\n" +
                    "Cache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray())
                output.write(body)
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

    private const val DOWNLOAD_CHANNEL = "lemma_browser_downloads"
}
