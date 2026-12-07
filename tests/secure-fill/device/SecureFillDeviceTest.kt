// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.graphics.Color
import android.os.SystemClock
import android.test.ActivityInstrumentationTestCase2
import android.util.SparseArray
import android.view.KeyEvent
import android.view.autofill.AutofillValue
import org.json.JSONObject
import org.lemma.browser.agent.DriveGeckoView
import org.lemma.browser.agent.DriveMode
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

@Suppress("DEPRECATION")
class SecureFillDeviceTest : ActivityInstrumentationTestCase2<MainActivity>(MainActivity::class.java) {
    private val editorStayedEmpty = CompletableFuture<Boolean>()
    private val passwordDelivered = CompletableFuture<Boolean>()
    private val passwordInvalidated = CompletableFuture<Boolean>()
    private val invalidatePassword = CountDownLatch(1)

    fun testNativeEditorFillsAndCaptureMasksTheCode() = withFixture("/") { browser, page, field ->
        val device = instrumentation
        check(device.ui { SecureFillGeckoFixture.typeSyntheticCode(browser, field) }.toCompletableFuture()
            .get(20, TimeUnit.SECONDS))
        val capture = device.ui { browser.read(PageRead(PageScope.VIEWPORT, screenshot = true)) }
            .get(10, TimeUnit.SECONDS)
        val result = mappedField(capture.data, "autocomplete", "one-time-code") ?: error("Missing code field")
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
        await { device.ui(browser::needsOwnerAfterSecureFill) }
        check(device.ui { browser.tabs().single().title.isEmpty() })
        check(runCatching { device.ui { browser.read() }.get(4, TimeUnit.SECONDS) }.isFailure)
    }

    fun testNativeEditorRefusesAFieldChangedDuringCommit() = withFixture("/editor-invalidated") { browser, _, field ->
        check(!instrumentation.ui { SecureFillGeckoFixture.typeSyntheticCode(browser, field) }.toCompletableFuture()
            .get(20, TimeUnit.SECONDS))
        check(editorStayedEmpty.get(10, TimeUnit.SECONDS))
    }

    fun testSameDocumentNavigationReturnsTheKeyboardToTheOwner() = withFixture("/fragment-change") { browser, _, field ->
        val device = instrumentation
        check(!device.ui { SecureFillGeckoFixture.typeSyntheticCode(browser, field) }.toCompletableFuture()
            .get(20, TimeUnit.SECONDS))
        fun state() = runCatching {
            device.ui { browser.read(PageRead(PageScope.PAGE)) }.get(4, TimeUnit.SECONDS).data
        }.getOrNull()
        await {
            val code = state()?.let { mappedField(it, "autocomplete", "one-time-code") }
            code?.getJSONObject("states")?.optBoolean("filled") == true
        }
        device.sendKeyDownUpSync(KeyEvent.KEYCODE_X)
        await {
            val ownerField = state()?.let { mappedField(it, "name", "Darkroom code") }
            ownerField?.optJSONObject("states")?.optBoolean("filled") == true
        }
    }

    fun testAndroidAutofillWritesTheApprovedPasswordWithoutRunningThePreEditHandler() =
        verifyAndroidAutofill("/password-native")

    fun testAndroidAutofillReceivesTheWriteInAClosedShadowForm() =
        verifyAndroidAutofill("/password-closed")

    private fun verifyAndroidAutofill(path: String) =
        withFixture(path, password = true) { browser, _, field ->
            val result = instrumentation.ui {
                SecureFillGeckoFixture.requestSyntheticDataset(browser, field) { id, authorized ->
                    check(authorized())
                    registerDatasetStructure(browser, id)
                    deliverDataset(browser, id)
                    CompletableFuture.completedFuture(true)
                }
            }
            check(result.toCompletableFuture().get(20, TimeUnit.SECONDS))
            check(passwordDelivered.get(5, TimeUnit.SECONDS))
            val mapped = instrumentation.ui { browser.read(PageRead(PageScope.PAGE)) }.get(5, TimeUnit.SECONDS).data
            val target = checkNotNull(mappedField(mapped, "name", "Password field"))
            check(target.getJSONObject("states").getBoolean("filled") && target.getString("value") == "••••")
            check(!mapped.toString().contains("SyntheticFixturePassword"))
        }

    fun testAndroidAutofillRefusesARevokedPasswordTarget() =
        withFixture("/password-invalidated", password = true) { browser, _, field ->
            val requested = CompletableFuture<Int>()
            val result = instrumentation.ui {
                SecureFillGeckoFixture.requestSyntheticDataset(browser, field) { id, authorized ->
                    check(authorized())
                    registerDatasetStructure(browser, id)
                    requested.complete(id)
                    CompletableFuture.completedFuture(true)
                }
            }
            val id = requested.get(12, TimeUnit.SECONDS)
            invalidatePassword.countDown()
            check(passwordInvalidated.get(8, TimeUnit.SECONDS))
            instrumentation.ui { deliverDataset(browser, id) }
            check(!result.toCompletableFuture().get(12, TimeUnit.SECONDS))
            val mapped = instrumentation.ui { browser.read(PageRead(PageScope.PAGE)) }.get(5, TimeUnit.SECONDS).data
            val target = checkNotNull(mappedField(mapped, "name", "Password field"))
            check(!target.getJSONObject("states").getBoolean("filled"))
        }

    private fun registerDatasetStructure(browser: GeckoDriveBrowser, id: Int) {
        val structure = FixtureAutofillStructure(browser.view.autofillId)
        browser.view.onProvideAutofillVirtualStructure(structure, 0)
        check(structure.containsVirtualId(id))
    }

    private fun deliverDataset(browser: GeckoDriveBrowser, id: Int) {
        val values = SparseArray<AutofillValue>(1)
        values.put(id, AutofillValue.forText("SyntheticFixturePassword"))
        browser.view.autofill(values)
    }

    private fun withFixture(path: String, password: Boolean = false, verify: (GeckoDriveBrowser, URI, ElementRef) -> Unit) {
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
                            val route = headers.readLine()?.split(' ')?.getOrNull(1).orEmpty()
                            while (!headers.readLine().isNullOrEmpty()) continue
                            if (route.startsWith("/edit-done?empty=")) {
                                editorStayedEmpty.complete(route == "/edit-done?empty=true")
                            }
                            if (route == "/wait-for-password-change") invalidatePassword.await(8, TimeUnit.SECONDS)
                            if (route.startsWith("/password-delivered?ok=")) {
                                passwordDelivered.complete(route == "/password-delivered?ok=true")
                            }
                            if (route.startsWith("/password-invalidated?empty=")) {
                                passwordInvalidated.complete(route == "/password-invalidated?empty=true")
                            }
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
                val page = URI("http://127.0.0.1:${server.localPort}$path")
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
                        if (password) it.onDriveModeChanged(DriveMode.DRIVING)
                        it.openOwnerPage(page)
                    }
                }
                try {
                    var target: ElementRef? = null
                    await {
                        val snapshot = runCatching {
                            device.ui { browser.read(PageRead(PageScope.PAGE)) }.get(4, TimeUnit.SECONDS).data
                        }.getOrNull()
                        if (snapshot != null) {
                            val field = if (password) mappedField(snapshot, "name", "Password field")
                            else mappedField(snapshot, "autocomplete", "one-time-code")
                            if (field != null) target = ElementRef(snapshot.getString("id"), field.getString("ref"))
                        }
                        target != null
                    }
                    verify(browser, page, checkNotNull(target))
                } finally {
                    device.ui { browser.close() }
                }
            } finally {
                invalidatePassword.countDown()
                server.close()
                responder.join(3_000)
            }
        }
    }

    private fun mappedField(page: JSONObject, key: String, value: String): JSONObject? {
        val entries = page.getJSONArray("elements")
        return (0 until entries.length()).asSequence().map(entries::getJSONObject)
            .firstOrNull { it.optString("role") == "textbox" && it.optString(key) == value }
    }

    private fun await(ready: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 20_000
        do {
            if (ready()) return
            SystemClock.sleep(50)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Timed out waiting for the secure fill fixture")
    }

    private fun <T> Instrumentation.ui(block: () -> T): T {
        val result = CompletableFuture<T>()
        runOnMainSync { runCatching(block).onSuccess(result::complete).onFailure(result::completeExceptionally) }
        return result.get(5, TimeUnit.SECONDS)
    }
}
