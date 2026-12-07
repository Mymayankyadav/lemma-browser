// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.graphics.Bitmap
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

private const val SYNTHETIC_PASSWORD = "SyntheticFixturePassword"

@Suppress("DEPRECATION")
class SecureFillDeviceTest : ActivityInstrumentationTestCase2<MainActivity>(MainActivity::class.java) {
    private val editorRefusedPrivately = CompletableFuture<Boolean>()
    private val replacementRequested = CompletableFuture<Unit>()
    private val passwordDelivered = CompletableFuture<Boolean>()
    private val passwordInvalidated = CompletableFuture<Boolean>()
    private val codeConsumed = CompletableFuture<Boolean>()
    private val invalidatePassword = CountDownLatch(1)

    fun testSecurePromptFocusAndCheckoutDepartureUseDistinctLifecyclePaths() {
        val owner = activity
        await("the unlocked fixture activity") { instrumentation.ui(owner::hasWindowFocus) }
        instrumentation.ui { SecureFillGeckoFixture.checkDriveFocusTransitions(owner) }.get(5, TimeUnit.SECONDS)
    }

    fun testNativeEditorFillsAndCaptureMasksTheCode() = withFixture("/") { browser, page, field ->
        val device = instrumentation
        check(device.ui { SecureFillGeckoFixture.typeSyntheticCode(browser, field) }.toCompletableFuture()
            .get(20, TimeUnit.SECONDS))
        val capture = device.ui { browser.read(PageRead(PageScope.VIEWPORT, screenshot = true)) }
            .get(10, TimeUnit.SECONDS)
        val result = mappedField(capture.data, "autocomplete", "one-time-code") ?: error("Missing code field")
        check(result.getJSONObject("states").getBoolean("filled") && result.getString("value") == "••••")
        check(!capture.data.toString().contains("5937"))
        val pixels = checkNotNull(capture.screenshot).readAndRecycle()
        check(pixels.contains(Color.rgb(108, 108, 108)))
        check(pixels.none { Color.red(it) > 170 && Color.blue(it) > 170 && Color.green(it) < 60 })
        device.ui { checkNotNull(browser.view.session).loadUri(page.resolve("continuation/5937").toString()) }
        await("the owner handoff") { device.ui(browser::needsOwnerAfterSecureFill) }
        check(device.ui { browser.tabs().single().title.isEmpty() })
        check(runCatching { device.ui { browser.read() }.get(4, TimeUnit.SECONDS) }.isFailure)
    }

    fun testNativeEditorRefusesAFieldChangedDuringCommit() = withFixture("/editor-invalidated") { browser, _, field ->
        check(!instrumentation.ui { SecureFillGeckoFixture.typeSyntheticCode(browser, field) }.toCompletableFuture()
            .get(20, TimeUnit.SECONDS))
        check(editorRefusedPrivately.get(10, TimeUnit.SECONDS))
    }

    fun testSameDocumentNavigationReturnsTheKeyboardToTheOwner() = withFixture("/fragment-change") { browser, _, field ->
        val device = instrumentation
        check(!device.ui { SecureFillGeckoFixture.typeSyntheticCode(browser, field) }.toCompletableFuture()
            .get(20, TimeUnit.SECONDS))
        fun state() = runCatching {
            device.ui { browser.read(PageRead(PageScope.PAGE)) }.get(4, TimeUnit.SECONDS).data
        }.getOrNull()
        await("partial code entry") {
            val code = state()?.let { mappedField(it, "autocomplete", "one-time-code") }
            code?.getJSONObject("states")?.optBoolean("filled") == true
        }
        device.sendKeyDownUpSync(KeyEvent.KEYCODE_X)
        await("the owner's keyboard input") {
            val ownerField = state()?.let { mappedField(it, "name", "Darkroom code") }
            ownerField?.optJSONObject("states")?.optBoolean("filled") == true
        }
    }

    fun testDocumentReplacementSettlesInterruptedNativeCodeEntry() =
        withFixture("/document-replacement") { browser, _, field ->
            val device = instrumentation
            val outcome = device.ui { SecureFillGeckoFixture.typeSyntheticCodeSettled(browser, field) }
            replacementRequested.get(10, TimeUnit.SECONDS)
            val (filled, settled) = outcome.toCompletableFuture().get(20, TimeUnit.SECONDS)
            check(!filled) { "The interrupted fill reported success" }
            check(settled) { "Missing renderer settlement after the interrupted fill" }
            await("the owner handoff after document replacement") { device.ui(browser::needsOwnerAfterSecureFill) }
            check(runCatching { device.ui { browser.read() }.get(4, TimeUnit.SECONDS) }.isFailure)
        }

    fun testCodeConsumedOnTheFinalInputReportsFilledAndClosesPublication() =
        consumedCode("/code-consumed", expectedFilled = true)

    fun testCodeConsumedEarlyStopsTheRemainingInputAndClosesPublication() =
        consumedCode("/code-consumed-early", expectedFilled = false)

    fun testTheFinalCodeInputMayChangeTheFragmentAfterDelivery() = withFixture("/final-fragment") { browser, _, field ->
        val device = instrumentation
        val (filled, settled) = device.ui { SecureFillGeckoFixture.typeSyntheticCodeSettled(browser, field) }
            .toCompletableFuture().get(20, TimeUnit.SECONDS)
        check(filled && settled)
        check(codeConsumed.get(5, TimeUnit.SECONDS))
        val mapped = device.ui { browser.read(PageRead(PageScope.PAGE)) }.get(5, TimeUnit.SECONDS).data
        check(!mapped.toString().contains("5937"))
    }

    private fun consumedCode(path: String, expectedFilled: Boolean) = withFixture(path) { browser, _, field ->
        val device = instrumentation
        val (filled, settled) = device.ui { SecureFillGeckoFixture.typeSyntheticCodeSettled(browser, field) }
            .toCompletableFuture().get(20, TimeUnit.SECONDS)
        check(filled == expectedFilled && settled)
        check(codeConsumed.get(5, TimeUnit.SECONDS))
        // A timed-out instrumentation wait is not evidence of a redaction refusal.
        check(device.ui { browser.read(PageRead(PageScope.PAGE, screenshot = true)) }
            .handle { page, failure -> page == null && failure != null }.get(5, TimeUnit.SECONDS))
    }

    fun testAndroidAutofillWritesTheApprovedPasswordWithoutRunningThePreEditHandler() =
        withFixture("/password-native", password = true) { browser, _, field ->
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
            check(!mapped.toString().contains(SYNTHETIC_PASSWORD))
        }

    fun testClosedShadowPasswordRemainsOpaqueAndMasked() =
        withFixture("/password-closed") { browser, _, _ ->
            val capture = instrumentation.ui { browser.read(PageRead(PageScope.PAGE, screenshot = true)) }
                .get(10, TimeUnit.SECONDS)
            val pixels = checkNotNull(capture.screenshot).readAndRecycle()
            check(mappedField(capture.data, "name", "Password field") == null)
            check(mappedField(capture.data, "autocomplete", "current-password") == null)
            check(!capture.data.toString().contains(SYNTHETIC_PASSWORD))
            check(pixels.any { Color.green(it) > 170 && Color.red(it) < 60 && Color.blue(it) < 60 }) {
                "Missing the visible fixture marker"
            }
            check(pixels.none { Color.red(it) > 170 && Color.green(it) < 60 && Color.blue(it) < 60 }) {
                "Closed password pixels escaped masking"
            }
        }

    fun testConsumedPasswordReportsFilledAndClosesPublication() =
        withFixture("/password-consumed", password = true) { browser, _, field ->
            val device = instrumentation
            val result = device.ui {
                SecureFillGeckoFixture.requestSyntheticDataset(browser, field) { id, authorized ->
                    check(authorized())
                    registerDatasetStructure(browser, id)
                    deliverDataset(browser, id)
                    CompletableFuture.completedFuture(true)
                }
            }
            check(result.toCompletableFuture().get(20, TimeUnit.SECONDS))
            check(passwordDelivered.get(5, TimeUnit.SECONDS))
            check(device.ui { browser.read(PageRead(PageScope.PAGE, screenshot = true)) }
                .handle { page, failure -> page == null && failure != null }.get(5, TimeUnit.SECONDS))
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

    fun testARefusedPasswordDatasetCanRetryWithAFreshVirtualId() = retryPassword("/password-retry", cancelBeforeDelivery = false)

    fun testCancelledPasswordManagerRequestCannotFillTheNextApproval() =
        retryPassword("/password-native", cancelBeforeDelivery = true)

    private fun retryPassword(path: String, cancelBeforeDelivery: Boolean) =
        withFixture(path, password = true) { browser, _, field ->
            val device = instrumentation
            val requested = CompletableFuture<Int>()
            val cancelled = CompletableFuture<Unit>()
            val first = device.ui {
                SecureFillGeckoFixture.requestSyntheticDataset(browser, field, cancelled) { id, authorized ->
                    check(authorized())
                    registerDatasetStructure(browser, id)
                    requested.complete(id)
                    if (!cancelBeforeDelivery) deliverDataset(browser, id)
                    CompletableFuture.completedFuture(true)
                }
            }
            val oldId = requested.get(12, TimeUnit.SECONDS)
            if (cancelBeforeDelivery) device.ui { cancelled.complete(Unit) }
            check(!first.toCompletableFuture().get(20, TimeUnit.SECONDS))
            check(!passwordDelivered.isDone)
            val empty = device.ui { browser.read(PageRead(PageScope.PAGE)) }.get(5, TimeUnit.SECONDS).data
            val target = checkNotNull(mappedField(empty, "name", "Password field"))
            check(!target.getJSONObject("states").getBoolean("filled"))
            val fresh = ElementRef(empty.getString("id"), target.getString("ref"))
            val second = device.ui {
                SecureFillGeckoFixture.requestSyntheticDataset(browser, fresh) { id, authorized ->
                    check(authorized() && id != oldId)
                    registerDatasetStructure(browser, id)
                    deliverDataset(browser, oldId, "StaleFixturePassword")
                    deliverDataset(browser, id)
                    CompletableFuture.completedFuture(true)
                }
            }
            check(second.toCompletableFuture().get(20, TimeUnit.SECONDS))
            check(passwordDelivered.get(5, TimeUnit.SECONDS))
            val mapped = device.ui { browser.read(PageRead(PageScope.PAGE)) }.get(5, TimeUnit.SECONDS).data
            val filled = checkNotNull(mappedField(mapped, "name", "Password field"))
            check(filled.getJSONObject("states").getBoolean("filled") && filled.getString("value") == "••••")
            check(!mapped.toString().contains(SYNTHETIC_PASSWORD) && !mapped.toString().contains("StaleFixturePassword"))
        }

    private fun registerDatasetStructure(browser: GeckoDriveBrowser, id: Int) {
        val structure = FixtureAutofillStructure(browser.view.autofillId)
        browser.view.onProvideAutofillVirtualStructure(structure, 0)
        check(structure.containsVirtualId(id))
    }

    private fun deliverDataset(browser: GeckoDriveBrowser, id: Int, value: String = SYNTHETIC_PASSWORD) {
        val values = SparseArray<AutofillValue>(1)
        values.put(id, AutofillValue.forText(value))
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
                            if (route.startsWith("/edit-done?private=")) {
                                editorRefusedPrivately.complete(route == "/edit-done?private=true")
                            }
                            if (route == "/continued-after-code") replacementRequested.complete(Unit)
                            if (route.startsWith("/code-consumed-receipt?ok=")) {
                                codeConsumed.complete(route == "/code-consumed-receipt?ok=true")
                            }
                            if (route.startsWith("/code-complete?ok=")) codeConsumed.complete(route == "/code-complete?ok=true")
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
                    val kind = if (password) "password" else "code"
                    await("the mapped $kind field at $path") {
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

    private fun await(stage: String, ready: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 20_000
        do {
            if (ready()) return
            SystemClock.sleep(50)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Timed out waiting for $stage")
    }

    private fun Bitmap.readAndRecycle(): IntArray = try {
        IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }
    } finally {
        recycle()
    }

    private fun <T> Instrumentation.ui(block: () -> T): T {
        val result = CompletableFuture<T>()
        runOnMainSync { runCatching(block).onSuccess(result::complete).onFailure(result::completeExceptionally) }
        return result.get(5, TimeUnit.SECONDS)
    }
}
