// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.collect

import org.lemma.browser.agent.ElementRef
import java.math.BigDecimal
import java.net.URI
import java.time.LocalDate
import java.util.Collections
import java.util.concurrent.CompletionStage

/** Opaque native tab/document/navigation identity. It contains no page data for the app to publish. */
class CollectionPage internal constructor(private val identity: Any) {
    override fun equals(other: Any?): Boolean = other is CollectionPage && identity == other.identity
    override fun hashCode(): Int = identity.hashCode()
}

enum class ColumnType {
    TEXT, NUMBER, MONEY_INR, BOOLEAN, URL, DATE,
}

data class CollectionColumn(val name: String, val type: ColumnType, val optional: Boolean = false) {
    init { require(name.matches(Regex("[a-z][a-z0-9_]{0,63}"))) }
}

class CollectCommand(val name: String, columns: List<CollectionColumn>, items: List<ElementRef>) {
    val columns: List<CollectionColumn>
    val items: List<ElementRef>

    init {
        require(name.isNotBlank() && name.length <= 120 && name.none(Char::isISOControl))
        require(columns.size in 1..24 && columns.map(CollectionColumn::name).distinct().size == columns.size)
        require(items.size in 1..500 && items.distinct().size == items.size)
        require(items.all { it.snapshotId == items.first().snapshotId })
        this.columns = Collections.unmodifiableList(columns.toList())
        this.items = Collections.unmodifiableList(items.toList())
    }
}

sealed interface CollectionCell {
    data class Text(val value: String) : CollectionCell
    data class Number(val value: BigDecimal) : CollectionCell
    data class Flag(val value: Boolean) : CollectionCell
    data class Link(val value: URI) : CollectionCell
    data class Date(val value: LocalDate) : CollectionCell
}

class DraftCollection internal constructor(
    val name: String,
    val columns: List<CollectionColumn>,
    rows: List<List<CollectionCell?>>,
) {
    val rows: List<List<CollectionCell?>> = Collections.unmodifiableList(rows.map { Collections.unmodifiableList(it.toList()) })
    val status: String = "draft"
    val untrusted: Boolean = true
}

data class CollectionReceipt(val rowCount: Int)

fun interface CollectionDraftSink {
    /** The app's ResultSink accepts a complete draft. The browser kit owns no storage. */
    fun accept(draft: DraftCollection): CompletionStage<Unit>
}

fun interface CollectionAudit {
    fun record(rowCount: Int)
}
