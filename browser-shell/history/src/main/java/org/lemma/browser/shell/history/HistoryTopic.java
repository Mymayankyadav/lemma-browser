// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A local cluster of visits to distinct pages. A null title identifies the ungrouped visits. */
public final class HistoryTopic {
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");
    private static final Set<String> STOP_WORDS = new HashSet<>(Arrays.asList(
            "about", "and", "are", "can", "for", "from", "how", "into", "the", "this", "that",
            "their", "there", "was", "what", "when", "where", "which", "will", "with", "you", "your"
    ));
    private static final Comparator<HistoryEntry> VISIT_ORDER =
            Comparator.comparingLong((HistoryEntry entry) -> entry.visitedAt).reversed().thenComparing(entry -> entry.id);

    @Nullable public final String title;
    @NonNull public final List<HistoryEntry> entries;
    public final int pageCount;

    private HistoryTopic(@Nullable String title, List<HistoryEntry> entries, int pageCount) {
        this.title = title;
        this.entries = Collections.unmodifiableList(entries);
        this.pageCount = pageCount;
    }

    static List<HistoryTopic> group(List<HistoryEntry> visits) {
        List<HistoryEntry> ordered = new ArrayList<>(visits);
        ordered.sort(VISIT_ORDER);
        Index index = new Index();
        Map<String, HistoryEntry> rows = new HashMap<>();
        for (HistoryEntry entry : ordered) {
            index.add(entry);
            rows.put(entry.id, entry);
        }
        List<HistoryTopic> topics = new ArrayList<>();
        for (Group group : index.groups()) topics.add(materialize(group, group.visits, rows));
        return topics;
    }

    /** A bounded slice of globally assigned topics, with each topic's complete distinct-page count. */
    public static final class Page {
        @NonNull public final List<HistoryTopic> topics;
        public final boolean hasMore;

        private Page(List<HistoryTopic> topics, boolean hasMore) {
            this.topics = Collections.unmodifiableList(topics);
            this.hasMore = hasMore;
        }
    }

    static Page page(HistoryDao dao, String text, int limit, int offset) {
        if (limit < 1 || limit > 200) throw new IllegalArgumentException("Invalid history page size");
        List<HistoryEntry> batch = dao.libraryHistoryPage(text, 200, 0);
        Index index = new Index(batch.size() < 200 ? null : new CandidateCounts());
        if (index.counts != null) {
            scan(dao, text, batch, index.counts::record);
            batch = dao.libraryHistoryPage(text, 200, 0);
        }
        // Do not retain full URLs or titles from the scan: large histories can exceed the app heap.
        scan(dao, text, batch, index::add);
        List<Group> groups = index.groups();
        int skip = Math.max(0, offset);
        int remaining = limit;
        List<HistoryTopic> topics = new ArrayList<>();
        for (Group group : groups) {
            if (skip >= group.visits.size()) {
                skip -= group.visits.size();
                continue;
            }
            int end = skip + Math.min(remaining, group.visits.size() - skip);
            List<Visit> visible = group.visits.subList(skip, end);
            List<String> ids = new ArrayList<>();
            for (Visit visit : visible) ids.add(visit.id);
            Map<String, HistoryEntry> rows = new HashMap<>();
            for (HistoryEntry entry : dao.visitsById(ids)) rows.put(entry.id, entry);
            topics.add(materialize(group, visible, rows));
            remaining -= visible.size();
            if (remaining == 0) break;
            skip = 0;
        }
        return new Page(topics, (long) Math.max(0, offset) + limit < index.ordered.size());
    }

    private static void scan(HistoryDao dao, String text, List<HistoryEntry> batch, Consumer<HistoryEntry> receive) {
        while (true) {
            for (HistoryEntry entry : batch) receive.accept(entry);
            if (batch.size() < 200) return;
            HistoryEntry last = batch.get(batch.size() - 1);
            batch = dao.libraryHistoryAfter(text, 200, last.visitedAt, last.id);
        }
    }

    private static HistoryTopic materialize(Group group, List<Visit> visits, Map<String, HistoryEntry> rows) {
        List<HistoryEntry> entries = new ArrayList<>();
        for (Visit visit : visits) entries.add(Objects.requireNonNull(rows.get(visit.id)));
        return new HistoryTopic(group.title, entries, group.pageCount);
    }

    private static final class Visit {
        final String id;
        final ByteBuffer address;
        final long visitedAt;

        Visit(HistoryEntry entry, MessageDigest digest) {
            id = entry.id;
            address = ByteBuffer.wrap(digest.digest(entry.address.getBytes(StandardCharsets.UTF_8)));
            visitedAt = entry.visitedAt;
        }
    }

    private static final class Group {
        final String title;
        final List<Visit> visits;
        final int pageCount;

        Group(String title, List<Visit> visits) {
            this.title = title;
            this.visits = visits;
            Set<ByteBuffer> addresses = new HashSet<>();
            for (Visit visit : visits) addresses.add(visit.address);
            pageCount = addresses.size();
        }
    }

    private static final class Index {
        final List<Visit> ordered = new ArrayList<>();
        final Map<String, List<Visit>> phrases = new LinkedHashMap<>();
        final Map<String, List<Visit>> words = new LinkedHashMap<>();
        final Map<String, List<Visit>> hosts = new LinkedHashMap<>();
        final MessageDigest digest;
        CandidateCounts counts;

        Index() {
            this(null);
        }

        Index(CandidateCounts counts) {
            this.counts = counts;
            try {
                digest = MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException unavailable) {
                throw new IllegalStateException(unavailable);
            }
        }

        void add(HistoryEntry entry) {
            Visit visit = new Visit(entry, digest);
            ordered.add(visit);
            candidates(entry, (kind, key) -> {
                if (counts == null || counts.eligible(kind, key)) {
                    addTo(kind == 0 ? phrases : kind == 1 ? words : hosts, key, visit);
                }
            });
        }

        List<Group> groups() {
            counts = null;
            Set<String> assigned = new HashSet<>();
            List<Group> topics = new ArrayList<>();
            collect(phrases, 2, assigned, topics);
            phrases.clear();
            if (assigned.size() < ordered.size()) collect(words, 3, assigned, topics);
            words.clear();
            if (assigned.size() < ordered.size()) collect(hosts, 2, assigned, topics);
            hosts.clear();
            topics.sort(Comparator.comparing((Group group) -> group.visits.get(0),
                    Comparator.comparingLong((Visit visit) -> visit.visitedAt).reversed().thenComparing(visit -> visit.id)));
            List<Visit> ungrouped = new ArrayList<>();
            for (Visit visit : ordered) {
                if (!assigned.contains(visit.id)) ungrouped.add(visit);
            }
            if (!ungrouped.isEmpty()) topics.add(new Group(null, ungrouped));
            return topics;
        }
    }

    private interface CandidateSink {
        void add(int kind, String key);
    }

    private static void candidates(HistoryEntry entry, CandidateSink sink) {
        List<String> tokens = titleWords(entry.title);
        Set<String> pairs = new LinkedHashSet<>();
        for (int i = 1; i < tokens.size(); i++) pairs.add(tokens.get(i - 1) + " " + tokens.get(i));
        for (String phrase : pairs) sink.add(0, sentenceCase(phrase));
        for (String word : new LinkedHashSet<>(tokens)) sink.add(1, sentenceCase(word));
        String host = host(entry.address);
        if (host != null) sink.add(2, host);
    }

    /**
     * A fixed-size counting filter avoids retaining every one-off phrase in a large history.
     * Collisions only over-count, so every potentially eligible candidate survives the first
     * pass. Exact distinct-address counts and assignment still decide groups in the second.
     */
    private static final class CandidateCounts {
        private static final int MASK = (1 << 22) - 1;
        private final byte[][] buckets = new byte[3][MASK + 1];

        void record(HistoryEntry entry) {
            candidates(entry, (kind, key) -> count(kind, key, true));
        }

        boolean eligible(int kind, String key) {
            return count(kind, key, false) >= (kind == 1 ? 3 : 2);
        }

        private int count(int kind, String key, boolean add) {
            long hash = 0xcbf29ce484222325L ^ kind;
            for (int i = 0; i < key.length(); i++) {
                hash = (hash ^ key.charAt(i)) * 0x100000001b3L;
            }
            hash ^= hash >>> 33;
            hash *= 0xff51afd7ed558ccdL;
            hash ^= hash >>> 33;
            int start = (int) hash;
            int step = (int) (hash >>> 32) | 1;
            int minimum = 3;
            for (int i = 0; i < buckets.length; i++) {
                int slot = (start + i * step) & MASK;
                if (add && buckets[i][slot] < 3) buckets[i][slot]++;
                minimum = Math.min(minimum, buckets[i][slot]);
            }
            return minimum;
        }
    }

    private static void collect(
        Map<String, List<Visit>> candidates, int minimumPages, Set<String> assigned, List<Group> topics
    ) {
        List<Group> eligible = new ArrayList<>();
        for (Map.Entry<String, List<Visit>> candidate : candidates.entrySet()) {
            if (candidate.getValue().size() < minimumPages) continue;
            List<Visit> available = candidate.getValue();
            if (!assigned.isEmpty()) {
                available = new ArrayList<>();
                for (Visit entry : candidate.getValue()) {
                    if (!assigned.contains(entry.id)) available.add(entry);
                }
            }
            if (available.size() < minimumPages) continue;
            Group topic = new Group(candidate.getKey(), available);
            if (topic.pageCount >= minimumPages) eligible.add(topic);
        }
        eligible.sort(Comparator.comparingInt((Group topic) -> topic.pageCount).reversed());
        for (Group candidate : eligible) {
            List<Visit> available = new ArrayList<>();
            for (Visit entry : candidate.visits) {
                if (!assigned.contains(entry.id)) available.add(entry);
            }
            if (available.size() < minimumPages) continue;
            Group topic = new Group(candidate.title, available);
            if (topic.pageCount < minimumPages) continue;
            topics.add(topic);
            for (Visit entry : topic.visits) assigned.add(entry.id);
        }
    }

    private static void addTo(Map<String, List<Visit>> index, String key, Visit entry) {
        index.computeIfAbsent(key, ignored -> new ArrayList<>()).add(entry);
    }

    private static List<String> titleWords(String title) {
        List<String> tokens = new ArrayList<>();
        Matcher matcher = WORD.matcher(title.toLowerCase(Locale.ROOT));
        while (matcher.find()) {
            String word = matcher.group();
            if (word.length() >= 3 && !STOP_WORDS.contains(word) && word.codePoints().anyMatch(Character::isLetter)) {
                tokens.add(word);
            }
        }
        return tokens;
    }

    private static String sentenceCase(String word) {
        int end = Character.charCount(word.codePointAt(0));
        return word.substring(0, end).toUpperCase(Locale.ROOT) + word.substring(end);
    }

    @Nullable private static String host(String address) {
        try {
            String host = new URI(address).getHost();
            if (host == null) return null;
            String lower = host.toLowerCase(Locale.ROOT);
            return lower.startsWith("www.") ? lower.substring(4) : lower;
        } catch (URISyntaxException invalidAddress) {
            return null;
        }
    }
}
