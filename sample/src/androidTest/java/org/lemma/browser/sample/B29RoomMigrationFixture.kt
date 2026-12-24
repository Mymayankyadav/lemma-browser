// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertTrue
import org.json.JSONObject
import org.lemma.browser.shell.tabs.TabDatabase

/** Builds the exported v1 database and lets the generated Room implementation migrate and validate it. */
object B29RoomMigrationFixture {
    @JvmStatic fun run(instrumentation: Instrumentation) {
        val context = instrumentation.targetContext
        upgradeFilledV2(instrumentation)
        upgradeFilledV3(instrumentation)
        val name = "b29-migration-fixture.db"
        context.deleteDatabase(name)
        try {
            val schema = instrumentation.context.assets.open(
                "org.lemma.browser.shell.tabs.TabDatabase/1.json",
            ).bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
            val file = context.getDatabasePath(name)
            check(file.parentFile?.mkdirs() == true || file.parentFile?.isDirectory == true)
            SQLiteDatabase.openOrCreateDatabase(file, null).use { legacy ->
                val entities = schema.getJSONArray("entities")
                for (index in 0 until entities.length()) {
                    val entity = entities.getJSONObject(index)
                    legacy.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", entity.getString("tableName")))
                }
                val setup = schema.getJSONArray("setupQueries")
                for (index in 0 until setup.length()) legacy.execSQL(setup.getString(index))
                legacy.execSQL("INSERT INTO tab_snapshot(singleton, revision, selected) VALUES(1, 9, ?)", arrayOf(SECOND))
                legacy.execSQL("INSERT INTO open_tabs(id, address, position) VALUES(?, ?, 0)",
                    arrayOf(FIRST, "https://one.example.invalid/article"))
                legacy.execSQL("INSERT INTO open_tabs(id, address, position) VALUES(?, ?, 1)",
                    arrayOf(SECOND, "https://two.example.invalid/article"))
                legacy.version = 1
            }
            var database = Room.databaseBuilder(context, TabDatabase::class.java, name)
                .addMigrations(TabDatabase.MIGRATION_1_2, TabDatabase.MIGRATION_2_3, TabDatabase.MIGRATION_3_4).build()
            try {
                // Opening the generated DAO forces Room's schema validation after migration.
                assertEquals(listOf(FIRST, SECOND), database.snapshot().tabs().map { it.id })
                assertEquals(SECOND, database.snapshot().status()!!.selected)
                assertEquals(9L, database.snapshot().status()!!.revision)
                assertEquals(listOf("https://one.example.invalid/article", "https://two.example.invalid/article"),
                    database.snapshot().tabs().map { it.address })
                assertTrue(database.snapshot().groups().isEmpty())
                assertTrue("The migration fixture must run the generated Room database", database.javaClass.name.endsWith("_Impl"))
                assertEquals(4, database.openHelper.writableDatabase.version)
                database.snapshot().putGroups(listOf(TabDatabase.Group("fixture-group", "Fixture study", "blue", "claude", true, 0)))
            } finally { database.close() }
            database = Room.databaseBuilder(context, TabDatabase::class.java, name)
                .addMigrations(TabDatabase.MIGRATION_1_2, TabDatabase.MIGRATION_2_3, TabDatabase.MIGRATION_3_4).build()
            try {
                assertEquals("Fixture study", database.snapshot().groups().single().name)
                assertEquals("claude", database.snapshot().groups().single().badge)
                assertEquals(listOf(FIRST, SECOND), database.snapshot().tabs().map { it.id })
            } finally { database.close() }
        } finally { context.deleteDatabase(name) }
    }

    private fun upgradeFilledV2(instrumentation: Instrumentation) {
        val context = instrumentation.targetContext
        val name = "b69-filled-tabs-v2.db"
        context.deleteDatabase(name)
        try {
            val schema = instrumentation.context.assets.open(
                "org.lemma.browser.shell.tabs.TabDatabase/2.json",
            ).bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
            assertEquals(2, schema.getInt("version"))
            assertEquals("3503456439187c33083b522831f1204b", schema.getString("identityHash"))
            val file = context.getDatabasePath(name)
            check(file.parentFile?.mkdirs() == true || file.parentFile?.isDirectory == true)
            SQLiteDatabase.openOrCreateDatabase(file, null).use { legacy ->
                val entities = schema.getJSONArray("entities")
                for (index in 0 until entities.length()) {
                    val entity = entities.getJSONObject(index)
                    legacy.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", entity.getString("tableName")))
                }
                val setup = schema.getJSONArray("setupQueries")
                for (index in 0 until setup.length()) legacy.execSQL(setup.getString(index))
                legacy.execSQL("INSERT INTO tab_snapshot VALUES(1, 12, ?)", arrayOf(FIRST))
                legacy.execSQL("INSERT INTO open_tabs VALUES(?, 'https://one.invalid/', 0)", arrayOf(FIRST))
                legacy.execSQL("INSERT INTO tab_details VALUES(?, 'A page', 75, 1, 'group')", arrayOf(FIRST))
                legacy.execSQL("INSERT INTO tab_groups VALUES('group', 'My group', 'PINK', 'badge', 0, 0)")
                legacy.execSQL("INSERT INTO recently_closed_tabs VALUES('last', 0, 'preserved')")
                legacy.version = 2
            }
            repeat(2) {
                val database = Room.databaseBuilder(context, TabDatabase::class.java, name)
                    .addMigrations(TabDatabase.MIGRATION_1_2, TabDatabase.MIGRATION_2_3, TabDatabase.MIGRATION_3_4).build()
                try {
                    val rows = database.snapshot()
                    assertEquals(4, database.openHelper.writableDatabase.version)
                    assertEquals(12L, rows.status()!!.revision)
                    assertEquals(FIRST, rows.status()!!.selected)
                    assertEquals("https://one.invalid/", rows.tabs().single().address)
                    val tab = rows.details().single()
                    assertTrue(tab.pinned)
                    assertEquals(75L, tab.lastTouchedAt)
                    assertEquals("A page", tab.title)
                    assertEquals("group", tab.groupId)
                    assertTrue(tab.putAwayAt == null)
                    val group = rows.groups().single()
                    assertEquals("My group", group.name)
                    assertEquals("PINK", group.colour)
                    assertEquals("badge", group.badge)
                    assertTrue(!group.collapsed && group.madeAt == null && group.putAwayAt == null && !group.fromTrail)
                    assertEquals("preserved", rows.recent().single().payload)
                } finally { database.close() }
            }
        } finally { context.deleteDatabase(name) }
    }

    private fun upgradeFilledV3(instrumentation: Instrumentation) {
        val context = instrumentation.targetContext
        val name = "b69-filled-tabs-v3.db"
        context.deleteDatabase(name)
        try {
            val schema = instrumentation.context.assets.open("org.lemma.browser.shell.tabs.TabDatabase/3.json")
                .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
            assertEquals(3, schema.getInt("version"))
            assertEquals("32199a8e8981326221777b2ebe1ffad9", schema.getString("identityHash"))
            val file = context.getDatabasePath(name)
            check(file.parentFile?.mkdirs() == true || file.parentFile?.isDirectory == true)
            SQLiteDatabase.openOrCreateDatabase(file, null).use { legacy ->
                val tables = schema.getJSONArray("entities")
                for (i in 0 until tables.length()) {
                    val table = tables.getJSONObject(i)
                    legacy.execSQL(table.getString("createSql").replace("\${TABLE_NAME}", table.getString("tableName")))
                }
                val setup = schema.getJSONArray("setupQueries")
                for (i in 0 until setup.length()) legacy.execSQL(setup.getString(i))
                legacy.execSQL("INSERT INTO tab_snapshot VALUES(1, 42, ?)", arrayOf(FIRST))
                legacy.execSQL("INSERT INTO open_tabs VALUES(?, 'https://one.invalid/', 0)", arrayOf(FIRST))
                legacy.execSQL("INSERT INTO tab_details VALUES(?, 'Page', 75, 0, 'group', 22)", arrayOf(FIRST))
                legacy.execSQL("INSERT INTO tab_groups VALUES('group', 'Reading', 'TEAL', NULL, 0, 0, 22, 11, 1)")
                legacy.execSQL("INSERT INTO recently_closed_tabs VALUES('last', 0, 'preserved')")
                legacy.version = 3
            }
            repeat(2) { pass ->
                val db = Room.databaseBuilder(context, TabDatabase::class.java, name)
                    .addMigrations(TabDatabase.MIGRATION_3_4).build()
                try {
                    val dao = db.snapshot()
                    assertEquals(42L, dao.status()!!.revision)
                    assertEquals(4, db.openHelper.writableDatabase.version)
                    assertEquals(FIRST, dao.tabs().single().id)
                    assertEquals(22L, dao.details().single().putAwayAt!!)
                    assertTrue(dao.groups().single().let { it.fromTrail && it.madeAt == 11L && it.putAwayAt == 22L })
                    assertEquals("preserved", dao.recent().single().payload)
                    if (pass == 0) {
                        assertTrue(dao.reading("group") == null && dao.readings("group").isEmpty())
                        dao.configure(TabDatabase.Reading("group", "date", null, true, 1, 480, true))
                        dao.record((1L..28L).flatMap { time -> (0..1).map { position ->
                            TabDatabase.Finding("group", time, position, "https://one.invalid/$position", "Page",
                                "date", null, "2027-01-15", "found", null)
                        } })
                        dao.trimReadings("group")
                    }
                    assertTrue(dao.reading("group")!!.enabled)
                    val history = dao.readings("group")
                    assertEquals(52, history.size)
                    assertEquals(28L, history.first().readAt)
                    assertEquals(3L, history.last().readAt)
                    if (pass == 1) {
                        dao.clearGroups()
                        dao.removeSchedules()
                        dao.removeFindings()
                        assertTrue(dao.reading("group") == null && dao.readings("group").isEmpty())
                    }
                } finally { db.close() }
            }
        } finally { context.deleteDatabase(name) }
    }

    private const val FIRST = "00000000-0000-0000-0000-000000000001"
    private const val SECOND = "00000000-0000-0000-0000-000000000002"
}
