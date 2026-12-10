# SPDX-License-Identifier: MPL-2.0
"""Run the production audit SQL against SQLite, independently of Android.

The device regressions cover Android callbacks, process death and rate callers.
These checks execute the actual SQL literals for storage and migration failures.
"""
import json
import re
import sqlite3
import tempfile
import time
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / "guard-extension/guard/src/main/kotlin/org/lemma/browser/guard/NativeAuditJournal.kt"
LITERAL = r'"(?:\\.|[^"\\])*"'


def statements(path=SOURCE):
    return ["".join(json.loads(part) for part in re.findall(LITERAL, expression))
            for expression in re.findall(
                r'(?:execSQL|rawQuery)\(\s*((?:' + LITERAL + r'\s*\+\s*)*' + LITERAL + r')',
                path.read_text())]


def sql(prefix):
    found = [statement for statement in statements() if statement.startswith(prefix)]
    if len(found) != 1:
        raise AssertionError(f"Expected one production statement for {prefix!r}, got {found!r}")
    return found[0]


def create(connection, receipts=True):
    for statement in statements():
        if statement.startswith("CREATE ") and (receipts or "audit_receipts" not in statement):
            connection.execute(statement)


def append(connection, route="owner-a", request="denial-1"):
    connection.execute(sql("INSERT OR IGNORE INTO audit_outbox"),
                       (route, "1", request, "POST", "tab", None, None, "rule-block", 600, route, request))


def acknowledge(connection, route="owner-a", request="denial-1"):
    connection.execute(sql("INSERT OR IGNORE INTO audit_receipts"), (route, request))
    # Android SQLiteDatabase.delete is parameterized with this exact predicate.
    predicate = re.search(r'db\.delete\("audit_outbox", "([^"]+)"', SOURCE.read_text()).group(1)
    connection.execute("DELETE FROM audit_outbox WHERE " + predicate, (route, request))


def pending(connection, route="owner-a"):
    return connection.execute(sql("SELECT epoch, request_id"), (route,)).fetchone()


class AuditSqliteTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.path = Path(self.directory.name) / "audit.sqlite"
        self.db = sqlite3.connect(self.path)
        create(self.db)

    def tearDown(self):
        self.db.close()
        self.directory.cleanup()

    def test_delivered_id_stays_deduplicated_after_reopen(self):
        with self.db:
            append(self.db)
        self.assertIsNotNone(pending(self.db))
        with self.db:
            acknowledge(self.db)
        self.db.close()
        self.db = sqlite3.connect(self.path)
        with self.db:
            append(self.db)
        self.assertIsNone(pending(self.db))

    def test_receipt_does_not_suppress_another_route_or_request(self):
        with self.db:
            append(self.db)
            acknowledge(self.db)
            append(self.db, "owner-b")
            append(self.db, request="denial-2")
        self.assertEqual("denial-1", pending(self.db, "owner-b")[1])
        self.assertEqual("denial-2", pending(self.db)[1])

    def test_interrupted_acknowledgement_keeps_the_pending_row(self):
        with self.db:
            append(self.db)
        self.db.execute("BEGIN IMMEDIATE")
        acknowledge(self.db)
        self.db.rollback()
        self.assertIsNotNone(pending(self.db))
        self.assertEqual(0, self.db.execute("SELECT count(*) FROM audit_receipts").fetchone()[0])

    def test_owner_receipt_deduplicates_a_repeated_fallback_transfer(self):
        # First transfer commits, then the sink finishes before the fallback
        # journal can delete its copy. Its next transfer must be a no-op.
        with self.db:
            append(self.db)
            acknowledge(self.db)
        with self.db:
            append(self.db)
            append(self.db)
        self.assertIsNone(pending(self.db))

    def test_write_failure_is_observable(self):
        self.db.execute("CREATE TRIGGER fail_append BEFORE INSERT ON audit_outbox "
                        "BEGIN SELECT RAISE(ABORT, 'synthetic first append failure'); END")
        with self.assertRaises(sqlite3.IntegrityError):
            append(self.db)
        self.assertIsNone(pending(self.db))

    def test_guard_does_not_wait_for_a_contending_sqlite_writer(self):
        self.db.execute(sql("PRAGMA busy_timeout=0"))
        self.db.commit()
        blocker = sqlite3.connect(self.path)
        try:
            blocker.execute("BEGIN EXCLUSIVE")
            started = time.monotonic()
            with self.assertRaisesRegex(sqlite3.OperationalError, "locked"):
                append(self.db)
            self.assertLess(time.monotonic() - started, 0.6)
        finally:
            blocker.rollback()
            blocker.close()
        with self.db:
            append(self.db)
        self.assertIsNotNone(pending(self.db))

    def test_v4_addition_preserves_v3_rows_and_route(self):
        old = sqlite3.connect(":memory:")
        try:
            create(old, receipts=False)
            old.execute("INSERT INTO audit_checkpoint VALUES (1, 'original')")
            old.execute("INSERT INTO audit_outbox VALUES "
                        "(1, 'original', '1', 'legacy', NULL, 'navigation', NULL, NULL, 'external-navigation', 0)")
            old.execute(sql("CREATE TABLE IF NOT EXISTS audit_receipts"))
            self.assertEqual("original", old.execute(sql("SELECT route FROM audit_checkpoint")).fetchone()[0])
            self.assertEqual("legacy", pending(old, "original")[1])
            with old:
                acknowledge(old, "original", "legacy")
                append(old, "original", "legacy")
            self.assertIsNone(pending(old, "original"))
        finally:
            old.close()

    def test_new_schema_initialization_tolerates_another_process_finishing_first(self):
        # SQLiteOpenHelper may call onCreate/onUpgrade using the version read
        # before it obtained the migration lock. Repeating new DDL must preserve data.
        with self.db:
            acknowledge(self.db)
            self.db.execute(sql("CREATE TABLE IF NOT EXISTS audit_receipts"))
        self.assertEqual(1, self.db.execute("SELECT count(*) FROM audit_receipts").fetchone()[0])
        rate_source = ROOT / "lookups/src/main/kotlin/org/lemma/browser/lookups/RecipeRuntime.kt"
        create_rate = next(statement for statement in statements(rate_source) if statement.startswith("CREATE TABLE"))
        self.db.execute(create_rate)
        self.db.execute("INSERT INTO recipe_rates VALUES ('https://fixture.test', 1, 3, 1000)")
        self.db.execute(create_rate)
        self.assertEqual((1, 3, 1000), self.db.execute("SELECT day, count, last FROM recipe_rates").fetchone())

    def test_resume_catalogue_covers_every_shipping_guard_journal(self):
        used = set()
        for path in ROOT.rglob("*.kt"):
            if "androidTest" in path.parts or "build" in path.parts:
                continue
            source = path.read_text()
            pattern = r"(?:NetworkGuard\.)?install\(" if path.name == "NetworkGuard.kt" else r"NetworkGuard\.install\("
            for match in re.finditer(pattern, source):
                if re.search(r"\bfun\s+$", source[:match.start()]):
                    continue
                depth, position = 1, match.end()
                start = position
                while depth and position < len(source):
                    if source[position] == '"':
                        literal = re.match(LITERAL, source[position:])
                        if literal:
                            position += len(literal.group())
                            continue
                    depth += (source[position] == "(") - (source[position] == ")")
                    position += 1
                names = {json.loads(value) for value in re.findall(LITERAL, source[start:position])
                         if json.loads(value).endswith(".sqlite")}
                self.assertEqual(1, len(names), f"Guard journal must be explicit in {path.relative_to(ROOT)}")
                used.update(names)
        receiver = (SOURCE.parent / "AuditDestination.kt").read_text()
        catalogue = re.search(r"internal val GUARD_AUDIT_JOURNALS = listOf\((.*?)\)", receiver, re.S).group(1)
        self.assertTrue(used, "No installed guard journals were found")
        self.assertEqual(used, {json.loads(value) for value in re.findall(LITERAL, catalogue)})


if __name__ == "__main__":
    unittest.main(verbosity=2)
