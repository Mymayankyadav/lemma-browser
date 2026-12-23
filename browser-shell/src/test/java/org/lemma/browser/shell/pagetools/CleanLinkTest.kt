// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class CleanLinkTest {
    @Test fun twentySyntheticAddressesRemoveTheNamedParameters() {
        val cases = listOf(
            "https://one.example/a?utm_source=letter" to "https://one.example/a",
            "https://two.example/a?fbclid=1&q=two" to "https://two.example/a?q=two",
            "http://three.example/a?q=three&gclid=2" to "http://three.example/a?q=three",
            "https://four.example/a?dclid=3#part" to "https://four.example/a#part",
            "https://five.example/a?a=1&gbraid=4&b=2" to "https://five.example/a?a=1&b=2",
            "https://six.example/a?wbraid" to "https://six.example/a",
            "https://seven.example/a?msclkid=&q=seven" to "https://seven.example/a?q=seven",
            "https://eight.example/a?mc_cid=8&q=a%20b" to "https://eight.example/a?q=a%20b",
            "https://nine.example/a?q=a+b&mc_eid=9" to "https://nine.example/a?q=a+b",
            "https://ten.example/a?igshid=10&x=%2F" to "https://ten.example/a?x=%2F",
            "https://eleven.example/a?ref_src=11#" to "https://eleven.example/a#",
            "https://twelve.example/a?a=&ref_url=12" to "https://twelve.example/a?a=",
            "https://thirteen.example/a?_hsenc=13&same=1&same=2" to "https://thirteen.example/a?same=1&same=2",
            "https://fourteen.example/a?_hsmi=14&x=one=two" to "https://fourteen.example/a?x=one=two",
            "https://fifteen.example/a?mkt_tok=15&x=a?b" to "https://fifteen.example/a?x=a?b",
            "https://sixteen.example/a?yclid=16&ref=friend" to "https://sixteen.example/a?ref=friend",
            "https://seventeen.example/a?twclid=17&x=0#kept" to "https://seventeen.example/a?x=0#kept",
            "https://eighteen.example/a?x=18&ttclid=18" to "https://eighteen.example/a?x=18",
            "https://nineteen.example/a?li_fat_id=19" to "https://nineteen.example/a",
            "https://twenty.example/a?vero_id=20&yes" to "https://twenty.example/a?yes",
        )
        assertEquals(20, cases.size)
        cases.forEach { (original, expected) -> assertEquals(original, expected, CleanLink.withoutTracking(original)) }
    }

    @Test fun unchangedAddressesRemainLetterForLetterTheSame() {
        val cases = listOf(
            "https://Example.example:443/a%2fb?x=%2F+%20&ref=friend#",
            "https://plain.example/", "http://plain.example/a?", "https://plain.example/a?&&",
            "https://plain.example/a?name=utm_source%3Dvalue&notutm_source=1",
            "https://plain.example/a#utm_source=value", "https://plain.example/a?utm=1",
            "https://plain.example/a?referrer=kept&source=kept&fbclid_extra=kept",
        )
        cases.forEach { assertSame(it, CleanLink.withoutTracking(it)) }
    }

    @Test fun repeatedAndEncodedKeysAreRemovedWithoutDecodingOtherParts() {
        val original = "https://same.example/a?%75tm_source=one&x=a%26utm_source%3Db&UTM_MEDIUM=two&gclid=3&gclid=4&x=%2f%2F"
        assertEquals("https://same.example/a?x=a%26utm_source%3Db&x=%2f%2F", CleanLink.withoutTracking(original))
        assertEquals("https://same.example/a", CleanLink.withoutTracking("https://same.example/a?gclid=x&"))
        assertEquals("https://same.example/a", CleanLink.withoutTracking("https://same.example/a?gclid=x&&"))
        assertEquals("https://same.example/a?utm+source=kept", CleanLink.withoutTracking("https://same.example/a?utm+source=kept&gclid=x"))
        assertEquals("https://same.example/a?%2575tm_source=kept", CleanLink.withoutTracking("https://same.example/a?%2575tm_source=kept&gclid=x"))
    }

    @Test fun pathAuthorityFragmentAndNonAsciiSpellingAreNotNormalised() {
        assertEquals("HTTPS://Name.example:443/UP%2flow?a=b#utm_source=kept",
            CleanLink.withoutTracking("HTTPS://Name.example:443/UP%2flow?gclid=x&a=b#utm_source=kept"))
        assertEquals("https://例え.テスト/é?a=é#片", CleanLink.withoutTracking("https://例え.テスト/é?utm_source=x&a=é#片"))
        assertEquals("https://name:word@example.test/a?x=1", CleanLink.withoutTracking("https://name:word@example.test/a?x=1&gclid=x"))
    }

    @Test fun malformedRelativeAndNonWebAddressesAreUntouched() {
        listOf("not a url?utm_source=x", "https://example.test/%zz?utm_source=x", "/a?utm_source=x",
            "//example.test/a?utm_source=x", "https:a?utm_source=x", "mailto:a@example.test?utm_source=x",
            "about:reader?utm_source=x", "file:///a?gclid=x").forEach { assertSame(it, CleanLink.withoutTracking(it)) }
    }
}
