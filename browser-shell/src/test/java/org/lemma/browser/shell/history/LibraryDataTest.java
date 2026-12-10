// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history;

import androidx.sqlite.db.SupportSQLiteDatabase;

import org.junit.Test;
import org.lemma.browser.shell.features.LegacyDownloadFile;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.function.IntFunction;
import java.util.stream.IntStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class LibraryDataTest {
    @Test public void netscapeImportIgnoresDoubleEscapedScriptData() throws IOException {
        Archive archive = Archive.read("""
                <DL><p>
                <script><!--<script></script>
                  <A HREF="https://hidden.example.invalid/">still script text</A>
                </script>
                <script></script\u2003><A HREF="https://also-hidden.example.invalid/">not an end tag</A></script>
                <A HREF="https://outside.example.invalid/">Outside</A>
                </DL><p>
                """);
        assertEquals(List.of("https://outside.example.invalid/"), archive.links.stream().map(link -> link.address).toList());
    }

    @Test public void historyStoreDeletionIncludesBothBoundaryMinutesAndPreservesOutsideRows() throws Exception {
        // The repository already uses host Python/SQLite. Run the exact Room query constants;
        // neither a fake DAO nor a copied predicate can conceal an incorrect SQL boundary.
        String script = """
                import sqlite3, sys
                db = sqlite3.connect(':memory:')
                db.execute('CREATE TABLE history_visits (id TEXT PRIMARY KEY, address TEXT, title TEXT, visitedAt INTEGER)')
                now = 1800000000000
                start = now - 3600000
                db.executemany('INSERT INTO history_visits VALUES (?, ?, ?, ?)',
                    [(name, 'https://fixture.invalid/' + name, name, timestamp) for name, timestamp in
                     [('older', start-1), ('start', start), ('recent', now-1), ('now', now), ('future', now+1)]])
                assert db.execute(sys.argv[1], {'since': start, 'until': now}).rowcount == 3
                assert {row[0] for row in db.execute('SELECT id FROM history_visits')} == {'older', 'future'}
                db.executemany('INSERT INTO history_visits VALUES (?, ?, ?, ?)',
                    ((str(i), 'https://fixture.invalid/' + 'a'*4096 + str(i), 'Large history', i) for i in range(40000)))
                page = db.execute(sys.argv[2], {'text': '', 'limit': 201, 'offset': 200}).fetchall()
                assert len(page) == 201
                assert db.execute(sys.argv[1], {'since': -(2**63), 'until': 2**63-1}).rowcount == 40002
                assert db.execute('SELECT count(*) FROM history_visits').fetchone()[0] == 0
                """;
        Process process = new ProcessBuilder("python3", "-c", script, HistoryDao.DELETE_HISTORY_RANGE,
                HistoryDao.LIBRARY_HISTORY_PAGE).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(20, TimeUnit.SECONDS));
        if (process.exitValue() != 0) throw new AssertionError(output);
    }

    @Test public void resavingBookmarkRefreshesNewestOrderAndPreservesItsFolder() {
        Bookmark a = new Bookmark("stable-a", "A", 100, "orchids", 50L, "https://fixture.invalid/a");
        Bookmark b = new Bookmark("stable-b", "B", 200, "mobile", null, "https://fixture.invalid/b");
        Bookmark saved = a.savedAgain("A updated", a.address, 300);
        assertEquals(List.of("stable-a", "stable-b"), ids(BookmarkSort.NEWEST.sorted(List.of(b, saved))));
        assertEquals(a.id, saved.id);
        assertEquals(a.folderId, saved.folderId);
        assertEquals(a.lastOpenedAt, saved.lastOpenedAt);
        assertEquals(300, saved.savedAt);
        assertEquals(100, a.savedAt);
    }

    @Test public void staleStarsApplyTheDisplayedIntent() throws Exception {
        try (BookmarkDatabase database = new BookmarkDatabase()) {
            HistoryDao dao = database.dao;
            String url = "https://fixture.invalid/shared";
            Bookmark first = new Bookmark("a", "Window A", 10, "mobile", null, url);
            Bookmark second = new Bookmark("b", "Window B", 20, "mobile", null, url);

            boolean firstStar = dao.bookmarkByAddress(url) != null;
            boolean secondStar = dao.bookmarkByAddress(url) != null;
            assertEquals(first.id, dao.applyBookmarkStar(first, firstStar).id);
            Bookmark savedAgain = dao.applyBookmarkStar(second, secondStar);
            assertTrue(savedAgain != null);
            assertEquals(first.id, savedAgain.id);
            assertEquals(first.title, dao.bookmarkByAddress(url).title);
            assertEquals(null, database.byId(second.id));

            firstStar = dao.bookmarkByAddress(url) != null;
            secondStar = dao.bookmarkByAddress(url) != null;
            assertEquals(null, dao.applyBookmarkStar(first, firstStar));
            assertEquals(null, dao.applyBookmarkStar(second, secondStar));
            assertEquals(null, dao.bookmarkByAddress(url));
        }
    }

    @Test public void snackbarEditTargetsTheSavedRow() throws Exception {
        try (BookmarkDatabase database = new BookmarkDatabase()) {
            HistoryDao dao = database.dao;
            String x = "https://fixture.invalid/x";
            String y = "https://fixture.invalid/y";
            Bookmark saved = dao.applyBookmarkStar(new Bookmark("a", "Window A", 10, "mobile", null, x), false);
            Bookmark newer = dao.applyBookmarkStar(new Bookmark("b", "Window B", 20, "mobile", null, y), false);
            dao.editBookmark(newer.id, newer.title, x);
            assertEquals(newer.id, dao.bookmarkByAddress(x).id);

            assertTrue(dao.renameSavedBookmark(saved, "Edited in A"));
            assertEquals("Edited in A", database.byId(saved.id).title);
            assertEquals(newer.title, database.byId(newer.id).title);

            dao.editBookmark(saved.id, "Edited in A", y);
            assertTrue(dao.renameSavedBookmark(saved, "New title"));
            assertEquals(y, database.byId(saved.id).address);

            dao.deleteBookmarksById(List.of(saved.id));
            assertFalse(dao.renameSavedBookmark(saved, "Stale edit"));
            assertEquals(null, database.byId(saved.id));
            assertEquals(newer.title, database.byId(newer.id).title);
        }
    }

    /** Run the production DAO's default methods on its exported schema and SQL, using host SQLite. */
    private static final class BookmarkDatabase implements AutoCloseable {
        private final Path file = Files.createTempFile("menu-bookmarks-", ".db");
        private final Path fixtures = Files.isDirectory(Path.of("tests/library"))
                ? Path.of("tests/library") : Path.of("../tests/library");
        private final MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(HistoryDao.class, MethodHandles.lookup());
        final HistoryDao dao = (HistoryDao) Proxy.newProxyInstance(HistoryDao.class.getClassLoader(),
                new Class<?>[]{HistoryDao.class}, (proxy, method, args) -> {
                    if (method.isDefault()) {
                        return lookup.unreflectSpecial(method, HistoryDao.class).bindTo(proxy).invokeWithArguments(args);
                    }
                    String name = method.getName();
                    return switch (name) {
                        case "bookmarkByAddress" -> row(run(name, (String) args[0]));
                        case "bookmark" -> {
                            Bookmark b = (Bookmark) args[0];
                            run(name, b.id, b.title, Long.toString(b.savedAt), b.folderId,
                                    b.lastOpenedAt == null ? "" : b.lastOpenedAt.toString(), b.targetAddress);
                            yield null;
                        }
                        case "removeBookmark" -> run(name, (String) args[0]);
                        case "editBookmark" -> run(name, (String) args[0], (String) args[1], (String) args[2]);
                        case "updateBookmarkTitle" -> Integer.parseInt(run(name, (String) args[0], (String) args[1]));
                        case "deleteBookmarksById" -> run(name, (String) ((List<?>) args[0]).get(0));
                        default -> throw new AssertionError("Unexpected bookmark DAO operation " + name);
                    };
                });

        BookmarkDatabase() throws IOException, InterruptedException, IllegalAccessException {
            run("create");
        }

        Bookmark byId(String id) throws IOException, InterruptedException {
            return row(run("bookmarksById", id));
        }

        private static Bookmark row(String output) {
            if (output.isEmpty()) return null;
            String[] fields = output.split("\\t", -1);
            return new Bookmark(fields[0], fields[1], Long.parseLong(fields[2]), fields[3],
                    fields[4].isEmpty() ? null : Long.parseLong(fields[4]), fields[5].isEmpty() ? null : fields[5]);
        }

        private String run(String method, String... arguments) throws IOException, InterruptedException {
            var command = new ArrayList<>(List.of("python3", "-B", "bookmark_dao_fixture.py", file.toString(), method));
            Collections.addAll(command, arguments);
            Process process = new ProcessBuilder(command).directory(fixtures.toFile()).redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (process.waitFor() != 0) throw new AssertionError(output);
            return output.endsWith("\n") ? output.substring(0, output.length() - 1) : output;
        }

        @Override public void close() throws IOException {
            Files.deleteIfExists(file);
        }
    }

    @Test public void legacyDownloadDeletionRejectsAReplacementAtTheSameName() throws IOException {
        var directory = Files.createTempDirectory("lemma-download-identity");
        var original = directory.resolve("report.pdf");
        var replacement = directory.resolve("replacement.pdf");
        try {
            Files.write(original, "original".getBytes(StandardCharsets.UTF_8));
            String identity = LegacyDownloadFile.identity(original.toFile());
            var modified = Files.getLastModifiedTime(original);
            Files.write(replacement, "replaced".getBytes(StandardCharsets.UTF_8));
            Files.setLastModifiedTime(replacement, modified);
            Files.move(replacement, original, StandardCopyOption.REPLACE_EXISTING);
            assertFalse(LegacyDownloadFile.matches(original.toFile(), identity));
            assertFalse(LegacyDownloadFile.delete(original.toFile(), identity));
            assertEquals("replaced", new String(Files.readAllBytes(original), StandardCharsets.UTF_8));
            assertFalse(LegacyDownloadFile.delete(original.toFile(), null));
            String current = LegacyDownloadFile.identity(original.toFile());
            assertTrue(LegacyDownloadFile.delete(original.toFile(), current));
            assertFalse(Files.exists(original));
        } finally {
            Files.deleteIfExists(original);
            Files.deleteIfExists(replacement);
            Files.delete(directory);
        }
    }

    @Test public void sortsBookmarksWithUnopenedRowsLastAndStableTies() {
        List<Bookmark> rows = List.of(
                bookmark("b", "beta", 3000, null),
                bookmark("d", "alpha", 1000, 8000L),
                bookmark("c", "alpha", 1000, 8000L),
                bookmark("a", "Gamma", 2000, 6000L)
        );
        assertEquals(List.of("b", "a", "c", "d"), ids(BookmarkSort.NEWEST.sorted(rows)));
        assertEquals(List.of("c", "d", "a", "b"), ids(BookmarkSort.OLDEST.sorted(rows)));
        assertEquals(List.of("c", "d", "b", "a"), ids(BookmarkSort.A_TO_Z.sorted(rows)));
        assertEquals(List.of("c", "d", "a", "b"), ids(BookmarkSort.LAST_OPENED.sorted(rows)));
        assertEquals(List.of("b", "d", "c", "a"), ids(rows));
    }

    @Test public void selectedFolderMoveChecksDestinationAndBatchesEveryIdOnce() throws IllegalAccessException {
        List<List<String>> moved = new ArrayList<>();
        List<String> destinations = new ArrayList<>();
        var lookup = MethodHandles.privateLookupIn(HistoryDao.class, MethodHandles.lookup());
        HistoryDao dao = (HistoryDao) Proxy.newProxyInstance(
                HistoryDao.class.getClassLoader(), new Class<?>[] {HistoryDao.class},
                (proxy, method, args) -> {
                    if (method.isDefault()) {
                        return lookup.unreflectSpecial(method, HistoryDao.class).bindTo(proxy).invokeWithArguments(args);
                    }
                    return switch (method.getName()) {
                        case "bookmarkFolderExists" -> args[0].equals("orchids");
                        case "moveBookmarks" -> {
                            List<?> ids = (List<?>) args[0];
                            moved.add(ids.stream().map(String.class::cast).toList());
                            destinations.add((String) args[1]);
                            yield null;
                        }
                        default -> throw new AssertionError("Unexpected DAO operation " + method.getName());
                    };
                });

        List<String> ids = IntStream.range(0, 901).mapToObj(i -> "bookmark-" + i).toList();
        List<String> selection = new ArrayList<>(ids);
        selection.add(ids.get(0));
        assertThrows(IllegalArgumentException.class, () -> dao.moveSelectedBookmarks(selection, "missing"));
        assertTrue(moved.isEmpty());
        dao.moveSelectedBookmarks(selection, "orchids");
        assertEquals(List.of(900, 1), moved.stream().map(List::size).toList());
        assertEquals(ids, moved.stream().flatMap(List::stream).toList());
        assertEquals(List.of("orchids", "orchids"), destinations);
        dao.moveSelectedBookmarks(List.of(ids.get(0)), BookmarkFolder.MOBILE_ID);
        assertEquals(BookmarkFolder.MOBILE_ID, destinations.get(2));
    }

    @Test public void netscapeRoundTripPreservesTreeDuplicateAddressesAndEscaping() throws IOException {
        Archive initial = Archive.read("""
                <!DOCTYPE NETSCAPE-Bookmark-file-1>
                <DL><p>
                <DT><A HREF='https://garden.example.invalid/a?one=1&amp;two=2' ADD_DATE=1700000000
                    LAST_VISIT="1710000000" COOKIE="private">Root &amp; garden</A>
                <DT><H3>Seeds &lt; spring</H3>
                <DL><p>
                <DT><H3>Orchids &#x1F33A;</H3>
                <DL><p>
                <DT><A ADD_DATE='1700000100' HREF="https://garden.example.invalid/a?one=1&amp;two=2"
                    ICON="data:image/png;base64,example">&quot;Flower&quot; &lt;A&gt;</A>
                </DL><p>
                </DL><p>
                </DL><p>
                """);
        assertEquals(2, initial.links.size());
        assertEquals(2, initial.folders.size());
        assertEquals(initial.folders.get(0).id, initial.folders.get(1).parentId);
        assertEquals(List.of("Seeds < spring", "Orchids 🌺"), initial.folders.stream().map(folder -> folder.title).toList());
        assertEquals(BookmarkFolder.MOBILE_ID, initial.links.get(0).folderId);
        assertEquals(initial.folders.get(1).id, initial.links.get(1).folderId);
        assertEquals(initial.links.get(0).address, initial.links.get(1).address);
        assertEquals("\"Flower\" <A>", initial.links.get(1).title);
        assertEquals(1700000000000L, initial.links.get(0).savedAt);
        assertEquals(Long.valueOf(1710000000000L), initial.links.get(0).lastOpenedAt);

        StringWriter output = new StringWriter();
        NetscapeBookmarks.write(output, initial.folders, initial.links);
        assertTrue(output.toString().startsWith("<!DOCTYPE NETSCAPE-Bookmark-file-1>"));
        assertTrue(output.toString().contains("&quot;Flower&quot; &lt;A&gt;"));
        assertFalse(output.toString().contains("COOKIE") || output.toString().contains("ICON"));
        Archive restored = Archive.read(output.toString());
        assertEquals(initial.folderRows(), restored.folderRows());
        assertEquals(initial.linkRows(), restored.linkRows());
    }

    @Test public void netscapeImportSkipsScriptsCommentsUnsafeSchemesAndUnknownAttributes() throws IOException {
        Archive archive = Archive.read("""
                <!DOCTYPE NETSCAPE-Bookmark-file-1>
                <DL><p>
                <!-- <A HREF='https://comment.example.invalid/'>hidden</A> -->
                <ScRiPt data-untrusted=">">
                  '<A HREF="https://script.example.invalid/">hidden</A>';
                </sCrIpT >
                <STYLE><A HREF='https://style.example.invalid/'>hidden</A></STYLE>
                <TEMPLATE>
                  <SCRIPT>'</template><A HREF="https://nested-script.example.invalid/">hidden</A>';</SCRIPT>
                  <A HREF="https://template.example.invalid/">hidden</A>
                </TEMPLATE>
                <A HREF="java&#x73;cript:void(0)">Unsafe</A>
                <A HREF="data:text/html,example">Unsafe</A>
                <A HREF="file:///local/file">Unsafe</A>
                <A HREF="https://user:secret@example.invalid/">Unsafe</A>
                <A DATA-UNKNOWN="href='https://attribute.example.invalid/'">Missing href</A>
                <A ONCLICK="ignored" DATA-UNKNOWN=">" HREF="https://safe.example.invalid/"
                    HREF="https://duplicate-attribute.example.invalid/">Visible &amp; safe</A>
                </DL><p>
                """);
        assertEquals(1, archive.links.size());
        assertEquals("https://safe.example.invalid/", archive.links.get(0).address);
        assertEquals("Visible & safe", archive.links.get(0).title);
    }

    @Test public void historyTopicsUseTitlePhrasesAndHostsWithDeterministicMembership() {
        List<HistoryEntry> visits = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            visits.add(new HistoryEntry("orchid-" + i, "https://garden" + (i % 2) + ".example.invalid/" + i,
                    "Orchid care treatment " + i, 10 + i));
        }
        visits.add(new HistoryEntry("orchid-repeat", visits.get(0).address, "Orchid care", 17));
        visits.add(new HistoryEntry("host-a", "https://www.journal.example.invalid/a", "Complete overview", 5));
        visits.add(new HistoryEntry("host-b", "https://journal.example.invalid/b", "Evening review", 5));
        visits.add(new HistoryEntry("other", "https://elsewhere.example.invalid/", "Weather", 4));
        List<HistoryTopic> topics = HistoryTopic.group(visits);
        assertEquals(3, topics.size());
        assertEquals("Orchid care", topics.get(0).title);
        assertEquals(6, topics.get(0).pageCount);
        assertEquals(7, topics.get(0).entries.size());
        assertEquals("journal.example.invalid", topics.get(1).title);
        assertEquals(List.of("host-a", "host-b"), topics.get(1).entries.stream().map(entry -> entry.id).toList());
        assertEquals(null, topics.get(2).title);
        assertEquals("other", topics.get(2).entries.get(0).id);

        Collections.shuffle(visits, new Random(42));
        assertEquals(topicVisits(topics), topicVisits(HistoryTopic.group(visits)));
    }

    @Test public void historyTopicsSpanVisitPagesAndCountDistinctAddresses() throws Exception {
        List<HistoryEntry> visits = new ArrayList<>();
        for (int i = 0; i < 205; i++) {
            visits.add(new HistoryEntry("orchid-" + i, "https://garden.invalid/" + (i % 204),
                    "Orchid care " + i, 2L * i));
        }
        for (int i = 0; i < 201; i++) {
            visits.add(new HistoryEntry("lunar-" + i, "https://moon.invalid/" + i,
                    "Lunar orbit " + i, 2L * i + 1));
        }
        visits.add(new HistoryEntry("other", "https://other.invalid/", "Weather", -1));
        HistoryDao dao = topicDao(visits);
        HistoryTopic.Page first = dao.libraryHistoryTopicPage("", 200, 0);
        HistoryTopic.Page second = dao.libraryHistoryTopicPage("", 200, 200);
        HistoryTopic.Page last = dao.libraryHistoryTopicPage("", 200, 400);
        assertEquals(List.of("Orchid care"), first.topics.stream().map(topic -> topic.title).toList());
        assertEquals(204, first.topics.get(0).pageCount);
        assertEquals(200, first.topics.get(0).entries.size());
        assertEquals(List.of("Orchid care", "Lunar orbit"), second.topics.stream().map(topic -> topic.title).toList());
        assertEquals(List.of(204, 201), second.topics.stream().map(topic -> topic.pageCount).toList());
        assertEquals(List.of(5, 195), second.topics.stream().map(topic -> topic.entries.size()).toList());
        assertEquals(List.of(201, 1), last.topics.stream().map(topic -> topic.pageCount).toList());
        assertEquals(List.of(6, 1), last.topics.stream().map(topic -> topic.entries.size()).toList());
        assertTrue(first.hasMore);
        assertTrue(second.hasMore);
        assertFalse(last.hasMore);
        List<String> actual = List.of(first, second, last).stream().flatMap(page -> page.topics.stream())
                .flatMap(topic -> topic.entries.stream()).map(entry -> entry.id).toList();
        assertEquals(407, actual.size());
        assertEquals(407, actual.stream().distinct().count());
        assertEquals(HistoryTopic.group(visits).stream().flatMap(topic -> topic.entries.stream())
                .map(entry -> entry.id).toList(), actual);
        HistoryTopic.Page searched = dao.libraryHistoryTopicPage("ORCHID", 200, 200);
        assertEquals(1, searched.topics.size());
        assertEquals(204, searched.topics.get(0).pageCount);
        assertEquals(5, searched.topics.get(0).entries.size());
        assertFalse(searched.hasMore);
        assertTrue(dao.libraryHistoryTopicPage("missing", 200, 0).topics.isEmpty());
        assertTrue(dao.libraryHistoryTopicPage("", 200, 600).topics.isEmpty());
        assertEquals(topicVisits(first.topics), topicVisits(dao.libraryHistoryTopicPage("", 200, -10).topics));
    }

    @Test public void historyTopicMembershipUsesVisitsBeyondTheVisiblePage() throws Exception {
        List<HistoryEntry> visits = new ArrayList<>();
        visits.add(new HistoryEntry("new", "https://garden.invalid/new", "Orchid care", 201));
        for (int i = 1; i < 200; i++) {
            visits.add(new HistoryEntry("filler-" + i, "https://filler-" + i + ".invalid/", "", i));
        }
        visits.add(new HistoryEntry("old", "https://garden.invalid/old", "Orchid care", 0));
        HistoryDao dao = topicDao(visits);
        HistoryTopic.Page first = dao.libraryHistoryTopicPage("", 200, 0);
        assertEquals("Orchid care", first.topics.get(0).title);
        assertEquals(2, first.topics.get(0).pageCount);
        assertEquals(List.of("new", "old"), first.topics.get(0).entries.stream().map(entry -> entry.id).toList());
        assertEquals(null, first.topics.get(1).title);
        assertEquals(199, first.topics.get(1).pageCount);
        assertTrue(first.hasMore);
        HistoryTopic.Page last = dao.libraryHistoryTopicPage("", 200, 200);
        assertEquals(1, last.topics.size());
        assertEquals(199, last.topics.get(0).pageCount);
        assertEquals(List.of("filler-1"), last.topics.get(0).entries.stream().map(entry -> entry.id).toList());
        assertFalse(last.hasMore);
    }

    @Test public void historyCandidateFilterPreservesPhraseWordAndHostGroups() throws Exception {
        List<HistoryEntry> visits = new ArrayList<>();
        for (int i = 0; i < 205; i++) {
            visits.add(new HistoryEntry("other-" + i, "https://other-" + i + ".invalid/", "", i));
        }
        visits.add(new HistoryEntry("phrase-a", "https://garden-a.invalid/", "Orchid care", 400));
        visits.add(new HistoryEntry("phrase-b", "https://garden-b.invalid/", "Orchid care", 1));
        visits.add(new HistoryEntry("word-a", "https://nebula-a.invalid/", "Nebula", 399));
        visits.add(new HistoryEntry("word-b", "https://nebula-b.invalid/", "Nebula observation", 2));
        visits.add(new HistoryEntry("word-c", "https://nebula-c.invalid/", "Detailed nebula", 3));
        visits.add(new HistoryEntry("host-a", "https://www.journal.invalid/a", "Complete overview", 398));
        visits.add(new HistoryEntry("host-b", "https://journal.invalid/b", "Evening review", 4));
        List<HistoryTopic> expected = HistoryTopic.group(visits);
        assertEquals(List.of("Orchid care", "Nebula", "journal.invalid"),
                expected.subList(0, 3).stream().map(topic -> topic.title).toList());
        assertEquals(List.of(2, 3, 2), expected.subList(0, 3).stream().map(topic -> topic.pageCount).toList());
        HistoryDao dao = topicDao(visits);
        List<String> actual = new ArrayList<>();
        for (int offset = 0; offset < visits.size(); offset += 200) {
            HistoryTopic.Page page = dao.libraryHistoryTopicPage("", 200, offset);
            int rows = 0;
            for (HistoryTopic topic : page.topics) {
                for (HistoryEntry row : topic.entries) {
                    actual.add(row.id + ":" + topic.title + ":" + topic.pageCount);
                    rows++;
                }
            }
            assertTrue(rows <= 200);
            assertEquals(offset + rows < visits.size(), page.hasMore);
        }
        assertEquals(expected.stream().flatMap(topic -> topic.entries.stream()
                .map(row -> row.id + ":" + topic.title + ":" + topic.pageCount)).toList(), actual);
    }

    @Test public void historyTopicScanKeepsFortyThousandLongUrlsPaged() throws Exception {
        String prefix = "https://fixture.invalid/" + "a".repeat(4096);
        IntFunction<HistoryEntry> row = i -> new HistoryEntry("visit-" + i, prefix + "/" + i, "Large history", i);
        HistoryTopic.Page page = largeTopicPage(row);
        assertEquals(1, page.topics.size());
        assertEquals("Large history", page.topics.get(0).title);
        assertEquals(40_000, page.topics.get(0).pageCount);
        assertEquals(200, page.topics.get(0).entries.size());
        assertEquals("visit-39799", page.topics.get(0).entries.get(0).id);
        assertTrue(page.topics.get(0).entries.get(0).address.startsWith(prefix));
        assertTrue(page.hasMore);
    }

    @Test public void historyTopicIndexHandlesFortyThousandVariedTitles() throws Exception {
        HistoryTopic.Page page = largeTopicPage(i -> {
            Random random = new Random(0x5a17L * i + 9);
            StringBuilder title = new StringBuilder("Large history");
            for (int word = 0; word < 12; word++) title.append(" term").append(random.nextInt(4096));
            return new HistoryEntry("visit-" + i, "https://fixture.invalid/" + i, title.toString(), i);
        });
        assertEquals(1, page.topics.size());
        assertEquals("Large history", page.topics.get(0).title);
        assertEquals(40_000, page.topics.get(0).pageCount);
        assertEquals(200, page.topics.get(0).entries.size());
        assertTrue(page.hasMore);
    }

    private static HistoryTopic.Page largeTopicPage(IntFunction<HistoryEntry> row) throws Exception {
        var lookup = MethodHandles.privateLookupIn(HistoryDao.class, MethodHandles.lookup());
        int[] scanned = {0};
        HistoryDao dao = (HistoryDao) Proxy.newProxyInstance(HistoryDao.class.getClassLoader(),
                new Class<?>[]{HistoryDao.class}, (proxy, method, args) -> {
                    if (method.isDefault()) {
                        return lookup.unreflectSpecial(method, HistoryDao.class).bindTo(proxy).invokeWithArguments(args);
                    }
                    return switch (method.getName()) {
                        case "libraryHistoryPage", "libraryHistoryAfter" -> {
                            assertEquals("", args[0]);
                            int limit = (int) args[1];
                            int offset = method.getName().equals("libraryHistoryPage") ? (int) args[2]
                                    : 40_000 - Math.toIntExact((long) args[2]);
                            assertTrue(limit <= 200);
                            int count = Math.min(limit, 40_000 - offset);
                            scanned[0] += count;
                            yield IntStream.range(0, count).mapToObj(i -> row.apply(39_999 - offset - i)).toList();
                        }
                        case "visitsById" -> {
                            List<?> ids = (List<?>) args[0];
                            assertTrue(ids.size() <= 200);
                            yield ids.stream().map(id -> row.apply(Integer.parseInt(((String) id).substring(6)))).toList();
                        }
                        default -> throw new AssertionError("Unexpected history operation " + method.getName());
                    };
                });
        HistoryTopic.Page page = dao.libraryHistoryTopicPage("", 200, 200);
        assertEquals(80_000, scanned[0]);
        return page;
    }

    private static HistoryDao topicDao(List<HistoryEntry> visits) throws IllegalAccessException {
        var lookup = MethodHandles.privateLookupIn(HistoryDao.class, MethodHandles.lookup());
        Comparator<HistoryEntry> order = Comparator.comparingLong((HistoryEntry row) -> row.visitedAt)
                .reversed().thenComparing(row -> row.id);
        return (HistoryDao) Proxy.newProxyInstance(HistoryDao.class.getClassLoader(),
                new Class<?>[]{HistoryDao.class}, (proxy, method, args) -> {
                    if (method.isDefault()) {
                        return lookup.unreflectSpecial(method, HistoryDao.class).bindTo(proxy).invokeWithArguments(args);
                    }
                    return switch (method.getName()) {
                        case "libraryHistoryPage" -> {
                            String text = ((String) args[0]).toLowerCase(Locale.ROOT);
                            yield visits.stream().filter(row -> row.title.toLowerCase(Locale.ROOT).contains(text)
                                    || row.address.toLowerCase(Locale.ROOT).contains(text)).sorted(order)
                                    .skip((int) args[2]).limit((int) args[1]).toList();
                        }
                        case "libraryHistoryAfter" -> {
                            String text = ((String) args[0]).toLowerCase(Locale.ROOT);
                            long beforeAt = (long) args[2];
                            String beforeId = (String) args[3];
                            yield visits.stream().filter(row -> (row.visitedAt < beforeAt
                                    || row.visitedAt == beforeAt && row.id.compareTo(beforeId) > 0)
                                    && (row.title.toLowerCase(Locale.ROOT).contains(text)
                                    || row.address.toLowerCase(Locale.ROOT).contains(text)))
                                    .sorted(order).limit((int) args[1]).toList();
                        }
                        case "visitsById" -> visits.stream().filter(row -> ((List<?>) args[0]).contains(row.id))
                                .sorted(order).toList();
                        default -> throw new AssertionError("Unexpected history operation " + method.getName());
                    };
                });
    }

    @Test public void roomMigrationAddsLibraryColumnsTablesAndIndices() {
        List<String> statements = new ArrayList<>();
        SupportSQLiteDatabase schema = (SupportSQLiteDatabase) Proxy.newProxyInstance(
                SupportSQLiteDatabase.class.getClassLoader(), new Class<?>[] {SupportSQLiteDatabase.class},
                (proxy, method, args) -> {
                    if (!method.getName().equals("execSQL")) throw new AssertionError(method.getName());
                    statements.add((String) args[0]);
                    return null;
                });

        HistoryDatabase.MIGRATION_1_2.migrate(schema);

        assertEquals(7, statements.size());
        assertEquals(3, statements.stream().filter(sql -> sql.startsWith("ALTER TABLE bookmarks ADD COLUMN ")).count());
        assertEquals(2, statements.stream().filter(sql -> sql.startsWith("CREATE INDEX IF NOT EXISTS ")).count());
        assertTrue(statements.stream().anyMatch(sql -> sql.contains("DEFAULT 'mobile'")));
        assertTrue(statements.stream().anyMatch(sql -> sql.startsWith("CREATE TABLE IF NOT EXISTS bookmark_folders ")));
        assertTrue(statements.stream().anyMatch(sql -> sql.startsWith("CREATE TABLE IF NOT EXISTS reading_list ")));
    }

    private static Bookmark bookmark(String id, String title, long savedAt, Long openedAt) {
        return new Bookmark(id, title, savedAt, BookmarkFolder.MOBILE_ID, openedAt, "https://" + id + ".invalid/");
    }

    private static List<String> ids(List<Bookmark> rows) {
        return rows.stream().map(bookmark -> bookmark.id).toList();
    }

    private static List<List<String>> topicVisits(List<HistoryTopic> topics) {
        return topics.stream().map(topic -> topic.entries.stream().map(entry -> entry.id).toList()).toList();
    }

    private static final class Archive implements NetscapeBookmarks.Receiver {
        final List<BookmarkFolder> folders = new ArrayList<>();
        final List<Bookmark> links = new ArrayList<>();

        static Archive read(String html) throws IOException {
            Archive archive = new Archive();
            int count = NetscapeBookmarks.read(new StringReader(html), Archive::safeAddress, archive);
            assertEquals(archive.links.size(), count);
            return archive;
        }

        private static String safeAddress(String raw) {
            try {
                URI uri = new URI(raw);
                if (("https".equals(uri.getScheme()) || "http".equals(uri.getScheme()))
                        && uri.getHost() != null && uri.getUserInfo() == null) return uri.toASCIIString();
            } catch (URISyntaxException ignored) {
                // The store supplies its existing web address validator.
            }
            return null;
        }

        @Override public String folder(String parentId, String title) {
            String id = "folder-" + folders.size();
            folders.add(new BookmarkFolder(id, title, parentId));
            return id;
        }

        @Override public void link(String folderId, String address, String title, Long savedAt, Long openedAt) {
            links.add(new Bookmark("link-" + links.size(), title, savedAt == null ? 0 : savedAt, folderId, openedAt, address));
        }

        List<List<String>> folderRows() {
            return folders.stream().map(folder -> List.of(folder.id, folder.parentId, folder.title)).toList();
        }

        List<List<Object>> linkRows() {
            return links.stream().map(link -> List.<Object>of(
                    link.folderId, link.address, link.title, link.savedAt, String.valueOf(link.lastOpenedAt))).toList();
        }
    }
}
