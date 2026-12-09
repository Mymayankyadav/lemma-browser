// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.Manifest.permission.POST_NOTIFICATIONS
import android.Manifest.permission.WRITE_EXTERNAL_STORAGE
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import org.lemma.browser.shell.R
import org.lemma.browser.shell.history.HistoryStore
import org.mozilla.geckoview.GeckoSession
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/** Personal downloads and their file actions are shared across the shell and notification. */
class DownloadController private constructor(private val context: Context) {
    private val disk = Executors.newSingleThreadExecutor()
    private val files = DownloadFiles(context)
    private val ui = Handler(Looper.getMainLooper())
    private val notifications = DownloadNotifications(context)
    private val active = mutableMapOf<String, DownloadTransfer>()
    private val regenerating = mutableSetOf<String>()
    private val linkingOffline = mutableSetOf<String>()
    private val listeners = CopyOnWriteArrayList<(List<DownloadRecord>) -> Unit>()
    private val store by lazy { DownloadStore(File(context.noBackupFilesDir, "lemma-downloads")) }
    private var askedNotificationPermission = false
    private val spoolRoot = File(context.cacheDir, "lemma-download-spools")
    private val spoolDirectory = File(spoolRoot, UUID.randomUUID().toString())
    @Volatile private var snapshot: List<DownloadRecord> = emptyList()

    init {
        disk.execute {
            spoolRoot.listFiles()?.filter { it != spoolDirectory }?.forEach { runCatching { it.deleteRecursively() } }
            runCatching { notifications.clearInterrupted() }
            runCatching {
                for (row in store.records()) {
                    val recovered = when {
                        row.offlineLinkPending -> row
                        row.state == DownloadState.DOWNLOADING || row.state == DownloadState.PAUSED ->
                            runCatching { files.recoverInterrupted(row) }.getOrElse { row.copy(state = DownloadState.FAILED) }
                        row.state == DownloadState.CANCELLED -> {
                            if (row.location == null) continue
                            runCatching { files.discardUnpublished(row) }
                            row.copy(location = null, retryAddress = null, readyToPublish = false)
                        }
                        else -> continue
                    }
                    val entry = checkNotNull(store.get(row.id))
                    if (recovered.offlineLinkPending || recovered.state == DownloadState.COMPLETE && recovered.generatedPdf) {
                        finishOfflineCopy(entry, recovered, ::finishNotice)
                        continue
                    }
                    try {
                        store.update(entry, recovered)
                    } catch (_: IOException) {
                        entry.record = recovered
                    }
                }
                publish()
            }
        }
    }

    fun records(): List<DownloadRecord> = snapshot

    /** Observations are delivered on the main thread, including the initial snapshot. */
    fun observe(listener: (List<DownloadRecord>) -> Unit): AutoCloseable {
        listeners.add(listener)
        ui.post { if (listener in listeners) listener(records()) }
        return AutoCloseable { listeners.remove(listener) }
    }

    fun pause(id: String) = control(id, DownloadCommand.PAUSE)
    fun resume(id: String) = control(id, DownloadCommand.RESUME)
    fun cancel(id: String) = control(id, DownloadCommand.CANCEL)

    internal fun control(id: String, command: DownloadCommand) {
        disk.execute {
            val transfer = active[id]
            if (transfer == null) {
                notifications.remove(id)
                return@execute
            }
            val next = when (command) {
                DownloadCommand.PAUSE -> if (transfer.pause(::discardBody)) DownloadState.PAUSED else null
                DownloadCommand.RESUME -> if (transfer.resume()) DownloadState.DOWNLOADING else null
                DownloadCommand.CANCEL -> if (transfer.cancel(::discardBody)) DownloadState.CANCELLED else null
            } ?: return@execute
            val previous = transfer.entry.record
            if (next == DownloadState.CANCELLED) {
                downloadWorkers.execute { runCatching { files.discardUnpublished(previous) } }
            }
            updateTransfer(transfer, previous.copy(state = next, bytesDownloaded = transfer.bytes))
        }
    }

    fun retry(activity: Activity, id: String,
        regeneratePdf: ((String, (Result<InputStream>) -> Unit) -> Unit)? = null,
        sourceSession: (String) -> GeckoSession? = { null },
    ) {
        disk.execute {
            val entry = runCatching { store.get(id) }.getOrNull() ?: return@execute
            val prior = entry.record
            if (!prior.canRetry || active.containsKey(id) || id in regenerating || id in linkingOffline) return@execute
            when {
                prior.offlineLinkPending -> finishOfflineCopy(entry, prior, ::finishNotice)
                prior.readyToPublish -> {
                    if (prepareRetry(entry, retainBytes = true)) retryPublication(entry) else finishNotice(false)
                }
                prior.retryAddress != null -> {
                    val replay: (DownloadTransfer, Long) -> DownloadResponse = { transfer, generation ->
                        BrowserDownloadRetry.open(activity.applicationContext, prior, sourceSession) {
                            transfer.isObsolete(generation)
                        }
                    }
                    if (prepareRetry(entry)) start(entry, ::finishNotice, reopen = replay) else finishNotice(false)
                }
                prior.generatedPdf && prior.sourceAddress != null && regeneratePdf != null ->
                    retryGeneratedPdf(entry, prior.sourceAddress, regeneratePdf)
                else -> finishNotice(false)
            }
        }
    }

    private fun prepareRetry(entry: DownloadEntry, retainBytes: Boolean = false): Boolean {
        val before = entry.record
        val next = if (retainBytes) before.copy(state = DownloadState.DOWNLOADING)
            else before.copy(state = DownloadState.DOWNLOADING, bytesDownloaded = 0,
                location = null, readyToPublish = false)
        return runCatching { store.update(entry, next).also { publish() } }.getOrDefault(false)
    }

    private fun retryGeneratedPdf(
        entry: DownloadEntry,
        address: String,
        generate: (String, (Result<InputStream>) -> Unit) -> Unit,
    ) {
        val id = entry.record.id
        regenerating.add(id)
        val complete: (Result<InputStream>) -> Unit = { outcome ->
            disk.execute {
                val body = outcome.getOrNull()
                if (!regenerating.remove(id) || store.get(id) !== entry) {
                    body?.let(::discardBody)
                } else if (body != null && prepareRetry(entry)) {
                    val record = entry.record
                    val spooled = DownloadSpool(spoolDirectory, body, downloadWorkers)
                    start(entry, ::finishNotice, DownloadResponse(spooled, record.name, record.mimeType, null))
                } else {
                    body?.let(::discardBody)
                    finishNotice(false)
                }
            }
        }
        ui.post { runCatching { generate(address, complete) }.onFailure { complete(Result.failure(it)) } }
    }

    fun remove(id: String, result: (Result<DownloadRemoval>) -> Unit) = changeRows({ remove(id) }, result)

    /** Removes only the list entries whose creation times fall within both endpoints. */
    fun removeInRange(since: Long, until: Long, result: (Result<DownloadRemoval>) -> Unit) =
        changeRows({ removeInRange(since, until) }, result)

    fun restore(removal: DownloadRemoval, result: (Result<Unit>) -> Unit = {}) =
        changeRows({ restore(removal) }, result)

    fun fileUri(record: DownloadRecord): Uri? = runCatching { files.uri(record) }.getOrNull()

    fun perform(
        activity: Activity,
        id: String,
        action: DownloadFileAction,
        riskAccepted: Boolean = false,
        result: (Boolean) -> Unit = {},
    ) {
        disk.execute {
            val record = runCatching { store.get(id)?.record }.getOrNull()
            if (record == null || record.state != DownloadState.COMPLETE) {
                ui.post { result(false) }
                return@execute
            }
            if (action == DownloadFileAction.DELETE) {
                val deleted = runCatching {
                    files.delete(record).also { removed ->
                        if (removed) {
                            store.remove(id)
                            publish()
                        }
                    }
                }.getOrDefault(false)
                ui.post { result(deleted) }
                return@execute
            }
            val opens = action == DownloadFileAction.OPEN || action == DownloadFileAction.OPEN_WITH
            val target = if (opens && record.risk != null && !riskAccepted) null else readableFile(record)
            ui.post { result(target != null && openDownload(activity, record, target, action)) }
        }
    }

    fun addToReader(id: String, reader: (Uri, String) -> Unit, result: (Boolean) -> Unit = {}) {
        disk.execute {
            val record = runCatching { store.get(id)?.record }.getOrNull()
            val uri = record?.takeIf { it.isPdf && it.risk == null }?.let(::readableFile)
            ui.post { result(uri != null && record != null && runCatching { reader(uri, record.name) }.isSuccess) }
        }
    }

    /** Hosts targeting Android 13 or newer declare POST_NOTIFICATIONS in their app manifest. */
    fun requestNotifications(activity: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || askedNotificationPermission ||
            activity.checkSelfPermission(POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        @Suppress("DEPRECATION")
        val permissions = activity.packageManager.getPackageInfo(activity.packageName, PackageManager.GET_PERMISSIONS)
            .requestedPermissions.orEmpty()
        if (POST_NOTIFICATIONS !in permissions) return

        askedNotificationPermission = true
        BrowserSystemActivity.permit(activity, arrayOf(POST_NOTIFICATIONS), waitForFocus = false) { granted ->
            if (granted) disk.execute { active.values.forEach { notifications.update(it.entry.record) } }
        }
    }

    @JvmName("enqueuePagePdf")
    internal fun enqueuePagePdf(
        address: String,
        title: String,
        body: InputStream,
        result: (Result<DownloadRecord>) -> Unit = {},
    ) {
        val base = title.trim().ifBlank { "page" }.removeSuffix(".pdf")
        enqueue(address, DownloadResponse(body, downloadFileName("$base.pdf"), "application/pdf", null),
            networkDownload = false, sourceTitle = title, result = result)
    }

    internal fun enqueue(address: String, response: DownloadResponse, sourceSession: (String) -> GeckoSession?) =
        enqueue(address, response, networkDownload = true, sourceSession = sourceSession, result = ::finishNotice)

    private fun enqueue(
        address: String,
        response: DownloadResponse,
        networkDownload: Boolean,
        sourceTitle: String? = null,
        sourceSession: (String) -> GeckoSession? = { null },
        result: (Result<DownloadRecord>) -> Unit,
    ) {
        val source = downloadPageAddress(geckoWebAddress(address)?.toASCIIString() ?: address)
        val host = source?.let { URI(it).host }
            ?: geckoWebAddress(address.removePrefix("blob:"))?.host.orEmpty()
        val record = DownloadRecord(
            id = UUID.randomUUID().toString(),
            name = response.name,
            mimeType = response.mimeType,
            sourceHost = host,
            createdAtMillis = System.currentTimeMillis(),
            bytesDownloaded = 0,
            totalBytes = response.totalBytes,
            state = DownloadState.DOWNLOADING,
            sourceAddress = source,
            retryAddress = if (networkDownload) retryDownloadAddress(address) else null,
            location = null,
            generatedPdf = !networkDownload,
            declaredRisk = downloadRisk(response.name, response.mimeType),
            sourceTitle = sourceTitle,
        )
        val replay: ((DownloadTransfer, Long) -> DownloadResponse)? = if (record.retryAddress != null) {
            { transfer, generation ->
                BrowserDownloadRetry.open(context, record, sourceSession) { transfer.isObsolete(generation) }
            }
        } else null
        val initial = if (replay == null) response.copy(body = DownloadSpool(spoolDirectory, response.body, downloadWorkers))
            else response
        disk.execute {
            val entry = DownloadEntry(record)
            try {
                store.add(entry)
            } catch (error: Exception) {
                discardBody(initial.body)
                ui.post { result(Result.failure(error)) }
                return@execute
            }
            publish()
            start(entry, result, initial, replay)
        }
    }

    private fun start(
        entry: DownloadEntry,
        result: (Result<DownloadRecord>) -> Unit,
        initialResponse: DownloadResponse? = null,
        reopen: ((DownloadTransfer, Long) -> DownloadResponse)? = null,
    ) {
        val initial = entry.record
        val transfer = register(entry, replayable = reopen != null, initialInput = initialResponse?.body)
        downloadWorkers.execute { transferFile(transfer, initial, initialResponse, result, reopen) }
    }

    private fun register(
        entry: DownloadEntry,
        replayable: Boolean = false,
        initialInput: InputStream? = null,
    ): DownloadTransfer {
        val initial = entry.record
        return DownloadTransfer(entry, initial.bytesDownloaded, replayable, initialInput).also {
            active[initial.id] = it
            notifications.update(initial)
        }
    }

    private fun retryPublication(entry: DownloadEntry) {
        val initial = entry.record
        val transfer = register(entry)
        downloadWorkers.execute {
            var pending: DownloadFiles.Pending? = null
            val saved = runCatching {
                val file = files.republish(initial)?.also { pending = it } ?: throw IOException("Pending file unavailable")
                transfer.beginPublishing()
                file.publish()
            }
            if (transfer.cancelled) runCatching { pending?.discard() }
            finishTransfer(transfer, saved, if (pending != null && !transfer.cancelled) initial.location else null, ::finishNotice)
        }
    }

    private fun transferFile(
        transfer: DownloadTransfer,
        initial: DownloadRecord,
        initialResponse: DownloadResponse?,
        result: (Result<DownloadRecord>) -> Unit,
        reopen: ((DownloadTransfer, Long) -> DownloadResponse)?,
    ) {
        var pending: DownloadFiles.Pending? = null
        var containsCompleteBody = false
        val saved = runCatching {
            val (input, generation) = if (initialResponse != null) initialResponse to 0L
                else openRetryResponse(transfer, checkNotNull(reopen))
            input.body.use { source ->
                if (transfer.cancelled) throw DownloadCancelled()
                val destination = files.create(initial.id, input.name, input.mimeType).also { pending = it }
                disk.submit<Unit> {
                    val row = transfer.entry.record
                    if (transfer.cancelled) throw DownloadCancelled()
                    updateTransfer(transfer, row.copy(name = input.name, mimeType = input.mimeType,
                        totalBytes = input.totalBytes, location = destination.location,
                        sourceHost = input.sourceHost ?: row.sourceHost,
                        declaredRisk = downloadRisk(input.name, input.mimeType) ?: row.declaredRisk))
                }.get()
                var lastUpdate = 0L
                destination.output().use { out ->
                    val replay: ((Long) -> InputStream)? = reopen?.let { openAgain -> { attempt ->
                        val next = openAgain(transfer, attempt)
                        if (next.mimeType != input.mimeType || next.name != input.name ||
                            (input.totalBytes != null && next.totalBytes != null && input.totalBytes != next.totalBytes)) {
                            discardBody(next.body)
                            throw IOException("The source file changed")
                        }
                        disk.execute {
                            if (transfer.isObsolete(attempt)) return@execute
                            val row = transfer.entry.record
                            updateTransfer(transfer, row.copy(sourceHost = next.sourceHost ?: row.sourceHost))
                        }
                        next.body
                    } }
                    transfer.copy(source, out, replay, destination::prefix, generation) {
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastUpdate >= 750) {
                            lastUpdate = now
                            disk.execute { checkpoint(transfer) }
                        }
                    }
                }
                if (input.totalBytes != null && input.totalBytes != transfer.bytes) throw IOException("Incomplete download")
            }
            containsCompleteBody = true
            transfer.beginPublishing()
            val destination = checkNotNull(pending)
            disk.submit<Unit> {
                val row = transfer.entry.record
                updateTransfer(transfer, row.copy(bytesDownloaded = transfer.bytes, readyToPublish = true))
            }.get()
            destination.publish()
        }
        val retained = if (containsCompleteBody && !transfer.cancelled) pending?.location else null
        if (saved.isFailure && retained == null) runCatching { pending?.discard() }
        finishTransfer(transfer, saved, retained, result)
    }

    private fun openRetryResponse(
        transfer: DownloadTransfer,
        open: (DownloadTransfer, Long) -> DownloadResponse,
    ): Pair<DownloadResponse, Long> {
        while (true) {
            val generation = transfer.awaitRunningGeneration()
            try {
                val response = open(transfer, generation)
                if (transfer.bindSource(response.body, generation)) return response to generation
                discardBody(response.body)
            } catch (error: IOException) {
                if (!transfer.isObsolete(generation)) throw error
            }
        }
    }

    private fun finishTransfer(
        transfer: DownloadTransfer,
        saved: Result<DownloadFiles.Saved>,
        retained: String?,
        result: (Result<DownloadRecord>) -> Unit,
    ) {
        disk.execute {
            val previous = transfer.entry.record
            active.remove(previous.id)
            val file = saved.getOrNull()
            val finished = when {
                file != null -> previous.copy(name = file.name, state = DownloadState.COMPLETE,
                    bytesDownloaded = transfer.bytes, totalBytes = transfer.bytes,
                    retryAddress = null, location = file.location, readyToPublish = false, fileIdentity = file.fileIdentity)
                transfer.cancelled -> previous.copy(state = DownloadState.CANCELLED,
                    bytesDownloaded = transfer.bytes, retryAddress = null, location = null, readyToPublish = false)
                else -> previous.copy(state = DownloadState.FAILED, bytesDownloaded = transfer.bytes,
                    location = retained, readyToPublish = retained != null)
            }
            val address = finished.sourceAddress
            if (file != null && finished.generatedPdf && address != null) {
                finishOfflineCopy(transfer.entry, finished, result)
            } else {
                updateTransfer(transfer, finished)
                val outcome: Result<DownloadRecord> = if (transfer.cancelled) Result.failure(DownloadCancelled()) else saved.map { finished }
                ui.post { result(outcome) }
            }
        }
    }

    /** Persist publication before linking, so interruption or a Room failure remains recoverable. */
    private fun finishOfflineCopy(entry: DownloadEntry, published: DownloadRecord,
        result: (Result<DownloadRecord>) -> Unit,
    ) {
        if (!linkingOffline.add(published.id)) return
        val pending = published.copy(state = DownloadState.DOWNLOADING, offlineLinkPending = true,
            readyToPublish = false, retryAddress = null)
        updateEntry(entry, pending)
        val copy = readableFile(pending.copy(state = DownloadState.COMPLETE))
        fun completed(linked: Result<Unit>) {
            disk.execute {
                linkingOffline.remove(published.id)
                val row = pending.copy(state = if (linked.isSuccess) DownloadState.COMPLETE else DownloadState.FAILED,
                    offlineLinkPending = linked.isFailure && copy != null,
                    location = if (copy != null) pending.location else null)
                updateEntry(entry, row)
                ui.post { result(linked.map { row }) }
            }
        }
        val address = pending.sourceAddress
        if (copy == null || address == null) completed(Result.failure(IOException("The offline copy is unavailable")))
        else HistoryStore.personal(context).saveReadingListOfflineCopy(address,
            pending.sourceTitle ?: pending.name.removeSuffix(".pdf"), copy.toString(), ::completed)
    }

    private fun checkpoint(transfer: DownloadTransfer) {
        val record = transfer.entry.record
        if (active[record.id] === transfer && record.state == DownloadState.DOWNLOADING) {
            updateTransfer(transfer, record.copy(bytesDownloaded = transfer.bytes))
        }
    }

    private fun updateTransfer(transfer: DownloadTransfer, record: DownloadRecord) = updateEntry(transfer.entry, record)

    private fun updateEntry(entry: DownloadEntry, record: DownloadRecord) {
        try {
            store.update(entry, record)
        } catch (_: IOException) {
            // The current transfer can still finish if the metadata volume is temporarily full.
            entry.record = record
        }
        publish()
        notifications.update(record)
    }

    private fun <T> changeRows(change: DownloadStore.() -> T, result: (Result<T>) -> Unit) {
        disk.execute {
            val outcome = runCatching { store.change().also { publish() } }
            ui.post { result(outcome) }
        }
    }

    private fun publish() {
        val rows = store.records(active.values.map { it.entry })
        if (rows == snapshot) return
        snapshot = rows
        ui.post { listeners.forEach { it(records()) } }
    }

    private fun readableFile(record: DownloadRecord): Uri? =
        runCatching { files.uri(record)?.takeIf(files::readable) }.getOrNull()

    private fun finishNotice(result: Result<DownloadRecord>) {
        if (result.exceptionOrNull() is DownloadCancelled) return
        finishNotice(result.isSuccess)
    }

    private fun finishNotice(saved: Boolean) {
        ui.post { downloadNotice(context, saved) }
    }

    companion object {
        @Volatile private var personal: DownloadController? = null

        @JvmStatic fun forContext(context: Context): DownloadController = personal ?: synchronized(this) {
            personal ?: DownloadController(context.applicationContext).also { personal = it }
        }

        internal fun requestLegacyStorage(activity: Activity, result: (Boolean) -> Unit) {
            val permissions = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) arrayOf(WRITE_EXTERNAL_STORAGE)
                else emptyArray()
            BrowserSystemActivity.permit(activity, permissions, waitForFocus = false, result = result)
        }
    }
}

internal val downloadWorkers = Executors.newCachedThreadPool()

internal fun discardBody(body: InputStream) {
    downloadWorkers.execute { runCatching { body.close() } }
}

internal fun downloadNotice(context: Context, saved: Boolean) {
    val text = if (saved) R.string.browser_download_saved else R.string.browser_download_failed
    Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
}
