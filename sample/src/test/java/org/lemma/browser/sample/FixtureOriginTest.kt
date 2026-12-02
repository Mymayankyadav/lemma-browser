/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
package org.lemma.browser.sample

import java.net.URI
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.w3c.dom.Element

class FixtureOriginTest {
    @Test fun relativeBookLinkStaysOnTheEmulatorFixtureOrigin() {
        val catalogue = URI(CATALOGUE)
        assertEquals(URI("http://127.0.0.1:8765/book.html"), catalogue.resolve("book.html"))
        assertNull(catalogue.userInfo)
    }

    @Test fun cleartextExceptionMatchesOnlyTheFixtureHost() {
        val policy = requireNotNull(javaClass.getResourceAsStream("/network_security_config.xml")).use {
            DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it)
        }
        val base = policy.getElementsByTagName("base-config").item(0) as Element
        val domains = policy.getElementsByTagName("domain")
        assertEquals("false", base.getAttribute("cleartextTrafficPermitted"))
        assertEquals(1, domains.length)
        val fixture = domains.item(0) as Element
        assertEquals(URI(CATALOGUE).host, fixture.textContent)
        assertEquals("false", fixture.getAttribute("includeSubdomains"))
        assertEquals("true", (fixture.parentNode as Element).getAttribute("cleartextTrafficPermitted"))
    }
}
