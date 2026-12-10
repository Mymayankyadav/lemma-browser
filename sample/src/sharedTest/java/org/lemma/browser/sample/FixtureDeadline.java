// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import junit.framework.AssertionFailedError;

/** A blocked platform call must fail its own fixture and leave the JUnit runner free to proceed. */
final class FixtureDeadline {
    interface Action {
        void run() throws Throwable;
    }

    interface WindowProbe {
        String read(Consumer<String> partialState) throws Exception;
    }

    private static final class Worker extends Thread {
        volatile boolean expired;

        Worker(String name, Runnable work) {
            super(work, name);
            setDaemon(true);
        }
    }

    static boolean currentWorkerExpired() {
        return Thread.currentThread() instanceof Worker worker && worker.expired;
    }

    static void run(String name, long testMillis, long cleanupMillis, long diagnosticMillis,
            Action test, Action cleanup, WindowProbe window, Thread uiThread) throws Throwable {
        Throwable failure = null;
        try {
            runPhase(name, testMillis, diagnosticMillis, test, window, uiThread);
        } catch (Throwable primary) {
            failure = primary;
        }
        try {
            runPhase(name + " teardown", cleanupMillis, diagnosticMillis, cleanup, window, uiThread);
        } catch (Throwable secondary) {
            if (failure == null) throw secondary;
            failure.addSuppressed(secondary);
        }
        if (failure != null) throw failure;
    }

    private static void runPhase(String name, long limit, long diagnosticMillis,
            Action action, WindowProbe window, Thread uiThread) throws Throwable {
        var work = new FutureTask<Throwable>(() -> {
            try {
                action.run();
                return null;
            } catch (Throwable failure) {
                return failure;
            }
        });
        var worker = new Worker(name, work);
        worker.start();
        Throwable result;
        try {
            result = work.get(limit, TimeUnit.MILLISECONDS);
        } catch (TimeoutException timeout) {
            StackTraceElement[] blocked = worker.getStackTrace();
            StackTraceElement[] mainStack = uiThread.getStackTrace();
            worker.expired = true;
            work.cancel(true);
            // Allow interrupted fixture code to release its resources before framework teardown.
            worker.join(Math.min(250, diagnosticMillis));
            String state = readWindowState(name, window, diagnosticMillis);
            var failure = new AssertionFailedError(name + " timed out after " + limit + " ms; fixtureWindowState: " + state);
            failure.setStackTrace(blocked);
            var main = new Throwable("Main thread at fixture deadline");
            main.setStackTrace(mainStack);
            failure.addSuppressed(main);
            throw failure;
        } finally {
            if (!work.isDone()) {
                worker.expired = true;
                work.cancel(true);
            }
        }
        if (result != null) throw result;
    }

    private static String readWindowState(String name, WindowProbe window, long limit) {
        var partial = new AtomicReference<>("unavailable");
        var state = new FutureTask<>(() -> window.read(partial::set));
        new Worker(name + " window state", state).start();
        try {
            return state.get(limit, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return partial.get() + " (diagnostic interrupted)";
        } catch (Exception unavailable) {
            return partial.get() + " (diagnostic " + unavailable + ")";
        } finally {
            state.cancel(true);
        }
    }
}
