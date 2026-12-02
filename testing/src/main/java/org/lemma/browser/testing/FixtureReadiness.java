/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.lemma.browser.testing;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public final class FixtureReadiness {
    private static final Duration CHECK_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(1);
    private static final Duration RETRY_INTERVAL = Duration.ofMillis(200);

    public static void main(String[] args) throws IOException, InterruptedException {
        int port = FixtureServer.portArgument(args);
        await(port, CHECK_TIMEOUT);
        System.out.println("Fixture server ready at " + FixtureServer.uri(port, FixtureServer.READY_PATH));
    }

    static void await(int port, Duration timeout) throws IOException, InterruptedException {
        URI uri = FixtureServer.uri(port, FixtureServer.READY_PATH);
        var request = HttpRequest.newBuilder(uri).GET().build();
        var client = HttpClient.newBuilder()
            .connectTimeout(REQUEST_TIMEOUT)
            .proxy(HttpClient.Builder.NO_PROXY)
            .build();

        try {
            long deadline = System.nanoTime() + timeout.toNanos();
            IOException lastFailure;
            long remaining = timeout.toNanos();
            do {
                var pending = client.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                try {
                    var response = pending.get(Math.min(REQUEST_TIMEOUT.toNanos(), remaining), TimeUnit.NANOSECONDS);
                    if (response.statusCode() == 200 && response.body().equals(FixtureServer.READY_MARKER)) {
                        return;
                    }
                    lastFailure = new IOException("Unexpected readiness response (HTTP " + response.statusCode() + ")");
                } catch (ExecutionException | TimeoutException error) {
                    lastFailure = new IOException("Readiness request failed", error);
                } finally {
                    pending.cancel(true);
                }

                remaining = deadline - System.nanoTime();
                if (remaining > 0) {
                    TimeUnit.NANOSECONDS.sleep(Math.min(RETRY_INTERVAL.toNanos(), remaining));
                }
                remaining = deadline - System.nanoTime();
            } while (remaining > 0);

            throw new IOException("Fixture server was not ready at " + uri + " within " + timeout.toMillis() + " ms", lastFailure);
        } finally {
            client.shutdownNow();
        }
    }
}
