// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.tabs

import androidx.sqlite.db.SupportSQLiteDatabase
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TabMigrationTest {
    @Test fun migrationCreatesExactlyTheNewTablesInTheExportedSchema() {
        val previous = export(1)
        val next = export(2)
        val before = tables(previous)
        val after = tables(next)
        assertTrue(previous.contains(TabDatabase.V1_IDENTITY))
        assertEquals(mapOf("tab_snapshot" to TabDatabase.STATUS_V1, "open_tabs" to TabDatabase.OPEN_TABS_V1), before)
        assertEquals(before, after.filterKeys(before::containsKey))

        val executed = mutableListOf<String>()
        val sqlite = SupportSQLiteDatabase::class.java
        val db = sqlite.cast(Proxy.newProxyInstance(sqlite.classLoader, arrayOf(sqlite)) { _, method, arguments ->
            check(method.name == "execSQL" && arguments.size == 1)
            executed += arguments[0] as String
            null
        })
        val migration = TabDatabase.MIGRATION_1_2
        assertEquals(1, migration.startVersion)
        assertEquals(2, migration.endVersion)
        migration.migrate(db)

        val addedTables = after.filterKeys { it !in before }
        assertEquals(setOf("tab_details", "tab_groups", "recently_closed_tabs"), addedTables.keys)
        assertEquals(addedTables.values.toList(), executed.dropLast(1))
        assertEquals(TabDatabase.INITIAL_DETAILS, executed.last())
        assertTrue(executed.last().startsWith("INSERT INTO `tab_details`"))
        assertTrue(executed.last().endsWith("FROM `open_tabs`"))
    }

    @Test fun versionThreePreservesEveryVersionTwoColumnAndAddsOnlyTheFourDefaults() {
        val before = tables(export(2))
        val after = tables(export(3))
        val migration = TabDatabase.MIGRATION_2_3
        assertEquals(2, migration.startVersion)
        assertEquals(3, migration.endVersion)
        val expected = linkedMapOf(
            "tab_details" to listOf("`putAwayAt` INTEGER"),
            "tab_groups" to listOf("`putAwayAt` INTEGER", "`madeAt` INTEGER", "`fromTrail` INTEGER NOT NULL DEFAULT 0"),
        )
        val executed = mutableListOf<String>()
        val sqlite = SupportSQLiteDatabase::class.java
        migration.migrate(sqlite.cast(Proxy.newProxyInstance(sqlite.classLoader, arrayOf(sqlite)) { _, method, arguments ->
            check(method.name == "execSQL" && arguments.size == 1)
            executed += arguments[0] as String
            null
        }))
        assertEquals(expected.flatMap { (table, additions) ->
            additions.map { column -> "ALTER TABLE `$table` ADD COLUMN $column" }
        }, executed)
        assertEquals(before.keys, after.keys)
        for ((name, sql) in before) {
            val additions = expected[name].orEmpty().joinToString("") { "$it, " }
            assertEquals(sql.replace("PRIMARY KEY", additions + "PRIMARY KEY"), after[name])
        }
    }

    @Test fun versionFourAddsOnlyReadingSettingsAndFindings() {
        val before = tables(export(3))
        assertEquals(4, TabDatabase.VERSION)
        val after = tables(export(TabDatabase.VERSION))
        assertEquals(before, after.filterKeys(before::containsKey))
        val added = after.filterKeys { it !in before }
        assertEquals(setOf("group_reading", "group_reading_page"), added.keys)
        val migration = TabDatabase.MIGRATION_3_4
        assertEquals(3, migration.startVersion)
        assertEquals(TabDatabase.VERSION, migration.endVersion)
        val executed = mutableListOf<String>()
        val sqlite = SupportSQLiteDatabase::class.java
        migration.migrate(sqlite.cast(Proxy.newProxyInstance(sqlite.classLoader, arrayOf(sqlite)) { _, method, arguments ->
            check(method.name == "execSQL" && arguments.size == 1)
            executed += arguments[0] as String
            null
        }))
        assertEquals(added.values.toList(), executed)
    }

    private fun tables(schema: String): Map<String, String> = ENTITY.findAll(schema).associate { match ->
        val (name, template) = match.destructured
        name to template.replace("\${TABLE_NAME}", name)
    }

    private fun export(version: Int): String = checkNotNull(javaClass.getResourceAsStream(
        "/org.lemma.browser.shell.tabs.TabDatabase/$version.json",
    )) { "Missing exported Room schema version $version" }.bufferedReader().use { it.readText() }

    private companion object {
        val ENTITY = Regex("""["]tableName["]:\s*["]([^"]+)["],\s*["]createSql["]:\s*["]([^"]+)["]""")
    }
}
