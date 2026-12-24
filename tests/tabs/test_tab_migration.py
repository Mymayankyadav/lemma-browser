# SPDX-License-Identifier: MPL-2.0
"""Exercise B29's exact Java migration SQL with SQLite and both exported schemas.

The on-device B29RoomMigrationFixture additionally runs the generated Room validator.
This test has no Android SDK or third-party Python dependency.
"""
import ast
import json
import re
import sqlite3
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SCHEMAS = ROOT / "browser-shell/schemas/org.lemma.browser.shell.tabs.TabDatabase"
DATABASE = ROOT / "browser-shell/tabs/src/main/java/org/lemma/browser/shell/tabs/TabDatabase.java"


def schema(version):
    return json.loads((SCHEMAS / f"{version}.json").read_text())["database"]


def not_null(field):
    # Room 2.7 writes schemas with kotlinx.serialization, which leaves out values equal to their
    # default; FieldBundle declares `notNull` with default false, so a nullable column has no key.
    # Exports from older Room versions (1.json here) still write "notNull": false explicitly.
    value = field.get("notNull", False)
    if not isinstance(value, bool):
        raise AssertionError(f"notNull must be a boolean: {field}")
    return value


def migration_sql(index=0):
    source = DATABASE.read_text()
    constants = {}
    for name, expression in re.findall(r"static final String (\w+)\s*=\s*(.*?);", source, re.S):
        literals = re.findall(r'"(?:[^"\\]|\\.)*"', expression)
        constants[name] = "".join(ast.literal_eval(part) for part in literals)
    body = re.findall(r"void migrate\([^)]*\)\s*\{([^}]+)\}", source)[index]
    names = re.findall(r"db\.execSQL\((\w+)\);", body)
    if not names or re.sub(r"db\.execSQL\(\w+\);|\s+", "", body):
        raise AssertionError("The test must execute every production migration statement")
    return [constants[name] for name in names]


class TabMigrationTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        for entity in schema(1)["entities"]:
            self.db.execute(entity["createSql"].replace("${TABLE_NAME}", entity["tableName"]))
        for sql in schema(1)["setupQueries"]:
            self.db.execute(sql)
        self.db.execute("INSERT INTO tab_snapshot VALUES(1, 31, 'second')")
        self.db.executemany("INSERT INTO open_tabs VALUES(?, ?, ?)", [
            ("first", "https://one.example.invalid/one", 0),
            ("second", "https://two.example.invalid/two", 1),
            ("blank", None, 2),
        ])
        self.db.commit()

    def tearDown(self):
        self.db.close()

    def migrate(self):
        with self.db:
            for sql in migration_sql():
                self.db.execute(sql)

    def test_migration_preserves_all_existing_rows_and_order(self):
        before_tabs = self.db.execute("SELECT * FROM open_tabs ORDER BY position").fetchall()
        before_status = self.db.execute("SELECT * FROM tab_snapshot").fetchall()
        self.migrate()
        self.assertEqual(before_tabs, self.db.execute("SELECT * FROM open_tabs ORDER BY position").fetchall())
        self.assertEqual(before_status, self.db.execute("SELECT * FROM tab_snapshot").fetchall())
        details = self.db.execute("SELECT id, title, lastTouchedAt, pinned, groupId FROM tab_details ORDER BY id").fetchall()
        self.assertEqual(["blank", "first", "second"], [row[0] for row in details])
        self.assertTrue(all(row[1] == "" and row[2] > 0 and row[3] == 0 and row[4] is None for row in details))
        self.assertEqual([], self.db.execute("SELECT * FROM tab_groups").fetchall())
        self.assertEqual([], self.db.execute("SELECT * FROM recently_closed_tabs").fetchall())

    def test_migrated_structure_matches_every_exported_v2_table(self):
        self.migrate()
        expected_tables = {entity["tableName"] for entity in schema(2)["entities"]}
        actual_tables = {row[0] for row in self.db.execute("SELECT name FROM sqlite_master WHERE type='table'")}
        self.assertEqual(expected_tables | {"room_master_table"}, actual_tables)
        for entity in schema(2)["entities"]:
            table = entity["tableName"]
            columns = {row[1]: row for row in self.db.execute(f"PRAGMA table_info(`{table}`)")}
            self.assertEqual({field["columnName"] for field in entity["fields"]}, set(columns), table)
            for field in entity["fields"]:
                actual = columns[field["columnName"]]
                self.assertEqual(field["affinity"], actual[2], (table, field))
                self.assertEqual(not_null(field), bool(actual[3]), (table, field))
            expected_key = entity["primaryKey"]["columnNames"]
            self.assertEqual(expected_key, [row[1] for row in sorted(columns.values(), key=lambda c: c[5]) if row[5]])

    def test_filled_version_two_reopens_with_nullable_times_and_no_invented_trail(self):
        self.migrate()
        self.db.execute("UPDATE tab_details SET title='one', pinned=1, groupId='g' WHERE id='first'")
        self.db.execute("INSERT INTO tab_groups VALUES('g', 'Lessons', 'PINK', 'note', 0, 0)")
        self.db.execute("INSERT INTO recently_closed_tabs VALUES('closed', 0, 'keep it')")
        old = {entity["tableName"]: entity["fields"] for entity in schema(2)["entities"]}

        def rows():
            return {name: self.db.execute("SELECT " + ", ".join(field["columnName"] for field in fields)
                                         + f" FROM {name} ORDER BY rowid").fetchall() for name, fields in old.items()}

        before = rows()
        statements = migration_sql(1)
        self.assertEqual(4, len(statements))
        with self.db:
            for sql in statements:
                self.assertRegex(sql, r"^ALTER TABLE `tab_(details|groups)` ADD COLUMN ")
                self.db.execute(sql)
        self.assertEqual(before, rows())
        self.assertEqual([(None,)] * 3, self.db.execute("SELECT putAwayAt FROM tab_details").fetchall())
        self.assertEqual([(None, None, 0)], self.db.execute(
            "SELECT putAwayAt, madeAt, fromTrail FROM tab_groups").fetchall())
        for entity in schema(3)["entities"]:
            table = entity["tableName"]
            columns = self.db.execute(f"PRAGMA table_info({table})").fetchall()
            self.assertEqual([(f["columnName"], f["affinity"], not_null(f), f.get("defaultValue"))
                              for f in entity["fields"]], [(r[1], r[2], bool(r[3]), r[4]) for r in columns])

    def test_migration_only_creates_tables_and_seeds_new_metadata(self):
        original_tables = {entity["tableName"] for entity in schema(1)["entities"]}
        for sql in migration_sql():
            self.assertRegex(sql, r"^(CREATE TABLE IF NOT EXISTS|INSERT INTO) ")
            if sql.startswith("INSERT INTO"):
                target = re.search(r"INSERT INTO `([^`]+)`", sql).group(1)
                self.assertNotIn(target, original_tables, "Existing rows must never be changed by the migration")


if __name__ == "__main__":
    unittest.main(verbosity=2)
