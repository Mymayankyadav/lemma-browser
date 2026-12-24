// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.ask

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast
import org.lemma.browser.shell.R
import org.lemma.browser.shell.PrivateTabsActivity
import org.lemma.browser.shell.companion.CompanionBrowser
import org.lemma.browser.shell.omnibox.BrowserChromePreferences

internal data class CompanionEntry(
    val canSend: Boolean,
    val open: (String) -> Unit,
    val choose: (() -> Unit)? = null,
    val camera: (() -> Unit)? = null,
    val canOpenDraft: () -> Boolean,
)

internal var View.companionEntry: CompanionEntry?
    get() = getTag(R.id.companion_entry) as? CompanionEntry
    set(entry) = setTag(R.id.companion_entry, entry)

internal class AskControls(
    private val activity: Activity,
    private val draftOpened: (String) -> Unit,
    private val sendToChat: (String) -> Unit,
    private val openDraft: (String) -> Unit = { address ->
        activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address)).addCategory(Intent.CATEGORY_BROWSABLE))
    },
    private val openChatGptComposer: ((String) -> Boolean)? = null,
) {
    private var input: AddressBarInput.Ask? = null
    private var attached = false

    private val send = Button(activity).apply {
        id = R.id.ask_attached
        setText(R.string.ask_attached_chat)
        isAllCaps = false
        setOnClickListener { input?.question?.let(sendToChat) }
    }

    private val companion: Button = Button(activity).apply {
        setText(R.string.companion_ask)
        isAllCaps = false
        setOnClickListener {
            input?.let { actions.companionEntry?.open?.invoke(if (it.companion) it.question.drop(4).trim() else it.question) }
        }
    }

    val actions: LinearLayout = LinearLayout(activity).apply {
        id = R.id.ask_actions
        visibility = View.GONE
        addButton(R.string.ask_claude, R.id.ask_claude, AskProvider.CLAUDE)
        addButton(R.string.ask_chatgpt, R.id.ask_chatgpt, AskProvider.CHATGPT)
        addView(send, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(companion, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (activity !is PrivateTabsActivity) CompanionBrowser.mountDefaultOnAttach(this, activity)
    }

    fun update(input: AddressBarInput) {
        this.input = input as? AddressBarInput.Ask
        val entry = actions.companionEntry
        val route = this.input?.let { question -> askAction(question, attached, entry != null, entry?.canSend == true) }
        actions.visibility = if (activity is PrivateTabsActivity || route == null) View.GONE else View.VISIBLE
        for (index in 0 until actions.childCount) {
            val item = actions.getChildAt(index)
            val visible = when (route) {
                AskAction.COMPANION -> item === companion
                AskAction.ATTACHED -> item === send
                AskAction.PROVIDERS -> item !== send && item !== companion
                null -> false
            }
            item.visibility = if (visible) View.VISIBLE else View.GONE
        }
    }

    fun setAttached(available: Boolean) {
        attached = available
        update(input ?: AddressBarInput.Empty)
    }

    fun hide() = update(AddressBarInput.Empty)

    private fun LinearLayout.addButton(label: Int, viewId: Int, provider: AskProvider) {
        addView(Button(activity).apply {
            id = viewId
            setText(label)
            isAllCaps = false
            setOnClickListener { launch(provider) }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    }

    fun chatGptQuestion(text: String): String? {
        val entry = actions.companionEntry ?: return null
        return providerQuestion(text, attached, entry.canSend)
    }

    fun canOpenChatGptDraft(): Boolean = actions.companionEntry?.canOpenDraft?.invoke() == true

    /** Recheck the edited text and current site before the explicit external hand-off. */
    fun launchChatGptDraft(text: String) {
        val question = chatGptQuestion(text) ?: return
        if (!canOpenChatGptDraft()) {
            Toast.makeText(activity, R.string.companion_never, Toast.LENGTH_SHORT).show()
            return
        }
        try {
            openDraft(AskProvider.CHATGPT.draft(question))
            draftOpened(question)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, R.string.ask_open_failed, Toast.LENGTH_SHORT).show()
        } catch (_: SecurityException) {
            Toast.makeText(activity, R.string.ask_open_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun launch(provider: AskProvider) {
        val text = input?.takeUnless(AddressBarInput.Ask::companion)?.question ?: return
        if (actions.companionEntry?.canOpenDraft?.invoke() == false) {
            Toast.makeText(activity, R.string.companion_never, Toast.LENGTH_SHORT).show()
            return
        }
        if (provider == AskProvider.CHATGPT && BrowserChromePreferences(activity).v12Look) {
            openChatGptComposer?.invoke(text)
            return
        }
        try {
            openDraft(provider.draft(text))
            draftOpened(text)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, R.string.ask_open_failed, Toast.LENGTH_SHORT).show()
        } catch (_: SecurityException) {
            Toast.makeText(activity, R.string.ask_open_failed, Toast.LENGTH_SHORT).show()
        }
    }
}
