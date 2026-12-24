// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.*
import org.junit.Test

class CameraLookTest {
    @Test fun codeIsOnlyAnAddressUntilAnOwnerOpensIt() {
        val link = "https://college.example/study?q=form#notes"
        val image = QRCodeWriter().encode(link, BarcodeFormat.QR_CODE, 256, 256)
        val pixels = IntArray(256 * 256) { if (image[it % 256, it / 256]) 0xff000000.toInt() else -1 }
        assertEquals(link, readCameraCode(pixels, 256, 256))
        pixels.fill(0)
        assertNull(readCameraCode(pixels, 256, 256))
        assertNull(readCameraCode(pixels, 256, 255))
    }

    @Test fun codesCannotSupplyAnIntentOrImpersonateAnotherHost() {
        for (link in listOf("javascript:alert(1)", "tel:55555", "file:///tmp/x", "intent://example.com",
            "https://college.example@other.example/x", "https://college.example\\@other.example",
            "https://college.example/\u202eevil", "https://college.example:65536/", "", null)) {
            assertNull(link, cameraAddress(link))
        }
        assertEquals("http://localhost:8080/docs", cameraAddress("http://localhost:8080/docs"))
    }
}
