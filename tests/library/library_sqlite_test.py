# SPDX-License-Identifier: MPL-2.0
"""Execute the production Room migration and DAO SQL with Python's real SQLite.

This is a host check, not a replacement for the Android Room migration fixture.
No SQL implementation is duplicated here: Java string literals are loaded from
HistoryDatabase.java and HistoryDao.java, and v1 is created from its export.
"""
import json
import re
import sqlite3
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
HISTORY = ROOT / "browser-shell/history"
JAVA = HISTORY / "src/main/java/org/lemma/browser/shell/history"
SCHEMAS = HISTORY / "schemas/org.lemma.browser.shell.history.HistoryDatabase"
LITERAL = re.compile(r'"(?:\\.|[^"\\])*"')


def java_strings(expression):
    return "".join(json.loads(token) for token in LITERAL.findall(expression))


def query(method):
    source = (JAVA / "HistoryDao.java").read_text()
    annotations = re.finditer(r"@Query\((.*?)\)\s*(?:@\w+\s+)*[\w<>]+\s+(\w+)\(", source, re.S)
    for annotation in annotations:
        if annotation.group(2) == method:
            expression = annotation.group(1).strip()
            if re.fullmatch(r"[A-Z_]+", expression):
                constant = re.search(r"String\s+" + expression + r"\s*=\s*(.*?);", source, re.S)
                if constant is None:
                    raise AssertionError(f"Missing SQL constant: {expression}")
                expression = constant.group(1)
            return java_strings(expression)
    raise AssertionError(f"Production DAO query not found: {method}")


def migration_sql(name="MIGRATION_1_2"):
    source = (JAVA / "HistoryDatabase.java").read_text()
    body = source.split(name, 1)[1].split("};", 1)[0]
    statements = [java_strings(expression) for expression in re.findall(r"db\.execSQL\((.*?)\);", body, re.S)]
    if not statements:
        raise AssertionError("Production migration was not found")
    return statements


class LibrarySqliteTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.db.row_factory = sqlite3.Row
        schema = json.loads((SCHEMAS / "1.json").read_text())["database"]
        for entity in schema["entities"]:
            self.db.execute(entity["createSql"].replace("${TABLE_NAME}", entity["tableName"]))
            for index in entity.get("indices", []):
                self.db.execute(index["createSql"].replace("${TABLE_NAME}", entity["tableName"]))
        self.db.execute("INSERT INTO history_visits VALUES (?, ?, ?, ?)",
                        ("old-visit", "https://fixture.invalid/kept", "Kept visit", 1))
        self.db.execute("INSERT INTO bookmarks VALUES (?, ?, ?)",
                        ("https://fixture.invalid/bookmark", "Kept bookmark", 2))
        for statement in migration_sql():
            self.db.execute(statement)

    def tearDown(self):
        self.db.close()

    def test_migration_is_additive_and_preserves_v1_data(self):
        for statement in migration_sql():
            self.assertRegex(statement, r"^(ALTER TABLE \w+ ADD COLUMN|CREATE (?:TABLE|INDEX)) ")
        self.assertEqual(("Kept visit", 1), tuple(self.db.execute(
            "SELECT title, visitedAt FROM history_visits WHERE id = 'old-visit'").fetchone()))
        row = self.db.execute("SELECT * FROM bookmarks").fetchone()
        self.assertEqual(("https://fixture.invalid/bookmark", "Kept bookmark", 2),
                         (row["address"], row["title"], row["savedAt"]))
        self.assertEqual("mobile", row["folderId"])
        self.assertIsNone(row["lastOpenedAt"])
        self.assertIsNone(row["targetAddress"])
        self.assertEqual(0, self.db.execute("SELECT count(*) FROM reading_list").fetchone()[0])

    def test_filled_v2_upgrade_retains_data_and_matches_current_schema(self):
        self.db.execute("INSERT INTO bookmark_folders VALUES (?, ?, ?)", ("notes", "Notes", "mobile"))
        self.db.execute("UPDATE bookmarks SET folderId = 'notes'")
        self.db.execute("INSERT INTO reading_list VALUES (?, ?, ?, ?, ?)",
                        ("https://fixture.invalid/article", "Article", 3, 4, "content://fixture/copy"))
        stored = {name: self.db.execute(f"SELECT * FROM {name}").fetchall()
                  for name in ("history_visits", "bookmarks", "bookmark_folders", "reading_list")}
        upgrade = migration_sql("MIGRATION_2_3")
        self.assertEqual(4, len(upgrade))
        for sql in upgrade:
            self.assertRegex(sql, "^CREATE TABLE IF NOT EXISTS ")
            self.db.execute(sql)
        for name, rows in stored.items():
            self.assertTrue(rows)
            self.assertEqual(rows, self.db.execute(f"SELECT * FROM {name}").fetchall())
        schema = json.loads((SCHEMAS / "3.json").read_text())["database"]
        self.assertEqual(3, schema["version"])
        old = json.loads((SCHEMAS / "2.json").read_text())["database"]
        for original in old["entities"]:
            retained = next(item for item in schema["entities"] if item["tableName"] == original["tableName"])
            self.assertEqual(original["createSql"], retained["createSql"])
            self.assertEqual(original.get("indices", []), retained.get("indices", []))
        # The v3 exporter elides the default false for nullable fields.
        expected = set(stored) | {"reading_progress", "kept_out", "site_requests", "hidden_parts"}
        self.assertEqual(expected, {e["tableName"] for e in schema["entities"]})
        for entity in schema["entities"]:
            columns = list(self.db.execute('PRAGMA table_info("' + entity["tableName"] + '")'))
            actual = {c["name"]: (c["type"], bool(c["notnull"])) for c in columns}
            self.assertEqual({f["columnName"]: (f["affinity"], f.get("notNull", False))
                              for f in entity["fields"]}, actual)
            keys = [c["name"] for c in sorted(columns, key=lambda c: c["pk"]) if c["pk"]]
            self.assertEqual(entity["primaryKey"]["columnNames"], keys)
        self.db.executemany("INSERT INTO reading_progress(address,words,percent,firstAt,lastAt) VALUES (?, 300, 50, ?, ?)",
                            (("before", 1, 4), ("overlap", 2, 8), ("within", 5, 6), ("after", 7, 8)))
        self.assertTrue(all(row["scrolled"] is None for row in self.db.execute(query("readingPositions"))))
        self.db.execute("UPDATE reading_progress SET scrolled = 1 WHERE address = 'overlap'")
        self.db.execute("UPDATE reading_progress SET scrolled = 0 WHERE address = 'within'")
        self.assertEqual({"before": None, "overlap": 1, "within": 0, "after": None},
                         {r["address"]: r["scrolled"] for r in self.db.execute(query("readingPositions"))})
        self.db.execute(query("erasePositions"), {"since": 5, "until": 6})
        self.assertEqual(["after", "before"],
                         [row["address"] for row in self.db.execute(query("readingPositions"))])

    def test_only_latest_request_per_site_and_permission_survives(self):
        for sql in migration_sql("MIGRATION_2_3"):
            self.db.execute(sql)
        insert = "INSERT INTO site_requests VALUES (?, ?, ?, 'ON', NULL, 0)"
        self.db.executemany(insert, [("first", "CAMERA", 10), ("first", "CAMERA", 20),
                                     ("second", "CAMERA", 10), ("first", "LOCATION", 10)])
        self.db.execute(query("removeSupersededRequests"))
        self.assertEqual(3, len(self.db.execute(query("recentRequests")).fetchall()))
        for asked in (30, 15):
            self.db.execute(insert, ("first", "CAMERA", asked))
            self.db.execute(query("keepNewestRequest"), {"site": "first", "kind": "CAMERA"})
        rows = self.db.execute(query("recentRequests")).fetchall()
        self.assertEqual({("first", "CAMERA", 30), ("second", "CAMERA", 10), ("first", "LOCATION", 10)},
                         {(r["site"], r["permission"], r["askedAt"]) for r in rows})

    def test_clear_permission_asked_or_used_in_range_and_all(self):
        for sql in migration_sql("MIGRATION_2_3"):
            self.db.execute(sql)
        self.db.executemany("INSERT INTO site_requests VALUES (?, 'CAMERA', ?, 'ON', ?, 0)", [
            ("asked", 100, None), ("used", 7, 200), ("both", 121, 150),
            ("outside", 8, 99), ("newer", 201, None)])
        self.db.execute(query("eraseRequestsInRange"), {"since": 100, "until": 200})
        self.db.execute(query("reportUse"), {"site": "used", "kind": "CAMERA", "asked": 7,
                                             "whenUsed": 220, "minutes": 5})
        self.assertEqual(["newer", "outside"], [r["site"] for r in self.db.execute(query("recentRequests"))])
        self.db.execute(query("eraseSiteRequests"), {"site": "outside"})
        self.assertEqual(["newer"], [r["site"] for r in self.db.execute(query("recentRequests"))])
        self.db.execute(query("eraseRequests"))
        self.assertEqual([], self.db.execute(query("recentRequests")).fetchall())

    def test_daily_counter_applies_an_entire_page_at_once(self):
        for sql in migration_sql("MIGRATION_2_3"):
            self.db.execute(sql)
        self.db.execute("INSERT INTO kept_out VALUES (17, 'TRACKER', 4)")
        self.db.execute(query("markBlocked"), {"day": 17, "kind": "TRACKER", "count": 203})
        row = self.db.execute(query("blockedCounts"), {"first": 17, "last": 17}).fetchone()
        self.assertEqual((17, "TRACKER", 207), tuple(row))

    def test_reading_requires_live_visit_and_home_skips_completed_pages(self):
        for sql in migration_sql("MIGRATION_2_3"):
            self.db.execute(sql)
        url = "https://fixture.invalid/reading"
        self.db.execute("INSERT INTO history_visits VALUES ('read', ?, 'Reading', 20)", (url,))
        self.assertEqual("read", self.db.execute(query("visitForReading"), {"address": url}).fetchone()[0])
        self.assertEqual("read", self.db.execute(query("lastUnfinished")).fetchone()["id"])
        self.db.execute("INSERT INTO reading_progress(address,words,percent,firstAt,lastAt) VALUES (?, 300, 89, 20, 21)", (url,))
        self.assertEqual("read", self.db.execute(query("lastUnfinished")).fetchone()["id"])
        self.db.execute("UPDATE reading_progress SET percent = 90")
        self.assertEqual("old-visit", self.db.execute(query("lastUnfinished")).fetchone()["id"])
        visit = {"address": url, "id": "read"}
        self.assertTrue(self.db.execute(query("hasReadingVisit"), visit).fetchone()[0])
        self.db.execute(query("deleteHistoryInRange"), {"since": 20, "until": 20})
        self.assertFalse(self.db.execute(query("hasReadingVisit"), visit).fetchone()[0])
        self.db.execute("INSERT INTO history_visits VALUES ('new', ?, 'Later', 22)", (url,))
        self.assertFalse(self.db.execute(query("hasReadingVisit"), visit).fetchone()[0])

    def test_migrated_columns_and_indices_match_export(self):
        schema = json.loads((SCHEMAS / "2.json").read_text())["database"]
        self.assertEqual(2, schema["version"])
        for entity in schema["entities"]:
            table = entity["tableName"]
            columns = {row["name"]: row for row in self.db.execute(f'PRAGMA table_info("{table}")')}
            self.assertEqual({field["columnName"] for field in entity["fields"]}, set(columns))
            for field in entity["fields"]:
                column = columns[field["columnName"]]
                self.assertEqual(field["affinity"], column["type"])
                self.assertEqual(field["notNull"], bool(column["notnull"]))
                if "defaultValue" in field:
                    self.assertEqual(field["defaultValue"], column["dflt_value"])
            indices = {row["name"] for row in self.db.execute(f'PRAGMA index_list("{table}")')}
            for index in entity.get("indices", []):
                self.assertIn(index["name"], indices)

    def test_history_range_includes_boundary_milliseconds(self):
        since, until = 1_000_000, 4_600_000
        fixtures = [("before", since - 1), ("boundary", since), ("recent", until - 1),
                    ("now", until), ("future", until + 1)]
        self.db.executemany("INSERT INTO history_visits VALUES (?, ?, ?, ?)",
                            [(name, f"https://fixture.invalid/{name}", name, at) for name, at in fixtures])
        params = {"since": since, "until": until}
        rows = self.db.execute(query("historyInRange"), params).fetchall()
        self.assertEqual({"boundary", "recent", "now"}, {row["id"] for row in rows})
        self.assertEqual(3, self.db.execute(query("deleteHistoryInRange"), params).rowcount)
        self.assertEqual({"old-visit", "before", "future"},
                         {row["id"] for row in self.db.execute("SELECT id FROM history_visits")})
        self.assertEqual(1, self.db.execute("SELECT count(*) FROM bookmarks").fetchone()[0])

    def test_history_undo_restores_exact_rows_without_replacing_newer_data(self):
        removed = self.db.execute(query("visitsById"), {"ids": "old-visit"}).fetchall()
        self.db.execute(query("deleteVisitsById"), {"ids": "old-visit"})
        self.assertEqual(0, self.db.execute("SELECT count(*) FROM history_visits").fetchone()[0])
        # Room's @Insert(onConflict = IGNORE) uses this SQLite conflict mode.
        self.db.executemany("INSERT OR IGNORE INTO history_visits VALUES (?, ?, ?, ?)", [tuple(row) for row in removed])
        self.assertEqual([tuple(row) for row in removed],
                         [tuple(row) for row in self.db.execute("SELECT * FROM history_visits")])

    def test_bookmark_move_edit_last_opened_preserve_stable_id_and_timestamp(self):
        key = "https://fixture.invalid/bookmark"
        self.db.execute("INSERT INTO bookmark_folders VALUES ('garden', 'Garden', 'mobile')")
        self.db.execute(query("moveBookmarks"), {"ids": key, "folderId": "garden"})
        self.db.execute(query("editBookmark"), {"id": key, "title": "Orchid care", "targetAddress": "https://fixture.invalid/orchid"})
        self.db.execute(query("markBookmarkOpened"), {"id": key, "openedAt": 300})
        rows = self.db.execute(query("bookmarksInFolder"), {"folderId": "garden"}).fetchall()
        self.assertEqual(1, len(rows))
        self.assertEqual((key, 2, "Orchid care", 300),
                         (rows[0]["address"], rows[0]["savedAt"], rows[0]["title"], rows[0]["lastOpenedAt"]))
        self.assertEqual("https://fixture.invalid/orchid", rows[0]["targetAddress"])
        self.assertEqual(1, len(self.db.execute(query("bookmarks"), {"text": "orchid", "limit": 20}).fetchall()))

    def test_reading_list_read_and_offline_state_are_persistent(self):
        address = "https://fixture.invalid/read"
        self.db.execute("INSERT INTO reading_list VALUES (?, ?, ?, NULL, NULL)", (address, "Read me", 100))
        self.assertEqual(1, len(self.db.execute(query("readingList"), {"read": False, "text": "READ"}).fetchall()))
        self.db.execute(query("markReadingListRead"), {"address": address, "readAt": 200})
        self.db.execute(query("setReadingListOfflineCopy"), {"address": address, "copyUri": "content://fixture/copy.pdf"})
        self.assertEqual([], self.db.execute(query("readingList"), {"read": False, "text": ""}).fetchall())
        row = self.db.execute(query("readingList"), {"read": True, "text": ""}).fetchone()
        self.assertEqual("content://fixture/copy.pdf", row["offlineCopyUri"])

    def test_existing_b8_search_and_bookmarks_still_work_after_migration(self):
        rows = self.db.execute(query("search"), {"text": "KEPT", "limit": 20}).fetchall()
        self.assertEqual(["old-visit"], [row["id"] for row in rows])
        self.assertEqual(1, len(self.db.execute(query("bookmarks"), {"text": "bookmark", "limit": 20}).fetchall()))
        self.db.execute(query("clearHistory"))
        self.assertEqual(0, self.db.execute("SELECT count(*) FROM history_visits").fetchone()[0])
        self.assertEqual(1, self.db.execute("SELECT count(*) FROM bookmarks").fetchone()[0])

    def test_reading_batch_undo_only_removes_an_unchanged_addition(self):
        rows = [("plain", "Plain", 100, None, None),
                ("title", "Owner changed this", 100, None, None),
                ("time", "Time", 101, None, None),
                ("read", "Read", 100, 200, None),
                ("copy", "Copy", 100, None, "content://fixture/copy"),
                ("older", "Older", 1, None, None)]
        self.db.executemany("INSERT INTO reading_list VALUES (?, ?, ?, ?, ?)", rows)
        for address, title in [("plain", "Plain"), ("title", "Title"), ("time", "Time"),
                               ("read", "Read"), ("copy", "Copy"), ("older", "Older")]:
            count = self.db.execute(query("removeUnchangedReadingAddition"),
                                    {"address": address, "title": title, "savedAt": 100}).rowcount
            self.assertEqual(1 if address == "plain" else 0, count)
        self.assertEqual(["copy", "older", "read", "time", "title"],
                         [row["address"] for row in self.db.execute("SELECT address FROM reading_list ORDER BY address")])
        self.assertEqual(0, self.db.execute(query("removeUnchangedReadingAddition"),
                                          {"address": "plain", "title": "Plain", "savedAt": 100}).rowcount)

    def test_saved_reading_copies_requires_a_uri_and_keeps_newest_order(self):
        self.db.executemany("INSERT INTO reading_list VALUES (?, ?, ?, ?, ?)",
                            [("first", "First", 1, None, "content://fixture/first"),
                             ("missing", "Missing", 2, None, None),
                             ("last", "Last", 3, 4, "content://fixture/last")])
        self.assertEqual(["last", "first"], [row["address"] for row in self.db.execute(query("savedReadingCopies"))])


if __name__ == "__main__":
    unittest.main(verbosity=2)
