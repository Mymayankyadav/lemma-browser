// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.view.View
import org.lemma.browser.approvals.LemmaTokens

/** Exercises the exact native control surround installed by BrowserFullscreen. */
object B40MediaSurfaceFixture {
    fun verify(context: Context) {
        val phone = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
            densityDpi = 160
            fontScale = 1f
        })
        var exits = 0
        var pictureInPictures = 0
        var rotations = 0
        val controls = BrowserFullscreenControls(phone, LemmaTokens.v8WarmPaper, "Fixture media",
            onExit = { exits++ }, onPip = { pictureInPictures++ }, onRotate = { rotations++ })
        controls.measure(View.MeasureSpec.makeMeasureSpec(390, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(844, View.MeasureSpec.EXACTLY))
        controls.layout(0, 0, 390, 844)
        fun bounds(view: View) = Rect(0, 0, view.width, view.height).also { controls.offsetDescendantRectToMyCoords(view, it) }
        val exit = bounds(controls.exit)
        val pip = bounds(checkNotNull(controls.pictureInPicture))
        val rotate = bounds(controls.rotate)
        check(exit.width() == 48 && exit.height() == 48 && exit.top == 8 && exit.right == 374)
        check(pip.top == 788 && rotate.top == pip.top && pip.right < rotate.left)
        check(rotate.width() == 48 && rotate.height() == 48 && rotate.right == exit.right)
        check(!controls.isClickable) { "The surround must not consume the page's media controls" }
        controls.exit.performClick()
        controls.pictureInPicture?.performClick()
        controls.rotate.performClick()
        check(exits == 1 && pictureInPictures == 1 && rotations == 1)
        controls.setRotationLocked(true)
        check(controls.rotate.isSelected && controls.rotate.contentDescription.toString() == "Unlock rotation")
        controls.setRotationLocked(false)
        check(!controls.rotate.isSelected && controls.rotate.contentDescription.toString() == "Lock rotation")
    }
}
