// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.graphics.Bitmap
import org.lemma.browser.agent.CompanionJpeg
import java.util.concurrent.CompletableFuture

internal class PictureFrame(
    val image: Bitmap, val top: Double, val height: Double, val places: List<Double>,
)

internal class PictureAccess(
    val valid: () -> Boolean,
    val connected: () -> Boolean,
    val capture: (Boolean) -> CompletableFuture<PictureFrame>,
    val attach: (CompanionJpeg) -> Unit,
)
