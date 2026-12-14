// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.view.KeyEvent
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import junit.framework.Assert.assertFalse
import org.lemma.browser.shell.PrivateTabsActivity

/** Private media restrictions in the real dedicated browser window. */
@Suppress("DEPRECATION")
class B49SaveFixture : GuardedBrowserFixtureTest() {
    fun testPrivateHttpImageAndVideoDoNotOfferForbiddenSaveActions() {
        val test = instrumentation
        PersonalTabsFixture.withFreshV12Tabs(test, this::getActivity) { activity, context, _ ->
            MediaPage(test).use { page ->
                try {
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
                } finally {
                    test.runOnMainSync { PrivateTabsActivity.stop(context) }
                    PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "finish the Private save fixture")
                }
            }
        }
    }

    private class MediaPage(test: Instrumentation) : AutoCloseable {
        private val image = test.context.assets.open("b30-swatch.png").use { it.readBytes() }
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
                            "/swatch.png" -> "image/png" to image
                            "/clip.mp4" -> "video/mp4" to video
                            "/image" -> "text/html; charset=utf-8" to html(
                                "<h1>B49 image page</h1><img width='160' height='160' src='/swatch.png' alt='B49 fixture image'>")
                            "/video" -> "text/html; charset=utf-8" to html(
                                "<h1>B49 video page</h1><video width='240' height='180' aria-label='B49 fixture video' src='/clip.mp4' poster='/swatch.png'></video>")
                            else -> "text/plain; charset=utf-8" to "Unknown fixture resource".toByteArray()
                        }
                        val status = if (path in setOf("/swatch.png", "/clip.mp4", "/image", "/video")) "200 OK" else "404 Not Found"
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
