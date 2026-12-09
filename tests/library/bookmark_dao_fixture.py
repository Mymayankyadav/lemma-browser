# SPDX-License-Identifier: MPL-2.0
"""SQLite bindings for the bookmark menu JVM tests. SQL comes from the Room DAO and schema."""
import json
import sqlite3
import sys

from library_sqlite_test import SCHEMAS, query


def execute(db, method, args):
    if method == "create":
        schema = json.loads((SCHEMAS / "2.json").read_text())["database"]
        for entity in schema["entities"]:
            for item in [entity, *entity.get("indices", [])]:
                db.execute(item["createSql"].replace("${TABLE_NAME}", entity["tableName"]))
    elif method == "bookmark":
        # Room's @Insert(onConflict = REPLACE), with columns in exported entity order.
        db.execute("INSERT OR REPLACE INTO bookmarks VALUES (?, ?, ?, ?, ?, ?)",
                   [*args[:4], args[4] or None, args[5] or None])
    else:
        parameters = {
            "bookmarkByAddress": ("address",),
            "removeBookmark": ("address",),
            "bookmarksById": ("ids",),
            "editBookmark": ("id", "title", "targetAddress"),
            "updateBookmarkTitle": ("id", "title"),
            "deleteBookmarksById": ("ids",),
        }
        cursor = db.execute(query(method), dict(zip(parameters[method], args)))
        if cursor.description:
            for row in cursor:
                print("\t".join("" if field is None else str(field) for field in row))
        else:
            print(cursor.rowcount)


if __name__ == "__main__":
    path, operation, *arguments = sys.argv[1:]
    with sqlite3.connect(path) as connection:
        execute(connection, operation, arguments)
