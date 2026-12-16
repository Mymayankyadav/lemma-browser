// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import junit.framework.Test;
import junit.framework.TestCase;
import junit.framework.TestSuite;

/**
 * Chooses one shard of the device suite (BB111). Pure Java, so the JVM unit tests and the device runner use the same
 * rule: sort the full names {@code class#method}, keep the case at sorted position {@code i} when
 * {@code (i + offset) % numShards == shardIndex}. Every case lands in exactly one shard, shard sizes differ by at most
 * one, and the choice does not depend on the order the runner built the suite in.
 */
final class ShardSelection {
    private ShardSelection() {
    }

    /** The runner arguments as given; any of them may be null when absent. */
    static final class Arguments {
        final Integer numShards;
        final Integer shardIndex;
        final int offset;

        private Arguments(Integer numShards, Integer shardIndex, int offset) {
            this.numShards = numShards;
            this.shardIndex = shardIndex;
            this.offset = offset;
        }

        /** True when the run is sharded; false runs the whole suite exactly as the platform runner does. */
        boolean sharded() {
            return numShards != null;
        }
    }

    /** Thrown for arguments that must never run quietly as an unsharded or empty suite. */
    static final class ShardArgumentException extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        ShardArgumentException(String message) {
            super(message);
        }
    }

    /**
     * Reads {@code numShards}, {@code shardIndex} and {@code shardOffset}. Both of the first two or neither; an offset
     * alone is refused too, because it would mean a regrouping that silently ran everything.
     */
    static Arguments parse(String numShards, String shardIndex, String shardOffset) {
        boolean hasCount = present(numShards);
        boolean hasIndex = present(shardIndex);
        boolean hasOffset = present(shardOffset);
        if (!hasCount && !hasIndex) {
            if (hasOffset) {
                throw new ShardArgumentException("shardOffset needs numShards and shardIndex");
            }
            return new Arguments(null, null, 0);
        }
        if (hasCount != hasIndex) {
            throw new ShardArgumentException("numShards and shardIndex must be given together");
        }
        int count = integer("numShards", numShards);
        int index = integer("shardIndex", shardIndex);
        int offset = hasOffset ? integer("shardOffset", shardOffset) : 0;
        if (count < 1) {
            throw new ShardArgumentException("numShards must be at least 1, got " + count);
        }
        if (index < 0 || index >= count) {
            throw new ShardArgumentException("shardIndex must be between 0 and " + (count - 1) + ", got " + index);
        }
        if (offset < 0) {
            throw new ShardArgumentException("shardOffset must not be negative, got " + offset);
        }
        return new Arguments(count, index, offset);
    }

    /** The names of this shard, in sorted order. Refuses an empty shard of a non-empty suite. */
    static List<String> select(List<String> names, int numShards, int shardIndex, int offset) {
        if (numShards < 1 || shardIndex < 0 || shardIndex >= numShards || offset < 0) {
            throw new ShardArgumentException("invalid shard " + shardIndex + " of " + numShards + " offset " + offset);
        }
        List<String> sorted = sorted(names);
        List<String> selected = new ArrayList<>();
        for (int i = 0; i < sorted.size(); i++) {
            if ((int) (((long) i + offset) % numShards) == shardIndex) {
                selected.add(sorted.get(i));
            }
        }
        if (selected.isEmpty() && !sorted.isEmpty()) {
            throw new ShardArgumentException("shard " + shardIndex + " of " + numShards + " selects none of the "
                + sorted.size() + " tests");
        }
        return selected;
    }

    /** SHA-256 of the sorted full names joined by newlines, so every shard can show it saw the same suite. */
    static String digest(List<String> names) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                .digest(String.join("\n", sorted(names)).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                hex.append(Character.forDigit((b >> 4) & 0xf, 16)).append(Character.forDigit(b & 0xf, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The one logcat line CI's merge job reads: {@code index=… of=… offset=… selected=… total=… digest=…}. */
    static String logLine(Arguments arguments, int selected, List<String> names) {
        return "index=" + arguments.shardIndex + " of=" + arguments.numShards + " offset=" + arguments.offset
            + " selected=" + selected + " total=" + names.size() + " digest=" + digest(names);
    }

    /** What the runner hands to the platform: the suite to run, plus the logcat line or the refusal to report. */
    static final class Choice {
        final Test suite;
        final String logLine;
        final String refusal;

        private Choice(Test suite, String logLine, String refusal) {
            this.suite = suite;
            this.logLine = logLine;
            this.refusal = refusal;
        }
    }

    /**
     * Chooses this shard of the suite the platform runner built. Unsharded: the suite itself, untouched. Sharded: a new
     * suite holding this shard's cases, in sorted order. A refusal replaces the suite with one failing test named after
     * the problem, so bad arguments never pass quietly.
     */
    static Choice choose(Test suite, Arguments arguments, String argumentError) {
        if (argumentError != null) {
            return refused(argumentError);
        }
        if (arguments == null || !arguments.sharded()) {
            return new Choice(suite, null, null);
        }
        List<Test> cases = new ArrayList<>();
        flatten(suite, cases);
        List<String> names = new ArrayList<>(cases.size());
        Map<String, ArrayDeque<Test>> byName = new HashMap<>();
        for (Test test : cases) {
            String name = name(test);
            names.add(name);
            byName.computeIfAbsent(name, key -> new ArrayDeque<>()).add(test);
        }
        List<String> selected;
        try {
            selected = select(names, arguments.numShards, arguments.shardIndex, arguments.offset);
        } catch (ShardArgumentException e) {
            return refused(e.getMessage());
        }
        TestSuite chosen = new TestSuite("shard " + arguments.shardIndex + " of " + arguments.numShards);
        for (String name : selected) {
            chosen.addTest(byName.get(name).removeFirst());
        }
        return new Choice(chosen, logLine(arguments, selected.size(), names), null);
    }

    /** The full name of a case: {@code class#method}. */
    static String name(Test test) {
        if (test instanceof TestCase) {
            return test.getClass().getName() + "#" + ((TestCase) test).getName();
        }
        return test.getClass().getName() + "#" + test;
    }

    private static Choice refused(String problem) {
        TestSuite refused = new TestSuite("shard arguments");
        refused.addTest(TestSuite.warning("Shard arguments: " + problem));
        return new Choice(refused, null, problem);
    }

    private static void flatten(Test test, List<Test> into) {
        if (test instanceof TestSuite) {
            TestSuite suite = (TestSuite) test;
            for (int i = 0; i < suite.testCount(); i++) {
                flatten(suite.testAt(i), into);
            }
        } else {
            into.add(test);
        }
    }

    private static List<String> sorted(List<String> names) {
        List<String> sorted = new ArrayList<>(names);
        Collections.sort(sorted);
        return sorted;
    }

    private static boolean present(String value) {
        return value != null && !value.isEmpty();
    }

    private static int integer(String name, String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            throw new ShardArgumentException(name + " must be a whole number, got \"" + value + "\"");
        }
    }
}
