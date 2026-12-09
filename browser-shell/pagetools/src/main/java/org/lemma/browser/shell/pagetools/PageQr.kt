// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

internal fun pageQr(url: String) = QRCodeWriter().encode(
    url, BarcodeFormat.QR_CODE, 0, 0,
    mapOf(
        EncodeHintType.CHARACTER_SET to "UTF-8",
        EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
        EncodeHintType.MARGIN to 4,
    ),
)
