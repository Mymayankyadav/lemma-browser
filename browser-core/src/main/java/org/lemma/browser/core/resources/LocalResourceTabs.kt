// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core.resources

import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CompletableFuture

enum class ResourceTabKind { WEB, LOCAL_RESOURCE }
enum class LocalOperation { PAGE, SEEK, READY, FRAME, CLOSE }
enum class LocalResourceState { OPENING, READY, PAUSED, ERROR, REVOKED, CLOSED }
enum class LocalResourceFailure {
    UNAVAILABLE, MIME_MISMATCH, UNSUPPORTED_TYPE, UNSUPPORTED_OPERATION, INVALID_REQUEST,
    STALE_BINDING, BUSY, NOT_READY, VIEWER_FAILED, INVALID_REPLY, CLOSED, REVOKED, CAPACITY,
}

enum class LocalResourceType(mimeTypes: Set<String>, operations: Set<LocalOperation>) {
    PDF(setOf("application/pdf"), setOf(LocalOperation.PAGE, LocalOperation.READY, LocalOperation.FRAME, LocalOperation.CLOSE)),
    TEXT(setOf("text/plain"), setOf(LocalOperation.PAGE, LocalOperation.READY, LocalOperation.CLOSE)),
    IMAGE(setOf("image/jpeg", "image/png", "image/webp"), setOf(LocalOperation.READY, LocalOperation.FRAME, LocalOperation.CLOSE)),
    VIDEO(setOf("video/mp4", "video/webm"), setOf(LocalOperation.SEEK, LocalOperation.READY, LocalOperation.FRAME, LocalOperation.CLOSE)),
    ;
    val mimeTypes: Set<String> = Collections.unmodifiableSet(mimeTypes)
    val operations: Set<LocalOperation> = Collections.unmodifiableSet(operations)
}

/** A native decoder supplies its verified type. Picker metadata alone is insufficient. */
data class LocalViewerDescription(
    val type: LocalResourceType,
    val verifiedMimeType: String,
    val operations: Set<LocalOperation>,
    val pageCount: Int? = null,
    val durationMillis: Long? = null,
)

sealed interface LocalResourceRequest {
    data object Ready : LocalResourceRequest
    data class Page(val index: Int) : LocalResourceRequest
    data class Seek(val positionMillis: Long) : LocalResourceRequest
    data object Frame : LocalResourceRequest
}

/** A native frame object has no URL, path, serialization or page-script lookup operation. */
interface LocalFrame

sealed interface LocalViewerReply {
    val sourceRevision: Long
    data class Ready(override val sourceRevision: Long) : LocalViewerReply
    data class Page(val index: Int, val pageCount: Int, override val sourceRevision: Long) : LocalViewerReply
    data class Position(val requestedMillis: Long, val actualMillis: Long, override val sourceRevision: Long) : LocalViewerReply
    data class Frame(val frame: LocalFrame, val actualMillis: Long?, override val sourceRevision: Long) : LocalViewerReply
}

class LocalViewerOperation internal constructor(
    val id: String,
    val resourceId: String,
    val epoch: Long,
    val request: LocalResourceRequest,
)

/** Native-only adapter. Implementations retain source permissions and decoding material themselves. */
interface LocalResourceViewer {
    val description: LocalViewerDescription
    fun read(operation: LocalViewerOperation): CompletableFuture<LocalViewerReply>
    fun cancel(operationId: String)
    fun back(): Boolean = false
    fun close()
}

/** Object identity is the authority. A serialized ID is only display metadata. */
class LocalResourceHandle internal constructor(
    internal val owner: Any,
    val tabRef: String,
    val resourceId: String,
) {
    override fun toString(): String = "LocalResourceHandle"
}

class LocalResourceBinding internal constructor(
    internal val handle: LocalResourceHandle,
    internal val epoch: Long,
) {
    override fun toString(): String = "LocalResourceBinding"
}

data class LocalResourceSnapshot(
    val tabRef: String,
    val resourceId: String,
    val type: LocalResourceType,
    val epoch: Long,
    val state: LocalResourceState,
    val operations: Set<LocalOperation>,
    val selected: Boolean,
    val sourceRevision: Long?,
    val kind: ResourceTabKind = ResourceTabKind.LOCAL_RESOURCE,
)

sealed interface LocalResourceOpen {
    data class Opened(val handle: LocalResourceHandle) : LocalResourceOpen
    data class Refused(val reason: LocalResourceFailure) : LocalResourceOpen
}

sealed interface LocalResourceResult {
    data class Value(val operation: LocalViewerOperation, val reply: LocalViewerReply) : LocalResourceResult
    data class Unavailable(val reason: LocalResourceFailure) : LocalResourceResult
}

enum class LocalBackResult { NAVIGATED, CLOSE_TAB, UNAVAILABLE }

/**
 * One native host owns the registry. It never constructs a GeckoSession, an origin or a workspace
 * attachment. A44 supplies decoders; B56 may inspect the read-only availability snapshot.
 * Completion and lifecycle callbacks are fenced by an exact handle, epoch and operation identity.
 */
class LocalResourceTabs(
    private val enabled: () -> Boolean = { false },
    private val capabilityAvailable: () -> Boolean = { false },
    private val newId: () -> String = { UUID.randomUUID().toString() },
) : AutoCloseable {
    private val owner = Any()
    private class Entry(
        val handle: LocalResourceHandle,
        val description: LocalViewerDescription,
        val viewer: LocalResourceViewer,
        var epoch: Long = 1L,
        var state: LocalResourceState = LocalResourceState.OPENING,
        var sourceRevision: Long? = null,
        var pending: Pending? = null,
        var disposed: Boolean = false,
    )
    private class Pending(val operation: LocalViewerOperation, val result: CompletableFuture<LocalResourceResult>)
    private val entries = linkedMapOf<String, Entry>()
    private var foreground = true
    private var stopped = false
    private var changing = false
    private var selected: String? = null

    @Synchronized
    fun open(declaredMimeType: String, viewer: LocalResourceViewer): LocalResourceOpen {
        if (!available()) return LocalResourceOpen.Refused(LocalResourceFailure.UNAVAILABLE)
        if (entries.size >= MAX_LOCAL_TABS) return LocalResourceOpen.Refused(LocalResourceFailure.CAPACITY)
        val description = validate(declaredMimeType, viewer)
            ?: return LocalResourceOpen.Refused(validationFailure(declaredMimeType, viewer))
        val tabRef = "local-tab-" + newId()
        if (tabRef in entries) return LocalResourceOpen.Refused(LocalResourceFailure.CAPACITY)
        val handle = LocalResourceHandle(owner, tabRef, "local-resource-" + newId())
        entries[tabRef] = Entry(handle, description, viewer)
        return LocalResourceOpen.Opened(handle)
    }

    @Synchronized
    fun replace(handle: LocalResourceHandle, declaredMimeType: String, viewer: LocalResourceViewer): LocalResourceOpen {
        val before = entry(handle) ?: return LocalResourceOpen.Refused(LocalResourceFailure.STALE_BINDING)
        if (!available()) return LocalResourceOpen.Refused(LocalResourceFailure.UNAVAILABLE)
        val description = validate(declaredMimeType, viewer)
            ?: return LocalResourceOpen.Refused(validationFailure(declaredMimeType, viewer))
        invalidate(before, LocalResourceFailure.STALE_BINDING)
        dispose(before)
        val next = LocalResourceHandle(owner, handle.tabRef, "local-resource-" + newId())
        entries[handle.tabRef] = Entry(next, description, viewer, before.epoch)
        return LocalResourceOpen.Opened(next)
    }

    @Synchronized
    fun select(handle: LocalResourceHandle): Boolean {
        val next = entry(handle) ?: return false
        if (!available() || next.state in terminal) return false
        if (selected != handle.tabRef) {
            selected?.let(entries::get)?.let { pause(it) }
            invalidate(next, LocalResourceFailure.STALE_BINDING)
            next.state = LocalResourceState.OPENING
            selected = handle.tabRef
        }
        return true
    }

    /** Call before attaching a web tab. All old local operation IDs expire before it becomes active. */
    @Synchronized
    fun selectWeb() {
        selected?.let(entries::get)?.let { pause(it) }
        selected = null
    }

    /** Lock, blur, a background window and leaving the local surface all use the same fence. */
    @Synchronized
    fun setForeground(value: Boolean) {
        if (foreground == value) return
        foreground = value
        entries.values.filter { it.state !in terminal }.forEach { pause(it) }
        if (value && available()) {
            val current = selected?.let(entries::get)
            if (current?.state == LocalResourceState.PAUSED) current.state = LocalResourceState.OPENING
        }
    }

    @Synchronized
    fun bindSelected(handle: LocalResourceHandle): LocalResourceBinding? {
        val current = entry(handle) ?: return null
        if (!available() || !foreground || selected != handle.tabRef || current.state in terminal) return null
        return LocalResourceBinding(handle, current.epoch)
    }

    @Synchronized
    fun read(binding: LocalResourceBinding, request: LocalResourceRequest): CompletableFuture<LocalResourceResult> {
        if (changing) return refused(LocalResourceFailure.STALE_BINDING)
        val current = entry(binding.handle)
        if (!available() || !foreground) {
            current?.let { pause(it) }
            return refused(LocalResourceFailure.UNAVAILABLE)
        }
        if (current == null || current.epoch != binding.epoch || selected != binding.handle.tabRef || current.state in terminal)
            return refused(LocalResourceFailure.STALE_BINDING)
        val operation = kind(request)
        if (operation !in current.description.operations) return refused(LocalResourceFailure.UNSUPPORTED_OPERATION)
        if (!validRequest(current, request)) return refused(LocalResourceFailure.INVALID_REQUEST)
        if (current.pending != null) return refused(LocalResourceFailure.BUSY)
        if (request == LocalResourceRequest.Frame && current.state != LocalResourceState.READY)
            return refused(LocalResourceFailure.NOT_READY)
        val token = LocalViewerOperation(newId(), current.handle.resourceId, current.epoch, request)
        val result = CompletableFuture<LocalResourceResult>()
        val pending = Pending(token, result)
        current.pending = pending
        if (request is LocalResourceRequest.Seek || request is LocalResourceRequest.Page) {
            current.sourceRevision = null
            current.state = LocalResourceState.OPENING
        }
        try {
            current.viewer.read(token).whenComplete { reply, failure -> complete(current, pending, reply, failure) }
        } catch (_: RuntimeException) {
            complete(current, pending, null, IllegalStateException())
        }
        return result
    }

    @Synchronized
    fun availability(tabRef: String): LocalResourceSnapshot? = entries[tabRef]?.let(::snapshot)

    @Synchronized
    fun snapshots(): List<LocalResourceSnapshot> = entries.values.filter { it.state != LocalResourceState.CLOSED }.map(::snapshot)

    @Synchronized
    fun revoke(handle: LocalResourceHandle): Boolean {
        val current = entry(handle) ?: return false
        invalidate(current, LocalResourceFailure.REVOKED)
        current.state = LocalResourceState.REVOKED
        dispose(current)
        return true
    }

    @Synchronized
    fun close(handle: LocalResourceHandle): Boolean {
        val current = entry(handle) ?: return false
        invalidate(current, LocalResourceFailure.CLOSED)
        current.state = LocalResourceState.CLOSED
        dispose(current)
        entries.remove(handle.tabRef)
        if (selected == handle.tabRef) selected = null
        return true
    }

    @Synchronized
    fun back(handle: LocalResourceHandle): LocalBackResult {
        val current = entry(handle) ?: return LocalBackResult.UNAVAILABLE
        if (!foreground || selected != handle.tabRef)
            return LocalBackResult.UNAVAILABLE
        if (!available() || current.state in terminal) return LocalBackResult.CLOSE_TAB
        invalidate(current, LocalResourceFailure.STALE_BINDING)
        current.state = LocalResourceState.OPENING
        return try {
            if (current.viewer.back()) {
                current.state = LocalResourceState.OPENING
                LocalBackResult.NAVIGATED
            } else LocalBackResult.CLOSE_TAB
        } catch (_: RuntimeException) {
            current.state = LocalResourceState.ERROR
            LocalBackResult.UNAVAILABLE
        }
    }

    /** A host must call this when flags/capability are disabled, as well as on Stop. */
    @Synchronized
    override fun close() {
        if (stopped) return
        stopped = true
        entries.values.toList().forEach { close(it.handle) }
    }

    @Synchronized
    private fun complete(entry: Entry, pending: Pending, reply: LocalViewerReply?, failure: Throwable?) {
        if (entries[entry.handle.tabRef] !== entry || entry.pending !== pending) return
        if (!available() || !foreground || selected != entry.handle.tabRef || entry.epoch != pending.operation.epoch) {
            pause(entry)
            return
        }
        entry.pending = null
        if (failure != null || reply == null) {
            entry.state = LocalResourceState.ERROR
            entry.sourceRevision = null
            pending.result.complete(LocalResourceResult.Unavailable(LocalResourceFailure.VIEWER_FAILED))
            return
        }
        if (!validReply(entry, pending.operation.request, reply)) {
            entry.state = LocalResourceState.ERROR
            entry.sourceRevision = null
            pending.result.complete(LocalResourceResult.Unavailable(LocalResourceFailure.INVALID_REPLY))
            return
        }
        if (reply is LocalViewerReply.Ready) {
            entry.state = LocalResourceState.READY
            entry.sourceRevision = reply.sourceRevision
        }
        pending.result.complete(LocalResourceResult.Value(pending.operation, reply))
    }

    private fun validReply(entry: Entry, request: LocalResourceRequest, reply: LocalViewerReply): Boolean {
        if (reply.sourceRevision < 0) return false
        return when (request) {
            LocalResourceRequest.Ready -> reply is LocalViewerReply.Ready
            is LocalResourceRequest.Page -> reply is LocalViewerReply.Page && reply.index == request.index &&
                reply.pageCount in 1..MAX_PAGES && reply.index < reply.pageCount &&
                (entry.description.pageCount == null || entry.description.pageCount == reply.pageCount)
            is LocalResourceRequest.Seek -> reply is LocalViewerReply.Position && reply.requestedMillis == request.positionMillis &&
                reply.actualMillis >= 0 && (entry.description.durationMillis == null || reply.actualMillis <= entry.description.durationMillis)
            LocalResourceRequest.Frame -> reply is LocalViewerReply.Frame && reply.sourceRevision == entry.sourceRevision &&
                (if (entry.description.type == LocalResourceType.VIDEO) reply.actualMillis != null else reply.actualMillis == null) &&
                (reply.actualMillis == null || reply.actualMillis >= 0 &&
                    (entry.description.durationMillis == null || reply.actualMillis <= entry.description.durationMillis))
        }
    }

    private fun validRequest(entry: Entry, request: LocalResourceRequest): Boolean = when (request) {
        is LocalResourceRequest.Page -> request.index in 0 until MAX_PAGES &&
            (entry.description.pageCount == null || request.index < entry.description.pageCount)
        is LocalResourceRequest.Seek -> request.positionMillis >= 0 && request.positionMillis != Long.MAX_VALUE &&
            (entry.description.durationMillis == null || request.positionMillis <= entry.description.durationMillis)
        else -> true
    }

    private fun entry(handle: LocalResourceHandle): Entry? =
        entries[handle.tabRef]?.takeIf { handle.owner === owner && it.handle === handle }

    private fun available(): Boolean = !stopped && !changing && enabled() && capabilityAvailable()

    private fun pause(entry: Entry) {
        if (entry.state in terminal) return
        entry.state = LocalResourceState.PAUSED
        invalidate(entry, LocalResourceFailure.STALE_BINDING)
    }

    private fun invalidate(entry: Entry, reason: LocalResourceFailure) {
        entry.epoch = Math.addExact(entry.epoch, 1L)
        entry.sourceRevision = null
        val pending = entry.pending
        entry.pending = null
        if (pending != null) {
            val wasChanging = changing
            changing = true
            try {
                pending.result.complete(LocalResourceResult.Unavailable(reason))
                try { entry.viewer.cancel(pending.operation.id) } catch (_: RuntimeException) { /* Already fenced. */ }
            } finally { changing = wasChanging }
        }
    }

    private fun dispose(entry: Entry) {
        if (entry.disposed) return
        entry.disposed = true
        val wasChanging = changing
        changing = true
        try { entry.viewer.close() } catch (_: RuntimeException) { /* Identity is already revoked. */ }
        finally { changing = wasChanging }
    }

    private fun snapshot(entry: Entry) = LocalResourceSnapshot(
        entry.handle.tabRef, entry.handle.resourceId, entry.description.type, entry.epoch, entry.state,
        entry.description.operations, selected == entry.handle.tabRef, entry.sourceRevision,
    )

    private fun validate(declared: String, viewer: LocalResourceViewer): LocalViewerDescription? = try {
        val value = viewer.description
        val mime = declared.trim().lowercase(Locale.ROOT)
        val verified = value.verifiedMimeType.trim().lowercase(Locale.ROOT)
        if (mime != verified || verified !in value.type.mimeTypes || LocalOperation.READY !in value.operations ||
            LocalOperation.CLOSE !in value.operations || !value.type.operations.containsAll(value.operations) ||
            (value.pageCount != null && (value.type !in setOf(LocalResourceType.PDF, LocalResourceType.TEXT) || value.pageCount !in 1..MAX_PAGES)) ||
            (value.durationMillis != null && (value.type != LocalResourceType.VIDEO || value.durationMillis < 0 || value.durationMillis == Long.MAX_VALUE))) null
        else value.copy(verifiedMimeType = verified, operations = Collections.unmodifiableSet(value.operations.toSet()))
    } catch (_: RuntimeException) { null }

    private fun validationFailure(declared: String, viewer: LocalResourceViewer): LocalResourceFailure = try {
        if (declared.trim().lowercase(Locale.ROOT) != viewer.description.verifiedMimeType.trim().lowercase(Locale.ROOT))
            LocalResourceFailure.MIME_MISMATCH else LocalResourceFailure.UNSUPPORTED_TYPE
    } catch (_: RuntimeException) { LocalResourceFailure.UNSUPPORTED_TYPE }

    private fun kind(request: LocalResourceRequest): LocalOperation = when (request) {
        LocalResourceRequest.Ready -> LocalOperation.READY
        is LocalResourceRequest.Page -> LocalOperation.PAGE
        is LocalResourceRequest.Seek -> LocalOperation.SEEK
        LocalResourceRequest.Frame -> LocalOperation.FRAME
    }

    private fun refused(reason: LocalResourceFailure) =
        CompletableFuture.completedFuture<LocalResourceResult>(LocalResourceResult.Unavailable(reason))

    companion object {
        const val MAX_LOCAL_TABS = 24
        const val MAX_PAGES = 1_000_000
        private val terminal = setOf(LocalResourceState.ERROR, LocalResourceState.REVOKED, LocalResourceState.CLOSED)
    }
}
