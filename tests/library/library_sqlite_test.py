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


def migration_sql():
    source = (JAVA / "HistoryDatabase.java").read_text()
    body = source.split("MIGRATION_1_2", 1)[1].split("};", 1)[0]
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

    def test_topic_keyset_scan_preserves_ties_search_and_long_addresses(self):
        self.db.execute("DELETE FROM history_visits")
        prefix = "https://fixture.invalid/" + "a" * 4096
        self.db.executemany("INSERT INTO history_visits VALUES (?, ?, ?, ?)",
                            ((f"visit-{i:05}", f"{prefix}/{i}", "Orchid care" if i % 3 else "Lunar orbit", i // 3)
                             for i in range(40_000)))
        for text in ("", "ORCHID", "/39999", "absent"):
            expected = [row["id"] for row in self.db.execute(
                "SELECT id FROM history_visits WHERE instr(lower(address), lower(:text)) > 0 "
                "OR instr(lower(title), lower(:text)) > 0 ORDER BY visitedAt DESC, id", {"text": text})]
            params = {"text": text, "limit": 200, "offset": 0}
            batch = self.db.execute(query("libraryHistoryPage"), params).fetchall()
            actual = []
            while batch:
                self.assertLessEqual(len(batch), 200)
                actual.extend(row["id"] for row in batch)
                self.assertTrue(all(row["address"].startswith(prefix) for row in batch))
                last = batch[-1]
                params.update(beforeAt=last["visitedAt"], beforeId=last["id"])
                batch = self.db.execute(query("libraryHistoryAfter"), params).fetchall()
            self.assertEqual(expected, actual)
            self.assertEqual(len(actual), len(set(actual)))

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


if __name__ == "__main__":
    unittest.main(verbosity=2)
