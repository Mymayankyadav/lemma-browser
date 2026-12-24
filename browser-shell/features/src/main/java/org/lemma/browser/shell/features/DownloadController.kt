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
import org.lemma.browser.shell.chrome.BrowserNavigationRules
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.mozilla.geckoview.GeckoSession
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

private typealias OpenDownload = (DownloadTransfer, Long, Map<String, String>) -> DownloadResponse

/** Personal downloads and their file actions are shared across the shell and notification. */
class DownloadController private constructor(private val context: Context) {
    private val disk = Executors.newSingleThreadExecutor()
    private val files = DownloadFiles(context)
    private val ui = Handler(Looper.getMainLooper())
    private val notifications = DownloadNotifications(context)
    private val active = mutableMapOf<String, DownloadTransfer>()
    private val wifiRules = mutableMapOf<String, DownloadWifiRule>()
    private val network: DownloadConnection by lazy { DownloadNetwork(context) { disk.execute(::networkChanged) } }
    private val regenerating = mutableSetOf<String>()
    private val linkingOffline = mutableSetOf<String>()
    private val listeners = CopyOnWriteArrayList<(List<DownloadRecord>) -> Unit>()
    private val store by lazy { DownloadStore(File(context.noBackupFilesDir, "lemma-downloads")) }
    private var askedNotificationPermission = false
    @Volatile private var snapshot: List<DownloadRecord> = emptyList()

    init {
        disk.execute {
            // Clean up temporary PDF spools from earlier builds.
            runCatching { File(context.cacheDir, "lemma-download-spools").deleteRecursively() }
            runCatching { notifications.clearInterrupted() }
            runCatching {
                for (row in store.records()) {
                    val recovered = when {
                        row.offlineLinkPending -> row
                        row.state == DownloadState.DOWNLOADING || row.state == DownloadState.PAUSED ||
                            row.state == DownloadState.WAITING_WIFI ->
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
    fun now(id: String) = control(id, DownloadCommand.NOW)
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
                DownloadCommand.RESUME -> if (transfer.resume(needsWifi(transfer) && !network.unmetered()))
                    transfer.currentState else null
                DownloadCommand.NOW -> if (transfer.currentState == DownloadState.WAITING_WIFI &&
                    wifiRules[id]?.now() == true && transfer.wifiAvailable()) {
                    wifiRules.remove(id)
                    network.observe(wifiRules.isNotEmpty())
                    DownloadState.DOWNLOADING
                } else null
                DownloadCommand.CANCEL -> if (transfer.cancel(::discardBody)) DownloadState.CANCELLED else null
            } ?: return@execute
            val previous = transfer.entry.record
            updateTransfer(transfer, previous.copy(state = next, bytesDownloaded = transfer.bytes, restarted = false))
            if (next == DownloadState.CANCELLED) {
                wifiRules.remove(id)
                network.observe(wifiRules.isNotEmpty())
            }
        }
    }

    private fun needsWifi(transfer: DownloadTransfer): Boolean = wifiRules[transfer.entry.record.id]
        ?.needsWifi(transfer.entry.record.totalBytes, transfer.bytes) == true

    private fun networkChanged() {
        val unmetered = network.unmetered()
        for (transfer in active.values) applyNetwork(transfer, unmetered)
    }

    private fun applyNetwork(transfer: DownloadTransfer, unmetered: Boolean = network.unmetered()) {
        if (!needsWifi(transfer)) return
        val changed = if (unmetered) transfer.wifiAvailable() else transfer.waitForWifi(::discardBody)
        if (changed) updateTransfer(transfer, transfer.entry.record.copy(state = transfer.currentState,
            bytesDownloaded = transfer.bytes, restarted = false))
    }

    fun retry(activity: Activity, id: String,
        regeneratePdf: ((String, (Result<InputStream>) -> Unit) -> Unit)? = null,
        sourceSession: (String) -> GeckoSession? = { null },
        navigationRules: BrowserNavigationRules? = null,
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
                    val replay: OpenDownload = { transfer, generation, headers ->
                        BrowserDownloadRetry.open(activity.applicationContext, prior, sourceSession, navigationRules, headers) {
                            transfer.isObsolete(generation)
                        }
                    }
                    if (prepareRetry(entry, canPause = downloadAddress(prior.retryAddress) != null)) {
                        start(entry, ::finishNotice, reopen = replay,
                            networkTransfer = downloadAddress(prior.retryAddress) != null)
                    } else finishNotice(false)
                }
                prior.generatedPdf && prior.sourceAddress != null && regeneratePdf != null ->
                    retryGeneratedPdf(entry, prior.sourceAddress, regeneratePdf)
                else -> finishNotice(false)
            }
        }
    }

    private fun prepareRetry(entry: DownloadEntry, retainBytes: Boolean = false, canPause: Boolean = false): Boolean {
        val before = entry.record
        val next = if (retainBytes) before.copy(state = DownloadState.DOWNLOADING)
            else before.copy(state = DownloadState.DOWNLOADING, bytesDownloaded = 0,
                location = null, readyToPublish = false, canPause = canPause, restarted = false)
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
                    start(entry, ::finishNotice, DownloadResponse(body, record.name, record.mimeType, null))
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

    internal fun enqueue(
        address: String,
        response: DownloadResponse,
        repeatable: Boolean,
        sourceSession: (String) -> GeckoSession?,
        navigationRules: BrowserNavigationRules?,
        result: (Result<DownloadRecord>) -> Unit = ::finishNotice,
    ) = enqueue(address, response, networkDownload = true, repeatable = repeatable,
        sourceSession = sourceSession, navigationRules = navigationRules, result = result)

    private fun enqueue(
        address: String,
        response: DownloadResponse,
        networkDownload: Boolean,
        repeatable: Boolean = false,
        sourceTitle: String? = null,
        sourceSession: (String) -> GeckoSession? = { null },
        navigationRules: BrowserNavigationRules? = null,
        result: (Result<DownloadRecord>) -> Unit,
    ) {
        val source = downloadPageAddress(geckoWebAddress(address)?.toASCIIString() ?: address)
        val host = source?.let { URI(it).host }
            ?: geckoWebAddress(address.removePrefix("blob:"))?.host.orEmpty()
        val canReplay = response.beforePublish == null && response.documentUri == null
        val canPause = canReplay && repeatable && downloadAddress(address) != null
        val retryBlob = canReplay && networkDownload && address.startsWith("blob:")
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
            retryAddress = if (canPause || retryBlob) retryDownloadAddress(address) else null,
            location = response.documentUri?.toString(),
            generatedPdf = !networkDownload,
            declaredRisk = downloadRisk(response.name, response.mimeType),
            sourceTitle = sourceTitle,
            canPause = canPause,
        )
        val replay: OpenDownload? = if (canPause) {
            { transfer, generation, headers ->
                BrowserDownloadRetry.open(context, record, sourceSession, navigationRules, headers) {
                    transfer.isObsolete(generation)
                }
            }
        } else null
        disk.execute {
            val entry = DownloadEntry(record)
            try {
                store.add(entry)
            } catch (error: Exception) {
                discardBody(response.body)
                if (response.documentUri != null) runCatching { files.discardUnpublished(record) }
                ui.post { result(Result.failure(error)) }
                return@execute
            }
            publish()
            // Verified media and already generated documents contain local bytes. Their network
            // admission belongs before staging, never at this final publication step.
            start(entry, result, response, replay,
                networkTransfer = networkDownload && canReplay && downloadAddress(address) != null)
        }
    }

    private fun start(
        entry: DownloadEntry,
        result: (Result<DownloadRecord>) -> Unit,
        initialResponse: DownloadResponse? = null,
        reopen: OpenDownload? = null,
        networkTransfer: Boolean = false,
    ) {
        val initial = entry.record
        val transfer = register(entry, initialInput = initialResponse?.body)
        if (networkTransfer && BrowserChromePreferences(context).lineLook) {
            wifiRules[initial.id] = DownloadWifiRule(enabled = true)
            network.observe(true)
            applyNetwork(transfer)
        }
        downloadWorkers.execute { transferFile(transfer, initial, initialResponse, result, reopen) }
    }

    private fun register(
        entry: DownloadEntry,
        initialInput: InputStream? = null,
    ): DownloadTransfer {
        val initial = entry.record
        return DownloadTransfer(entry, initial.bytesDownloaded, initial.canPause, initialInput).also {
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
        reopen: OpenDownload?,
    ) {
        var pending: DownloadFiles.Pending? = null
        var canRetryPublication = false
        val saved = runCatching {
            val (input, generation) = if (initialResponse != null) initialResponse to 0L
                else openRetryResponse(transfer, checkNotNull(reopen))
            input.body.use {
                pending = input.documentUri?.let { files.document(it, input.name) }
                if (transfer.cancelled) throw DownloadCancelled()
                val destination = pending ?: files.create(initial.id, input.name, input.mimeType).also { pending = it }
                disk.submit<Unit> {
                    val row = transfer.entry.record
                    if (transfer.cancelled) throw DownloadCancelled()
                    updateTransfer(transfer, row.copy(name = input.name, mimeType = input.mimeType,
                        totalBytes = input.totalBytes, location = destination.location,
                        sourceHost = input.sourceHost ?: row.sourceHost,
                        declaredRisk = downloadRisk(input.name, input.mimeType) ?: row.declaredRisk,
                        fileIdentity = destination.fileIdentity))
                    applyNetwork(transfer)
                }.get()
                var lastUpdate = 0L
                var checkedUnknownSize = false
                val replay = reopen?.let { openAgain ->
                    { attempt: Long, offset: Long, range: DownloadRange? ->
                        resumeDownload(input, initial.retryAddress, offset, range, { transfer.isObsolete(attempt) }) { headers ->
                            openAgain(transfer, attempt, headers)
                        }
                    }
                }
                transfer.copy(input.copyInput(initial.retryAddress), destination::output, replay, generation,
                    resumedWith = { attempt, resumed ->
                        disk.submit<Unit> {
                            if (transfer.isObsolete(attempt)) return@submit
                            val row = transfer.entry.record
                            updateTransfer(transfer, row.copy(
                                bytesDownloaded = if (resumed.append) transfer.bytes else 0,
                                totalBytes = resumed.totalBytes, restarted = !resumed.append,
                                sourceHost = resumed.sourceHost ?: row.sourceHost,
                            ))
                            applyNetwork(transfer)
                        }.get()
                    },
                    outputClosed = {
                        val identity = destination.fileIdentity
                        if (identity != null) disk.execute {
                            val row = transfer.entry.record
                            if (active[row.id] === transfer &&
                                (row.state == DownloadState.PAUSED || row.state == DownloadState.CANCELLED ||
                                    row.state == DownloadState.WAITING_WIFI)) {
                                updateTransfer(transfer, row.copy(fileIdentity = identity))
                            }
                        }
                    },
                ) {
                    val now = SystemClock.elapsedRealtime()
                    val crossedUnknownSize = !checkedUnknownSize && input.totalBytes == null &&
                        transfer.bytes > DOWNLOAD_WIFI_THRESHOLD
                    if (crossedUnknownSize || now - lastUpdate >= 750) {
                        if (crossedUnknownSize) checkedUnknownSize = true
                        lastUpdate = now
                        val identity = runCatching { destination.snapshotIdentity() }.getOrNull()
                        if (crossedUnknownSize) disk.submit<Unit> { checkpoint(transfer, identity) }.get()
                        else disk.execute { checkpoint(transfer, identity) }
                    }
                }
            }
            // A later Retry cannot recreate an owner's publication callback after process death.
            canRetryPublication = input.beforePublish == null
            disk.submit<Unit> {
                if (wifiRules.remove(initial.id) != null) {
                    network.observe(wifiRules.isNotEmpty())
                    // Publication contains no network reads. A late connectivity callback must
                    // not turn a fully copied local file into another Wi-Fi wait.
                    if (transfer.wifiAvailable()) updateTransfer(transfer,
                        transfer.entry.record.copy(state = DownloadState.DOWNLOADING))
                }
            }.get()
            transfer.beginPublishing()
            val destination = checkNotNull(pending)
            disk.submit<Unit> {
                val row = transfer.entry.record
                updateTransfer(transfer, row.copy(bytesDownloaded = transfer.bytes, readyToPublish = canRetryPublication,
                    fileIdentity = destination.fileIdentity))
            }.get()
            destination.publish(input.beforePublish)
        }
        val retained = if (canRetryPublication && !transfer.cancelled) pending?.location else null
        if (saved.isFailure && retained == null) runCatching { pending?.discard() }
        finishTransfer(transfer, saved, retained, result)
    }

    private fun openRetryResponse(
        transfer: DownloadTransfer,
        open: OpenDownload,
    ): Pair<DownloadResponse, Long> {
        while (true) {
            val generation = transfer.awaitRunningGeneration()
            try {
                val response = open(transfer, generation, emptyMap())
                if (transfer.bindSource(response.body, generation)) return response to generation
                discardBody(response.body)
            } catch (error: IOException) {
                if (!transfer.isObsolete(generation)) throw error
            }
        }
    }

    private fun resumeDownload(
        original: DownloadResponse,
        replayAddress: String?,
        offset: Long,
        range: DownloadRange?,
        obsolete: () -> Boolean,
        open: (Map<String, String>) -> DownloadResponse,
    ): DownloadCopyInput {
        val headers = range?.request(offset).orEmpty()
        if (headers.isNotEmpty()) {
            val next = try {
                open(headers)
            } catch (error: IOException) {
                if (error is DownloadPolicyDenied || obsolete()) throw error
                null
            }
            if (next != null) {
                val size = range?.responseSize(next.address, offset, next.headers, next.totalBytes)
                if (next.statusCode == 206 && size != null) {
                    checkDownloadType(original, next)
                    return DownloadCopyInput(next.body, size, range, append = true, sourceHost = next.sourceHost)
                }
                if (next.statusCode == 200) {
                    checkDownloadType(original, next)
                    return next.copyInput(replayAddress)
                }
                discardBody(next.body)
            }
        }
        if (obsolete()) throw DownloadCancelled()
        val next = open(emptyMap())
        if (next.statusCode != 200) {
            discardBody(next.body)
            throw IOException("A full download response was expected")
        }
        checkDownloadType(original, next)
        return next.copyInput(replayAddress)
    }

    private fun checkDownloadType(original: DownloadResponse, next: DownloadResponse) {
        if (next.mimeType != original.mimeType || next.name != original.name) {
            discardBody(next.body)
            throw IOException("The source file type or name changed")
        }
    }

    private fun DownloadResponse.copyInput(replayAddress: String?) = DownloadCopyInput(body, totalBytes,
        if (statusCode == 200) DownloadRange.from(address, replayAddress, headers, totalBytes) else null,
        sourceHost = sourceHost)

    private fun finishTransfer(
        transfer: DownloadTransfer,
        saved: Result<DownloadFiles.Saved>,
        retained: String?,
        result: (Result<DownloadRecord>) -> Unit,
    ) {
        disk.execute {
            val previous = transfer.entry.record
            active.remove(previous.id)
            wifiRules.remove(previous.id)
            network.observe(wifiRules.isNotEmpty())
            val file = saved.getOrNull()
            val finished = when {
                file != null -> previous.copy(name = file.name, state = DownloadState.COMPLETE,
                    bytesDownloaded = transfer.bytes, totalBytes = transfer.bytes,
                    retryAddress = null, location = file.location, readyToPublish = false, fileIdentity = file.fileIdentity,
                    canPause = false, restarted = false)
                transfer.cancelled -> previous.copy(state = DownloadState.CANCELLED,
                    bytesDownloaded = transfer.bytes, retryAddress = null, location = null, readyToPublish = false,
                    canPause = false, restarted = false)
                else -> previous.copy(state = DownloadState.FAILED, bytesDownloaded = transfer.bytes,
                    location = retained, readyToPublish = retained != null, canPause = false, restarted = false)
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

    private fun checkpoint(transfer: DownloadTransfer, identity: String?) {
        val record = transfer.entry.record
        if (active[record.id] === transfer && record.state == DownloadState.DOWNLOADING) {
            updateTransfer(transfer, record.copy(bytesDownloaded = transfer.bytes, fileIdentity = identity ?: record.fileIdentity))
            applyNetwork(transfer)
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

    internal fun finishNotice(result: Result<DownloadRecord>) {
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
