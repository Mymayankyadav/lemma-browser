# SPDX-License-Identifier: MPL-2.0
"""BB62 regressions execute the production DAO SQL, including its work on repeated visits."""
import sqlite3
import unittest

import library_sqlite_test as library
from library_sqlite_test import query


class Bf1HistorySqliteTest(unittest.TestCase):
    setUp = library.LibrarySqliteTest.setUp
    tearDown = library.LibrarySqliteTest.tearDown

    def test_unicode_hostname_matches_visits_and_bookmarks_without_losing_title_matches(self):
        address = "https://xn--bcher-kva.example.invalid/read"
        self.db.execute("INSERT INTO history_visits VALUES (?, ?, ?, ?)", ("idn", address, "Reading", 10))
        self.db.execute("INSERT INTO bookmarks VALUES (?, ?, ?, 'mobile', NULL, NULL)", (address, "Reading", 10))
        self.db.execute("INSERT INTO history_visits VALUES (?, ?, ?, ?)",
                        ("title", "https://fixture.invalid/other", "bücher.example.invalid", 11))
        params = {"text": "bücher.example.invalid", "addressText": "xn--bcher-kva.example.invalid",
                  "limit": 20, "offset": 0}
        for method in ("search", "suggest", "libraryHistoryPage"):
            self.assertEqual({"idn", "title"}, {row["id"] for row in self.db.execute(query(method), params)}, method)
        for method in ("bookmarks", "suggestBookmarks"):
            self.assertEqual([address], [row["address"] for row in self.db.execute(query(method), params)], method)

    def test_suggestions_pick_the_latest_matching_title_and_break_timestamp_ties(self):
        address = "https://fixture.invalid/plant"
        self.db.executemany("INSERT INTO history_visits VALUES (?, ?, ?, ?)", [
            ("match-old", address, "Orchid", 10),
            ("match-tie", address, "Orchid care", 10),
            ("nonmatch-new", address, "Lily", 20),
            ("other", "https://fixture.invalid/another", "Orchid", 15),
        ])
        rows = self.db.execute(query("suggest"), {"text": "orchid", "addressText": "orchid", "limit": 20})
        self.assertEqual(["other", "match-tie"], [row["id"] for row in rows])

    def test_four_thousand_repeated_visits_do_not_rescan_each_other(self):
        address = "https://fixture.invalid/orchid"
        self.db.executemany("INSERT INTO history_visits VALUES (?, ?, ?, ?)",
                            [(str(i), address, "Orchid", i // 2) for i in range(4000)])
        # Count VM work, not elapsed time: the old correlated query exceeds this by orders of magnitude.
        ticks = 0
        def progress():
            nonlocal ticks
            ticks += 1
            return int(ticks > 2000)
        self.db.set_progress_handler(progress, 1000)
        try:
            rows = self.db.execute(query("suggest"), {"text": "orchid", "addressText": "orchid", "limit": 4}).fetchall()
        except sqlite3.OperationalError as error:
            self.fail(f"Repeated-history suggestions exhausted 2,000,000 SQLite operations: {error}")
        finally:
            self.db.set_progress_handler(None, 0)
        self.assertEqual(["3999"], [row["id"] for row in rows])


if __name__ == "__main__":
    unittest.main(verbosity=2)
