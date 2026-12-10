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
import org.lemma.browser.shell.features.MediaPlaybackSessions
import org.lemma.browser.shell.features.Playback
import org.lemma.browser.shell.features.browserOrigin
import org.lemma.browser.shell.features.contentPermissionOrigin
import org.lemma.browser.shell.features.geckoWebAddress
import org.lemma.browser.shell.features.isHttpScheme
import org.lemma.browser.shell.features.permissionsGranted
import org.lemma.browser.shell.features.pickerDateBounds
import org.lemma.browser.shell.features.pickerDateStepMatches
import org.lemma.browser.shell.features.pickerTimeBounds
import org.lemma.browser.shell.features.pickerNeedsStepBase
import org.lemma.browser.shell.features.pickerStepBaseTime
import org.lemma.browser.shell.features.pickerTimePrecision
import org.lemma.browser.shell.features.pickerTimeStepMatches
import org.lemma.browser.shell.features.safeFileName
import org.w3c.dom.Element
import java.io.File
import java.net.URI
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.ChronoUnit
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

    @Test fun playbackFallsBackToTheTabThatIsStillPlaying() {
        val sessions = MediaPlaybackSessions<String>()
        val audio = Playback("audio", "Fixture audio", true)
        val video = Playback("video", "Fixture video", true)
        sessions.play(audio)
        sessions.play(video)
        assertEquals(video, sessions.current)

        sessions.update(video.copy(playing = false))
        assertEquals(audio, sessions.current)
        sessions.play(video)
        sessions.remove(video.engine)
        assertEquals(audio, sessions.current)

        val paused = audio.copy(playing = false)
        sessions.update(paused)
        assertEquals(paused, sessions.current)
        sessions.remove(audio.engine)
        sessions.update(audio)
        assertNull(sessions.current)
    }

    @Test fun mutedNewVideoDoesNotStealControlsFromAudibleAudio() {
        val sessions = MediaPlaybackSessions<String>()
        val audio = Playback("audio", "Audible", true, audible = true)
        val video = Playback("video", "Muted full screen", true, audible = false)
        sessions.play(audio)
        sessions.play(video)
        assertEquals(audio, sessions.current)
        sessions.update(video.copy(audible = true))
        assertEquals("video", sessions.current?.engine)
        sessions.update(video)
        assertEquals(audio, sessions.current)
        sessions.update(audio.copy(playing = false))
        assertEquals(video, sessions.current)
        sessions.remove(video.engine)
        assertEquals("audio", sessions.current?.engine)
    }

    @Test fun permissionPromptShowsTheOriginWithoutThePageAddress() {
        assertEquals("https://example.invalid:443", browserOrigin("https://example.invalid:443/page?session=sample"))
        assertNull(browserOrigin("https://trusted.invalid@other.invalid/"))
        assertNull(browserOrigin("javascript:alert(1)"))
    }

    @Test fun geckoDisplayUrlKeepsItsWebSchemeAndCanonicalizesOnlyTheHost() {
        val address = "https://bücher.example.invalid:8443/a%2Fb?tag=%26#chapter"
        val asciiHost = "xn--bcher-kva.example.invalid"
        assertTrue(isHttpScheme(URI(address).scheme))
        assertNull(webAddress(address))

        val canonical = geckoWebAddress(address) { host ->
            assertEquals("bücher.example.invalid", host)
            asciiHost
        }
        assertEquals("https://$asciiHost:8443/a%2Fb?tag=%26#chapter", canonical?.toASCIIString())
        assertNull(geckoWebAddress("https://login@bücher.example.invalid/"))
        assertNull(geckoWebAddress("https://bücher.example.invalid:65536/") { asciiHost })
    }

    @Test fun contentPermissionsPromptOnlyForTheSameOrigin() {
        val page = "https://Museum.example.invalid:443/map?route=sample"
        val origin = "https://Museum.example.invalid:443"
        assertEquals(origin, contentPermissionOrigin(page, null))
        assertEquals(origin, contentPermissionOrigin(page, "https://museum.example.invalid^privateBrowsingId=1"))
        assertEquals(origin, contentPermissionOrigin(page, "https://museum.example.invalid:443"))
        assertNull(contentPermissionOrigin(page, "https://maps.example.invalid"))
        assertNull(contentPermissionOrigin(page, "http://museum.example.invalid:443"))
        assertNull(contentPermissionOrigin(page, "https://museum.example.invalid:8443"))
        assertNull(contentPermissionOrigin(page, "moz-nullprincipal:{fixture}"))
        assertNull(contentPermissionOrigin(page, ""))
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

    @Test fun datePickersHonorBoundsOutsideAndroidsDefaultYears() {
        val historical = pickerDateBounds(null, LocalDate.parse("1899-12-31"))
        assertTrue(LocalDate.parse("1899-12-20") in historical)
        assertFalse(LocalDate.parse("1900-01-01") in historical)

        val future = pickerDateBounds(LocalDate.parse("2101-01-01"), null)
        assertTrue(LocalDate.parse("2101-01-02") in future)
        assertFalse(LocalDate.parse("2100-12-31") in future)
    }

    @Test fun timePickersHonorDailyAndOvernightBounds() {
        val hours = pickerTimeBounds(null, "09:00", "17:00")
        assertFalse(LocalTime.parse("08:59") in hours)
        assertTrue(LocalTime.parse("09:00") in hours)
        assertTrue(LocalTime.parse("17:00") in hours)
        assertFalse(LocalTime.parse("17:01") in hours)

        val overnight = pickerTimeBounds(null, "23:00", "02:00")
        assertTrue(LocalTime.parse("23:30") in overnight)
        assertTrue(LocalTime.parse("01:30") in overnight)
        assertFalse(LocalTime.parse("12:00") in overnight)
    }

    @Test fun datetimePickersApplyTheTimeBoundsToTheirOwnDay() {
        val min = "2026-12-01T09:00"
        val max = "2026-12-03 17:00"
        val beforeHours = LocalTime.parse("08:00")
        val afterHours = LocalTime.parse("18:00")
        assertFalse(beforeHours in pickerTimeBounds(LocalDate.parse("2026-12-01"), min, max))
        assertTrue(beforeHours in pickerTimeBounds(LocalDate.parse("2026-12-02"), min, max))
        assertTrue(afterHours in pickerTimeBounds(LocalDate.parse("2026-12-02"), min, max))
        assertFalse(afterHours in pickerTimeBounds(LocalDate.parse("2026-12-03"), min, max))
    }

    @Test fun timePickersCheckTheStepFromThePagesMinimum() {
        assertTrue(pickerTimeStepMatches(null, "09:02", "900", LocalTime.parse("09:17")))
        assertFalse(pickerTimeStepMatches(null, "09:02", "900", LocalTime.parse("09:07")))
        assertTrue(pickerTimeStepMatches(null, "09:02", "any", LocalTime.parse("09:07")))
        assertTrue(pickerTimeStepMatches(null, "09:00:00.125", "0.25", LocalTime.parse("09:00:00.375")))
        assertFalse(pickerTimeStepMatches(null, "09:00:00.125", "0.25", LocalTime.parse("09:00:00.400")))
    }

    @Test fun datetimePickerStepsStayAnchoredAcrossMidnight() {
        val day = LocalDate.parse("2026-12-02")
        val minimum = "2026-12-01T21:00"
        assertTrue(pickerTimeStepMatches(day, minimum, "18000", LocalTime.parse("02:00")))
        assertFalse(pickerTimeStepMatches(day, minimum, "18000", LocalTime.parse("01:00")))
    }

    @Test fun declaredStepsWithoutAMinimumUseTheValueAttributeOrEpochBase() {
        assertFalse(pickerTimeStepMatches(null, null, "900", LocalTime.parse("09:18")))
        assertTrue(pickerTimeStepMatches(null, null, "900", LocalTime.parse("09:30")))
        val base = 33_420_000.0 // value attribute 09:17; live default value may have been edited to 09:18.
        assertFalse(pickerTimeStepMatches(null, null, "900", LocalTime.parse("09:18"), base))
        assertTrue(pickerTimeStepMatches(null, null, "900", LocalTime.parse("09:32"), base))
        val day = LocalDate.parse("2026-12-01")
        val dayBase = day.toEpochDay() * 86_400_000.0
        assertFalse(pickerDateStepMatches(day.plusDays(1), null, "7", ChronoUnit.DAYS, dayBase))
        assertTrue(pickerDateStepMatches(day.plusDays(7), null, "7", ChronoUnit.DAYS, dayBase))
        val monthBase = ChronoUnit.MONTHS.between(LocalDate.of(1970, 1, 1), day.withDayOfMonth(1)).toDouble()
        assertFalse(pickerDateStepMatches(day.plusMonths(1), null, "2", ChronoUnit.MONTHS, monthBase))
        assertTrue(pickerDateStepMatches(day.plusMonths(2), null, "2", ChronoUnit.MONTHS, monthBase))
        val epochWeek = LocalDate.parse("1969-12-29")
        assertTrue(pickerDateStepMatches(epochWeek.plusWeeks(2), null, "2", ChronoUnit.WEEKS))
        assertFalse(pickerDateStepMatches(epochWeek.plusWeeks(1), null, "2", ChronoUnit.WEEKS))
        assertTrue(pickerTimeStepMatches(day.plusDays(1), null, "18000", LocalTime.parse("02:00"),
            dayBase + 21 * 3_600_000))
        assertFalse(pickerTimeStepMatches(day.plusDays(1), null, "18000", LocalTime.parse("01:00"),
            dayBase + 21 * 3_600_000))
    }

    @Test fun pickerBasePrecisionAndUnavailableBridgeKeepOrdinaryInputsUsable() {
        assertFalse(pickerNeedsStepBase(null))
        assertFalse(pickerNeedsStepBase(""))
        assertFalse(pickerNeedsStepBase("any"))
        assertFalse(pickerNeedsStepBase("nonsense"))
        assertTrue(pickerNeedsStepBase("900"))
        val base = pickerStepBaseTime(33_450_000.0) // original 09:17:30, live value only exposes minutes.
        assertEquals("09:17:30", pickerTimePrecision("900", LocalTime.parse("09:15"), base).format(base!!))
        val historical = pickerStepBaseTime(-29_875.0)!!
        assertEquals("23:59:30.125", pickerTimePrecision("900", historical).format(historical))
        assertEquals("09:30", pickerTimePrecision(null, pickerStepBaseTime(null)).format(LocalTime.of(9, 30)))
    }

    @Test fun calendarPickerStepsUseDaysMonthsAndIsoWeeks() {
        val first = LocalDate.parse("2026-12-01")
        assertTrue(pickerDateStepMatches(first.plusDays(7), first, "7", ChronoUnit.DAYS))
        assertFalse(pickerDateStepMatches(first.plusDays(1), first, "7", ChronoUnit.DAYS))
        assertTrue(pickerDateStepMatches(first.plusDays(1), first, "any", ChronoUnit.DAYS))
        assertTrue(pickerDateStepMatches(first.plusMonths(2).plusDays(5), first, "2", ChronoUnit.MONTHS))
        assertFalse(pickerDateStepMatches(first.plusMonths(1), first, "2", ChronoUnit.MONTHS))

        val week = LocalDate.parse("2026-12-28")
        assertTrue(pickerDateStepMatches(week.plusDays(15), week, "2", ChronoUnit.WEEKS))
        assertFalse(pickerDateStepMatches(week.plusDays(13), week, "2", ChronoUnit.WEEKS))
    }
}
