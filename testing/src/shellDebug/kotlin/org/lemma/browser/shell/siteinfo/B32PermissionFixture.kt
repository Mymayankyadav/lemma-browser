// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.siteinfo

import android.app.Activity
import android.widget.LinearLayout
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.settings.SitePermission
import java.util.concurrent.CompletableFuture

object B32PermissionFixture {
    fun detachedCamera(activity: Activity, history: HistoryStore): CompletableFuture<LinearLayout> {
        val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        showPermissionActivity(activity, body, SitePermission.CAMERA, null, history) {
            error("This section has no permission owner")
        }
        // The same serial queue posts callbacks to the UI in order. Any read started during
        // construction would have already delivered to the still-detached section.
        val ready = CompletableFuture<LinearLayout>()
        history.query({ recentRequests().single() }) { result ->
            result.fold({ ready.complete(body) }, { ready.completeExceptionally(it) })
        }
        return ready
    }
}
