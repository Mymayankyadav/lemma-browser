// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.lemma.browser.shell.tabs.TabDatabase
import org.lemma.browser.shell.profiles.PersonalProfileRecords
import org.lemma.browser.shell.profiles.decodePersonalProfile
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.concurrent.Callable

internal fun PersonalTabStore.Companion.personal(context: Context, startPage: String): PersonalTabStore {
    val app = context.applicationContext
    val file = File(app.noBackupFilesDir, LEGACY_FILE_NAME)
    val database = File(app.noBackupFilesDir, TabDatabase.FILE_NAME)
    val identities = PersonalProfileRecords(app)
    val restoreIdentity: (PersonalSwitchRecovery) -> Unit = { recovery ->
        identities.write(recovery.tab.id, checkNotNull(decodePersonalProfile(recovery.profileRecord)))
    }
    val legacy = PersonalTabStore(file, startPage, restoreSwitchProfile = restoreIdentity)
    return PersonalTabStore(file, startPage, PersonalRoomTabStore(app, database, legacy), restoreIdentity)
}

internal class PersonalRoomTabStore(
    private val app: Context,
    private val file: File,
    private val legacy: PersonalTabStore,
) : PersonalTabStore.Persistence {
    private var room: TabDatabase? = null

    fun database(): TabDatabase = room ?: run {
        if (!file.exists()) legacy.load()?.let(::seedVersionOne)
        // ManualTabs publishes a change once this bounded local transaction commits, as in the B7 store.
        Room.databaseBuilder(app, TabDatabase::class.java, file.absolutePath)
            .addMigrations(TabDatabase.MIGRATION_1_2, TabDatabase.MIGRATION_2_3, TabDatabase.MIGRATION_3_4)
            .allowMainThreadQueries()
            .build().also { room = it }
    }

    private fun seedVersionOne(snapshot: TabSnapshot) {
        val temporary = File.createTempFile(file.name, ".pending", file.parentFile)
        try {
            SQLiteDatabase.openOrCreateDatabase(temporary, null).use { db ->
                db.beginTransaction()
                try {
                    db.execSQL(TabDatabase.STATUS_V1)
                    db.execSQL(TabDatabase.OPEN_TABS_V1)
                    db.execSQL("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)")
                    db.execSQL("INSERT INTO room_master_table VALUES (42, ?)", arrayOf(TabDatabase.V1_IDENTITY))
                    db.execSQL("INSERT INTO tab_snapshot VALUES (1, ?, ?)",
                        arrayOf<Any?>(snapshot.revision, snapshot.selected))
                    snapshot.tabs.forEachIndexed { position, tab ->
                        db.execSQL("INSERT INTO open_tabs VALUES (?, ?, ?)", arrayOf<Any?>(tab.id, tab.address, position))
                    }
                    db.version = 1
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            Files.move(temporary.toPath(), file.toPath(), ATOMIC_MOVE)
        } finally {
            temporary.delete()
        }
    }

    override fun load(): TabSnapshot? = transaction {
        val dao = snapshot()
        val status = dao.status() ?: return@transaction null
        val parked = mutableListOf<StoredAway<ManualTab>>()
        val parkedGroups = mutableListOf<StoredAway<TabGroup>>()
        val groups = dao.groups().mapIndexedNotNull { position, row ->
            val group = TabGroup(row.id, row.name, colour(row.colour), row.badge, row.collapsed, row.madeAt, row.fromTrail)
            val at = row.putAwayAt
            if (at == null) group else {
                parkedGroups.add(StoredAway(group, position, at))
                null
            }
        }
        val details = dao.details().associateBy { it.id }
        val tabs = dao.tabs().mapIndexedNotNull { position, tab ->
            val detail = details[tab.id]
            val page = ManualTab(tab.id, tab.address, detail?.title.orEmpty(), detail?.lastTouchedAt ?: 0L,
                detail?.pinned ?: false, detail?.groupId)
            val at = detail?.putAwayAt
            if (at == null) page else {
                parked.add(StoredAway(page, position, at))
                null
            }
        }
        if (tabs.isEmpty()) throw IOException("The personal tab snapshot has no open tabs")
        val selected = status.selected.takeIf { id -> tabs.any { it.id == id } } ?: tabs.first().id
        val recent = dao.recent()
        val pending = recent.filter { it.id.startsWith(PERSONAL_SWITCH_ROW_PREFIX) }
        if (pending.size > 1) throw IOException("Ambiguous Personal switch recovery")
        val recovery = pending.singleOrNull()?.let { row ->
            readPersonalSwitchRecovery(row.payload).also {
                if (row.id != PERSONAL_SWITCH_ROW_PREFIX + it.admissionId) {
                    throw IOException("Mismatched Personal switch recovery")
                }
            }
        }
        TabSnapshot(status.revision, tabs, selected, groups,
            recent.filterNot { it.id.startsWith(PERSONAL_SWITCH_ROW_PREFIX) }.mapNotNull { readRecent(it) }, recovery, parked, parkedGroups)
    }

    override fun save(previous: TabSnapshot, next: TabSnapshot) = transaction {
        val dao = snapshot()
        if ((dao.status()?.revision ?: 0L) != previous.revision) throw IOException("Stale personal tab snapshot")
        val before = if (previous.revision == 0L) emptyList() else previous.allPages()
        val pages = next.allPages()
        val oldParked = previous.parked.associate { it.value.id to it.putAwayAt }
        val parked = next.parked.associate { it.value.id to it.putAwayAt }
        if (before.map { it.id to it.address } != pages.map { it.id to it.address }) {
            dao.clearTabs()
            dao.putTabs(pages.mapIndexed { position, tab -> TabDatabase.OpenTab(tab.id, tab.address, position) })
        }
        val nextIds = pages.mapTo(mutableSetOf(), ManualTab::id)
        val removed = before.map(ManualTab::id).filterNot(nextIds::contains)
        if (removed.isNotEmpty()) dao.removeDetails(removed)
        val oldDetails = before.associate { it.id to it.copy(address = null) }
        val modified = pages.filter {
            it.copy(address = null) != oldDetails[it.id] || oldParked[it.id] != parked[it.id]
        }
        dao.putDetails(modified.map { TabDatabase.Details(it.id, it.title, it.lastTouchedAt, it.pinned, it.groupId, parked[it.id]) })
        if (previous.groups != next.groups || previous.parkedGroups != next.parkedGroups) {
            val hidden = next.parkedGroups.associate { it.value.id to it.putAwayAt }
            dao.clearGroups()
            dao.putGroups(next.allGroups().mapIndexed { position, group ->
                TabDatabase.Group(group.id, group.name, group.colour.name, group.badge, group.collapsed, position,
                    hidden[group.id], group.madeAt, group.fromTrail)
            })
            // Groups are rewritten on every edit. Prune only once the final membership is durable.
            dao.removeSchedules()
            dao.removeFindings()
        }
        if (previous.recentlyClosed != next.recentlyClosed || previous.switchRecovery != next.switchRecovery) {
            dao.clearRecent()
            val rows = next.recentlyClosed.mapIndexed { position, closed ->
                TabDatabase.Recent(closed.id, position, writeRecent(closed))
            }.toMutableList()
            // A tagged payload in the existing table keeps removal and its recovery
            // atomic. It is excluded from Recently closed and never creates Undo.
            next.switchRecovery?.let { recovery ->
                rows.add(TabDatabase.Recent(PERSONAL_SWITCH_ROW_PREFIX + recovery.admissionId,
                    Int.MAX_VALUE, writePersonalSwitchRecovery(recovery)))
            }
            dao.putRecent(rows)
        }
        dao.putStatus(TabDatabase.Status(1, next.revision, checkNotNull(next.selected)))
    }

    private fun <T> transaction(operation: TabDatabase.() -> T): T = try {
        val db = database()
        db.runInTransaction(Callable { db.operation() })
    } catch (error: RuntimeException) {
        throw IOException("Personal tab storage failed", error)
    }

    override fun close() {
        room?.close()
        room = null
    }
}

private fun colour(raw: String): TabGroupColour = TabGroupColour.entries.firstOrNull { it.name == raw }
    ?: TabGroupColour.GREY

private fun writeRecent(closed: ClosedTabs): String = JSONObject().apply {
    put("closedAt", closed.closedAt)
    put("selected", closed.selected)
    put("replacementId", closed.replacementId)
    put("isGroup", closed.isGroup)
    put("tabs", JSONArray(closed.tabs.zip(closed.positions).map { (tab, position) ->
        JSONObject().apply {
            put("id", tab.id)
            put("address", tab.address)
            put("title", tab.title)
            put("lastTouchedAt", tab.lastTouchedAt)
            put("pinned", tab.pinned)
            put("groupId", tab.groupId)
            put("position", position)
        }
    }))
    put("groups", JSONArray(closed.groups.mapIndexed { index, group ->
        JSONObject().apply {
            put("id", group.id)
            put("name", group.name)
            put("colour", group.colour.name)
            put("badge", group.badge)
            put("collapsed", group.collapsed)
            put("madeAt", group.madeAt)
            put("fromTrail", group.fromTrail)
            put("position", closed.groupPositions.getOrNull(index) ?: Int.MAX_VALUE)
        }
    }))
}.toString()

private fun readRecent(row: TabDatabase.Recent): ClosedTabs? = try {
    val data = JSONObject(row.payload)
    val tabs = data.getJSONArray("tabs").objects()
    val groups = data.getJSONArray("groups").objects()
    ClosedTabs(
        row.id,
        tabs.map { tab ->
            ManualTab(tab.getString("id"), tab.optionalString("address"), tab.getString("title"),
                tab.getLong("lastTouchedAt"), tab.getBoolean("pinned"), tab.optionalString("groupId"))
        },
        groups.map { group ->
            TabGroup(group.getString("id"), group.getString("name"), colour(group.getString("colour")),
                group.optionalString("badge"), group.getBoolean("collapsed"),
                group.optLong("madeAt").takeUnless { group.isNull("madeAt") }, group.optBoolean("fromTrail"))
        },
        tabs.map { it.getInt("position") }, data.optionalString("selected"), data.optionalString("replacementId"),
        data.getBoolean("isGroup"),
        groups.map { it.optInt("position", Int.MAX_VALUE) },
        data.optLong("closedAt").takeUnless { data.isNull("closedAt") },
    )
} catch (_: JSONException) {
    null
}

private fun JSONObject.optionalString(key: String): String? = if (isNull(key)) null else getString(key)

private fun JSONArray.objects(): List<JSONObject> = List(length(), ::getJSONObject)
