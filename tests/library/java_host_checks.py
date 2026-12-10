#!/usr/bin/env python3
"""Compile and run the library's Java unit tests on a host with JDK 17 or newer.

The temporary sources supply AndroidX annotations, Room interfaces, and JUnit
assertions used by the production Java and its real tests. The Gradle and
device suites exercise Kotlin integration and Room's generated code.
"""

import pathlib
import shutil
import subprocess
import tempfile
import textwrap


ROOT = pathlib.Path(__file__).resolve().parents[2]
PACKAGE = "org.lemma.browser.shell.history"
PACKAGE_PATH = pathlib.Path(*PACKAGE.split("."))
HISTORY_SOURCES = (
    "Bookmark", "BookmarkFolder", "BookmarkSort", "HistoryAddressVisits", "HistoryDao", "HistoryDatabase",
    "HistoryEntry", "HistoryTopic", "LibrarySelection", "NetscapeBookmarks", "ReadingListEntry",
)


def java_source(directory, package, name, body):
    path = directory / package.replace(".", "/") / f"{name}.java"
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(f"package {package};\n{textwrap.dedent(body).strip()}\n", encoding="utf-8")
    return path


def runtime_shims(directory):
    annotations = {
        "androidx.annotation": {"NonNull": "", "Nullable": ""},
        "androidx.room": {
            "Database": "Class<?>[] entities(); int version();",
            "Dao": "",
            "Entity": "String tableName(); Index[] indices() default {};",
            "Ignore": "",
            "Index": "String[] value();",
            "Insert": "int onConflict() default 0;",
            "OnConflictStrategy": "int REPLACE = 1; int IGNORE = 5;",
            "PrimaryKey": "",
            "Query": "String value();",
            "Transaction": "",
            "ColumnInfo": 'String name() default ""; String defaultValue() default "";',
        },
    }
    for package, members in annotations.items():
        for name, declaration in members.items():
            yield java_source(directory, package, name, f"public @interface {name} {{ {declaration} }}")
    # This Java-only harness does not execute IDN searches. The device fixture runs the Kotlin normalizer.
    yield java_source(directory, PACKAGE, "HistorySearch", """
        public final class HistorySearch {
            public static String addressText(String text) {
                if (!java.nio.charset.StandardCharsets.US_ASCII.newEncoder().canEncode(text)) {
                    throw new AssertionError("Unicode search requires the real Kotlin/Android fixture");
                }
                return text;
            }
        }
    """)
    yield java_source(directory, "androidx.room", "RoomDatabase", "public abstract class RoomDatabase {}")
    yield java_source(directory, "androidx.room.migration", "Migration", """
        public abstract class Migration {
            public Migration(int start, int end) {}
            public abstract void migrate(androidx.sqlite.db.SupportSQLiteDatabase database);
        }
    """)
    yield java_source(directory, "androidx.sqlite.db", "SupportSQLiteDatabase", """
        public interface SupportSQLiteDatabase { void execSQL(String sql); }
    """)
    yield java_source(directory, "org.junit", "Test", """
        @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
        public @interface Test {}
    """)
    yield java_source(directory, "org.junit", "Assert", """
        public final class Assert {
            public static void assertEquals(long expected, long actual) {
                if (expected != actual) throw new AssertionError(expected + " != " + actual);
            }
            public static void assertEquals(Object expected, Object actual) {
                if (!java.util.Objects.equals(expected, actual)) {
                    throw new AssertionError(expected + " != " + actual);
                }
            }
            public static void assertTrue(boolean passed) {
                if (!passed) throw new AssertionError("Expected true");
            }
            public static void assertFalse(boolean passed) {
                if (passed) throw new AssertionError("Expected false");
            }
            public static <T extends Throwable> T assertThrows(Class<T> type, Runnable action) {
                try {
                    action.run();
                } catch (Throwable error) {
                    if (type.isInstance(error)) return type.cast(error);
                    throw new AssertionError("Unexpected exception", error);
                }
                throw new AssertionError("Expected " + type.getName());
            }
        }
    """)
    yield java_source(directory, PACKAGE, "RunLibraryDataTest", """
        public final class RunLibraryDataTest {
            public static void main(String[] arguments) throws Throwable {
                LibraryDataTest tests = new LibraryDataTest();
                java.lang.reflect.Method[] methods = LibraryDataTest.class.getDeclaredMethods();
                java.util.Arrays.sort(methods, java.util.Comparator.comparing(java.lang.reflect.Method::getName));
                int passed = 0;
                for (java.lang.reflect.Method test : methods) {
                    if (test.getAnnotation(org.junit.Test.class) == null) continue;
                    try {
                        test.invoke(tests);
                    } catch (java.lang.reflect.InvocationTargetException error) {
                        throw error.getCause();
                    }
                    System.out.println("PASS " + test.getName());
                    passed++;
                }
                if (passed == 0) throw new AssertionError("No library tests found");
                System.out.println(passed + " Java library tests passed");
            }
        }
    """)


def main():
    java = shutil.which("java")
    if java is None:
        raise SystemExit("The Java library host checks require JDK 17 or newer.")
    javac = shutil.which("javac")
    compiler = [javac, "--release", "17"] if javac else [
        java, "-m", "jdk.compiler/com.sun.tools.javac.Main", "-source", "17", "-target", "17", "-Xlint:-options",
    ]
    history = ROOT / "browser-shell/history/src/main/java" / PACKAGE_PATH
    test = ROOT / "browser-shell/src/test/java" / PACKAGE_PATH / "LibraryDataTest.java"
    with tempfile.TemporaryDirectory(prefix=".java-library-checks-", dir=ROOT) as temporary:
        directory = pathlib.Path(temporary)
        classes = directory / "classes"
        classes.mkdir()
        sources = [history / f"{name}.java" for name in HISTORY_SOURCES]
        sources += [ROOT / "browser-shell/features/src/main/java/org/lemma/browser/shell/features/LegacyDownloadFile.java"]
        sources += [test, *runtime_shims(directory / "src")]
        subprocess.run([*compiler, "-encoding", "UTF-8", "-d", str(classes), *map(str, sources)], check=True)
        subprocess.run([java, f"-Djava.io.tmpdir={directory}", "-cp", str(classes), f"{PACKAGE}.RunLibraryDataTest"], check=True)


if __name__ == "__main__":
    main()
