// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals.look

import android.content.Context
import android.view.ViewGroup
import android.widget.LinearLayout

/** The app supplies the contents. The browser owns only placement and width. */
class LineWidgets(context: Context) : LinearLayout(context) {
    init {
        orientation = HORIZONTAL
        isBaselineAligned = false
    }

    fun bind(first: Boolean, privateMode: Boolean, provider: ((ViewGroup) -> Unit)?): Boolean {
        removeAllViews()
        if (privateMode || !first || provider == null) return false
        provider(this)
        if (childCount == 0) return false
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            child.layoutParams = LayoutParams(0, child.layoutParams.height, 1f)
        }
        return true
    }
}
