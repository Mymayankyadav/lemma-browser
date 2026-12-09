// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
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

    private HistoryTopic(@Nullable String title, List<HistoryEntry> entries) {
        this.title = title;
        this.entries = Collections.unmodifiableList(entries);
        Set<String> addresses = new HashSet<>();
        for (HistoryEntry entry : entries) addresses.add(entry.address);
        pageCount = addresses.size();
    }

    static List<HistoryTopic> group(List<HistoryEntry> visits) {
        List<HistoryEntry> ordered = new ArrayList<>(visits);
        ordered.sort(VISIT_ORDER);
        Map<String, List<HistoryEntry>> phrases = new LinkedHashMap<>();
        Map<String, List<HistoryEntry>> words = new LinkedHashMap<>();
        Map<String, List<HistoryEntry>> hosts = new LinkedHashMap<>();

        for (HistoryEntry entry : ordered) {
            List<String> tokens = titleWords(entry.title);
            Set<String> pairs = new LinkedHashSet<>();
            for (int i = 1; i < tokens.size(); i++) pairs.add(tokens.get(i - 1) + " " + tokens.get(i));
            for (String phrase : pairs) add(phrases, sentenceCase(phrase), entry);
            for (String word : new LinkedHashSet<>(tokens)) add(words, sentenceCase(word), entry);
            String host = host(entry.address);
            if (host != null) add(hosts, host, entry);
        }

        Set<String> assigned = new HashSet<>();
        List<HistoryTopic> topics = new ArrayList<>();
        collect(phrases, 2, assigned, topics);
        collect(words, 3, assigned, topics);
        collect(hosts, 2, assigned, topics);
        topics.sort(Comparator.comparing(topic -> topic.entries.get(0), VISIT_ORDER));

        List<HistoryEntry> ungrouped = new ArrayList<>();
        for (HistoryEntry entry : ordered) {
            if (!assigned.contains(entry.id)) ungrouped.add(entry);
        }
        if (!ungrouped.isEmpty()) topics.add(new HistoryTopic(null, ungrouped));
        return topics;
    }

    private static void collect(
        Map<String, List<HistoryEntry>> candidates, int minimumPages, Set<String> assigned, List<HistoryTopic> topics
    ) {
        List<HistoryTopic> eligible = new ArrayList<>();
        for (Map.Entry<String, List<HistoryEntry>> candidate : candidates.entrySet()) {
            if (candidate.getValue().size() < minimumPages) continue;
            List<HistoryEntry> available = new ArrayList<>();
            for (HistoryEntry entry : candidate.getValue()) {
                if (!assigned.contains(entry.id)) available.add(entry);
            }
            HistoryTopic topic = new HistoryTopic(candidate.getKey(), available);
            if (topic.pageCount >= minimumPages) eligible.add(topic);
        }
        eligible.sort(Comparator.comparingInt((HistoryTopic topic) -> topic.pageCount).reversed());
        for (HistoryTopic candidate : eligible) {
            List<HistoryEntry> available = new ArrayList<>();
            for (HistoryEntry entry : candidate.entries) {
                if (!assigned.contains(entry.id)) available.add(entry);
            }
            HistoryTopic topic = new HistoryTopic(candidate.title, available);
            if (topic.pageCount < minimumPages) continue;
            topics.add(topic);
            for (HistoryEntry entry : topic.entries) assigned.add(entry.id);
        }
    }

    private static void add(Map<String, List<HistoryEntry>> index, String key, HistoryEntry entry) {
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
