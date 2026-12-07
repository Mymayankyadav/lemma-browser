// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.classify

import org.lemma.browser.guard.WorkerFetchPreference
import java.util.concurrent.CompletableFuture

internal object WorkerFetchPreferenceCheck {
    @JvmStatic
    fun main(args: Array<String>) {
        check(args.isEmpty())
        run()
    }

    fun run() {
        val browser = PreferenceBackend()
        browser.preference.configure(false).join()
        check(browser.reads == 0 && browser.writes.isEmpty())
        val start = browser.preference.configure(true)
        check(browser.writes == listOf(false) && !start.isDone)
        browser.settle()
        check(start.isDone && !browser.default && browser.reads == 2)
        start.join()

        val replace = browser.preference.configure(true)
        check(browser.writes == listOf(false, true) && !replace.isDone)
        browser.settle()
        check(browser.writes == listOf(false, true, false) && !replace.isDone)
        browser.settle()
        replace.join()
        browser.user = false
        val stop = browser.preference.configure(false)
        check(!stop.isDone && !browser.default)
        browser.settle()
        stop.join()
        check(browser.default && browser.user == false)

        val stoppedBeforeRead = PreferenceBackend()
        val pendingRead = CompletableFuture<WorkerFetchPreference.Value>()
        stoppedBeforeRead.delayRead = pendingRead
        stoppedBeforeRead.preference.configure(true)
        val stopDuringRead = stoppedBeforeRead.preference.configure(false)
        pendingRead.complete(WorkerFetchPreference.Value(true, null))
        stopDuringRead.join()
        check(stoppedBeforeRead.writes.isEmpty() && stoppedBeforeRead.default)

        val stoppedDuringWrite = PreferenceBackend()
        val stale = stoppedDuringWrite.preference.configure(true)
        val stopDuringWrite = stoppedDuringWrite.preference.configure(false)
        check(!stale.isDone && !stopDuringWrite.isDone)
        stoppedDuringWrite.settle()
        check(stoppedDuringWrite.writes == listOf(false, true) && !stopDuringWrite.isDone)
        stoppedDuringWrite.settle()
        stopDuringWrite.join()
        check(stoppedDuringWrite.default)

        val failedWrite = PreferenceBackend()
        val refused = failedWrite.preference.configure(true)
        failedWrite.settle(acknowledged = false)
        check(!refused.isDone && !failedWrite.default && failedWrite.writes == listOf(false, true))
        failedWrite.settle()
        check(refused.isCompletedExceptionally && failedWrite.default)

        val changedDuringWrite = PreferenceBackend()
        val rejected = changedDuringWrite.preference.configure(true)
        changedDuringWrite.user = true
        changedDuringWrite.settle()
        check(!rejected.isDone && changedDuringWrite.writes == listOf(false, true))
        changedDuringWrite.settle()
        check(rejected.isCompletedExceptionally && changedDuringWrite.default && changedDuringWrite.user == true)

        val alreadyDisabled = PreferenceBackend(default = false)
        alreadyDisabled.preference.configure(true).join()
        alreadyDisabled.preference.configure(false).join()
        check(alreadyDisabled.writes.isEmpty() && !alreadyDisabled.default)
        val overridden = PreferenceBackend(user = true)
        check(overridden.preference.configure(true).isCompletedExceptionally)
        check(overridden.writes.isEmpty() && overridden.user == true)
    }

    private class PreferenceBackend(var default: Boolean = true, var user: Boolean? = null) {
        private data class Write(val value: Boolean, val ack: CompletableFuture<Unit>)

        private val pending = ArrayDeque<Write>()
        val writes = mutableListOf<Boolean>()
        var reads = 0
        var delayRead: CompletableFuture<WorkerFetchPreference.Value>? = null
        val preference = WorkerFetchPreference(
            read = {
                reads++
                delayRead.also { delayRead = null } ?: CompletableFuture.completedFuture(WorkerFetchPreference.Value(default, user))
            },
            writeDefault = { value ->
                writes += value
                CompletableFuture<Unit>().also { pending.add(Write(value, it)) }
            },
        )

        fun settle(acknowledged: Boolean = true) {
            val write = pending.removeFirst()
            default = write.value
            if (acknowledged) write.ack.complete(Unit)
            else write.ack.completeExceptionally(IllegalStateException("Gecko acknowledgment lost"))
        }
    }
}
