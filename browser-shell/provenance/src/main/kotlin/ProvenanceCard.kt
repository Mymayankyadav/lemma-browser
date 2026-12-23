// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.provenance

import android.app.Activity
import org.lemma.browser.approvals.look.*
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Typeface
import android.text.BidiFormatter
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.net.URI
import org.lemma.browser.lookups.ImageSearchEngine
import org.lemma.browser.lookups.ProvenanceAppearance
import org.lemma.browser.lookups.ProvenanceConfidence
import org.lemma.browser.lookups.ProvenanceQuote
import org.lemma.browser.lookups.ProvenanceResult
import org.lemma.browser.shell.R

data class ProvenanceNote(val title: String, val body: String)

class ProvenanceActions(
    val openSource: (URI) -> Unit,
    val saveToNotes: (ProvenanceNote) -> Boolean,
)

internal class ProvenanceCard(
    private val activity: Activity,
    private val result: ProvenanceResult,
    private val actions: ProvenanceActions,
) {
    private val content = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        val pad = dp(20)
        setPadding(pad, dp(8), pad, pad)
    }
    private val noteLines = mutableListOf<String>()

    private var modern = false

    fun view(): View = view(false, null, null)

    fun view(lineStyle: Boolean, showOther: (() -> Unit)?, draft: (() -> Unit)?): View {
        modern = lineStyle
        section(R.string.provenance_where)
        val original = result.original
        if (original == null) line(activity.getString(R.string.provenance_unconfirmed))
        else appearance(original)
        result.firstSeen?.let { line(activity.getString(R.string.provenance_first_seen, it)) }
        credit(R.string.provenance_creator, result.creatorCredit)
        credit(R.string.provenance_licence, result.licenceCredit)
        line(activity.getString(when (result.confidence) {
            ProvenanceConfidence.HIGH -> R.string.provenance_confidence_high
            ProvenanceConfidence.MODERATE -> R.string.provenance_confidence_moderate
            ProvenanceConfidence.LOW -> R.string.provenance_confidence_low
        }))

        section(R.string.provenance_what)
        result.attribution?.let { attribution ->
            line(activity.resources.getQuantityString(R.plurals.provenance_named, attribution.captions.size,
                attribution.captions.size, attribution.name))
        }
        if (result.quotes.isEmpty()) line(activity.getString(R.string.provenance_no_quotes))
        result.quotes.forEach(::quote)

        section(R.string.provenance_elsewhere)
        if (result.elsewhere.isEmpty()) line(activity.getString(R.string.provenance_no_appearances))
        if (showOther != null && result.elsewhere.isNotEmpty()) {
            result.elsewhere.forEach { noteLines += "${sourceName(it)} · ${it.source}" }
            button(R.string.line_picture_places, showOther)
        } else result.elsewhere.forEach(::appearance)
        if (result.related.isNotEmpty()) {
            section(R.string.provenance_related)
            result.related.forEach(::appearance)
        }

        section(R.string.provenance_editing)
        result.reuse.forEach(::quote)
        line(activity.getString(R.string.provenance_ai))
        if (draft != null) button(R.string.line_picture_ask, draft)
        result.exif?.let { exif ->
            section(R.string.provenance_exif)
            exif.date?.let { line(activity.getString(R.string.provenance_exif_date, it)) }
            exif.camera?.let { line(activity.getString(R.string.provenance_exif_camera, it)) }
            exif.software?.let { line(activity.getString(R.string.provenance_exif_software, it)) }
        }

        section(if (modern) R.string.line_picture_boundary else R.string.provenance_boundary_heading)
        line(activity.getString(if (result.attribution == null) R.string.provenance_boundary_unknown else
            R.string.provenance_boundary))
        if (result.unavailable.isNotEmpty()) {
            line(activity.getString(R.string.provenance_engine_unavailable, result.unavailable.joinToString { engine ->
                when (engine) {
                    ImageSearchEngine.GOOGLE_LENS -> "Google Lens"
                    ImageSearchEngine.BING -> "Bing"
                    ImageSearchEngine.TINEYE -> "TinEye"
                    ImageSearchEngine.YANDEX -> "Yandex"
                }
            }))
        }
        val title = result.original?.title ?: activity.getString(R.string.provenance_title)
        val citation = listOfNotNull(result.creator, result.original?.title, result.original?.date?.toString(),
            result.source?.toASCIIString()).joinToString(" · ")
        result.source?.let { source -> button(R.string.provenance_open_source) { actions.openSource(source) } }
        button(R.string.provenance_save_notes) {
            val saved = actions.saveToNotes(ProvenanceNote(title, noteLines.joinToString("\n")))
            Toast.makeText(activity, if (saved) R.string.provenance_saved else R.string.provenance_save_failed,
                Toast.LENGTH_SHORT).show()
        }
        if (citation.isNotEmpty()) button(R.string.provenance_copy_citation) {
            activity.getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText(activity.getString(R.string.provenance_copy_citation), citation))
        }
        return if (modern) content else ScrollView(activity).apply { addView(content) }
    }

    private fun section(label: Int) {
        val text = activity.getString(label)
        noteLines += "\n$text"
        content.addView(TextView(activity).apply {
            setPadding(0, dp(16), 0, dp(4))
            setTypeface(typeface, Typeface.BOLD)
            textSize = 16f
            setText(text)
            if (modern) lineAppearance(LineTypes.section)
            if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        })
    }

    private fun sourceName(item: ProvenanceAppearance) =
        listOfNotNull(item.title, item.source.host, item.date?.toString()).joinToString(" · ")

    private fun appearance(item: ProvenanceAppearance) = link(sourceName(item), item.source)

    private fun credit(label: Int, credit: ProvenanceQuote?) {
        credit ?: return
        link("${activity.getString(label, credit.text)} · ${credit.source.host}", credit.source)
    }

    private fun quote(quote: ProvenanceQuote) {
        line("“${quote.text}”")
        link(quote.source.host, quote.source)
    }

    private fun line(value: String) {
        noteLines += value
        content.addView(TextView(activity).apply {
            text = BidiFormatter.getInstance().unicodeWrap(value)
            textSize = 15f
            if (modern) lineAppearance(LineTypes.read)
            setPadding(0, dp(4), 0, dp(4))
        })
    }

    private fun link(label: String, destination: URI) {
        noteLines += "$label · $destination"
        if (modern) {
            content.addView(LineRows.row(activity, BidiFormatter.getInstance().unicodeWrap(label),
                onTap = { actions.openSource(destination) }))
            return
        }
        content.addView(Button(activity).apply {
            text = BidiFormatter.getInstance().unicodeWrap(label)
            isAllCaps = false
            setOnClickListener { actions.openSource(destination) }
        })
    }

    private fun button(label: Int, action: () -> Unit) {
        if (modern) {
            content.addView(LineButtons.button(activity, activity.getText(label), LineButtons.Style.SECOND, action),
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            return
        }
        content.addView(Button(activity).apply {
            setText(label)
            isAllCaps = false
            setOnClickListener { action() }
        })
    }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()
}
