// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import mozilla.components.browser.state.state.ContentState
import mozilla.components.browser.state.state.SecurityInfoState
import mozilla.components.browser.state.state.TabSessionState
import mozilla.components.concept.engine.manifest.WebAppManifest
import mozilla.components.concept.engine.manifest.WebAppManifestParser
import mozilla.components.feature.pwa.ext.installableManifest
import org.json.JSONObject
import org.lemma.browser.core.BrowserPage
import org.lemma.browser.core.ProfileManager
import org.lemma.browser.shell.R
import org.lemma.browser.shell.features.ManualPageFeatures
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.MediaSession
import org.mozilla.geckoview.WebResponse
import java.net.URI
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID

internal fun installablePage(url: String, secure: Boolean, json: JSONObject?): WebAppManifest? {
    val manifest = (json?.let { WebAppManifestParser().parse(it) } as? WebAppManifestParser.Result.Success)
        ?.manifest ?: return null
    val target = shortcutTarget(url, manifest.startUrl, privateMode = false) ?: return null
    val start = toolUrl(target.url) ?: return null
    val scope = toolUrl(manifest.scope) ?: return null
    if (!sameOrigin(scope, start) || !start.path.startsWith(scope.path)) return null
    val content = ContentState(url = url, webAppManifest = manifest, securityInfo = SecurityInfoState(secure))
    return TabSessionState(content = content).installableManifest()
}

internal fun shortcutIntent(context: Context, target: ShortcutTarget, scope: String? = null): Intent =
    Intent(context, PageShortcutActivity::class.java).setAction(target.action).setData(Uri.parse(target.url))
        .putExtra(PageShortcutActivity.APP_SCOPE, scope)

internal class PageShortcuts(private val activity: Activity) {
    private val manager get() = activity.getSystemService(ShortcutManager::class.java)
    val supported get() = manager?.isRequestPinShortcutSupported == true

    fun pin(target: ShortcutTarget, label: String, manifest: WebAppManifest?): Boolean {
        val manager = manager ?: return false
        val id = UUID.nameUUIDFromBytes((target.action + target.url).toByteArray(UTF_8)).toString()
        val shortLabel = label.trim().take(40).ifBlank { toolUrl(target.url)?.host ?: return false }
        return try {
            val shortcut = ShortcutInfo.Builder(activity, id)
                .setShortLabel(shortLabel)
                .setIcon(Icon.createWithResource(activity, R.drawable.page_tool_site))
                .setIntent(shortcutIntent(activity, target, manifest?.scope))
                .build()
            manager.requestPinShortcut(shortcut, null)
        } catch (_: IllegalStateException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
}

/** The launcher calls an explicit, unexported activity in the browser's own package. */
class PageShortcutActivity : Activity(), BrowserPage.Events {
    private var browser: BrowserPage? = null
    private var runtime: GeckoRuntime? = null
    private var address: String? = null
    private var appScope: URI? = null
    private lateinit var origin: TextView
    private lateinit var preferences: PageToolSettings
    private lateinit var features: ManualPageFeatures

    override val promptDelegate: GeckoSession.PromptDelegate get() = features.prompts
    override val permissionDelegate: GeckoSession.PermissionDelegate get() = features.permissions
    override val mediaSessionDelegate: MediaSession.Delegate? get() = features.media

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = toolUrl(intent.dataString)
        val installed = intent.action == OPEN_INSTALLED_WEB_APP
        if (uri == null || (!installed && intent.action != OPEN_SITE_SHORTCUT)) {
            finish()
            return
        }
        appScope = toolUrl(intent.getStringExtra(APP_SCOPE))?.takeIf {
            installed && sameOrigin(uri, it) && uri.path.startsWith(it.path)
        }
        preferences = PageToolSettings(this, privateMode = false)
        features = ManualPageFeatures(this, privateMode = false) { browser != null }
        origin = TextView(this).apply {
            minHeight = dp(48)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        onLocation(uri.toASCIIString())

        val page = try {
            ProfileManager(this).openPersonal(this, uri.toASCIIString(), this)
        } catch (_: IllegalStateException) {
            finish()
            return
        }
        browser = page
        val session = (page.view as? GeckoView)?.session
        runtime = session?.let(::pageToolRuntime)
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(origin, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(page.view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        })
    }

    override fun onLocation(location: String) {
        address = location
        val uri = toolUrl(location)
        val scope = appScope
        origin.text = uri?.rawAuthority.orEmpty()
        origin.visibility = if (uri != null && scope != null && sameOrigin(uri, scope) && uri.path.startsWith(scope.path)) {
            View.GONE
        } else View.VISIBLE
        refreshZoom()
    }

    override fun onTitle(title: String) { this.title = title }

    override fun onLoadRequest(request: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny>? =
        features.links.decide(request)

    override fun onExternalResponse(response: WebResponse): Boolean {
        features.download(response)
        return true
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) refreshZoom()
    }

    private fun refreshZoom() {
        if (hasWindowFocus()) runtime?.let { applyPageZoom(it, this, preferences, address) }
    }

    override fun onDestroy() {
        if (::features.isInitialized) features.close()
        browser?.close()
        browser = null
        runtime = null
        super.onDestroy()
    }

    companion object { internal const val APP_SCOPE = "org.lemma.browser.shell.PWA_SCOPE" }
}

internal fun pageToolRuntime(session: GeckoSession): GeckoRuntime? = runCatching {
    val getter = GeckoSession::class.java.getDeclaredMethod("getRuntime").apply { isAccessible = true }
    getter.invoke(session) as? GeckoRuntime
}.getOrNull()
