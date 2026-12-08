// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpsOnlyExceptionsTest {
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
        assertEquals(BrowserOrigin.parse("http://xn--bcher-kva.test/"), BrowserOrigin.parse("http://BÜCHER.test:80/page"))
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
            "http://example.test\\@other.test", "http://.example.test", "http://foo..example.test", "http://[fe80::1%25eth0]")
        invalid.forEach { url -> assertNull(url, BrowserOrigin.parse(url)) }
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
