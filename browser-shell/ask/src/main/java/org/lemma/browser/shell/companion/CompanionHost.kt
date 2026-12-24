// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.net.Uri
import org.lemma.browser.shell.PrivateCompanionEvent
import org.lemma.browser.shell.PrivateCompanionTab
import org.lemma.browser.agent.watch.WatchAudit
import org.lemma.browser.agent.watch.WatchPolicy

enum class CompanionFilePicker { PHOTO, PDF }

/** A host-owned action; the host keeps its existing consent and approval gates. */
data class CompanionTask(val id: String, val label: String, val run: () -> Unit)

/** Native surfaces controlled by the embedding app, outside the browser's own sheet and pickers. */
data class CompanionProtectedSurfaces(
    val sheetOpen: Boolean = false,
    val approvalWaiting: Boolean = false,
    val paymentHandover: Boolean = false,
)

/**
 * Main-process host capability for an explicitly enabled Private Companion. This is NOT
 * CompanionTransport: implementations must use the transient live relay, never uploads,
 * hand-off storage, Personal history, notifications, checkpoints or an offline queue.
 * Calls may come from a Binder thread; return promptly, never log payloads, and close
 * cancels in-flight sends and releases all thread references. Late answers are discarded.
 */
interface PrivateCompanionRelay {
    fun open(tab: PrivateCompanionTab, receive: (String) -> Unit): PrivateCompanionLiveSession?
}

interface PrivateCompanionLiveSession : AutoCloseable {
    fun send(event: PrivateCompanionEvent): Boolean
    /** Host-owned site policy, checked again immediately before a page/selection send. */
    fun canReadPage(origin: String): Boolean = true
    /** B50 hosts opt in and open their normal task setup, never enroll the originating tab. */
    val canStartTask: Boolean get() = false
    override fun close()
}

/** Owner settings and native host actions for a personal browser surface. */
class CompanionHost @JvmOverloads constructor(
    val transport: CompanionTransport? = null,
    val contextDefault: () -> CompanionDefault = { CompanionDefault.NOTHING },
    val groupForTab: ((String) -> String)? = null,
    val personalTabs: (() -> List<CompanionTab>)? = null,
    val selectPersonalTab: ((String) -> Boolean)? = null,
    val askOffForSite: (String) -> Boolean = { false },
    val pickFile: ((CompanionFilePicker, (Uri?) -> Unit) -> Unit)? = null,
    val openChat: (String) -> Boolean = { false },
    val showOnPage: ((CompanionTab, CompanionReference) -> Boolean)? = null,
    val makeCard: ((CompanionTab, String) -> Unit)? = null,
    val saveToNotes: ((CompanionTab, String) -> Unit)? = null,
    val protectedSurfaces: () -> CompanionProtectedSurfaces = { CompanionProtectedSurfaces() },
    val watchPolicy: WatchPolicy = WatchPolicy { _, _ -> false },
    val watchAudit: WatchAudit? = null,
    val askClaudeTo: (() -> List<CompanionTask>)? = null,
    /** Both callbacks must be supplied together for host-owned tabs. Seek is absolute seconds. */
    val canSeekPersonalTab: ((CompanionTab, Double) -> Boolean)? = null,
    val seekPersonalTab: ((CompanionTab, Double) -> Boolean)? = null,
    /** Reopen in the original group, selecting the reopened tab. */
    val canReopenPersonalTab: ((CompanionTab) -> Boolean)? = null,
    val reopenPersonalTab: ((CompanionTab) -> Boolean)? = null,
    /** B50: absent or disabled by default; the embedding host owns task authority and Stop. */
    val driveTasks: org.lemma.browser.shell.companion.drive.DriveTaskCompanionHost? = null,
    /** Default off: only a host with an authenticated live-only relay enables Private Ask. */
    val privateRelay: PrivateCompanionRelay? = null,
    /** Look up the authenticated Personal owner channel after the transport has mounted. */
    val calls: (() -> CompanionCalls?)? = null,
    /** Only an active Personal host can evaluate typing and commit its audit before the edit. */
    val pen: GuidePenHost? = null,
    /** A separate, live read decision for each named Personal page. */
    val groupRead: ((ownerTab: String, tabs: List<CompanionTab>, done: (CompanionGroupReadPermit?) -> Unit) -> Unit)? = null,
    /** Owner-only registration. The local video surface has no access to a sender or recipient. */
    val videoFiles: ((CompanionVideoFiles) -> AutoCloseable)? = null,
)

/** UI-thread bridge from the local picker into the existing Personal file composer. */
interface CompanionVideoFiles {
    /** Choosing an app does not attach it. The separate Watch action needs another owner tap. */
    fun choose(requestWatch: () -> Unit, dropped: () -> Unit): Boolean
    /** Display the host's ordinary, still unconfirmed code. A code is never send authority. */
    fun offer(code: CompanionAttachOffer, call: java.util.UUID, stopped: () -> Unit): Boolean
    /** The caller owns the original JPEGs. On acceptance the composer owns a temporary copy. */
    fun review(pictures: List<ByteArray>, question: String, call: java.util.UUID,
               current: () -> Boolean, dropped: () -> Unit): Boolean
    fun cancel()
}

/** No field contents, assistant words or page path enter the local audit. */
interface GuidePenHost {
    fun permits(tab: String, origin: String): Boolean
    fun record(tab: String, origin: String, label: String, at: java.time.Instant): Boolean
}


/** Bound to this Send and its owner, login and selected document. It cannot authorize a later question. */
interface CompanionGroupReadPermit : AutoCloseable {
    fun current(): Boolean
}
