// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import android.os.Bundle;
import android.test.AndroidTestRunner;
import android.test.InstrumentationTestRunner;
import android.util.Log;
import junit.framework.Test;

/**
 * The platform runner with shard arguments (BB111). Without {@code numShards} and {@code shardIndex} it runs exactly
 * what {@link InstrumentationTestRunner} runs, in its order. With them it keeps only this shard of the suite the
 * platform runner built from the {@code class} argument, chosen by {@link ShardSelection}, and writes one
 * {@code LemmaShard} warning line to logcat for CI's merge job. Bad arguments fail the run with a test named after the
 * problem; they never run the whole suite or nothing.
 *
 * <p>Hook: {@code InstrumentationTestRunner.onCreate} asks {@link #getAndroidTestRunner()} for its runner and then
 * calls {@code setTest} with the suite it built, before counting and running the cases.
 */
@SuppressWarnings("deprecation")
public final class ShardingTestRunner extends InstrumentationTestRunner {
    static final String LOG_TAG = "LemmaShard";

    private ShardSelection.Arguments shard;
    private String argumentError;

    @Override
    public void onCreate(Bundle arguments) {
        try {
            shard = ShardSelection.parse(value(arguments, "numShards"), value(arguments, "shardIndex"),
                value(arguments, "shardOffset"));
        } catch (ShardSelection.ShardArgumentException e) {
            argumentError = e.getMessage();
        }
        super.onCreate(arguments);
    }

    @Override
    protected AndroidTestRunner getAndroidTestRunner() {
        return new AndroidTestRunner() {
            @Override
            public void setTest(Test test) {
                ShardSelection.Choice choice = ShardSelection.choose(test, shard, argumentError);
                if (choice.refusal != null) {
                    Log.e(LOG_TAG, "refused: " + choice.refusal);
                } else if (choice.logLine != null) {
                    Log.w(LOG_TAG, choice.logLine);
                }
                super.setTest(choice.suite);
            }
        };
    }

    private static String value(Bundle arguments, String key) {
        return arguments == null ? null : arguments.getString(key);
    }
}
