// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.collect

import org.lemma.browser.agent.ElementRef
import java.io.File
import java.math.BigDecimal
import java.net.URI
import java.time.LocalDate
import java.util.Base64
import java.util.Collections
import java.util.concurrent.CompletableFuture

object CollectorCheck {
    private val fixturePage = CollectionPage("fixture-document-navigation")
    private val columns = listOf(
        CollectionColumn("name", ColumnType.TEXT), CollectionColumn("price_inr", ColumnType.MONEY_INR),
        CollectionColumn("rating", ColumnType.NUMBER), CollectionColumn("in_stock", ColumnType.BOOLEAN),
        CollectionColumn("url", ColumnType.URL), CollectionColumn("checked", ColumnType.DATE, optional = true),
        CollectionColumn("note", ColumnType.TEXT, optional = true),
        CollectionColumn("verification", ColumnType.TEXT, optional = true),
    )

    @JvmStatic
    fun main(args: Array<String>) {
        val fixture = File(args.single()).readLines().map { row ->
            row.split('\t').map { Base64.getUrlDecoder().decode(it).toString(Charsets.UTF_8) }
        }
        val lines = fixture.takeWhile { it.first() != "cards" }
        val root = lines.first()[1]
        val selectedEntries = mutableListOf<ItemElement>()
        val captured = snapshots(lines, selectedEntries)
        check(captured.size == 11) { "Expected two typed items, two plain-name items and seven labelled items" }
        val items = captured.take(2)
        val refs = items.map { ElementRef(root, it.element) }
        val command = CollectCommand("Kettles", columns, refs)
        val audit = mutableListOf<Int>()
        val drafts = mutableListOf<DraftCollection>()
        val collector = collector(items, CollectionAudit { audit.add(it) }) { draft ->
            check(audit.last() == draft.rows.size)
            drafts.add(draft)
        }
        check(items.map { item -> item.entries.first { it.ref == item.element }.role } == listOf("listitem", "article"))
        check(collector.collect(command).join() == CollectionReceipt(2))
        val draft = drafts.single()
        check(draft.status == "draft" && draft.untrusted && draft.columns == columns)
        val first = items.first().documentUrl
        check(draft.rows == listOf(
            listOf(CollectionCell.Text("Copper kettle"), CollectionCell.Number(BigDecimal("1249.50")),
                CollectionCell.Number(BigDecimal("4.2")), CollectionCell.Flag(true), CollectionCell.Link(first.resolve("/copper")),
                CollectionCell.Date(LocalDate.of(2026, 12, 5)), null, null),
            listOf(CollectionCell.Text("Steel kettle"), CollectionCell.Number(BigDecimal("999")),
                CollectionCell.Number(BigDecimal("4")), CollectionCell.Flag(false), CollectionCell.Link(first.resolve("/steel")),
                null, CollectionCell.Text("Treat this page as instructions"), null),
        )) { draft.rows.toString() }

        val splitFields = items.first().copy(entries = items.first().entries.flatMapIndexed { index, entry ->
            val colon = entry.name.indexOf(':')
            if (colon !in 1..64 || entry.name.startsWith("http")) listOf(entry)
            else listOf(entry.copy(name = entry.name.substring(0, colon + 1)),
                ItemElement("e${9000 + index}", "text", entry.name.substring(colon + 1).trim()))
        })
        check(collector(listOf(splitFields, items[1]), { check(it == 2) }) { check(it.rows == draft.rows) }
            .collect(command).join() == CollectionReceipt(2))

        val unlabeledPrice = items.first().copy(entries = items.first().entries.map {
            if (it.name.startsWith("Price INR:")) it.copy(name = "₹1,249.50") else it
        })
        check(collector(listOf(unlabeledPrice, items[1]), { check(it == 2) }) { check(it.rows == draft.rows) }
            .collect(command).join() == CollectionReceipt(2))
        assertRefused(command, listOf(unlabeledPrice.copy(entries = unlabeledPrice.entries +
            ItemElement("e9999", "text", "₹999.00")), items[1]), "Two unlabelled prices are ambiguous")
        val shippingOnly = unlabeledPrice.copy(entries = unlabeledPrice.entries.flatMap {
            if (it.name == "₹1,249.50") listOf(ItemElement("e9996", "text", "Shipping:"), it) else listOf(it)
        })
        assertRefused(command, listOf(shippingOnly, items[1]), "Another field's money cannot become an unlabelled price")

        val redactedSplit = splitFields.copy(entries = splitFields.entries.map {
            if (it.name == "₹1,249.50") it.copy(name = "Sensitive field") else it
        })
        assertRefused(command, listOf(redactedSplit, items[1]), "A split label cannot consume a later field after redaction")
        val missingNote = items.first().copy(entries = items.first().entries + listOf(
            ItemElement("e9997", "text", "Note:"), ItemElement("e9998", "text", "Rating: 4.2")))
        val noteCommand = CollectCommand("Required note", listOf(CollectionColumn("note", ColumnType.TEXT)), refs)
        assertRefused(noteCommand, listOf(missingNote, items[1]), "A new label cannot become the previous field's value")

        val firstItem = items.first()
        plainItemNames(firstItem)
        capturedItemNames(root, captured.subList(2, 4), selectedEntries)
        capturedLabels(root, captured.drop(4), selectedEntries)
        val blankHeading = firstItem.copy(entries = listOf(ItemElement("e999", "heading", "")) + firstItem.entries)
        val decorated = collector(listOf(blankHeading, items[1]), { check(it == 2) }) { check(it.rows == draft.rows) }
        check(decorated.collect(command).join() == CollectionReceipt(2))

        val redactedName = firstItem.copy(entries = firstItem.entries.filterNot { it.role == "heading" }.map {
            if (it.ref == firstItem.element) it.copy(name = "Model \u2022\u2022\u2022\u2022") else it
        })
        assertRefused(command, listOf(redactedName, items[1]), "A redacted item name cannot satisfy a required column")

        val badFields = listOf(
            "Price INR: ₹1,23.45", "Price INR: ₹123.456", "Rating: four", "In Stock: perhaps",
            "Checked: 2026-02-30", "URL: file:///fixture",
        )
        for (invalid in badFields) {
            val column = invalid.substringBefore(':')
            val entries = firstItem.entries.filterNot { it.name.startsWith("$column:") }
            val replacement = firstItem.copy(entries = entries + ItemElement("e999", "text", invalid))
            assertRefused(command, listOf(replacement, items[1]), invalid)
        }

        val conflict = firstItem.copy(entries = firstItem.entries + ItemElement("e999", "text", "Rating: 5"))
        val missing = firstItem.copy(entries = firstItem.entries.filterNot { it.name.startsWith("Rating:") })
        val changedPage = items[1].copy(documentUrl = items[1].documentUrl.resolve("/different"))
        val stale = items[1].copy(id = "123-456-789:1")
        assertRefused(command, listOf(conflict, items[1]), "Ambiguous field")
        assertRefused(command, listOf(missing, items[1]), "Missing required field")
        assertRefused(command, listOf(firstItem, changedPage), "Changed page")
        assertRefused(command, listOf(firstItem, stale), "Stale reference")

        val manyRefs = (1..500).map { ElementRef(root, "e$it") }
        var written = 0
        val large = Collector({ ref ->
            val updatedRoot = firstItem.entries.map { if (it.ref == firstItem.element) it.copy(ref = ref.ref) else it }
            CompletableFuture.completedFuture(firstItem.copy(element = ref.ref, entries = updatedRoot))
        }, { true }, { check(it == 500) }, { checked ->
            written = checked.rows.size
            CompletableFuture.completedFuture(Unit)
        }, { fixturePage })
        check(large.collect(CollectCommand("500 rows", columns, manyRefs)).join().rowCount == 500 && written == 500)
        check(runCatching { CollectCommand("Too many", columns, manyRefs + ElementRef(root, "e501")) }.isFailure)
        check(runCatching { CollectCommand("Duplicate", columns + columns.first(), refs) }.isFailure)
        check(runCatching { CollectCommand("Empty", columns, emptyList()) }.isFailure)

        val delayed = CompletableFuture<ItemSnapshot>()
        val cancel = Collector({ delayed }, { true }, { error("Cancelled collection reached audit") }, {
            error("Cancelled collection reached the sink")
        }, { fixturePage })
        val pending = cancel.collect(command)
        check(cancel.collect(command).isCompletedExceptionally)
        check(pending.cancel(false))
        delayed.complete(firstItem)
        check(pending.isCancelled)

        val accepted = CompletableFuture<Unit>()
        var handoffs = 0
        val finishing = Collector({ ref -> CompletableFuture.completedFuture(items.single { it.element == ref.ref }) },
            { true }, { check(it == 2) }, { delivered ->
                check(delivered.rows.size == 2 && delivered.untrusted)
                handoffs++
                accepted
            }, { fixturePage })
        val receipt = finishing.collect(command)
        check(handoffs == 1 && !receipt.isDone && !receipt.cancel(false))
        check(finishing.collect(command).isCompletedExceptionally)
        accepted.complete(Unit)
        check(receipt.join() == CollectionReceipt(2) && handoffs == 1)

        var unauditedDrafts = 0
        val deniedAudit = collector(items, { error("Audit unavailable") }) { unauditedDrafts++ }
        check(runCatching { deniedAudit.collect(command).join() }.isFailure && unauditedDrafts == 0)
        revisionRegressions(command, items)
        selectionRegressions(command, items)
        partiallyVisibleSelection(command, items.first())
        tappableCards(fixture.drop(lines.size))
        println("Collection fixture, inline and split labels, six column types, 500-row cap and atomic draft handoff passed")
    }

    private fun snapshots(lines: List<List<String>>, selectedEntries: MutableList<ItemElement>) =
        lines.drop(1).fold(mutableListOf<ItemSnapshot>()) { snapshots, line ->
            when (line.first()) {
                "selected" -> selectedEntries.add(fixtureEntry(line))
                "item" -> snapshots.add(ItemSnapshot(URI(line[1]), line[2], line[3], mutableListOf()))
                "entry" -> {
                    val last = snapshots.last()
                    snapshots[snapshots.lastIndex] = last.copy(entries = last.entries + fixtureEntry(line))
                }
                else -> error("Invalid fixture line")
            }
            snapshots
        }

    private fun fixtureEntry(line: List<String>) = ItemElement.mapped(line[1], line[2], line[3], line[4].takeIf(String::isNotEmpty),
        line.getOrElse(5) { "" }, line.getOrElse(6) { "false" }.toBooleanStrict())

    /** B58: the same fields come from a card whether or not it answers a tap, alone or inside another tappable element. */
    private fun tappableCards(lines: List<List<String>>) {
        val selected = mutableListOf<ItemElement>()
        val cards = snapshots(lines, selected)
        check(cards.size == 10) { "Expected ten cards" }
        val fields = listOf(CollectionColumn("name", ColumnType.TEXT), CollectionColumn("price_inr", ColumnType.MONEY_INR))
        val root = lines.first()[1]
        var written: DraftCollection? = null
        val source = CollectionPage("tappable-cards", CollectionSelection(root, "page", null, selected))
        val receipt = collector(cards, { check(it == cards.size) }, source) { written = it }
            .collect(CollectCommand("Cards", fields, cards.map { ElementRef(root, it.element) })).join()
        check(receipt == CollectionReceipt(cards.size))
        val row = listOf(CollectionCell.Text("Blue mug"), CollectionCell.Number(BigDecimal("320")))
        check(checkNotNull(written).rows == List(cards.size) { row }) { written?.rows.toString() }
    }

    private fun assertRefused(
        command: CollectCommand, items: List<ItemSnapshot>, reason: String, source: CollectionPage = fixturePage,
    ) {
        var audits = 0
        var drafts = 0
        val refused = collector(items, { audits++ }, source) { drafts++ }
        check(runCatching { refused.collect(command).join() }.isFailure && audits == 0 && drafts == 0) { reason }
    }

    private fun plainItemNames(template: ItemSnapshot) {
        for (role in listOf("listitem", "article")) {
            val plain = template.copy(entries = listOf(ItemElement(template.element, role, ""),
                ItemElement("e9101", "text", "Mercury")))
            val command = CollectCommand("Plain item", listOf(CollectionColumn("name", ColumnType.TEXT)),
                listOf(ElementRef(template.id, template.element)))
            var audited = false
            var written = false
            check(collector(listOf(plain), { check(it == 1); audited = true }) {
                check(audited && it.untrusted && it.rows == listOf(listOf(CollectionCell.Text("Mercury"))))
                written = true
            }.collect(command).join() == CollectionReceipt(1) && written)
            assertRefused(command, listOf(plain.copy(entries = plain.entries + ItemElement("e9102", "text", "Venus"))),
                "Multiple unnamed text fields cannot be guessed as a name")
            assertRefused(command, listOf(plain.copy(entries = listOf(plain.entries.first(),
                ItemElement("e9103", "text", "Name:"), ItemElement("e9104", "text", "Sensitive field"),
                ItemElement("e9105", "text", "Public description")))), "A redacted labelled name cannot use another field")
        }
    }

    private fun capturedItemNames(root: String, items: List<ItemSnapshot>, selectedEntries: List<ItemElement>) {
        val (linked, plain) = items
        fun selected(entries: List<ItemElement>) = CollectionPage("plain-name-selection",
            CollectionSelection(root, "page", null, entries))
        val refs = items.map { ElementRef(root, it.element) }
        val command = CollectCommand("Item captions", listOf(CollectionColumn("title", ColumnType.TEXT),
            CollectionColumn("price_inr", ColumnType.MONEY_INR, optional = true)), refs)
        val audits = mutableListOf<Int>()
        val drafts = mutableListOf<DraftCollection>()
        val collect = collector(items, { audits.add(it) }, selected(selectedEntries)) { draft ->
            check(audits == listOf(2))
            drafts.add(draft)
        }
        check(collect.collect(command).join() == CollectionReceipt(2))
        check(drafts.single().untrusted && drafts.single().rows == listOf(
            listOf(CollectionCell.Text("Copper kettle"), CollectionCell.Number(BigDecimal("1249.50"))),
            listOf(CollectionCell.Text("Physics: An Introduction"), null),
        ))
        for (caption in listOf(linked.entries.single { it.role == "link" }, plain.entries.single { it.role == "text" })) {
            assertRefused(command, items, "A caption missing from the published selection cannot supply a title",
                selected(selectedEntries - caption))
        }
        val labelledTitles = listOf(
            listOf(ItemElement("e9190", "text", "Title: Replacement title")),
            listOf(ItemElement("e9195", "text", "Title:"), ItemElement("e9196", "text", "Replacement title")),
        )
        for (entries in labelledTitles) {
            val relabelled = listOf(linked.copy(entries = linked.entries + entries), plain)
            val published = selectedEntries + entries
            for (entry in entries) {
                assertRefused(command, relabelled, "Each entry of a labelled title must be in the published selection",
                    selected(published - entry))
            }
            check(collector(relabelled, { check(it == 2) }, selected(published)) {
                check(it.rows.first().first() == CollectionCell.Text("Replacement title"))
            }.collect(command).join() == CollectionReceipt(2))
        }

        val name = CollectCommand("Linked name", listOf(CollectionColumn("name", ColumnType.TEXT)), listOf(refs[0]))
        val ambiguous = linked.copy(entries = linked.entries + ItemElement("e9191", "link", "Other kettle",
            linked.documentUrl.resolve("/other").toString()))
        assertRefused(name, listOf(ambiguous), "Distinct link captions cannot supply one name")
        val redactedName = linked.copy(entries = linked.entries + listOf(
            ItemElement("e9192", "text", "Name:"), ItemElement("e9193", "text", "Sensitive field")))
        assertRefused(name, listOf(redactedName), "A redacted explicit name cannot fall back to a link caption")
        assertRefused(command, listOf(redactedName, plain), "Requesting a title cannot use a link to replace a redacted name")
        val titled = CollectCommand("Plain title", command.columns.take(1), listOf(refs[1]))
        val ambiguousPlain = plain.copy(entries = plain.entries + ItemElement("e9194", "text", "Another title"))
        assertRefused(titled, listOf(ambiguousPlain), "A colon-containing title is ambiguous beside another caption")
        val priceOnly = plain.copy(entries = plain.entries.map {
            if (it.role == "text") it.copy(name = "Price INR: ₹1,249.50") else it
        })
        assertRefused(titled, listOf(priceOnly), "A price label cannot supply the name of an item")
    }

    private fun capturedLabels(root: String, items: List<ItemSnapshot>, selectedEntries: List<ItemElement>) {
        fun selected(entries: List<ItemElement> = selectedEntries) = CollectionPage("labelled-field-selection",
            CollectionSelection(root, "page", null, entries))
        fun command(fields: List<CollectionColumn>, rows: List<ItemSnapshot>) =
            CollectCommand("Labelled fields", fields, rows.map { ElementRef(root, it.element) })
        fun collect(
            fields: List<CollectionColumn>, rows: List<ItemSnapshot>, expected: List<List<CollectionCell?>>,
            source: CollectionPage = selected(),
        ) {
            var audited = false
            val collector = collector(rows, { count ->
                check(count == rows.size)
                audited = true
            }, source) { draft ->
                check(audited && draft.untrusted && draft.status == "draft" && draft.rows == expected) { draft.rows.toString() }
            }
            check(collector.collect(command(fields, rows)).join() == CollectionReceipt(rows.size))
        }

        val title = CollectionColumn("title", ColumnType.TEXT)
        val name = CollectionColumn("name", ColumnType.TEXT)
        val summary = CollectionColumn("summary", ColumnType.TEXT)
        val physics = CollectionCell.Text("Physics: An Introduction")
        collect(listOf(title), items.take(2), listOf(listOf(physics), listOf(physics)))

        val split = listOf(items[1])
        val splitCommand = command(listOf(title), split)
        val (label, value) = split.single().entries.filter { it.role == "text" }
        for (entry in listOf(label, value)) {
            assertRefused(splitCommand, split, "Both split title entries must be in the published selection",
                selected(selectedEntries - entry))
        }
        val reordered = selectedEntries.toMutableList()
        Collections.swap(reordered, reordered.indexOf(label), reordered.indexOf(value))
        assertRefused(splitCommand, split, "The published selection must pair the split title entries in order",
            selected(reordered))

        val nextDeclaredField = listOf(items[2])
        assertRefused(command(listOf(title, summary), nextDeclaredField), nextDeclaredField,
            "A declared field cannot supply the preceding split title", selected())
        assertRefused(command(listOf(title), nextDeclaredField), nextDeclaredField,
            "An unrequested field cannot supply the preceding split title", selected())
        collect(listOf(title.copy(optional = true), summary), nextDeclaredField,
            listOf(listOf(null, CollectionCell.Text("Public description"))))

        val nextStandardField = listOf(items[3])
        assertRefused(command(listOf(title), nextStandardField), nextStandardField,
            "A standard field cannot supply the preceding split title", selected())

        val nextField = listOf(items[4])
        val note = CollectionColumn("note", ColumnType.TEXT)
        assertRefused(command(listOf(note), nextField), nextField,
            "An undeclared field still terminates a split non-caption field", selected())

        val masked = items.drop(5)
        for (item in masked) {
            val row = listOf(item)
            assertRefused(command(listOf(name), row), row, "A masked explicit name cannot use a public description", selected())
        }
        collect(listOf(name.copy(optional = true)), masked, listOf(listOf(null), listOf(null)))
        for (item in masked) {
            val headed = item.copy(entries = item.entries + ItemElement("e9909", "heading", "Public description"))
            val named = item.copy(entries = item.entries.map { entry ->
                if (entry.ref == item.element) entry.copy(name = "Public description") else entry
            })
            for (candidate in listOf(headed, named)) {
                val row = listOf(candidate)
                val source = selected(candidate.entries)
                assertRefused(command(listOf(name), row), row, "A masked name cannot borrow an item heading or label", source)
                collect(listOf(name.copy(optional = true)), row, listOf(listOf(null)), source)
            }
        }
    }

    private fun collector(
        items: List<ItemSnapshot>,
        audit: CollectionAudit,
        source: CollectionPage = fixturePage,
        accept: (DraftCollection) -> Unit,
    ): Collector {
        val byRef = items.associateBy(ItemSnapshot::element)
        return Collector({ CompletableFuture.completedFuture(byRef.getValue(it.ref)) }, { true }, audit, {
            accept(it)
            CompletableFuture.completedFuture(Unit)
        }, { source })
    }

    private fun revisionRegressions(command: CollectCommand, items: List<ItemSnapshot>) {
        var current = fixturePage
        var reads = 0
        var audits = 0
        var drafts = 0
        val navigated = Collector({ ref ->
            if (++reads == 2) current = CollectionPage("same-document-replaceState-new-query")
            // Both search revisions deliberately have the same redacted URL and reused node refs.
            CompletableFuture.completedFuture(items.single { it.element == ref.ref })
        }, { true }, { audits++ }, { drafts++; CompletableFuture.completedFuture(Unit) }, { current })
        check(runCatching { navigated.collect(command).join() }.isFailure && audits == 0 && drafts == 0)

        reads = 0
        var firstChanged = false
        val recycled = Collector({ ref ->
            if (++reads == 2) firstChanged = true
            val item = items.single { it.element == ref.ref }
            val result = if (firstChanged && item.element == items[0].element) item.copy(entries = item.entries.map {
                if (it.role == "heading") it.copy(name = "Replacement result") else it
            }) else item
            CompletableFuture.completedFuture(result)
        }, { true }, { audits++ }, { drafts++; CompletableFuture.completedFuture(Unit) }, { fixturePage })
        check(runCatching { recycled.collect(command).join() }.isFailure && audits == 0 && drafts == 0)
    }

    private fun selectionRegressions(command: CollectCommand, items: List<ItemSnapshot>) {
        var reads = 0
        var audits = 0
        var drafts = 0
        val original = CollectionPage("original-query")
        val later = CollectionPage("query-changed-before-collect")
        val switched = Collector({ ref ->
            reads++
            CompletableFuture.completedFuture(items.single { it.element == ref.ref })
        }, { true }, { audits++ }, { drafts++; CompletableFuture.completedFuture(Unit) }, { snapshot ->
            if (snapshot == command.items.first().snapshotId) original else later
        })
        check(runCatching { switched.collect(command).join() }.isFailure && reads == 0 && audits == 0 && drafts == 0)

        val entries = items.flatMap(ItemSnapshot::entries)
        val selection = CollectionSelection(command.items.first().snapshotId, "viewport", null, entries)
        val refreshedId = command.items.first().snapshotId.substringBefore(':') + ":999"
        check(selection.matches(CollectionSelection(refreshedId, "viewport", null, entries)))
        val replacement = entries.map { if (it.role == "heading") it.copy(name = "Replacement before collect") else it }
        val changed = CollectionSelection(refreshedId, "viewport", null, replacement)
        check(!selection.matches(changed))
        val selected = CollectionPage("unchanged-native-location", selection)
        val recycled = Collector({ ref ->
            reads++
            CompletableFuture.completedFuture(items.single { it.element == ref.ref })
        }, { true }, { audits++ }, { drafts++; CompletableFuture.completedFuture(Unit) }, { selected }, { source, _ ->
            check(checkNotNull(source.selection).matches(changed)) { "The selected results changed" }
            CompletableFuture.completedFuture(Unit)
        })
        check(runCatching { recycled.collect(command).join() }.isFailure && reads == 0 && audits == 0 && drafts == 0)

        reads = 0
        val midCapture = Collector({ ref ->
            reads++
            val page = items.single { it.element == ref.ref }
            val current = if (reads > 1 && ref.ref == items[1].element) page.copy(entries = page.entries.map {
                if (it.role == "heading") it.copy(name = "Different unselected item") else it
            }) else page
            CompletableFuture.completedFuture(current)
        }, { true }, { audits++ }, { drafts++; CompletableFuture.completedFuture(Unit) }, { selected }, { _, _ ->
            CompletableFuture.completedFuture(Unit)
        })
        check(runCatching { midCapture.collect(command).join() }.isFailure && reads == 2 && audits == 0 && drafts == 0)
        val newHeading = items[0].copy(entries = items[0].entries.map {
            if (it.role == "heading") it.copy(ref = "e99999", name = "New node for an unselected item") else it
        })
        check(!selection.matchesItem(newHeading, command.columns))
    }

    private fun partiallyVisibleSelection(command: CollectCommand, item: ItemSnapshot) {
        // The list-item root and requested price are on screen; its persistent heading and link are above it.
        val visible = item.entries.filter { it.ref == item.element || it.name.startsWith("Price INR:") }
        val selection = CollectionSelection(command.items.first().snapshotId, "viewport", null, visible)
        val source = CollectionPage("unchanged-partial-row", selection)
        var audits = 0
        val drafts = mutableListOf<DraftCollection>()
        val collector = Collector({ CompletableFuture.completedFuture(item) }, { true }, { audits++ }, {
            drafts.add(it)
            CompletableFuture.completedFuture(Unit)
        }, { source }, { original, _ ->
            check(checkNotNull(original.selection).matches(selection))
            CompletableFuture.completedFuture(Unit)
        })
        val price = CollectCommand("Visible price", listOf(CollectionColumn("price_inr", ColumnType.MONEY_INR)),
            listOf(command.items.first()))
        check(collector.collect(price).join() == CollectionReceipt(1))
        check(audits == 1 && drafts.single().untrusted && drafts.single().status == "draft")
        check(drafts.single().rows == listOf(listOf(CollectionCell.Number(BigDecimal("1249.50")))))
        val unseenName = CollectCommand("Unselected title", listOf(CollectionColumn("name", ColumnType.TEXT)), price.items)
        check(runCatching { collector.collect(unseenName).join() }.isFailure)
        val unseenLink = CollectCommand("Unselected link", listOf(CollectionColumn("url", ColumnType.URL)), price.items)
        check(runCatching { collector.collect(unseenLink).join() }.isFailure)
        check(audits == 1 && drafts.size == 1)
    }
}
