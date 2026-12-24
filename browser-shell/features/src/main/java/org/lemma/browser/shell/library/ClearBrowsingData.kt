// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.library

import android.os.Handler
import android.os.Looper
import org.lemma.browser.shell.history.HistoryStore
import org.mozilla.geckoview.StorageController

fun interface BrowsingDataStorage {
    fun clear(type: ClearDataType, finished: (Result<Int>) -> Unit)
}

/** Gecko 145's public controller uses the existing, process-local Gecko event dispatcher. */
class GeckoBrowsingDataStorage(private val available: () -> Boolean = { true }) : BrowsingDataStorage {
    private val ui = Handler(Looper.getMainLooper())

    override fun clear(type: ClearDataType, finished: (Result<Int>) -> Unit) {
        if (!available()) {
            finished(Result.failure(IllegalStateException("The browser storage is unavailable")))
            return
        }
        val flags = when (type) {
            ClearDataType.COOKIES -> StorageController.ClearFlags.COOKIES or StorageController.ClearFlags.DOM_STORAGES
            ClearDataType.CACHE -> StorageController.ClearFlags.ALL_CACHES
            ClearDataType.SITE_PERMISSIONS -> StorageController.ClearFlags.PERMISSIONS
            else -> {
                finished(Result.failure(IllegalArgumentException("Not a Gecko storage type")))
                return
            }
        }
        // Do not use SITE_DATA: it also clears unselected caches and permissions.
        val delivered = java.util.concurrent.atomic.AtomicBoolean(false)
        val timeout = Runnable {
            if (delivered.compareAndSet(false, true)) {
                finished(Result.failure(IllegalStateException("Browser storage deletion timed out")))
            }
        }
        val complete: (Result<Int>) -> Unit = { result ->
            ui.post {
                if (delivered.compareAndSet(false, true)) {
                    ui.removeCallbacks(timeout)
                    finished(result)
                }
            }
        }
        ui.postDelayed(timeout, 15_000)
        try {
            @Suppress("DEPRECATION")
            val controller = StorageController()
            controller.clearData(flags).accept(
                { complete(Result.success(0)) },
                { error -> complete(Result.failure(error ?: IllegalStateException("Gecko deletion failed"))) },
            )
        } catch (error: Exception) {
            complete(Result.failure(error))
        }
    }
}

/** Shared by the Library confirmation and the host's B30 Quick delete entry. Personal process only. */
class ClearBrowsingData(
    history: HistoryStore,
    removeDownloads: (Long, Long, (Result<Int>) -> Unit) -> Unit,
    clearTabs: (Long, Long) -> Int,
    storage: BrowsingDataStorage = GeckoBrowsingDataStorage(),
    now: () -> Long = System::currentTimeMillis,
) {
    private val engine = ClearDataEngine(mapOf(
        ClearDataType.HISTORY to ClearDataOperation { window, done -> history.clearHistory(window.since, window.until, done) },
        ClearDataType.DOWNLOADS to ClearDataOperation { window, done -> removeDownloads(window.since, window.until, done) },
        ClearDataType.TABS to ClearDataOperation { window, done -> done(runCatching { clearTabs(window.since, window.until) }) },
        ClearDataType.COOKIES to ClearDataOperation { _, done -> storage.clear(ClearDataType.COOKIES, done) },
        ClearDataType.CACHE to ClearDataOperation { _, done -> storage.clear(ClearDataType.CACHE, done) },
        ClearDataType.SITE_PERMISSIONS to ClearDataOperation { _, done -> storage.clear(ClearDataType.SITE_PERMISSIONS, done) },
    ), now)

    internal fun clearWindow(range: ClearDataRange, window: ClearDataWindow, types: Set<ClearDataType>,
        finished: (Result<ClearDataResult>) -> Unit) = engine.clearWindow(range, window, types, finished)

    fun clearData(range: ClearDataRange, types: Set<ClearDataType>, finished: (Result<ClearDataResult>) -> Unit) =
        engine.clearData(range, types, finished)
}
