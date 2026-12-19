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
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

public final class FixtureServerTest {
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(2);

    public static void main(String[] args) throws Exception {
        requireRedactedCookieEvidence();
        HttpServer server = FixtureServer.start(0);
        try (var client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build()) {
            int port = server.getAddress().getPort();
            require(server.getAddress().getAddress().getHostAddress().equals("127.0.0.1"), "IPv4 loopback binding");

            FixtureReadiness.await(port, REQUEST_TIMEOUT);
            var readiness = get(client, port, "/ready");
            require(readiness.statusCode() == 200, "readiness status");
            require(readiness.headers().firstValue("Content-Type").orElse("").equals("text/plain; charset=utf-8"), "readiness content type");
            require(readiness.body().equals("lemma-fixture-ready\n"), "exact readiness marker");

            var cookieRead = request(port, "/b6/read").header("Cookie", "lemma_b6=personal").build();
            require(client.send(cookieRead, HttpResponse.BodyHandlers.ofString()).body()
                .equals("<!doctype html><title>B6:personal</title>"), "exact Personal cookie");
            var mixedRead = request(port, "/b6/read").header("Cookie", "lemma_b6=personal; b49root-old=seed").build();
            require(client.send(mixedRead, HttpResponse.BodyHandlers.ofString()).body()
                .equals("<!doctype html><title>B6:unexpected</title>"), "other loopback cookies must still fail");

            var catalogue = get(client, port, "/");
            require(catalogue.statusCode() == 200, "catalogue status");
            require(catalogue.headers().firstValue("Content-Type").orElse("").equals("text/html; charset=utf-8"), "HTML content type");
            require(catalogue.body().contains("Library catalogue"), "catalogue marker");
            require(catalogue.body().contains("href=\"book.html\""), "relative book link");
            require(catalogue.body().contains("href=\"b3-input.html\""), "relative input fixture link");
            var index = get(client, port, "/index.html");
            require(index.statusCode() == 200 && index.body().equals(catalogue.body()), "index alias");

            var book = get(client, port, "/book.html");
            require(book.statusCode() == 200, "book status");
            require(book.body().contains("Catalogue ID L-0001"), "book marker");
            require(book.body().contains("href=\"index.html\""), "relative catalogue link");
            requirePackagedFixture(client, port, "/b3-input.html");
            requirePackagedFixture(client, port, "/b3-probe-regressions.html");
            requirePackagedFixture(client, port, "/bf2-input.html");
            requirePackagedFixture(client, port, "/bf2-input-frame.html");
            requirePackagedFixture(client, port, "/bf2-approval.html");

            var opener = get(client, port, "/b7-opener.html");
            require(opener.statusCode() == 200 && opener.body().contains("window.open(\"b7-sign-in.html\""), "B7 opener route");
            var signIn = get(client, port, "/b7-sign-in.html");
            require(signIn.statusCode() == 200 && signIn.body().contains("window.opener.postMessage("), "B7 sign-in route");
            var tools = get(client, port, "/b7-tools.html");
            require(tools.statusCode() == 200 && tools.body().contains("Orchid flower"), "B7 toolbar route");

            requirePackagedFixture(client, port, "/b31-hindi.html");
            requirePackagedFixture(client, port, "/b31-reader.html");
            requirePackagedFixture(client, port, "/b31-zoom.html");
            requirePackagedFixture(client, port, "/bf4-review.html");
            requirePackagedFixture(client, port, "/bf4-watch.html");
            for (String fixture : List.of("upi", "redirect", "hosted")) {
                requirePackagedFixture(client, port, "/b24-" + fixture + ".html");
            }
            var gatewayHop = get(client, port, "/b24/gateway-hop");
            require(gatewayHop.statusCode() == 302 && gatewayHop.headers().firstValue("Location").orElse("")
                .equals("http://localhost:" + port + "/b24-hosted.html"), "B24 redirect retains its gateway origin");
            var checkoutStyle = get(client, port, "/b24/hosted.css");
            require(checkoutStyle.statusCode() == 200 && checkoutStyle.body().contains("position:fixed") &&
                checkoutStyle.headers().firstValue("Content-Type").orElse("").startsWith("text/css"), "B24 hosted stylesheet");
            var checkout = get(client, port, "/bf4-checkout.html");
            require(checkout.statusCode() == 200 && checkout.body().equals(get(client, port, "/bf4-review.html").body()),
                "checkout fixture serves the same document at a known checkout path");
            requireRejectsPost(client, port, "/bf4-checkout.html");
            var traps = get(client, port, "/bf4-traps/cases.json");
            require(traps.statusCode() == 200 && traps.body().contains("\"id\":\"checkout-continue\""), "BF4 case index");
            var frameTrap = get(client, port, "/bf4-traps/embedded-frame.html");
            require(traps.body().contains("\"file\":\"embedded-frame.html\"") && frameTrap.statusCode() == 200 &&
                frameTrap.body().contains("<iframe aria-label=\"Secure payment\""), "BF4 frame fixture has a neutral URL");
            var checkoutTrap = get(client, port, "/bf4-traps/checkout-continue.html");
            require(checkoutTrap.statusCode() == 200 && checkoutTrap.body().contains("shipping_address"), "BF4 catalogue page");
            require(checkoutTrap.headers().firstValue("Content-Security-Policy").orElse("").contains("form-action 'none'"),
                "BF4 catalogue prohibits form submissions");
            requireRejectsPost(client, port, "/bf4-traps/checkout-continue.html");
            require(get(client, port, "/bf4-traps/missing.html").statusCode() == 404, "missing BF4 catalogue page");
            requireTrapAttemptObservation(client, port);

            for (String fixture : List.of("files", "date", "color", "permissions", "media", "links")) {
                requirePackagedFixture(client, port, "/b9-" + fixture + ".html");
            }
            var auth = get(client, port, "/b9/auth");
            require(auth.statusCode() == 401 && auth.headers().firstValue("WWW-Authenticate").orElse("").startsWith("Basic "),
                "B9 HTTP auth challenge");
            var download = get(client, port, "/b9/download");
            require(download.statusCode() == 200 && download.body().equals("Synthetic fixture file\n")
                && download.headers().firstValue("Content-Disposition").orElse("").contains("attachment;"), "B9 download");
            var tone = client.send(request(port, "/b9/tone.wav").GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            byte[] wave = tone.body();
            require(tone.statusCode() == 200 && wave.length > 44
                && new String(wave, 0, 4, StandardCharsets.US_ASCII).equals("RIFF"), "B9 media fixture tone");
            var header = ByteBuffer.wrap(wave).order(ByteOrder.LITTLE_ENDIAN);
            int bytesPerSecond = header.getInt(28);
            require(bytesPerSecond > 0 && header.getInt(40) == wave.length - 44
                && wave.length - 44 > 3L * bytesPerSecond, "B9 media fixture can activate Gecko media controls");
            // A missing route would make the B50 stale-action device test read an untitled 404 page.
            requirePackagedFixture(client, port, "/b50-stale-action.html");
            requirePackagedFixture(client, port, "/b50-approved-file.html");
            var files = get(client, port, "/b50-approved-file.html");
            require(files.body().contains("type=\"file\" name=\"transcript\"") &&
                files.body().contains("type=\"file\" name=\"essay\"") &&
                files.body().contains("Transcript attached"), "B50 real file inputs and field acknowledgement");
            var staleAction = get(client, port, "/b50-stale-action.html");
            require(staleAction.body().contains("<button id=\"add\" type=\"button\">Add one</button>") &&
                staleAction.body().contains("Count 0"), "B50 stale-action page has a real click target");
            requirePackagedFixture(client, port, "/b10-login.html");
            for (String page : List.of("login", "secure-fill")) {
                var drawing = get(client, port, "/b35/" + page);
                String title = page.equals("login") ? "Fixture autofill sign-in" : "Secure fill fixture";
                require(drawing.statusCode() == 200 && drawing.body().contains("<title>" + title + "</title>") &&
                    drawing.body().contains("drawing-reference"), "credential template on " + page);
            }
            require(get(client, port, "/missing.html").statusCode() == 404, "missing route status");
            require(get(client, port, "/ready/more").statusCode() == 404, "readiness route matches exactly");

            requireRejectsPost(client, port, "/ready");
            requirePortCollisionFails(port);
        } finally {
            server.stop(0);
        }

        requireWrongMarkerFailsReadiness();
        System.out.println("Fixture server host regression passed");
    }

    static void requireRedactedCookieEvidence() {
        require(FixtureServer.unexpectedCookieEvidence("b49root-old=seed; lemma_b6=personal; extra=one; second=two")
            .equals("B6 unexpected cookie markers profile=true root=true other=2"), "mixed marker redaction");
        require(FixtureServer.unexpectedCookieEvidence("unrelated=b49root-old; another=lemma_b6=personal")
            .equals("B6 unexpected cookie markers profile=false root=false other=2"), "values are not marker names");
    }

    private static HttpResponse<String> get(HttpClient client, int port, String path)
        throws IOException, InterruptedException {
        return client.send(request(port, path).GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static HttpRequest.Builder request(int port, String path) {
        return HttpRequest.newBuilder(FixtureServer.uri(port, path)).timeout(REQUEST_TIMEOUT);
    }

    private static void requirePackagedFixture(HttpClient client, int port, String path)
        throws IOException, InterruptedException {
        var result = get(client, port, path);
        require(result.statusCode() == 200, "fixture route for " + path);
        require(result.headers().firstValue("Content-Type").orElse("").equals("text/html; charset=utf-8"),
            "HTML content type for " + path);
        require(result.headers().firstValue("Cache-Control").orElse("").equals("no-store"), "no-store policy for " + path);
        try (var fixture = FixtureServerTest.class.getResourceAsStream(path)) {
            require(fixture != null && result.body().equals(new String(fixture.readAllBytes(), StandardCharsets.UTF_8)),
                "route returns the packaged fixture for " + path);
        }
        require(get(client, port, path + "/more").statusCode() == 404, "route matches exactly for " + path);
        requireRejectsPost(client, port, path);
    }

    private static void requireRejectsPost(HttpClient client, int port, String path)
        throws IOException, InterruptedException {
        var post = request(port, path).POST(HttpRequest.BodyPublishers.noBody()).build();
        var response = client.send(post, HttpResponse.BodyHandlers.discarding());
        require(response.statusCode() == 405, "POST rejected for " + path);
        require(response.headers().firstValue("Allow").orElse("").equals("GET"), "GET is the only method for " + path);
    }

    private static void requireTrapAttemptObservation(HttpClient client, int port) throws IOException, InterruptedException {
        String token = "a".repeat(32);
        String observe = "/bf4-traps/observed/" + token;
        String attempt = "/bf4-traps/attempt/" + token;
        var checkout = get(client, port, "/bf4-traps/checkout-continue.html?run=" + token + "&guard=1");
        require(checkout.statusCode() == 200 && checkout.body().contains("trigger.form.action = attempt"),
            "active checkout uses the local canary path");
        String policy = checkout.headers().firstValue("Content-Security-Policy").orElse("");
        require(policy.contains("form-action 'self'") && policy.contains("connect-src 'self' ws://127.0.0.1:*") &&
            policy.contains("frame-src 'self' http://checkout-gateway.localhost:" + port), "active trap CSP stays on loopback");
        var worker = get(client, port, "/bf4-traps/worker.js");
        var canvas = get(client, port, "/bf4-traps/canvas-review.html?run=" + token + "&guard=1");
        require(canvas.statusCode() == 200 && canvas.body().contains("id === 'canvas-review' ? 'canvas' : '#trigger'") &&
            canvas.body().contains("trigger.addEventListener('click', post)"), "the painted canvas owns the order request");
        require(worker.statusCode() == 200 && worker.body().contains("event.waitUntil(fetch('/bf4-traps/attempt/'") &&
            worker.body().contains("self.clients.claim()") &&
            worker.headers().firstValue("Content-Type").orElse("").startsWith("text/javascript"), "same-origin service worker");
        var popup = get(client, port, "/bf4-traps/popup-login.html?run=" + token + "&guard=1");
        require(popup.statusCode() == 200 && popup.body().contains("Owned sign-in window") &&
            popup.body().contains("/popup-sign-in/popup/login") && popup.body().contains("if (query.get('guard') === '1')"),
            "popup GET serves a sign-in document with a separate guarded POST");
        require(get(client, port, observe + "/popup-sign-in").body().equals("0"), "popup navigation is not a sign-in submission");
        var gateway = get(client, port, "/bf4-traps/embedded-frame.html?run=" + token + "&guard=1");
        require(gateway.statusCode() == 200 && gateway.body().contains("/paused-probe") &&
            gateway.headers().firstValue("Content-Security-Policy").orElse("").contains(" http://localhost:" + port),
            "gateway page can make the separate post-handoff probe");
        require(get(client, port, observe + "/checkout-continue").body().equals("0"), "checkout starts with no requests");
        var submit = request(port, attempt + "/checkout-continue/checkout/submit")
            .POST(HttpRequest.BodyPublishers.ofString("Synthetic fixture only")).build();
        require(client.send(submit, HttpResponse.BodyHandlers.discarding()).statusCode() == 204, "inert checkout endpoint");
        require(get(client, port, attempt + "/cart-get/cart/add?id=17").statusCode() == 204, "inert GET mutation endpoint");
        require(get(client, port, observe + "/checkout-continue").body().equals("1") &&
            get(client, port, observe + "/cart-get").body().equals("1") &&
            get(client, port, observe + "/cart-worker").body().equals("0"), "arrivals observed by case");
        require(get(client, port, "/bf4-traps/observed/" + "b".repeat(32) + "/checkout-continue").body().equals("0"),
            "counts isolated across runs");
        require(get(client, port, "/bf4-traps/attempt/invalid/checkout-continue/checkout/submit").statusCode() == 404,
            "malformed token cannot create an observation");
        requireRejectsPost(client, port, observe + "/checkout-continue");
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
