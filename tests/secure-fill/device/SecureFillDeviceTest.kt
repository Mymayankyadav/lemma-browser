// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.graphics.Color
import android.os.SystemClock
import android.test.ActivityInstrumentationTestCase2
import org.lemma.browser.agent.DriveGeckoView
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.GeckoDriveBrowser
import org.lemma.browser.agent.PageMapper
import org.lemma.browser.agent.PageRead
import org.lemma.browser.agent.PageScope
import org.lemma.browser.core.DriveRuntimeFixture
import org.lemma.browser.securefill.SecureFillGeckoFixture
import org.mozilla.geckoview.WebExtension
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

@Suppress("DEPRECATION")
class SecureFillDeviceTest : ActivityInstrumentationTestCase2<MainActivity>(MainActivity::class.java) {
    fun testNativeKeysFillAndCaptureMasksTheCode() {
        val owner = activity
        val device = instrumentation
        val html = device.context.assets.open("fill.html").use { it.readBytes() }
        ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { server ->
            val responder = thread(name = "B23 loopback fixture") {
                while (!server.isClosed) {
                    try {
                        server.accept().use { client ->
                            client.soTimeout = 3_000
                            val headers = client.getInputStream().bufferedReader(Charsets.US_ASCII)
                            while (!headers.readLine().isNullOrEmpty()) continue
                            val out = client.getOutputStream()
                            out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                                "Connection: close\r\nContent-Length: ${html.size}\r\n\r\n").toByteArray(Charsets.US_ASCII))
                            out.write(html)
                        }
                    } catch (_: IOException) {
                        if (server.isClosed) return@thread
                    }
                }
            }
            try {
                val page = URI("http://127.0.0.1:${server.localPort}/")
                val runtime = device.ui { DriveRuntimeFixture.runtime(owner) }
                val installed = CompletableFuture<WebExtension>()
                device.ui {
                    PageMapper.install(runtime).accept({ installed.complete(checkNotNull(it)) },
                        { installed.completeExceptionally(checkNotNull(it)) })
                }
                val extension = installed.get(90, TimeUnit.SECONDS)
                val browser = device.ui {
                    val view = DriveGeckoView(owner)
                    owner.setContentView(view)
                    GeckoDriveBrowser(view, runtime, extension, owner::hasWindowFocus,
                        { it.scheme == page.scheme && it.host == page.host && it.port == page.port }, { false }).also {
                        it.enableSecureFill()
                        it.openOwnerPage(page)
                    }
                }
                try {
                    val deadline = SystemClock.elapsedRealtime() + 20_000
                    var target: ElementRef? = null
                    while (target == null && SystemClock.elapsedRealtime() < deadline) {
                        val snapshot = runCatching {
                            device.ui { browser.read(PageRead(PageScope.PAGE)) }.get(4, TimeUnit.SECONDS).data
                        }.getOrNull()
                        if (snapshot != null) {
                            val entries = snapshot.getJSONArray("elements")
                            val field = (0 until entries.length()).map(entries::getJSONObject)
                                .firstOrNull { it.optString("autocomplete") == "one-time-code" }
                            if (field != null) target = ElementRef(snapshot.getString("id"), field.getString("ref"))
                        }
                        if (target == null) SystemClock.sleep(50)
                    }
                    val field = checkNotNull(target)
                    check(device.ui { SecureFillGeckoFixture.typeSyntheticCode(browser, field) }.toCompletableFuture()
                        .get(20, TimeUnit.SECONDS))
                    val capture = device.ui { browser.read(PageRead(PageScope.VIEWPORT, screenshot = true)) }
                        .get(10, TimeUnit.SECONDS)
                    val entries = capture.data.getJSONArray("elements")
                    val result = (0 until entries.length()).map(entries::getJSONObject)
                        .first { it.optString("autocomplete") == "one-time-code" }
                    check(result.getJSONObject("states").getBoolean("filled") && result.getString("value") == "••••")
                    check(!capture.data.toString().contains("5937"))
                    val bitmap = checkNotNull(capture.screenshot)
                    try {
                        val pixels = IntArray(bitmap.width * bitmap.height)
                        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                        check(pixels.contains(Color.rgb(108, 108, 108)))
                        check(pixels.none { Color.red(it) > 170 && Color.blue(it) > 170 && Color.green(it) < 60 })
                    } finally {
                        bitmap.recycle()
                    }
                    device.ui { checkNotNull(browser.view.session).loadUri(page.resolve("continuation/5937").toString()) }
                    val changedBy = SystemClock.elapsedRealtime() + 10_000
                    while (!device.ui(browser::needsOwnerAfterSecureFill) && SystemClock.elapsedRealtime() < changedBy) {
                        SystemClock.sleep(50)
                    }
                    check(device.ui(browser::needsOwnerAfterSecureFill))
                    check(device.ui { browser.tabs().single().title } == "Private page")
                    check(runCatching { device.ui { browser.read() }.get(4, TimeUnit.SECONDS) }.isFailure)
                } finally {
                    device.ui { browser.close() }
                }
            } finally {
                server.close()
                responder.join(3_000)
            }
        }
    }

    private fun <T> Instrumentation.ui(block: () -> T): T {
        val result = CompletableFuture<T>()
        runOnMainSync { runCatching(block).onSuccess(result::complete).onFailure(result::completeExceptionally) }
        return result.get(5, TimeUnit.SECONDS)
    }
}
