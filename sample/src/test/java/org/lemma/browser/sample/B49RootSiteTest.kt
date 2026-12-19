// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import java.net.CookieManager
import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class B49RootSiteTest {
    private val personal = CookieManager()
    private val root = B49RootSite(18080)
    private val catalogue = "http://127.0.0.1:8765/b6"

    private fun seed(url: String, cookie: String) =
        personal.put(URI(url), mapOf("Set-Cookie" to listOf(cookie)))

    private fun header(url: String) =
        personal.get(URI(url), emptyMap())["Cookie"].orEmpty().joinToString("; ")

    @Test fun hostWideSeedWouldContaminateTheExactProfileCheckAcrossPorts() {
        seed("http://127.0.0.1:18080/seed", "oldroot=seed; Path=/")
        seed("$catalogue/seed-personal", "lemma_b6=personal; Path=/b6/; HttpOnly; SameSite=Lax")
        assertEquals(setOf("lemma_b6=personal", "oldroot=seed"), header("$catalogue/read").split("; ").toSet())
    }

    @Test fun personalRootAndCatalogueKeepTheirExactCookiesInTheSameJar() {
        seed("${root.address}/seed", root.seedCookie)
        assertEquals("", header("$catalogue/read"))
        seed("$catalogue/seed-personal", "lemma_b6=personal; Path=/b6/; HttpOnly; SameSite=Lax")
        assertEquals("lemma_b6=personal", header("$catalogue/read"))
        for (path in listOf("/read", "/seed", "/shared", "/popup", "/from-blank", "/media-personal-before")) {
            val url = root.address + path
            assertEquals(path, root.route(URI(url).path))
            assertEquals("${root.storageKey}=seed", header(url))
        }
    }

    @Test fun aNewRootOnTheSamePortDoesNotInheritThePreviousRoot() {
        seed("${root.address}/seed", root.seedCookie)
        val next = B49RootSite(18080)
        assertEquals("", header("${next.address}/read"))
        assertNull(root.route(URI("${next.address}/read").path))
        assertNull(root.route("/seed"))
        assertNull(root.route("/b6/read"))
    }
}
