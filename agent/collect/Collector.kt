// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.collect

import org.lemma.browser.agent.ElementRef
import java.net.URI
import java.time.LocalDate
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.atomic.AtomicBoolean

internal data class ItemElement(val ref: String, val role: String, val name: String, val href: String? = null) {
    companion object {
        /**
         * A result that answers a tap by itself is a `clickable` in the map, named by all its text. [container] still
         * says which kind of result it is, and [labelled] whether the name is a label of that result.
         */
        fun mapped(ref: String, role: String, name: String, href: String?, container: String, labelled: Boolean) =
            if (container.isEmpty()) ItemElement(ref, role, name, href)
            else ItemElement(ref, container, if (labelled) name else "", href)
    }
}

internal data class ItemSnapshot(
    val documentUrl: URI,
    val id: String,
    val element: String,
    val entries: List<ItemElement>,
)

/** Collects from redacted B12 item maps and hands the app one validated, untrusted draft. */
class Collector internal constructor(
    private val readItem: (ElementRef) -> CompletionStage<ItemSnapshot>,
    private val isAvailable: () -> Boolean,
    private val audit: CollectionAudit,
    private val sink: CollectionDraftSink,
    private val currentPage: (String?) -> CollectionPage?,
    private val verifySelection: (CollectionPage, List<ElementRef>) -> CompletionStage<Unit> = { _, _ ->
        CompletableFuture.completedFuture(Unit)
    },
) {
    private val busy = AtomicBoolean(false)

    fun collect(command: CollectCommand): CompletableFuture<CollectionReceipt> {
        val reply = PendingReceipt()
        if (!busy.compareAndSet(false, true)) {
            reply.completeExceptionally(IllegalStateException("Another collection is in progress"))
            return reply
        }

        val rows = ArrayList<List<CollectionCell?>>(command.items.size)
        val capturedItems = ArrayList<ItemSnapshot>(command.items.size)
        var document: URI? = null
        var source: CollectionPage? = null
        fun requireAvailable() = check(!reply.isCancelled && isAvailable() && source != null && currentPage(null) == source) {
            "The collection page or session changed"
        }

        var capture: CompletionStage<Unit> = CompletableFuture.completedFuture(Unit).thenCompose {
            source = currentPage(command.items.first().snapshotId)
            requireAvailable()
            verifySelection(checkNotNull(source), command.items)
        }
        for ((index, item) in command.items.withIndex()) {
            capture = capture.thenCompose {
                requireAvailable()
                readItem(item).thenApply { page ->
                    requireAvailable()
                    val captured = ElementRef(page.id, page.element)
                    check(captured.ref == item.ref && captured.snapshotId.substringBefore(':') == item.snapshotId.substringBefore(':')) {
                        "The collection item belongs to another document"
                    }
                    if (document == null) document = page.documentUrl
                    check(document == page.documentUrl) { "The collection page changed" }
                    val selection = source?.selection
                    check(selection?.matchesItem(page, command.columns) != false) { "The selected item changed" }
                    capturedItems.add(page.copy(entries = page.entries.toList()))
                    rows.add(extract(page, command.columns, index + 1, selection))
                    Unit
                }
            }
        }
        // Recycled DOM nodes can retain a B12 ref without retaining their content.
        // Revalidate the captured rows before publishing any part of the draft.
        for ((index, item) in command.items.withIndex()) {
            capture = capture.thenCompose {
                requireAvailable()
                readItem(item).thenApply { verified ->
                    requireAvailable()
                    val captured = capturedItems[index]
                    check(verified.documentUrl == captured.documentUrl && verified.element == captured.element &&
                        verified.id.substringBefore(':') == captured.id.substringBefore(':') && verified.entries == captured.entries
                    ) { "The collection results changed" }
                }
            }
        }
        capture = capture.thenCompose {
            requireAvailable()
            verifySelection(checkNotNull(source), command.items)
        }
        capture.thenCompose {
            requireAvailable()
            val draft = DraftCollection(command.name, command.columns, rows)
            audit.record(draft.rows.size)
            requireAvailable()
            check(reply.beginHandoff()) { "The collection was cancelled" }
            sink.accept(draft)
        }.whenComplete { _, error ->
            busy.set(false)
            if (error == null) reply.complete(CollectionReceipt(rows.size))
            else reply.completeExceptionally(error)
        }
        return reply
    }

    private class PendingReceipt : CompletableFuture<CollectionReceipt>() {
        private var handingOff = false

        @Synchronized
        fun beginHandoff(): Boolean {
            if (isDone) return false
            handingOff = true
            return true
        }

        @Synchronized
        override fun cancel(mayInterruptIfRunning: Boolean): Boolean {
            // The app may have accepted the draft while its acknowledgement is still pending.
            return !handingOff && super.cancel(mayInterruptIfRunning)
        }
    }

    private fun extract(
        page: ItemSnapshot, columns: List<CollectionColumn>, row: Int, selection: CollectionSelection?,
    ): List<CollectionCell?> {
        val root = page.entries.firstOrNull { it.ref == page.element }
        check(root?.role in itemRoles) { "Row $row requires a page-map item container" }
        val wanted = columns.mapTo(hashSetOf(), CollectionColumn::name)
        val fieldLabels = wanted + standardLabels
        val values = mutableMapOf<String, String>()
        val conflicts = mutableSetOf<String>()
        val labels = mutableSetOf<String>()
        val prices = mutableSetOf<String>()
        val nameCandidates = mutableMapOf<String, Boolean>()
        val selectedNameLabels = mutableSetOf<String>()
        var pendingLabel: Pair<String, ItemElement>? = null
        fun wasSelected(entry: ItemElement, continuation: ItemElement = entry): Boolean {
            val entries = selection?.entries ?: return true
            val index = entries.indexOf(entry)
            return index >= 0 && (entry == continuation || entries.getOrNull(index + 1) == continuation)
        }
        fun record(key: String, value: String, label: ItemElement, valueEntry: ItemElement = label) {
            if (key !in wanted) return
            val old = values.put(key, value)
            if (old != null && old != value) conflicts.add(key)
            if (key in nameColumns && wasSelected(label, valueEntry)) selectedNameLabels.add(key)
        }
        var title: String? = null
        var link: String? = null
        var maskedName = false
        for (entry in page.entries) {
            val previousLabel = pendingLabel
            pendingLabel = null
            val text = entry.name.trim()
            if (entry.role !in readableRoles || text.isEmpty()) continue
            val separator = text.indexOf(':')
            val key = if (separator in 1..64 && !text.startsWith("http://", true) && !text.startsWith("https://", true)) {
                text.substring(0, separator).trim().lowercase(Locale.ROOT).replace(labelSeparator, "_")
            } else null
            if (redacted(text)) {
                if (key != null && key in fieldLabels) {
                    labels.add(key)
                    if (key in nameColumns) maskedName = true
                } else if (entry.role == "text" && previousLabel?.first in nameColumns) {
                    maskedName = true
                }
                continue
            }
            if (title == null && entry.role == "heading") title = text
            if (link == null && entry.role == "link") link = entry.href
            val canSupplyName = when {
                key != null -> {
                    val value = text.substring(separator + 1).trim()
                    // Known fields start their own values. Other colon prefixes can belong to a caption.
                    val isCaption = key !in fieldLabels && value.isNotEmpty() && !value.startsWith('₹')
                    if (isCaption && entry.role == "text" && previousLabel != null && previousLabel.first in nameColumns) {
                        record(previousLabel.first, text, previousLabel.second, entry)
                        continue
                    }
                    labels.add(key)
                    if (value.isEmpty()) pendingLabel = key to entry else record(key, value, entry)
                    previousLabel == null && isCaption
                }
                previousLabel != null -> {
                    // A split label owns only its immediate readable value, never another
                    // label or content beyond a blank, redacted or unreadable entry.
                    val (key, label) = previousLabel
                    if (entry.role == "text") record(key, text, label, entry)
                    false
                }
                text.startsWith('₹') && convert(text, ColumnType.MONEY_INR) != null -> {
                    if (entry.role == "text") prices.add(text)
                    false
                }
                else -> true
            }
            if (canSupplyName && entry.role in captionRoles) {
                // A later element read can expose extra text or links outside the original selection.
                nameCandidates[text] = nameCandidates[text] == true || wasSelected(entry)
            }
        }
        val plainName = nameCandidates.entries.singleOrNull()?.takeIf { it.value }?.key
            ?.takeIf { root?.name.isNullOrBlank() && labels.none(nameColumns::contains) }
        return columns.map { column ->
            check(column.name !in conflicts) { "Row $row has an ambiguous value for ${column.name}" }
            val labelled = values[column.name]
            if (labelled != null && column.name in nameColumns) {
                check(column.name in selectedNameLabels) { "The selected item changed" }
            }
            val priceFallback = column.name !in labels && column.name in priceColumns && column.type == ColumnType.MONEY_INR
            check(!priceFallback || prices.size <= 1) { "Row $row has an ambiguous value for ${column.name}" }
            val text = labelled ?: when (column.name) {
                "name", "title" -> if (maskedName) null
                    else title ?: root?.name?.trim()?.takeIf { it.isNotEmpty() && !redacted(it) } ?: plainName
                "link", "url" -> link
                else -> if (priceFallback) prices.singleOrNull() else null
            }
            val value = if (text == null && column.optional) null else text?.let { convert(it, column.type) }
            check(value != null || column.optional && text == null) { "Row $row has an invalid ${column.name} value" }
            value
        }
    }

    private fun convert(value: String, type: ColumnType): CollectionCell? {
        if (value.length !in 1..512 || value.any(Char::isISOControl)) return null
        return when (type) {
            ColumnType.TEXT -> CollectionCell.Text(value)
            ColumnType.NUMBER -> decimal(value)
            ColumnType.MONEY_INR -> {
                val amount = value.removePrefix("₹").trim()
                val normalized = if (amount.matches(westernGroups) || amount.matches(indianGroups)) amount.replace(",", "") else amount
                decimal(normalized)?.takeIf { it.value.scale() <= 2 }
            }
            ColumnType.BOOLEAN -> when (value.lowercase(Locale.ROOT)) {
                "true", "yes" -> CollectionCell.Flag(true)
                "false", "no" -> CollectionCell.Flag(false)
                else -> null
            }
            ColumnType.URL -> runCatching { URI(value) }.getOrNull()
                ?.takeIf { it.scheme in webSchemes && it.host != null && it.rawUserInfo == null && it.port in -1..65535 }
                ?.let { CollectionCell.Link(it) }
            ColumnType.DATE -> if (value.matches(isoDate)) runCatching { LocalDate.parse(value) }.getOrNull()
                ?.let { CollectionCell.Date(it) } else null
        }
    }

    private fun decimal(text: String): CollectionCell.Number? =
        if (text.length <= 64 && text.matches(decimalNumber)) text.toBigDecimalOrNull()?.let { CollectionCell.Number(it) } else null

    private fun redacted(name: String): Boolean = name == "Sensitive field" || "\u2022\u2022\u2022\u2022" in name

    private companion object {
        val itemRoles = setOf("article", "listitem", "region")
        val captionRoles = setOf("text", "link")
        val readableRoles = itemRoles + captionRoles + "heading"
        val webSchemes = setOf("http", "https")
        val nameColumns = setOf("name", "title")
        val priceColumns = setOf("price", "price_inr")
        val standardLabels = nameColumns + priceColumns + setOf("link", "url", "summary")
        val labelSeparator = Regex("[\\s-]+")
        val decimalNumber = Regex("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?")
        val westernGroups = Regex("[1-9][0-9]{0,2}(?:,[0-9]{3})+(?:\\.[0-9]{1,2})?")
        val indianGroups = Regex("[1-9][0-9]?(?:,[0-9]{2})+,[0-9]{3}(?:\\.[0-9]{1,2})?")
        val isoDate = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
    }
}
