// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.app.Instrumentation
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.text.format.Formatter
import android.view.KeyEvent
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertFalse
import junit.framework.Assert.assertNull
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.PrivateTabsActivity
import org.lemma.browser.shell.B49PrivatePinReceipt
import org.lemma.browser.shell.R
import org.lemma.browser.shell.features.DownloadController

/** Private media restrictions in the real dedicated browser window. */
@Suppress("DEPRECATION")
class B49SaveFixture : GuardedBrowserFixtureTest() {
    fun testPrivateHttpImageAndVideoDoNotOfferForbiddenSaveActions() {
        val test = instrumentation
        PersonalTabsFixture.withFreshB49Tabs(test, this::getActivity) { activity, context, _ ->
            MediaPage(test).use { page ->
                PersonalReturn(test, activity, context).use {
                    test.runOnMainSync { PrivateTabsActivity.open(activity, page.address + "/image") }
                    B49DeviceControls.visible(test, "Private, switch to Personal")
                    B49DeviceControls.longPress(test, "B49 fixture image")
                    B49DeviceControls.visible(test, "Image options")
                    B49DeviceControls.visible(test, "Open image in new tab, Private")
                    assertFalse("An HTTP image must not offer Download image",
                        PersonalTabsFixture.findControl(test, "Download image", false, 1_000, null))
                    test.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    test.runOnMainSync { PrivateTabsActivity.open(activity, page.address + "/video") }
                    B49DeviceControls.visible(test, "B49 video page")
                    B49DeviceControls.longPress(test, "B49 fixture video")
                    B49DeviceControls.visible(test, "Video options")
                    for (label in listOf("Save options…", "Save this moment")) {
                        assertFalse("Private video leaked " + label,
                            PersonalTabsFixture.findControl(test, label, false, 1_000, null))
                    }
                }
            }
        }
    }

    fun testTrustedPrivateHttpsImageSavesWithoutPersonalDownloadRecord() {
        verifyPrivateImageSave(profilesEnabled = true)
    }

    fun testFlagOffPrivateImageRetainsTheDownloadDialogAndSkipsPersonalHistory() {
        verifyPrivateImageSave(profilesEnabled = false)
    }

    private fun verifyPrivateImageSave(profilesEnabled: Boolean) {
        val test = instrumentation
        PersonalTabsFixture.withFreshProfileRouting(test, this::getActivity, profilesEnabled) { activity, context, _ ->
            MediaPage(test).use { page ->
                Bf4PasskeyTlsFixture().use { tls ->
                    tls.verifyHandshake()
                    val securePage = tls.registerPage(URI(page.address + page.pagePath))
                    val secureImage = tls.registerPage(URI(page.address + page.imagePath))
                    assertEquals("https", secureImage.scheme)
                    val resolver = context.contentResolver
                    val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
                    val filename = page.imagePath.removePrefix("/")
                    val store = File(context.noBackupFilesDir, "lemma-downloads")
                    fun snapshot() = store.takeIf(File::isFile)?.readBytes()
                    val downloads = DownloadController.forContext(context)
                    val before = snapshot()
                    fun published(): Uri? = resolver.query(collection,
                        arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.MIME_TYPE),
                        "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.IS_PENDING} = 0",
                        arrayOf(filename), null)?.use { cursor ->
                        if (!cursor.moveToFirst()) null else {
                            assertEquals("image/png", cursor.getString(1))
                            val result = ContentUris.withAppendedId(collection, cursor.getLong(0))
                            assertFalse("Only one matching published file", cursor.moveToNext())
                            result
                        }
                    }
                    PersonalReturn(test, activity, context) {
                        published()?.let { assertEquals(1, resolver.delete(it, null, null)) }
                    }.use { personal ->
                        assertNull(published())
                        // Create the real Private Gecko session before the one-shot debug fixture pin.
                        test.runOnMainSync { PrivateTabsActivity.open(activity, page.address + "/image") }
                        B49DeviceControls.visible(test, "B49 image page")
                        val pinned = CompletableFuture<Boolean>()
                        val receipt = B49PrivatePinReceipt(Handler(Looper.getMainLooper())) {
                            pinned.complete(it == Activity.RESULT_OK)
                        }
                        context.sendBroadcast(Intent("org.lemma.browser.sample.B49_PIN_PRIVATE_FIXTURE")
                            .setClassName(context.packageName, "org.lemma.browser.shell.B49PrivateTlsFixtureReceiver")
                            .putExtra("page", securePage.toASCIIString())
                            .putExtra("certificate", tls.certificateEncoding())
                            .putExtra("receipt", receipt))
                        assertTrue("Synthetic certificate pin was installed in the actual Private session",
                            pinned.get(10, TimeUnit.SECONDS))
                        B49DeviceControls.navigate(test, activity, securePage.toASCIIString())
                        B49DeviceControls.visible(test, "B49 HTTPS image loaded")
                        B49DeviceControls.longPress(test, "B49 fixture image")
                        B49DeviceControls.visible(test, "Image options")
                        B49DeviceControls.click(test, "Download image")
                        if (profilesEnabled) {
                            B49DeviceControls.visible(test, "Save to this device?")
                            val details = activity.getString(R.string.b49_save_details, filename,
                                Formatter.formatFileSize(activity, page.image.size.toLong()))
                            B49DeviceControls.visible(test, details)
                            B49DeviceControls.visible(test, "Cancel")
                            B49DeviceControls.click(test, "Save image")
                        } else {
                            B49DeviceControls.visible(test, "Download file?")
                            B49DeviceControls.visible(test, activity.getString(R.string.browser_download_description, filename))
                            assertFalse("Opt-out must keep the original Private download prompt",
                                PersonalTabsFixture.findControl(test, "Save to this device?", false, 1_000, null))
                            B49DeviceControls.visible(test, "Cancel")
                            B49DeviceControls.click(test, "Save")
                        }
                        val deadline = SystemClock.elapsedRealtime() + 15_000L
                        var uri = published()
                        while (uri == null && SystemClock.elapsedRealtime() < deadline) {
                            SystemClock.sleep(50)
                            uri = published()
                        }
                        val saved = checkNotNull(uri) { "Private HTTPS image was not published in Downloads" }
                        assertTrue("Saved image has the actual fixture bytes",
                            resolver.openInputStream(saved)!!.use { it.readBytes() }.contentEquals(page.image))
                        personal.stopAndAwait("close Private after saving")
                        assertEquals(saved, published())
                        assertFalse("Personal Downloads must not list a Private save",
                            downloads.records().any { it.name == filename })
                        val after = snapshot()
                        assertTrue("The durable Personal download index is unchanged",
                            if (before == null) after == null else after != null && before.contentEquals(after))
                    }
                }
            }
        }
    }

    private inner class PersonalReturn(
        private val test: Instrumentation,
        private var host: MainActivity,
        private val context: Context,
        private val removeSavedFile: () -> Unit = {},
    ) : AutoCloseable {
        private var task = -1

        init {
            test.runOnMainSync { task = host.taskId }
            check(task >= 0) { "The Personal host must own a live task" }
        }

        private val monitor = test.addMonitor(MainActivity::class.java.name, null, false)

        // Android may reclaim the stopped Personal host while Private owns the foreground.
        private fun hasPersonalFocus(): Boolean {
            if (host.isDestroyed) {
                val resumed = monitor.lastActivity as? MainActivity ?: return false
                if (resumed.isDestroyed || resumed.isFinishing || resumed.taskId != task) return false
                host = resumed
                setActivity(resumed) // Destroy the live host before withFreshTabs resets its store.
            }
            return !host.isDestroyed && !host.isFinishing && host.taskId == task && host.hasWindowFocus()
        }

        fun stopAndAwait(stage: String) {
            test.runOnMainSync { PrivateTabsActivity.stop(context) }
            PersonalTabsFixture.awaitWindow(host, ::hasPersonalFocus, stage)
        }

        override fun close() {
            // Keep the first failure and still remove the file and monitor if the return fails.
            AutoCloseable { test.removeMonitor(monitor) }.use {
                AutoCloseable { removeSavedFile() }.use {
                    stopAndAwait("finish the Private save fixture")
                }
            }
        }
    }

    private class MediaPage(test: Instrumentation) : AutoCloseable {
        private val id = UUID.randomUUID().toString()
        val pagePath = "/b49-image-$id"
        val imagePath = "/b49-$id.png"
        val image = test.context.assets.open("b30-swatch.png").use { it.readBytes() }
        private val video = test.context.assets.open("b30-protected.mp4").use { it.readBytes() }
        private val listener = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val address = "http://127.0.0.1:" + listener.localPort
        private val worker = thread(name = "B49 media fixture", isDaemon = true) {
            while (!listener.isClosed) {
                try {
                    listener.accept().use { socket ->
                        socket.soTimeout = 2_000
                        val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                        val path = reader.readLine()?.split(' ')?.getOrNull(1)
                        while (reader.readLine()?.isNotEmpty() == true) Unit
                        val (type, body) = when (path) {
                            "/swatch.png", imagePath -> "image/png" to image
                            "/clip.mp4" -> "video/mp4" to video
                            "/image" -> "text/html; charset=utf-8" to html(
                                "<h1>B49 image page</h1><img width='160' height='160' src='/swatch.png' alt='B49 fixture image'>")
                            pagePath -> "text/html; charset=utf-8" to html(
                                "<h1 id='ready'>Loading B49 HTTPS image</h1><img width='160' height='160' src='$imagePath' " +
                                    "alt='B49 fixture image' onload=\"document.getElementById('ready').textContent='B49 HTTPS image loaded'\">")
                            "/video" -> "text/html; charset=utf-8" to html(
                                "<h1>B49 video page</h1><video width='240' height='180' aria-label='B49 fixture video' src='/clip.mp4' poster='/swatch.png'></video>")
                            else -> "text/plain; charset=utf-8" to "Unknown fixture resource".toByteArray()
                        }
                        val status = if (path in setOf("/swatch.png", "/clip.mp4", "/image", "/video", pagePath, imagePath)) "200 OK" else "404 Not Found"
                        socket.getOutputStream().apply {
                            write(("HTTP/1.1 " + status + "\r\nContent-Type: " + type + "\r\nContent-Length: " +
                                body.size + "\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                            write(body)
                            flush()
                        }
                    }
                } catch (_: IOException) {
                    // Speculative Gecko connections can close without a request.
                }
            }
        }

        private fun html(body: String) = ("<!doctype html><meta name='viewport' content='width=device-width'>" +
            "<title>B49 media</title>" + body).toByteArray(Charsets.UTF_8)

        override fun close() {
            listener.close()
            worker.join(3_000)
            check(!worker.isAlive)
        }
    }
}
