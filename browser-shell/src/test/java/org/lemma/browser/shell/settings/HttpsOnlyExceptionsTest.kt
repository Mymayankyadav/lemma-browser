// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpsOnlyExceptionsTest {
    @org.junit.Test fun engineFallbackCapabilitiesAreNeitherOwnerExceptionsNorDeletionCandidates() {
        val permission = "https-only-load-insecure"
        org.junit.Assert.assertTrue(org.mozilla.geckoview.LemmaSessionRuntime.isExplicitHttpsOnlyException(permission, 1))
        for (capability in listOf(0, 2, 3, 4, 5, 6, 7, 8, 9)) {
            org.junit.Assert.assertFalse(org.mozilla.geckoview.LemmaSessionRuntime.isExplicitHttpsOnlyException(permission, capability))
        }
        org.junit.Assert.assertFalse(org.mozilla.geckoview.LemmaSessionRuntime.isExplicitHttpsOnlyException("geolocation", 1))
        val owner = BrowserOrigin.parse("http://fixture.example")!!
        // Filtering a temporary fallback out forces the explicit owner's ALLOW write, and never deletes it.
        val changes = httpsOnlyPermissionChanges(emptyList(), OriginExceptions.EMPTY.add(owner))
        org.junit.Assert.assertEquals(setOf(owner.value), changes.allow)
        org.junit.Assert.assertTrue(changes.remove.isEmpty())
    }
    @Test
    fun engineDisplayUrlsReconcileAcrossAddRemoveUndoAndRestart() {
        val a = checkNotNull(BrowserOrigin.parse("http://fixture.test"))
        val b = checkNotNull(BrowserOrigin.parse("http://fixture.test:8080"))
        val storage = MemoryPreferenceStorage()
        val preferences = BrowserPreferences(storage)
        val key = BrowserPreferences.HttpsOnlyExceptions
        preferences.update(key) { it.add(a) }
        assertEquals(HttpsOnlyPermissionChanges(emptySet(), setOf(a.value)),
            httpsOnlyPermissionChanges(emptyList(), preferences[key]))

        // This is the pinned engine's URI.displaySpec shape, not the app's origin spelling.
        val firstEngineRead = listOf("http://FIXTURE.test:80/")
        preferences.update(key) { it.add(b) }
        assertEquals(HttpsOnlyPermissionChanges(emptySet(), setOf(b.value)),
            httpsOnlyPermissionChanges(firstEngineRead, preferences[key]))
        val bothEngineRead = listOf("http://fixture.test/", "http://fixture.test:8080/")
        val removal = checkNotNull(preferences.update(key) { it.remove(a) })
        assertEquals(HttpsOnlyPermissionChanges(setOf(a.value), emptySet()),
            httpsOnlyPermissionChanges(bothEngineRead, preferences[key]))
        assertTrue(removal.undo())
        assertEquals(HttpsOnlyPermissionChanges(emptySet(), setOf(a.value)),
            httpsOnlyPermissionChanges(listOf("http://fixture.test:8080/"), BrowserPreferences(storage)[key]))
        assertEquals(HttpsOnlyPermissionChanges(emptySet(), emptySet()),
            httpsOnlyPermissionChanges(bothEngineRead, BrowserPreferences(storage)[key]))
    }

    @Test
    fun staleExceptionRemovalUsesCanonicalOriginsAndIgnoresInvalidOrHttpsRecords() {
        assertEquals(HttpsOnlyPermissionChanges(setOf("http://fixture.test:8080"), emptySet()),
            httpsOnlyPermissionChanges(listOf("http://fixture.test:8080/", "https://fixture.test/",
                "http://user@fixture.test/", "not a web URL"), OriginExceptions.EMPTY))
    }

    @Test
    fun onlyCanonicalExactHttpOriginsMatch() {
        val root = checkNotNull(BrowserOrigin.parse(" HTTP://EXAMPLE.TEST:80/some/page?query=a#frag "))
        val alternatePort = checkNotNull(BrowserOrigin.parse("http://example.test:8080/"))
        val storage = MemoryPreferenceStorage()
        val preferences = BrowserPreferences(storage)
        preferences.set(BrowserPreferences.HttpsOnlyExceptions, OriginExceptions.EMPTY.add(root).add(alternatePort))
        val exceptions = BrowserPreferences(storage)[BrowserPreferences.HttpsOnlyExceptions]
        assertEquals(setOf("http://example.test", "http://example.test:8080"), exceptions.origins.map { it.value }.toSet())
        assertTrue(exceptions.containsUrl("http://example.test:80/another/path#frag"))
        assertTrue(exceptions.containsUrl("http://EXAMPLE.TEST:8080/"))
        assertFalse(exceptions.containsUrl("https://example.test/"))
        assertFalse(exceptions.containsUrl("http://example.test:443/"))
        assertFalse(exceptions.containsUrl("http://example.test:8081/"))
        assertFalse(exceptions.containsUrl("http://sub.example.test/"))
        assertFalse(exceptions.containsUrl("http://example.test.other/"))
        assertFalse(exceptions.containsUrl("http://example.test./"))
        assertFalse(exceptions.containsUrl("http://other.test/#http://example.test/"))
    }

    @Test
    fun parsingNormalizesIdnIpv6AndExplicitDefaultPorts() {
        assertEquals(BrowserOrigin.parse("http://xn--bcher-kva.test/"), BrowserOrigin.parse("http://BÜCHER.test:80/page") {
            assertEquals("BÜCHER.test", it)
            "xn--bcher-kva.test"
        })
        assertEquals(BrowserOrigin.parse("https://[2001:db8::1]:443/"), BrowserOrigin.parse("https://[2001:0DB8:0:0:0:0:0:1]/path"))
        assertEquals("https://[2001:db8::1]", BrowserOrigin.parse("https://[2001:db8::1]:443/")?.value)
        assertEquals("http://[::ffff:7f00:1]", BrowserOrigin.parse("http://[::ffff:127.0.0.1]/")?.value)
        assertEquals("http://example.test:8080", BrowserOrigin.fromExceptionInput("Example.TEST:8080")?.value)
        assertEquals("http://127.0.0.1", BrowserOrigin.parse("http://127.0.0.1.:80/")?.value)
        assertNull(BrowserOrigin.fromExceptionInput("user@example.test"))
        assertNull(BrowserOrigin.parse("http://127.1/"))
        assertNull(BrowserOrigin.parse("http://0x7f000001/"))
    }

    @Test
    fun rejectsUnusableOrAmbiguousExceptionAddresses() {
        val invalid = listOf("", "file:///tmp/file", "about:blank", "https:example.test", "http:///missing.test",
            "http://user@example.test", "http://example.test@other.test", "http://example%2etest",
            "http://example.test:", "http://example.test:0", "http://example.test:65536", "http://example.test:-1",
            "http://example.test\\@other.test", "http://.example.test", "http://foo..example.test", "http://[fe80::1%25eth0]",
            "https://device.3rd-floor", "https://device.42-test", "https://device.0xg")
        invalid.forEach { url -> assertNull(url, BrowserOrigin.parse(url)) }
    }

    @Test fun internationalizedOriginsRetainNontransitionalIdentityAndLiteralAsciiChoices() {
        val unicode = checkNotNull(BrowserOrigin.parse("https://straße.test:443/page") { host ->
            assertEquals("straße.test", host)
            "xn--strae-oqa.test"
        })
        assertEquals("https://xn--strae-oqa.test", unicode.value)
        val ascii = BrowserOrigin.parse("https://strasse.test")!!
        assertFalse(unicode == ascii)
        val storage = MemoryPreferenceStorage()
        val preferences = BrowserPreferences(storage)
        val key = BrowserPreferences.permissionExceptions(SitePermission.CAMERA)
        preferences.update(key) { it.set(unicode, PermissionState.ON).set(ascii, PermissionState.OFF) }
        assertEquals(mapOf(unicode to PermissionState.ON, ascii to PermissionState.OFF),
            BrowserPreferences(storage)[key].entries)
        assertNull(BrowserOrigin.parse("https://straße.test") { null })
    }

    @Test fun unsupportedPersistedHostsCannotReachPermissionObserversOrReturnAfterReopen() {
        val permission = BrowserPreferences.permissionExceptions(SitePermission.CAMERA)
        val storage = MemoryPreferenceStorage(mapOf(
            BrowserPreferences.SchemaId to BrowserPreferences.SchemaVersion,
            BrowserPreferences.TrackingExceptions.storageId to setOf("https://device.3rd-floor", "https://fixture.test"),
            BrowserPreferences.HttpsOnlyExceptions.storageId to setOf("http://device.3rd-floor", "http://fixture.test"),
            permission.storageId to setOf("https://device.3rd-floor\tON", "https://fixture.test\tOFF"),
        ))
        repeat(2) {
            val preferences = BrowserPreferences(storage)
            assertEquals(setOf("https://fixture.test"), preferences[BrowserPreferences.TrackingExceptions].origins.map { it.value }.toSet())
            assertEquals(setOf("http://fixture.test"), preferences[BrowserPreferences.HttpsOnlyExceptions].origins.map { it.value }.toSet())
            assertEquals(mapOf(BrowserOrigin.parse("https://fixture.test")!! to PermissionState.OFF), preferences[permission].entries)
        }
    }

    @Test
    fun removingAnExceptionPersistsAndUndoRestoresOnlyThatOrigin() {
        val host = checkNotNull(BrowserOrigin.parse("http://host.test/"))
        val second = checkNotNull(BrowserOrigin.parse("http://host.test:8080/"))
        val https = checkNotNull(BrowserOrigin.parse("https://host.test/"))
        val storage = MemoryPreferenceStorage()
        val preferences = BrowserPreferences(storage)
        val key = BrowserPreferences.HttpsOnlyExceptions
        preferences.update(key) { it.add(host).add(second).add(https) }
        assertEquals(setOf(host, second), preferences[key].origins)
        preferences.update(key) { it.add(checkNotNull(BrowserOrigin.parse("http://HOST.TEST:80/page"))) }
        assertEquals(setOf(host, second), preferences[key].origins)
        val undo = checkNotNull(preferences.update(key) { it.remove(host) })
        assertEquals(setOf(second), BrowserPreferences(storage)[key].origins)
        assertTrue(undo.undo())
        assertEquals(setOf(host, second), BrowserPreferences(storage)[key].origins)
    }

    @Test
    fun permissionOverridesRemainSeparatedByPermissionAndOrigin() {
        val homepage = checkNotNull(BrowserOrigin.parse("https://fixture.test/"))
        val otherSocket = checkNotNull(BrowserOrigin.parse("https://fixture.test:4999/"))
        val storage = MemoryPreferenceStorage()
        val preferences = BrowserPreferences(storage)
        val camera = BrowserPreferences.permissionExceptions(SitePermission.CAMERA)
        val microphone = BrowserPreferences.permissionExceptions(SitePermission.MICROPHONE)
        preferences.update(camera) { it.set(homepage, PermissionState.OFF).set(otherSocket, PermissionState.ASK) }
        preferences.update(microphone) { it.set(homepage, PermissionState.ON) }
        val reopened = BrowserPreferences(storage)
        assertEquals(mapOf(homepage to PermissionState.OFF, otherSocket to PermissionState.ASK), reopened[camera].entries)
        assertEquals(mapOf(homepage to PermissionState.ON), reopened[microphone].entries)
    }
}
