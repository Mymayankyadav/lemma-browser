// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import static org.junit.Assert.*;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import junit.framework.AssertionFailedError;
import junit.framework.TestCase;
import junit.framework.TestResult;
import junit.framework.TestSuite;
import org.junit.Test;

public class FixtureDeadlineTest {
    @Test(timeout = 5_000) public void hungLaunchAndWindowProbeFailOnlyTheirFixture() throws Exception {
        var releaseLaunch = new CountDownLatch(1);
        var lateLaunch = new CountDownLatch(1);
        var cleaned = new AtomicBoolean();
        var nextRan = new AtomicBoolean();
        var expired = new AtomicBoolean();
        var expiredOnInterrupt = new AtomicBoolean();
        var suite = new TestSuite();
        suite.addTest(new TestCase("hung launch") {
            @Override public void runBare() throws Throwable {
                FixtureDeadline.run(getName(), 250, 1_000, 150, () -> {
                    // Instrumentation.startActivitySync ignores interruption while waiting for onCreate.
                    for (;;) {
                        try {
                            releaseLaunch.await();
                            break;
                        } catch (InterruptedException ignored) {
                            expiredOnInterrupt.set(FixtureDeadline.currentWorkerExpired());
                        }
                    }
                    expired.set(FixtureDeadline.currentWorkerExpired());
                    lateLaunch.countDown();
                }, () -> cleaned.set(true), partial -> {
                    partial.accept("interactive=true, keyguardLocked=false, activeWindow=pending");
                    releaseLaunch.await();
                    return "ready";
                }, Thread.currentThread());
            }
        });
        suite.addTest(new TestCase("next fixture") {
            @Override public void runBare() throws Throwable {
                FixtureDeadline.run(getName(), 1_000, 1_000, 150, () -> {
                    assertTrue(cleaned.get());
                    assertFalse(FixtureDeadline.currentWorkerExpired());
                    nextRan.set(true);
                }, () -> {}, partial -> "ready", Thread.currentThread());
            }
        });
        var result = new TestResult();
        try {
            suite.run(result);
        } finally {
            releaseLaunch.countDown();
        }
        assertTrue(lateLaunch.await(1, TimeUnit.SECONDS));
        assertTrue(expiredOnInterrupt.get());
        assertTrue(expired.get());
        assertTrue(nextRan.get());
        assertEquals(2, result.runCount());
        assertEquals(1, result.failureCount());
        assertEquals(0, result.errorCount());
        Throwable failure = result.failures().nextElement().thrownException();
        assertTrue(failure.getMessage(), failure.getMessage().contains("fixtureWindowState: interactive=true"));
        assertTrue(failure.getMessage(), failure.getMessage().contains("activeWindow=pending"));
        assertTrue(failure.getStackTrace().length > 0);
        assertEquals("Main thread at fixture deadline", failure.getSuppressed()[0].getMessage());
    }

    @Test(timeout = 5_000) public void aHungTeardownCannotHideTheOriginalAssertion() {
        var original = new AssertionFailedError("original assertion");
        Throwable failure = assertThrows(AssertionFailedError.class, () ->
                FixtureDeadline.run("failing fixture", 1_000, 150, 100, () -> { throw original; },
                        () -> new CountDownLatch(1).await(), partial -> "catalogue", Thread.currentThread()));
        assertSame(original, failure);
        assertEquals(1, failure.getSuppressed().length);
        assertTrue(failure.getSuppressed()[0].getMessage().contains("teardown timed out"));
        assertTrue(failure.getSuppressed()[0].getMessage().contains("fixtureWindowState: catalogue"));
    }
}
