// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals.look

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import org.lemma.browser.core.R

/** The wide browser's one-line address. The owner supplies all navigation and page identity. */
class LineTabletBar(context: Context) : LinearLayout(context) {
    class Navigation(
        val back: () -> Unit, val forward: () -> Unit, val reload: () -> Unit,
        val bookmark: () -> Unit, val canBack: Boolean, val canForward: Boolean,
        val canReload: Boolean, val canBookmark: Boolean, val loading: Boolean = false,
        val backId: Int = View.NO_ID, val forwardId: Int = View.NO_ID, val reloadId: Int = View.NO_ID,
        val bookmarkId: Int = View.NO_ID, val forwardHistory: (() -> Unit)? = null,
        val split: (() -> Unit)? = null, val splitActive: Boolean = false,
    )

    val assistantAnchor = FrameLayout(context)
    private var model: LineBar.Model? = null
    private var navigation: Navigation? = null
    private var pagesAlongside = false

    init {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = context.lineDp(72)
        isSaveFromParentEnabled = false
    }

    fun bind(model: LineBar.Model, navigation: Navigation, pagesAlongside: Boolean) {
        this.model = model
        this.navigation = navigation
        this.pagesAlongside = pagesAlongside
        render()
    }

    private fun render() {
        val model = model ?: return
        val navigation = navigation ?: return
        val plain = pagesAlongside && !model.private
        val ink = when { model.private -> LineWords.privateWords; plain -> LineWords.words; else -> LineWords.white }
        setBackgroundColor((when { model.private -> LineFill.privateRaised; plain -> LineFill.ground; else -> LineFill.raised }).of(context))
        setPadding(context.lineDp(14), context.lineDp(12), context.lineDp(14), context.lineDp(12))
        removeAllViews()
        assistantAnchor.setOnClickListener(null)
        assistantAnchor.setOnLongClickListener(null)
        assistantAnchor.isClickable = false
        assistantAnchor.isLongClickable = false
        assistantAnchor.isEnabled = false
        assistantAnchor.contentDescription = null
        val gap = if (plain) 4 else 6
        fun add(view: View, last: Boolean = false) = addView(view,
            LayoutParams(context.lineDp(48), context.lineDp(48)).apply { if (!last) marginEnd = context.lineDp(gap) })
        fun action(label: Int, sign: Int, enabled: Boolean, id: Int, run: () -> Unit) =
            context.lineIconButton(context.getString(label), sign, tint = ink, onTap = run).apply {
                this.id = id
                isEnabled = enabled
                alpha = if (enabled) 1f else .4f
            }
        add(action(R.string.line_back, R.drawable.line_icon_back, navigation.canBack, navigation.backId, navigation.back).apply {
            model.held?.let { held -> setOnLongClickListener { held(); true } }
        })
        add(action(R.string.line_forward, R.drawable.line_icon_next, navigation.canForward, navigation.forwardId, navigation.forward).apply {
            navigation.forwardHistory?.let { history -> setOnLongClickListener { history(); true } }
        })
        add(action(if (navigation.loading) R.string.line_stop else R.string.line_reload,
            if (navigation.loading) R.drawable.line_icon_close else R.drawable.line_icon_reload,
            navigation.canReload, navigation.reloadId, navigation.reload))
        if (!plain && !model.private) {
            val app = model.assistant
            val title = app?.displayName(context) ?: context.getString(R.string.line_no_app)
            assistantAnchor.apply {
                removeAllViews()
                id = model.ids?.logo ?: NO_ID
                contentDescription = title
                lineBox(title)
                val sign = context.lineIcon(R.drawable.line_mark, 24, app?.nearMark ?: LineWords.barMark).apply {
                    background = context.lineShape(app?.near, 20)
                    val inset = context.lineDp(8)
                    setPadding(inset, inset, inset, inset)
                }
                addView(sign, FrameLayout.LayoutParams(context.lineDp(40), context.lineDp(40), Gravity.CENTER))
                isEnabled = model.assistantTap != null
                setOnClickListener { model.assistantTap?.invoke() }
                setOnLongClickListener(if (model.assistantHold != null) OnLongClickListener {
                    model.assistantHold?.invoke(); true
                } else null)
                importantForAccessibility = if (isEnabled) IMPORTANT_FOR_ACCESSIBILITY_YES else IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            add(assistantAnchor)
        }
        val label = model.label.ifEmpty { model.hint ?: context.getString(R.string.line_search) }
        val field = context.row().apply {
            id = model.ids?.address ?: NO_ID
            contentDescription = label
            lineBox(label)
            background = context.lineShape(if (model.private) LineFill.privateBar else if (plain) LineFill.band else LineFill.raisedField, 24)
            setPadding(context.lineDp(20), 0, context.lineDp(20), 0)
            model.sign?.let { sign ->
                addView(context.lineIcon(sign, 18, ink), LayoutParams(context.lineDp(18), context.lineDp(18)).apply {
                    marginEnd = context.lineDp(10)
                })
            }
            addView(context.lineWords(label, LineType(18f, 24f), ink).apply {
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.START
            }, weight())
            tap(ink) { model.editOutside?.invoke() }
            model.held?.let { held -> setOnLongClickListener { held(); true } }
        }
        addView(field, LayoutParams(0, context.lineDp(48), 1f).apply { marginEnd = context.lineDp(gap) })
        val addressAction = model.addressAction
        if (!plain && addressAction?.icon != R.drawable.line_icon_star) {
            add(action(R.string.line_star_it, R.drawable.line_icon_star,
                navigation.canBookmark, navigation.bookmarkId, navigation.bookmark))
        }
        if (addressAction != null) {
            add(context.addressButton(addressAction, tablet = true).apply {
                if (addressAction.icon == R.drawable.line_icon_star) id = navigation.bookmarkId
            })
        } else model.profile?.let { profile ->
            val private = model.private
            val title = context.getString(if (private) R.string.line_private else R.string.line_personal)
            val tint = if (private) LineWords.onPrivateLight else LineWords.mintLabelWords
            add(FrameLayout(context).apply {
                id = model.ids?.profile ?: NO_ID
                contentDescription = title
                lineBox(title)
                val sign = context.lineIcon(if (private) R.drawable.line_icon_eyeoff else R.drawable.line_icon_user, 21, tint).apply {
                    background = context.lineShape(if (private) LineFill.privateLight else LineFill.mintLabel, 19)
                    val inset = context.lineDp(8.5f)
                    setPadding(inset, inset, inset, inset)
                }
                addView(sign, FrameLayout.LayoutParams(context.lineDp(38), context.lineDp(38), Gravity.CENTER))
                tap(tint, profile)
            })
        }
        navigation.split?.takeUnless { model.private }?.let { toggle ->
            val label = if (navigation.splitActive) R.string.line_one_again else R.string.line_two_pages
            add(action(label, R.drawable.line_icon_split, true, NO_ID, toggle).apply {
                if (navigation.splitActive) background = context.lineShape(if (plain) LineFill.tint else LineFill.raisedField, 24)
                isSelected = navigation.splitActive
            })
        }
        model.pageList?.takeUnless { plain && navigation.split != null }?.let { open ->
            val title = context.getString(if (model.pages == 1) R.string.line_one_page else R.string.line_pages, model.pages)
            add(FrameLayout(context).apply {
                id = model.ids?.pages ?: NO_ID
                contentDescription = title
                lineBox(title)
                val count = context.lineWords(model.pages.toString(), LineType(16f, 24f, 680), ink).apply {
                    gravity = Gravity.CENTER
                    background = context.lineShape(null, 8, ink)
                    minimumWidth = context.lineDp(27)
                    minimumHeight = minimumWidth
                }
                addView(count, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
                tap(ink, open)
            })
        }
        model.menu?.let { open -> add(context.lineIconButton(context.getString(R.string.line_menu),
            R.drawable.line_icon_more, tint = ink, onTap = open).apply { id = model.ids?.menu ?: NO_ID }, last = true) }
    }
}
