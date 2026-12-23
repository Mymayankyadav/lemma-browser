// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import org.junit.Assert.*
import org.junit.Test

class HiddenBoxTest {
    private val site = checkNotNull(PartScope.at("https://recipes.invalid/soups/dal?portion=2#steps"))
    private val fruit = checkNotNull(PartScope.at("https://recipes.invalid/fruit/pie"))
    private val other = checkNotNull(PartScope.at("https://other.invalid/soups/dal"))
    private val path = "MAIN:0:1/FORM:0:2"

    @Test fun noFileQueryFragmentOrDeeperFolderBecomesPartOfTheRule() {
        assertEquals("soups", site.folder)
        assertEquals("https://recipes.invalid", site.site)
        assertEquals(site, PartScope.at("https://RECIPES.invalid:443/soups/curry/step1"))
        assertEquals("", PartScope.at("https://recipes.invalid/owner-file?key=7")?.folder)
        assertNotEquals(site, PartScope.at("https://recipes.invalid:8443/soups/dal"))
        assertNotEquals(site, PartScope.at("http://recipes.invalid/soups/dal"))
        assertNull(PartScope.at("file:///soups/dal"))
        assertNull(PartScope.at("https://user@recipes.invalid/soups/dal"))
    }

    @Test fun onlyStructuralPathsOfAtMostFiveStepsCanBeReplayed() {
        assertTrue(PartScope.valid(path))
        assertTrue(PartScope.valid("@DIV:29:40/DIV:1:2/MENU:0:2/SPAN:1:2/P:0:1"))
        listOf("BODY", "DIV:0:0", "form", "@DIV:0:1", "DIV:0:1/@P:0:2", "MAIN:0:1/FORM:1:1",
            "DIV:1:2/DIV:1:2/DIV:1:2/DIV:1:2/DIV:1:2/P:0:1", "P:0:1/", "FORM:0:1#entry",
            "https://recipes.invalid/", "MAIN:0:1/FIELD:0:100000").forEach { assertFalse(it, PartScope.valid(it)) }
    }

    @Test fun privateRulesSurviveReloadInsideOnlyOnePageAndCloseWithIt() {
        val page = PageParts()
        page.set(site, path, true)
        assertEquals(listOf(path), page.onPage(checkNotNull(PartScope.at("https://recipes.invalid/soups/dal"))))
        assertTrue(page.onPage(other).isEmpty())
        assertTrue(page.onPage(fruit).isEmpty())
        assertTrue(PageParts().onPage(site).isEmpty())
        page.close()
        assertTrue(page.onPage(site).isEmpty())
    }

    @Test fun undoIsExactAndSiteActionClearsAllItsFoldersButNoOtherSite() {
        val page = PageParts()
        for (scope in listOf(site, fruit, other)) page.set(scope, path, true)
        page.set(site, path, true)
        assertEquals(2, page.count(site.site))
        page.set(site, path, false)
        assertEquals(1, page.count(site.site))
        assertEquals(listOf(path), page.onPage(fruit))
        page.set(site, path, true)
        page.bringBack(site.site)
        assertEquals(0, page.count(site.site))
        assertEquals(listOf(path), page.onPage(other))
    }

    @Test fun onlyABoxThatMeetsTheVisibleDocumentCanBeChosen() {
        val view = HiddenBox(path, 0f, -.5f, .9f, .45f, false, true)
        assertTrue(view.valid())
        assertFalse(view.copy(top = Float.NaN).valid())
        assertFalse(view.copy(top = -.8f, bottom = -.3f).valid())
        assertFalse(view.copy(left = 1f, right = 2f).valid())
        assertFalse(view.copy(left = .91f).valid())
        assertFalse(view.copy(path = "input").valid())
    }
}
