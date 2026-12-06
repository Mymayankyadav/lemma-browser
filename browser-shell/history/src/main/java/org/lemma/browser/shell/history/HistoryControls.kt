// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history

import android.app.Activity
import android.app.AlertDialog
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Toast
import org.lemma.browser.shell.R

internal class HistoryControls(
    private val activity: Activity,
    private val store: HistoryStore,
    private val navigate: (String) -> Unit,
) {
    val suggestionsView = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
    }
    private var suggestionsRequest = 0L
    private var dialog: AlertDialog? = null
    private var closed = false

    fun suggest(text: String) {
        val request = ++suggestionsRequest
        store.query({ suggestions(this, text.trim(), 4) }) { result ->
            if (closed || request != suggestionsRequest) return@query
            val rows = result.getOrDefault(emptyList())
            suggestionsView.removeAllViews()
            for (row in rows) {
                suggestionsView.addView(Button(activity).apply {
                    isAllCaps = false
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    this.text = row.title.ifBlank { row.address }
                    contentDescription = row.label()
                    setOnClickListener { navigate(row.address) }
                })
            }
            suggestionsView.visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    fun hideSuggestions() {
        suggestionsRequest++
        suggestionsView.removeAllViews()
        suggestionsView.visibility = View.GONE
    }

    fun saveBookmark(location: String, title: String) {
        val address = historyAddress(location) ?: return
        val bookmark = Bookmark(address, title.take(512), System.currentTimeMillis())
        store.query({ bookmark(bookmark) }) { result ->
            toast(if (result.isSuccess) R.string.history_bookmark_saved else R.string.history_unavailable)
        }
    }

    fun showHistory() = showEntries(bookmarksOnly = false)

    fun showBookmarks() = showEntries(bookmarksOnly = true)

    private fun showEntries(bookmarksOnly: Boolean) {
        dialog?.dismiss()
        val search = EditText(activity).apply {
            setSingleLine(true)
            setHint(if (bookmarksOnly) R.string.history_search_bookmarks else R.string.history_search_visits)
            imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        }
        val list = ListView(activity)
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(search)
            addView(list, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        val entries = AlertDialog.Builder(activity)
            .setTitle(if (bookmarksOnly) R.string.history_bookmarks else R.string.history_visits)
            .setView(body)
            .setNegativeButton(android.R.string.cancel, null)
            .apply { if (!bookmarksOnly) setNeutralButton(R.string.history_clear, null) }
            .create()
        dialog = entries
        var request = 0L
        fun refresh() {
            val text = search.text.toString().trim()
            val id = ++request
            store.query({
                if (bookmarksOnly) bookmarks(text, 200).map { HistorySuggestion(it.address, it.title, true) }
                else this.search(text, 200).map { HistorySuggestion(it.address, it.title, false) }
            }) { result ->
                if (!entries.isShowing || closed || id != request) return@query
                val rows = result.getOrElse {
                    toast(R.string.history_unavailable)
                    emptyList()
                }
                list.adapter = ArrayAdapter(activity, android.R.layout.simple_list_item_1, rows.map { it.label() })
                list.setOnItemClickListener { _, _, position, _ ->
                    val row = rows[position]
                    if (bookmarksOnly) {
                        openBookmark(entries, row, ::refresh)
                    } else {
                        entries.dismiss()
                        navigate(row.address)
                    }
                }
            }
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = refresh()
            override fun afterTextChanged(s: Editable?) = Unit
        })
        entries.show()
        entries.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        entries.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
            val confirm = AlertDialog.Builder(activity)
                .setMessage(R.string.history_clear_confirmation)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.history_clear) { _, _ ->
                    store.query({ clearHistory() }) { result ->
                        if (result.isFailure) toast(R.string.history_unavailable)
                        refresh()
                    }
                }.create()
            showChildDialog(entries, confirm)
        }
        refresh()
    }

    private fun openBookmark(entries: AlertDialog, row: HistorySuggestion, refresh: () -> Unit) {
        val actions = AlertDialog.Builder(activity)
            .setTitle(row.title.ifBlank { row.address })
            .setItems(arrayOf(activity.getString(R.string.history_open), activity.getString(R.string.history_remove))) { _, which ->
                if (which == 0) {
                    entries.dismiss()
                    navigate(row.address)
                } else {
                    store.query({ removeBookmark(row.address) }) { result ->
                        if (result.isFailure) toast(R.string.history_unavailable)
                        refresh()
                    }
                }
            }.create()
        showChildDialog(entries, actions)
    }

    private var childDialog: AlertDialog? = null

    private fun showChildDialog(parent: AlertDialog, child: AlertDialog) {
        childDialog?.dismiss()
        childDialog = child
        parent.setOnDismissListener { child.dismiss() }
        child.show()
    }

    private fun HistorySuggestion.label(): String {
        val text = if (title.isBlank()) address else "$title\n$address"
        return if (bookmarked) activity.getString(R.string.history_bookmarked_label, text) else text
    }

    private fun toast(label: Int) {
        if (!closed) Toast.makeText(activity, label, Toast.LENGTH_SHORT).show()
    }

    fun close() {
        closed = true
        hideSuggestions()
        childDialog?.dismiss()
        dialog?.dismiss()
    }
}
