// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.app.Activity
import android.app.KeyguardManager
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.View
import org.lemma.browser.approvals.look.LineSheet
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.history.SharedBookmarkLimit
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.settings.lineSetupSheet

/** Sharing opens a read-only preview in the foreground Personal window. Only its button imports. */
fun ManualTabView.openBookmarks(uri: Uri): Boolean {
    if (Looper.myLooper() != Looper.getMainLooper() || uri.scheme != "content" || uri.authority.isNullOrBlank()) return false
    val activity = context as? Activity ?: return false
    fun ready() = BrowserChromePreferences(context).lineLook && canReceivePersonalTab() &&
        isAttachedToWindow && isShown && windowVisibility == View.VISIBLE &&
        !activity.isFinishing && !activity.isDestroyed &&
        context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == false
    if (!ready() || !hasWindowFocus()) return false
    (getTag(R.id.line_shared_bookmarks) as? SharedBookmarkWindow)?.close()
    val owner = SharedBookmarkWindow(this)
    setTag(R.id.line_shared_bookmarks, owner)
    fun current() = getTag(R.id.line_shared_bookmarks) === owner && ready()
    val resolver = context.contentResolver
    val name = {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { row ->
            if (row.moveToFirst()) row.getString(0) else null
        }?.takeIf(String::isNotBlank) ?: "bookmarks"
    }
    HistoryStore.personal(context).previewSharedBookmarks(name, { resolver.openInputStream(uri) }) { result ->
        if (!current() || !hasWindowFocus()) { owner.close(); return@previewSharedBookmarks }
        result.fold(onSuccess = { preview ->
            val summary = bookmarkBrowserRole(activity)
            val sheet = lineSetupSheet(activity, summary, { openBookmarkBrowserRole(activity) }, preview,
                available = { current() && owner.sheet?.window?.decorView?.hasWindowFocus() == true })
            owner.sheet = sheet
            sheet.setOnDismissListener { owner.close() }
            sheet.show()
        }, onFailure = { error ->
            val message = when ((error as? SharedBookmarkLimit)?.kind) {
                SharedBookmarkLimit.Kind.BYTES -> R.string.line_setup_too_large
                SharedBookmarkLimit.Kind.STARS -> R.string.line_setup_too_many
                else -> R.string.library_error
            }
            note(resources.getString(message))
            owner.close()
        })
    }
    return true
}

private class SharedBookmarkWindow(private val view: View) : View.OnAttachStateChangeListener {
    var sheet: LineSheet? = null
    private var closed = false
    init { view.addOnAttachStateChangeListener(this) }
    override fun onViewAttachedToWindow(view: View) = Unit
    override fun onViewDetachedFromWindow(view: View) = close()
    fun close() {
        if (closed) return
        closed = true
        view.removeOnAttachStateChangeListener(this)
        if (view.getTag(R.id.line_shared_bookmarks) === this) view.setTag(R.id.line_shared_bookmarks, null)
        sheet?.dismiss()
        sheet = null
    }
}

private fun bookmarkWebIntent(scheme: String = "https") =
    Intent(Intent.ACTION_VIEW, Uri.parse("$scheme://example.invalid/")).addCategory(Intent.CATEGORY_BROWSABLE)

private fun bookmarkBrowserCapable(activity: Activity): Boolean = listOf("http", "https").all { scheme ->
    activity.packageManager.queryIntentActivities(bookmarkWebIntent(scheme).setPackage(activity.packageName),
        PackageManager.MATCH_DEFAULT_ONLY).isNotEmpty()
}

/** Same role state as the settings catalog; an incoming file never changes it. */
private fun bookmarkBrowserRole(activity: Activity): String {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
        activity.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_BROWSER) == true) {
        return activity.getString(R.string.b32_settings_default_browser_yes)
    }
    if (!bookmarkBrowserCapable(activity)) return activity.getString(R.string.b32_settings_default_browser_unavailable)
    val handler = activity.packageManager.resolveActivity(bookmarkWebIntent(), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    return activity.getString(when (handler) {
        activity.packageName -> R.string.b32_settings_default_browser_yes
        null, "android" -> R.string.b32_settings_default_browser_none
        else -> R.string.b32_settings_default_browser_no
    })
}

private fun openBookmarkBrowserRole(activity: Activity) {
    val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && bookmarkBrowserCapable(activity)) {
        activity.getSystemService(RoleManager::class.java)?.takeIf {
            it.isRoleAvailable(RoleManager.ROLE_BROWSER) && !it.isRoleHeld(RoleManager.ROLE_BROWSER)
        }?.createRequestRoleIntent(RoleManager.ROLE_BROWSER)
    } else null
    runCatching { activity.startActivity(intent ?: Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) }
}
