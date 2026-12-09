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
import mozilla.components.browser.state.state.ContentState
import mozilla.components.browser.state.state.SecurityInfoState
import mozilla.components.browser.state.state.TabSessionState
import mozilla.components.concept.engine.manifest.WebAppManifest
import mozilla.components.concept.engine.manifest.WebAppManifestParser
import mozilla.components.feature.pwa.ext.installableManifest
import org.json.JSONObject
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.R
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
class PageShortcutActivity : Activity() {
    private var browser: ManualTabView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = toolUrl(intent.dataString)
        val installed = intent.action == OPEN_INSTALLED_WEB_APP
        if (uri == null || (!installed && intent.action != OPEN_SITE_SHORTCUT)) {
            finish()
            return
        }
        val scope = toolUrl(intent.getStringExtra(APP_SCOPE))?.takeIf {
            installed && sameOrigin(uri, it) && uri.path.startsWith(it.path)
        }
        browser = ManualTabView.shortcut(this, uri.toASCIIString(), scope?.toASCIIString()).also(::setContentView)
    }

    override fun onDestroy() {
        browser?.close()
        super.onDestroy()
    }

    companion object { internal const val APP_SCOPE = "org.lemma.browser.shell.PWA_SCOPE" }
}
