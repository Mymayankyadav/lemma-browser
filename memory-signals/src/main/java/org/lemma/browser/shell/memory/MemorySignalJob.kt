// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.memory

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.Executors

class MemorySignalJob : JobService() {
    @Volatile private var running: JobParameters? = null

    override fun onStartJob(params: JobParameters): Boolean {
        running = params
        val memory = BrowserMemoryRuntime.inbox(applicationContext)
        val line = BrowserChromePreferences(applicationContext).lineLook
        BrowserMemoryRuntime.run({ memory.state().categories to memory.proposalRevision() }) { seed ->
            if (running !== params) return@run
            val selected = seed.getOrNull()?.first.orEmpty()
            val revision = seed.getOrNull()?.second ?: -1L
            if (selected.isEmpty()) {
                finish(params, seed.isFailure)
                return@run
            }
            val now = System.currentTimeMillis()
            HistoryStore.personal(applicationContext).recent(now - MemorySignals.weekMillis, 4000) { history ->
                if (running !== params) return@recent
                if (history.isFailure) {
                    finish(params, true)
                    return@recent
                }
                BrowserMemoryRuntime.run({
                    if (running === params) {
                        val proposals = if (line) MemorySignals.withOrigins(history.getOrThrow(), selected, now)
                        else MemoryProposals(MemorySignals.analyze(history.getOrThrow(), selected, now), emptyMap())
                        if (running === params) memory.propose(proposals, revision)
                    }
                }) { finish(params, it.isFailure) }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        if (running?.jobId == params.jobId) running = null
        return true
    }

    private fun finish(params: JobParameters, retry: Boolean) {
        if (running !== params) return
        running = null
        jobFinished(params, retry)
    }

    companion object {
        private const val JOB_ID = 0x4c423231

        internal fun schedule(context: Context) {
            val jobs = context.getSystemService(JobScheduler::class.java)
            if (jobs.getPendingJob(JOB_ID) != null) return
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, MemorySignalJob::class.java))
                .setPeriodic(MemorySignals.weekMillis)
                .setPersisted(true)
                .build()
            jobs.schedule(job)
        }
    }
}

internal object BrowserMemoryRuntime {
    private val disk = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private var sharedInbox: MemoryInbox? = null

    @Synchronized
    fun inbox(context: Context): MemoryInbox = sharedInbox ?: MemoryInbox(MemoryInboxFile(context.applicationContext)).also {
        sharedInbox = it
    }

    fun <T> run(operation: () -> T, complete: (Result<T>) -> Unit) {
        disk.execute {
            val result = runCatching(operation)
            ui.post { complete(result) }
        }
    }
}

internal class MemoryInboxFile(snapshot: File) : MemoryStateFile {
    constructor(context: Context) : this(File(context.noBackupFilesDir, "lemma-browsing-memories.v1.json"))
    private val file = AtomicFile(snapshot)

    override fun read(): MemoryInboxState {
        val snapshot = try { JSONObject(String(file.readFully(), Charsets.UTF_8)) }
        catch (_: FileNotFoundException) { return MemoryInboxState() }
        return MemoryInboxState(
            categories = snapshot.getJSONArray("categories").map { MemoryCategory.valueOf(getString(it)) }.toSet(),
            pending = snapshot.getJSONArray("pending").map { getJSONObject(it).memory() },
            kept = snapshot.getJSONArray("kept").map { getJSONObject(it).memory() },
            dismissed = snapshot.getJSONArray("dismissed").map { getString(it) }.toSet(),
            uncommittedKeeps = snapshot.optJSONArray("uncommittedKeeps")?.map { getJSONObject(it).memory() }.orEmpty(),
            editedDrafts = snapshot.optJSONArray("editedDrafts")?.map { getString(it) }.orEmpty().toSet(),
            origins = MemoryOriginCodec.read(snapshot.optJSONArray("origins")),
        )
    }

    override fun write(state: MemoryInboxState) {
        val snapshot = JSONObject()
            .put("categories", JSONArray(state.categories.map(MemoryCategory::name)))
            .put("pending", JSONArray(state.pending.map(::json)))
            .put("kept", JSONArray(state.kept.map(::json)))
            .put("dismissed", JSONArray(state.dismissed.toList()))
            .put("uncommittedKeeps", JSONArray(state.uncommittedKeeps.map(::json)))
            .put("editedDrafts", JSONArray(state.editedDrafts.toList()))
            .put("origins", MemoryOriginCodec.write(state.origins))
        val output = file.startWrite()
        try {
            output.write(snapshot.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
    }

    private fun json(memory: BrowsingMemory): JSONObject = JSONObject().put("id", memory.id)
        .put("category", memory.category.name).put("text", memory.text)

    private fun JSONObject.memory() = BrowsingMemory(getString("id"), MemoryCategory.valueOf(getString("category")), getString("text"))

    private fun <T> JSONArray.map(read: JSONArray.(Int) -> T): List<T> = (0 until length()).map { read(it) }
}
