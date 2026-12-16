// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import junit.framework.TestCase;
import junit.framework.TestResult;
import junit.framework.TestSuite;
import org.junit.Test;

/** BB111: the shard rule the device runner uses. */
public final class ShardSelectionTest {
    private static List<String> suite(int size) {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            names.add("org.lemma.browser.sample." + (i % 7 == 0 ? "B28FixtureTest" : "FixtureTest") + "#test" + i);
        }
        return names;
    }

    @Test
    public void everyCaseLandsInExactlyOneShardWithBalancedSizes() {
        List<String> names = suite(230);
        for (int shards = 1; shards <= 5; shards++) {
            for (int offset = 0; offset <= 4; offset++) {
                Map<String, Integer> seen = new HashMap<>();
                int smallest = Integer.MAX_VALUE;
                int largest = 0;
                for (int index = 0; index < shards; index++) {
                    List<String> chosen = ShardSelection.select(names, shards, index, offset);
                    smallest = Math.min(smallest, chosen.size());
                    largest = Math.max(largest, chosen.size());
                    for (String name : chosen) {
                        seen.merge(name, 1, Integer::sum);
                    }
                }
                assertEquals("shards " + shards + " offset " + offset, names.size(), seen.size());
                for (int count : seen.values()) {
                    assertEquals(1, count);
                }
                assertTrue("sizes differ by more than one", largest - smallest <= 1);
            }
        }
    }

    @Test
    public void theChoiceDoesNotDependOnInputOrder() {
        List<String> names = suite(230);
        List<String> shuffled = new ArrayList<>(names);
        Collections.shuffle(shuffled, new Random(11));
        for (int index = 0; index < 3; index++) {
            assertEquals(ShardSelection.select(names, 3, index, 1), ShardSelection.select(shuffled, 3, index, 1));
        }
        assertEquals(ShardSelection.digest(names), ShardSelection.digest(shuffled));
    }

    @Test
    public void oneShardIsTheWholeSuiteInSortedOrder() {
        List<String> names = suite(230);
        List<String> sorted = new ArrayList<>(names);
        Collections.sort(sorted);
        assertEquals(sorted, ShardSelection.select(names, 1, 0, 0));
        assertEquals(sorted, ShardSelection.select(names, 1, 0, 3));
    }

    @Test
    public void anOffsetRegroupsTheSuite() {
        List<String> names = suite(230);
        assertNotEquals(ShardSelection.select(names, 3, 0, 0), ShardSelection.select(names, 3, 0, 1));
    }

    @Test
    public void theDigestChangesWhenTheSuiteChanges() {
        List<String> names = suite(230);
        List<String> fewer = new ArrayList<>(names.subList(1, names.size()));
        assertNotEquals(ShardSelection.digest(names), ShardSelection.digest(fewer));
        assertEquals(64, ShardSelection.digest(names).length());
    }

    @Test
    public void noArgumentsMeansNotSharded() {
        assertFalse(ShardSelection.parse(null, null, null).sharded());
        assertFalse(ShardSelection.parse("", "", "").sharded());
        ShardSelection.Arguments arguments = ShardSelection.parse("3", "2", "1");
        assertTrue(arguments.sharded());
        assertEquals(3, (int) arguments.numShards);
        assertEquals(2, (int) arguments.shardIndex);
        assertEquals(1, arguments.offset);
        assertEquals(0, ShardSelection.parse("3", "0", null).offset);
    }

    @Test
    public void badArgumentsAreRefused() {
        assertRefused("3", null, null);
        assertRefused(null, "0", null);
        assertRefused(null, null, "1");
        assertRefused("0", "0", null);
        assertRefused("3", "3", null);
        assertRefused("3", "-1", null);
        assertRefused("3", "0", "-1");
        assertRefused("three", "0", null);
        assertThrows(ShardSelection.ShardArgumentException.class, () -> ShardSelection.select(suite(2), 3, 2, 0));
        assertThrows(ShardSelection.ShardArgumentException.class, () -> ShardSelection.select(suite(9), 3, 3, 0));
    }

    @Test
    public void theLogLineCarriesCountsAndDigest() {
        List<String> names = suite(10);
        ShardSelection.Arguments arguments = ShardSelection.parse("3", "1", "0");
        String line = ShardSelection.logLine(arguments, 3, names);
        assertEquals("index=1 of=3 offset=0 selected=3 total=10 digest=" + ShardSelection.digest(names), line);
    }

    /** Two JUnit 3 classes the way the platform runner builds them: one suite per class inside one suite. */
    public static final class Alpha extends TestCase {
        public void testOne() {
        }

        public void testTwo() {
        }

        public void testThree() {
        }

        public void testFour() {
        }
    }

    public static final class Beta extends TestCase {
        public void testOne() {
        }

        public void testTwo() {
        }

        public void testThree() {
        }
    }

    private static TestSuite platformSuite() {
        TestSuite suite = new TestSuite("platform");
        suite.addTestSuite(Alpha.class);
        suite.addTestSuite(Beta.class);
        return suite;
    }

    private static List<String> names(junit.framework.Test test) {
        List<String> names = new ArrayList<>();
        if (test instanceof TestSuite) {
            TestSuite suite = (TestSuite) test;
            for (int i = 0; i < suite.testCount(); i++) {
                names.addAll(names(suite.testAt(i)));
            }
        } else {
            names.add(ShardSelection.name(test));
        }
        return names;
    }

    @Test
    public void unshardedRunsTheSameSuiteObject() {
        TestSuite suite = platformSuite();
        ShardSelection.Choice choice = ShardSelection.choose(suite, ShardSelection.parse(null, null, null), null);
        assertTrue(choice.suite == suite);
        assertEquals(null, choice.logLine);
        assertEquals(null, choice.refusal);
    }

    @Test
    public void shardsOfARealSuiteCoverItOnceAndRun() {
        List<String> all = names(platformSuite());
        assertEquals(7, all.size());
        List<String> union = new ArrayList<>();
        for (int index = 0; index < 3; index++) {
            ShardSelection.Choice choice = ShardSelection.choose(platformSuite(), ShardSelection.parse("3", "" + index, "0"), null);
            List<String> chosen = names(choice.suite);
            union.addAll(chosen);
            assertTrue(choice.logLine.startsWith("index=" + index + " of=3 offset=0 selected=" + chosen.size() + " total=7 digest="));
            TestResult result = new TestResult();
            choice.suite.run(result);
            assertEquals(chosen.size(), result.runCount());
            assertEquals(0, result.failureCount() + result.errorCount());
        }
        Collections.sort(union);
        List<String> sorted = new ArrayList<>(all);
        Collections.sort(sorted);
        assertEquals(sorted, union);
        assertTrue(all.contains(Alpha.class.getName() + "#testOne"));
    }

    @Test
    public void refusedArgumentsRunOneFailingTest() {
        ShardSelection.Choice bad = ShardSelection.choose(platformSuite(), null, "numShards and shardIndex must be given together");
        assertEquals("numShards and shardIndex must be given together", bad.refusal);
        TestResult result = new TestResult();
        bad.suite.run(result);
        assertEquals(1, result.runCount());
        assertEquals(1, result.failureCount());

        ShardSelection.Choice empty = ShardSelection.choose(platformSuite(), ShardSelection.parse("9", "8", "0"), null);
        assertTrue(empty.refusal.contains("selects none of the 7 tests"));
        result = new TestResult();
        empty.suite.run(result);
        assertEquals(1, result.failureCount());
    }

    private static void assertRefused(String shards, String index, String offset) {
        assertThrows(ShardSelection.ShardArgumentException.class, () -> ShardSelection.parse(shards, index, offset));
    }
}
