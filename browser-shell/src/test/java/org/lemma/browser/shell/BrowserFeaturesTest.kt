// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.Manifest.permission.CAMERA
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.features.browserOrigin
import org.lemma.browser.shell.features.permissionsGranted
import org.lemma.browser.shell.features.pickerTimePrecision
import org.lemma.browser.shell.features.safeFileName
import org.w3c.dom.Element
import java.io.File
import java.time.LocalTime
import javax.xml.parsers.DocumentBuilderFactory

class BrowserFeaturesTest {
    @Test fun declaredForegroundServicesHaveAnExplicitType() {
        val manifest = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        val android = "http://schemas.android.com/apk/res/android"
        val services = manifest.getElementsByTagName("service")
        val types = (0 until services.length).map { i ->
            val service = services.item(i) as Element
            assertEquals("false", service.getAttributeNS(android, "exported"))
            service.getAttributeNS(android, "name") to service.getAttributeNS(android, "foregroundServiceType")
        }.filter { (_, type) -> type.isNotEmpty() }.toMap()
        assertEquals(mapOf("org.lemma.browser.shell.features.MediaPlaybackService" to "mediaPlayback"), types)
        val permissions = manifest.getElementsByTagName("uses-permission")
        val names = (0 until permissions.length).map { (permissions.item(it) as Element).getAttributeNS(android, "name") }
        assertTrue("android.permission.FOREGROUND_SERVICE" in names)
        assertTrue("android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK" in names)
    }

    @Test fun downloadsUseACleanSingleFileName() {
        assertEquals("download", safeFileName(".."))
        assertEquals("field_notes.txt", safeFileName("field/notes.txt"))
        assertEquals("clip_.mp4", safeFileName("clip\u202e.mp4"))
    }

    @Test fun permissionPromptShowsTheOriginWithoutThePageAddress() {
        assertEquals("https://example.invalid:443", browserOrigin("https://example.invalid:443/page?session=sample"))
        assertNull(browserOrigin("https://trusted.invalid@other.invalid/"))
        assertNull(browserOrigin("javascript:alert(1)"))
    }

    @Test fun approximateLocationDoesNotGrantUnrelatedPermissions() {
        assertTrue(permissionsGranted(arrayOf(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION), intArrayOf(-1, 0)))
        assertFalse(permissionsGranted(arrayOf(CAMERA, ACCESS_COARSE_LOCATION), intArrayOf(-1, 0)))
        assertFalse(permissionsGranted(arrayOf(CAMERA), intArrayOf()))
    }

    @Test fun timePickersKeepThePrecisionRequestedByThePage() {
        val time = LocalTime.parse("09:30:45")
        assertEquals("09:30:45", pickerTimePrecision("1", time).format(time))
        assertEquals("09:30:45", pickerTimePrecision(null, time).format(time))
        assertEquals("09:30:45.125", pickerTimePrecision("0.001", time).format(time.withNano(125_000_000)))
        assertEquals("09:30", pickerTimePrecision(null).format(LocalTime.of(9, 30)))
    }
}
