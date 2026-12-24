// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import org.lemma.browser.shell.chrome.V12AlertBuilder
import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.Manifest.permission.CAMERA
import android.Manifest.permission.RECORD_AUDIO
import android.app.Activity
import android.app.AlertDialog
import org.lemma.browser.shell.R
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PermissionDelegate
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.MediaSource
import java.net.URI

internal class BrowserPermissions(private val activity: Activity, private val owner: OwnerInteraction) : PermissionDelegate {
    override fun onAndroidPermissionsRequest(
        session: GeckoSession,
        permissions: Array<out String>?,
        callback: PermissionDelegate.Callback,
    ) {
        val allowed = setOf(ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION, CAMERA, RECORD_AUDIO)
        if (permissions.isNullOrEmpty() || !permissions.all(allowed::contains)) {
            callback.reject()
            return
        }
        val request = owner.begin(callback::reject) ?: return
        val requested = permissions.toSet().toMutableSet()
        if (ACCESS_FINE_LOCATION in requested) requested.add(ACCESS_COARSE_LOCATION)
        BrowserSystemActivity.permit(activity, requested.toTypedArray()) { granted ->
            request.finish { if (granted) callback.grant() else callback.reject() }
        }
    }

    override fun onContentPermissionRequest(session: GeckoSession, permission: ContentPermission): GeckoResult<Int> {
        val kind = when (permission.permission) {
            PermissionDelegate.PERMISSION_GEOLOCATION -> R.string.browser_location
            PermissionDelegate.PERMISSION_LOCAL_DEVICE_ACCESS -> R.string.browser_local_device
            PermissionDelegate.PERMISSION_LOCAL_NETWORK_ACCESS -> R.string.browser_local_network
            PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION -> return GeckoResult.fromValue(ContentPermission.VALUE_DENY)
            else -> return GeckoResult.fromValue(ContentPermission.VALUE_PROMPT)
        }
        // Gecko persists the decision for the top-level principal. PROMPT keeps future requests eligible for approval.
        val origin = contentPermissionOrigin(permission.uri, permission.thirdPartyOrigin)
            ?: return GeckoResult.fromValue(ContentPermission.VALUE_PROMPT)
        val result = GeckoResult<Int>()
        ask(
            origin,
            kind,
            cancel = { result.complete(ContentPermission.VALUE_PROMPT) },
            deny = { result.complete(ContentPermission.VALUE_DENY) },
        ) {
            result.complete(ContentPermission.VALUE_ALLOW)
        }
        return result
    }

    override fun onMediaPermissionRequest(
        session: GeckoSession,
        uri: String,
        video: Array<out MediaSource>?,
        audio: Array<out MediaSource>?,
        callback: PermissionDelegate.MediaCallback,
    ) {
        val origin = browserOrigin(uri)
        val camera = video?.firstOrNull { it.source == MediaSource.SOURCE_CAMERA }
        val microphone = audio?.firstOrNull { it.source == MediaSource.SOURCE_MICROPHONE }
        if (origin == null || (video != null && camera == null) || (audio != null && microphone == null) ||
            (camera == null && microphone == null)
        ) {
            callback.reject()
            return
        }
        val kind = when {
            camera != null && microphone != null -> R.string.browser_camera_mic
            camera != null -> R.string.browser_camera
            else -> R.string.browser_microphone
        }
        ask(origin, kind, callback::reject) { callback.grant(camera, microphone) }
    }

    private fun ask(origin: String, kind: Int, cancel: () -> Unit, deny: () -> Unit = cancel, grant: () -> Unit) {
        if (BrowserChromePreferences(activity).lineLook) {
            val headline = when (kind) {
                R.string.browser_location -> R.string.line_location_question
                R.string.browser_camera -> R.string.line_camera_question
                R.string.browser_microphone -> R.string.line_mic_question
                R.string.browser_camera_mic -> R.string.line_camera_mic_question
                else -> R.string.browser_site_permission
            }
            return LineQuestions.ask(activity, owner, cancel) { request ->
                val message = if (headline == R.string.browser_site_permission)
                    activity.getString(R.string.browser_permission_description, origin, activity.getString(kind))
                else activity.getString(R.string.line_permission_body, origin)
                LineQuestions.sheet(activity, request, activity.getString(headline), message,
                    R.string.browser_allow, grant, R.string.browser_deny, deny)
            }
        }
        val request = owner.begin(cancel) ?: return
        request.show(V12AlertBuilder(activity)
            .setTitle(R.string.browser_site_permission)
            .setMessage(activity.getString(R.string.browser_permission_description, origin, activity.getString(kind)))
            .setNegativeButton(R.string.browser_deny) { _, _ -> request.finish(deny) }
            .setPositiveButton(R.string.browser_allow) { _, _ -> request.finish(grant) }
            .create())
    }
}

internal fun contentPermissionOrigin(pageUri: String?, requestingOrigin: String?): String? {
    val pageOrigin = browserOrigin(pageUri) ?: return null
    if (requestingOrigin == null) return pageOrigin
    val requester = browserOrigin(requestingOrigin.substringBefore('^')) ?: return null
    val page = URI(pageOrigin)
    val frame = URI(requester)
    val defaultPort = if (page.scheme == "https") 443 else 80
    return pageOrigin.takeIf {
        page.scheme == frame.scheme && page.host.equals(frame.host, ignoreCase = true) &&
            (page.port.takeUnless { it == -1 } ?: defaultPort) == (frame.port.takeUnless { it == -1 } ?: defaultPort)
    }
}

internal fun browserOrigin(raw: String?): String? {
    val uri = raw?.let { geckoWebAddress(it) } ?: return null
    return URI(uri.scheme.lowercase(), null, uri.host, uri.port, null, null, null).toASCIIString()
}
