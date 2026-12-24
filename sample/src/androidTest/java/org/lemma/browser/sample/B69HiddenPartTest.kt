// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.test.InstrumentationTestCase
import androidx.room.Room
import org.lemma.browser.shell.history.HiddenPart
import org.lemma.browser.shell.history.HistoryDatabase
import java.util.UUID

/** A real close and reopen, with the same structural path used on two independent sites. */
@Suppress("DEPRECATION")
class B69HiddenPartTest : InstrumentationTestCase() {
    fun testReturningToAPageAndBringingBackASiteLeavesTheOtherSiteAlone() {
        val context = instrumentation.targetContext
        val name = "b69-parts-" + UUID.randomUUID() + ".db"
        fun open() = Room.databaseBuilder(context, HistoryDatabase::class.java, name).build()
        val first = "https://recipes.invalid"
        val other = "https://other.invalid"
        val path = "MAIN:0:1/FORM:0:2"
        var db = open()
        try {
            val store = db.history()
            store.writePart(HiddenPart(first, "soups", path, 10))
            store.writePart(HiddenPart(first, "fruit", path, 10))
            assertEquals(0, store.hiddenPartsOnSite(other))
            store.writePart(HiddenPart(other, "soups", path, 10))
            db.close()
            db = open()
            val reopened = db.history()
            assertEquals(path, reopened.hiddenParts(first, "soups").single().path)
            assertTrue(reopened.hiddenParts(first, "bread").isEmpty())
            assertEquals(2, reopened.hiddenPartsOnSite(first))
            assertEquals(2, reopened.revealPartsOnSite(first))
            assertTrue(reopened.hiddenParts(first, "soups").isEmpty())
            assertTrue(reopened.hiddenParts(first, "fruit").isEmpty())
            assertEquals(path, reopened.hiddenParts(other, "soups").single().path)
            reopened.revealPart(other, "soups", path)
            assertEquals(0, reopened.hiddenPartsOnSite(other))
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }
}
