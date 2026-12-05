/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.lemma.browser.testing;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.BindException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

public final class FixtureServerTest {
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(2);

    public static void main(String[] args) throws Exception {
        HttpServer server = FixtureServer.start(0);
        try (var client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build()) {
            int port = server.getAddress().getPort();
            require(server.getAddress().getAddress().getHostAddress().equals("127.0.0.1"), "IPv4 loopback binding");

            FixtureReadiness.await(port, REQUEST_TIMEOUT);
            var readiness = get(client, port, "/ready");
            require(readiness.statusCode() == 200, "readiness status");
            require(readiness.headers().firstValue("Content-Type").orElse("").equals("text/plain; charset=utf-8"), "readiness content type");
            require(readiness.body().equals("lemma-fixture-ready\n"), "exact readiness marker");

            var catalogue = get(client, port, "/");
            require(catalogue.statusCode() == 200, "catalogue status");
            require(catalogue.headers().firstValue("Content-Type").orElse("").equals("text/html; charset=utf-8"), "HTML content type");
            require(catalogue.body().contains("Library catalogue"), "catalogue marker");
            require(catalogue.body().contains("href=\"book.html\""), "relative book link");
            var index = get(client, port, "/index.html");
            require(index.statusCode() == 200 && index.body().equals(catalogue.body()), "index alias");

            var book = get(client, port, "/book.html");
            require(book.statusCode() == 200, "book status");
            require(book.body().contains("Catalogue ID L-0001"), "book marker");
            require(book.body().contains("href=\"index.html\""), "relative catalogue link");

            var opener = get(client, port, "/b7-opener.html");
            require(opener.statusCode() == 200 && opener.body().contains("window.open(\"b7-sign-in.html\""), "B7 opener route");
            var signIn = get(client, port, "/b7-sign-in.html");
            require(signIn.statusCode() == 200 && signIn.body().contains("window.opener.postMessage("), "B7 sign-in route");
            var tools = get(client, port, "/b7-tools.html");
            require(tools.statusCode() == 200 && tools.body().contains("Orchid flower"), "B7 toolbar route");
            require(get(client, port, "/missing.html").statusCode() == 404, "missing route status");
            require(get(client, port, "/ready/more").statusCode() == 404, "readiness route matches exactly");

            var post = request(port, "/ready").POST(HttpRequest.BodyPublishers.noBody()).build();
            require(client.send(post, HttpResponse.BodyHandlers.discarding()).statusCode() == 405, "POST rejected");
            requirePortCollisionFails(port);
        } finally {
            server.stop(0);
        }

        requireWrongMarkerFailsReadiness();
        System.out.println("Fixture server host regression passed");
    }

    private static HttpResponse<String> get(HttpClient client, int port, String path)
        throws IOException, InterruptedException {
        return client.send(request(port, path).GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static HttpRequest.Builder request(int port, String path) {
        return HttpRequest.newBuilder(FixtureServer.uri(port, path)).timeout(REQUEST_TIMEOUT);
    }

    private static void requirePortCollisionFails(int port) throws IOException {
        try {
            HttpServer competingServer = FixtureServer.start(port);
            competingServer.stop(0);
            throw new AssertionError("A second fixture server claimed the same port");
        } catch (BindException expected) {
            // The first server still owns the port.
        }
    }

    private static void requireWrongMarkerFailsReadiness() throws IOException, InterruptedException {
        HttpServer wrongServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var servedWrongMarker = new AtomicBoolean();
        wrongServer.createContext("/ready", exchange -> {
            try (exchange) {
                byte[] response = "other-server\n".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
                servedWrongMarker.set(true);
            }
        });
        wrongServer.start();
        try {
            FixtureReadiness.await(wrongServer.getAddress().getPort(), REQUEST_TIMEOUT);
            throw new AssertionError("Readiness accepted a different server on the expected port");
        } catch (IOException expected) {
            require(servedWrongMarker.get(), "readiness reaches the server with the wrong marker");
        } finally {
            wrongServer.stop(0);
        }
    }

    private static void require(boolean condition, String check) {
        if (!condition) {
            throw new AssertionError("Fixture contract failed: " + check);
        }
    }
}
