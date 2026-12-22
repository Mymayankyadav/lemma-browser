// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.BidiFormatter
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.concurrent.Executors
import org.json.JSONObject
import org.lemma.browser.shell.features.CameraCaptureProvider
import org.lemma.browser.shell.features.geckoWebAddress
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.ContentDelegate.ContextElement
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebResponse

internal val menuIo by lazy { Executors.newFixedThreadPool(2) }
internal val menuUi by lazy { Handler(Looper.getMainLooper()) }
internal const val MAX_MENU_URL_LENGTH = 8192
internal const val MAX_MENU_IMAGE_BYTES = 8 * 1024 * 1024
internal const val MAX_MENU_RESOURCE_BYTES = 32 * 1024 * 1024
internal const val MENU_EXTENSION_ID = "owner-menu@lemma.invalid"
internal const val MENU_NATIVE_APP = "lemma.owner_menu"
private val menuExtensions = java.util.WeakHashMap<GeckoRuntime, GeckoResult<WebExtension>>()

internal fun ensureMenuExtension(session: GeckoSession): GeckoResult<WebExtension> = try {
    // Gecko 145 exposes no public session-runtime accessor. Use only this pinned, R8-kept library method;
    // getDefault() would create a different runtime and lose the foreground tab's profile boundary.
    val method = GeckoSession::class.java.getDeclaredMethod("getRuntime").apply { isAccessible = true }
    ensureMenuExtension(method.invoke(session) as GeckoRuntime)
} catch (failure: Exception) {
    GeckoResult.fromException(failure)
}

internal fun ensureMenuExtension(runtime: GeckoRuntime): GeckoResult<WebExtension> {
    menuExtensions[runtime]?.let { return it }
    val controller = runtime.webExtensionController
    val result = controller.ensureBuiltIn("resource://android/assets/lemma-owner-menu/", MENU_EXTENSION_ID).then { extension ->
        val installed = extension ?: return@then GeckoResult.fromException<WebExtension>(
            IllegalStateException("Gecko returned no owner menu extension"),
        )
        if (installed.metaData.allowedInPrivateBrowsing) GeckoResult.fromValue(installed)
        else controller.setAllowedInPrivateBrowsing(installed, true)
    }
    menuExtensions[runtime] = result
    result.accept({}, { if (menuExtensions[runtime] === result) menuExtensions.remove(runtime) })
    return result
}

internal data class MenuEngineTarget(
    val port: WebExtension.Port,
    val revision: Long,
    val observedAt: Long,
    val token: String,
    val type: String,
    val source: String,
    val link: String,
    val linkText: String,
    val elementId: String,
    val screenX: Int,
    val screenY: Int,
    val sourceKind: MenuMediaSource,
    val position: Double?,
    val playing: Boolean,
    val seekable: Boolean,
    val loop: Boolean,
    val live: Boolean,
) {
    fun matches(element: ContextElement): Boolean {
        val kind = when (element.type) {
            ContextElement.TYPE_IMAGE -> "image"
            ContextElement.TYPE_VIDEO -> "video"
            ContextElement.TYPE_AUDIO -> "audio"
            else -> "link"
        }
        fun canonical(value: String) = safeMenuUrl(value) ?: value
        // Gecko's context delegate uses displaySpec; the DOM actor uses canonical href/currentSrc.
        return type == kind && canonical(link) == canonical(element.linkUri.orEmpty()) &&
            (canonical(source) == canonical(element.srcUri.orEmpty()) || source.startsWith("blob:") && element.srcUri.isNullOrBlank())
    }

    companion object {
        fun read(port: WebExtension.Port, revision: Long, data: JSONObject, previous: MenuEngineTarget?): MenuEngineTarget? {
            val token = data.optString("token").takeIf { it.length in 8..100 } ?: return null
            val old = previous?.takeIf { it.token == token && it.revision == revision }
            val type = data.optString("type").takeIf { it in setOf("audio", "video", "image", "link") }
                ?: data.optString("targetType").takeIf { it in setOf("audio", "video", "image", "link") }
                ?: old?.type ?: return null
            val source = data.optString("source", old?.source.orEmpty()).takeIf { it.length <= MAX_MENU_URL_LENGTH } ?: return null
            val link = data.optString("link", old?.link.orEmpty()).takeIf { it.length <= MAX_MENU_URL_LENGTH } ?: return null
            val kind = runCatching { MenuMediaSource.valueOf(data.optString("kind")) }.getOrDefault(MenuMediaSource.UNKNOWN)
            return MenuEngineTarget(port, revision, old?.observedAt ?: SystemClock.elapsedRealtime(), token, type, source, link,
                data.optString("linkText", old?.linkText.orEmpty()).take(65_536), data.optString("elementId", old?.elementId.orEmpty()).take(100),
                data.optInt("screenX", old?.screenX ?: 0), data.optInt("screenY", old?.screenY ?: 0), kind,
                data.optDouble("position", Double.NaN).takeIf { it.isFinite() && it >= 0 }, data.optBoolean("playing"),
                data.optBoolean("seekable"), data.optBoolean("loop"), data.optBoolean("live", true))
        }
    }
}

internal fun safeMenuUrl(address: String?): String? =
    address?.takeIf { it.length <= MAX_MENU_URL_LENGTH }?.let(::geckoWebAddress)?.toASCIIString()
        ?.takeIf { it.length <= MAX_MENU_URL_LENGTH }

/** A document without an address of its own, such as a srcdoc frame or a scripted pop-up. It can report only an edit. */
internal fun inheritedDocument(address: String?): Boolean =
    address?.substringBefore('#')?.substringBefore('?') in setOf("about:blank", "about:srcdoc")

internal fun menuDisplayText(value: String): String = BidiFormatter.getInstance().unicodeWrap(
    value.take(512).filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() },
)

internal fun menuPort(origin: URI): Int = origin.port.takeIf { it >= 0 }
    ?: if (origin.scheme.equals("https", ignoreCase = true)) 443 else 80

/** Stage a bounded raster for Android's clipboard or share chooser. */
internal fun stageMenuImage(context: Context, response: WebResponse): File {
    val data = (response.body ?: throw IOException("Missing image")).use { input ->
        if (response.headers["Content-Type"]?.startsWith("image/", ignoreCase = true) != true) {
            throw IOException("The resource is not an image")
        }
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (output.size() + count > MAX_MENU_IMAGE_BYTES) throw IOException("Image is too large")
            output.write(buffer, 0, count)
        }
        output.toByteArray()
    }
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data, 0, data.size, options)
    if (options.outWidth <= 0 || options.outHeight <= 0) throw IOException("Image format is unavailable")
    options.inJustDecodeBounds = false
    options.inSampleSize = 1
    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 2048) options.inSampleSize *= 2
    val bitmap = BitmapFactory.decodeByteArray(data, 0, data.size, options) ?: throw IOException("Could not decode image")
    return try {
        val file = CameraCaptureProvider.create(context)
        try {
            file.outputStream().use {
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it)) throw IOException("Could not encode image")
            }
            file
        } catch (error: Exception) {
            deleteMenuImage(file)
            throw error
        }
    } finally {
        bitmap.recycle()
    }
}

internal fun deleteMenuImage(file: File) {
    runCatching { file.delete() }
}

internal fun isPublicImageAddress(source: URI): Boolean {
    val host = source.host.lowercase().trimEnd('.')
    return source.scheme.equals("https", ignoreCase = true) && source.rawQuery == null &&
        source.rawFragment == null && source.port in listOf(-1, 443) && host.any { it.isLetter() } &&
        '.' in host && ':' !in host && !host.endsWith(".local") && !host.endsWith(".localhost") &&
        !host.endsWith(".internal") && !host.endsWith(".onion")
}

internal fun imageSearchUrl(provider: MenuImageSearchProvider, image: String): String {
    val (url, parameter) = when (provider) {
        MenuImageSearchProvider.GOOGLE_LENS -> "https://lens.google.com/uploadbyurl" to "url"
        MenuImageSearchProvider.BING -> "https://www.bing.com/images/searchbyimage?cbir=sbi" to "imgurl"
        MenuImageSearchProvider.TINEYE -> "https://tineye.com/search" to "url"
        MenuImageSearchProvider.YANDEX -> "https://yandex.com/images/search?rpt=imageview" to "url"
    }
    return Uri.parse(url).buildUpon().appendQueryParameter(parameter, image).build().toString()
}
