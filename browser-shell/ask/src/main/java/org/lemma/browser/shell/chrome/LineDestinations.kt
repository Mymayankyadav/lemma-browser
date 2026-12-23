// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import android.content.Context
import android.view.Gravity
import android.widget.LinearLayout
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.R

internal class LineDestinations(context: Context, destination: (String) -> Unit) : LinearLayout(context) {
    init {
        setBackgroundColor(LineFill.ground.of(context))
        listOf(
            Triple("today", R.string.line_home_today, Signs.drawable.line_icon_sun),
            Triple("study", R.string.line_home_tutor, Signs.drawable.line_icon_chat),
            Triple("life", R.string.line_home_life, Signs.drawable.line_icon_home),
            Triple("web", R.string.line_home_web, Signs.drawable.line_icon_globe),
        ).forEach { (route, label, sign) ->
            val current = route == "web"
            val tint = if (current) LineWords.neelWords else LineWords.words
            val button = if (context.lineLarge) context.lineIcon(sign, 24, tint).apply {
                val inset = context.lineDp(12)
                setPadding(inset, inset, inset, inset)
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
            } else context.lineWords(context.getText(label), LineType(17f, 21f, if (current) 680 else 520), tint)
                .apply { gravity = Gravity.CENTER }
            button.contentDescription = context.getText(label)
            button.isSelected = current
            button.setOnClickListener { destination(route) }
            addView(button, LayoutParams(0, context.lineDp(48), 1f))
        }
    }
}
