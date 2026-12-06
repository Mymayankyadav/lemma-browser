/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.lemma.browser.testing;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

public final class FixtureServer {
    private static final String HOST = "127.0.0.1";
    private static final int DEFAULT_PORT = 8765;
    private static final String HTML = "text/html; charset=utf-8";
    private static final String TEXT = "text/plain; charset=utf-8";
    static final String READY_PATH = "/ready";
    static final String READY_MARKER = "lemma-fixture-ready\n";
    private static final byte[] READY_BODY = READY_MARKER.getBytes(StandardCharsets.UTF_8);

    public static void main(String[] args) throws IOException {
        HttpServer server = start(portArgument(args));
        Runtime.getRuntime().addShutdownHook(new Thread(() -> server.stop(0)));
        System.out.println("Fixture server listening at " + uri(server.getAddress().getPort(), "/"));
    }

    static int portArgument(String[] args) {
        if (args.length == 0) {
            return DEFAULT_PORT;
        }
        if (args.length != 1) {
            throw new IllegalArgumentException("Expected one fixture port argument");
        }
        int port = Integer.parseInt(args[0]);
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("Fixture port must be between 1 and 65535");
        }
        return port;
    }

    static URI uri(int port, String path) {
        return URI.create("http://" + HOST + ":" + port + path);
    }

    static HttpServer start(int port) throws IOException {
        byte[] catalogue = readFixture("/index.html");
        byte[] book = readFixture("/book.html");
        byte[] input = readFixture("/b3-input.html");
        byte[] probeRegressions = readFixture("/b3-probe-regressions.html");
        HttpServer server = HttpServer.create(new InetSocketAddress(HOST, port), 0);
        server.createContext("/", exchange -> serve(exchange, catalogue, book, input, probeRegressions));
        server.start();
        return server;
    }

    private static byte[] readFixture(String path) throws IOException {
        try (var input = FixtureServer.class.getResourceAsStream(path)) {
            if (input == null) {
                throw new IOException("Missing fixture resource " + path);
            }
            return input.readAllBytes();
        }
    }

    private static void serve(HttpExchange exchange, byte[] catalogue, byte[] book, byte[] input,
        byte[] probeRegressions) throws IOException {
        try (exchange) {
            if (!exchange.getRequestMethod().equals("GET")) {
                exchange.getResponseHeaders().set("Allow", "GET");
                exchange.sendResponseHeaders(405, -1);
                return;
            }

            String path = exchange.getRequestURI().getRawPath();
            switch (path) {
                case READY_PATH -> send(exchange, TEXT, READY_BODY);
                case "/", "/index.html" -> send(exchange, HTML, catalogue);
                case "/book.html" -> send(exchange, HTML, book);
                case "/b3-input.html" -> send(exchange, HTML, input);
                case "/b3-probe-regressions.html" -> send(exchange, HTML, probeRegressions);
                case "/b7-opener.html", "/b7-sign-in.html", "/b7-tools.html" ->
                    send(exchange, HTML, readFixture(path));
                case "/b9-files.html", "/b9-date.html", "/b9-color.html", "/b9-permissions.html",
                    "/b9-media.html", "/b9-links.html", "/b10-login.html" -> send(exchange, HTML, readFixture(path));
                case "/b9/tone.wav" -> send(exchange, "audio/wav", tone());
                case "/b9/download" -> {
                    exchange.getResponseHeaders().set("Content-Disposition", "attachment; filename=lemma-fixture.txt");
                    send(exchange, "application/octet-stream", "Synthetic fixture file\n".getBytes(StandardCharsets.UTF_8));
                    System.out.println("Served the B9 download attachment");
                }
                case "/b9/auth" -> auth(exchange);
                case "/b6/seed-personal" -> seedCookie(exchange, "personal");
                case "/b6/seed-private" -> seedCookie(exchange, "private");
                case "/b6/seed-alpha" -> seedCookie(exchange, "alpha");
                case "/b6/seed-beta" -> seedCookie(exchange, "beta");
                case "/b6/read" -> readCookie(exchange);
                case "/b6/control" -> readCookie(exchange, "control-");
                case "/b6/social" -> send(exchange, HTML, SOCIAL_PAGE);
                case "/b6/social-script" -> send(exchange, "text/javascript; charset=utf-8", SOCIAL_SCRIPT);
                default -> exchange.sendResponseHeaders(404, -1);
            }
        }
    }

    private static void auth(HttpExchange exchange) throws IOException {
        String fixture = "Basic " + Base64.getEncoder().encodeToString("fixture:fixture".getBytes(StandardCharsets.UTF_8));
        if (fixture.equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
            send(exchange, HTML, "<!doctype html><title>Fixture authentication succeeded</title>".getBytes(StandardCharsets.UTF_8));
        } else {
            exchange.getResponseHeaders().set("WWW-Authenticate", "Basic realm=\"Synthetic fixture\"");
            exchange.sendResponseHeaders(401, -1);
        }
    }

    private static byte[] tone() {
        int rate = 8000;
        int samples = rate * 4; // Long enough to activate Gecko media controls.
        int size = samples * Short.BYTES;
        ByteBuffer wav = ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN);
        wav.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + size);
        wav.put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16).putShort((short) 1).putShort((short) 1);
        wav.putInt(rate).putInt(rate * Short.BYTES).putShort((short) Short.BYTES).putShort((short) 16);
        wav.put("data".getBytes(StandardCharsets.US_ASCII)).putInt(size);
        for (int i = 0; i < samples; i++) {
            wav.putShort((short) (1800 * Math.sin(2 * Math.PI * 440 * i / rate)));
        }
        return wav.array();
    }

    private static final byte[] SOCIAL_PAGE = """
            <!doctype html><title>Waiting for synthetic resource</title>
            <script>
              const script = document.createElement('script');
              script.onload = () => { document.title = 'B6:' + window.lemmaSocialFixture; };
              script.onerror = () => { document.title = 'B6:social-blocked'; };
              script.src = 'http://localhost:8765/b6/social-script';
              document.head.append(script);
            </script>
            """.getBytes(StandardCharsets.UTF_8);
    private static final byte[] SOCIAL_SCRIPT =
            "window.lemmaSocialFixture = 'social-allowed';".getBytes(StandardCharsets.UTF_8);

    private static void seedCookie(HttpExchange exchange, String profile) throws IOException {
        exchange.getResponseHeaders().add(
                "Set-Cookie", "lemma_b6=" + profile + "; Path=/b6/; HttpOnly; SameSite=Lax");
        sendTitle(exchange, "seeded-" + profile);
    }

    private static void readCookie(HttpExchange exchange) throws IOException {
        readCookie(exchange, "");
    }

    private static void readCookie(HttpExchange exchange, String prefix) throws IOException {
        String cookie = exchange.getRequestHeaders().getFirst("Cookie");
        if (cookie != null) {
            for (String profile : new String[]{"personal", "private", "alpha", "beta"}) {
                if (cookie.equals("lemma_b6=" + profile)) {
                    sendTitle(exchange, prefix + profile);
                    return;
                }
            }
        }
        sendTitle(exchange, prefix + (cookie == null ? "none" : "unexpected"));
    }

    private static void sendTitle(HttpExchange exchange, String marker) throws IOException {
        send(exchange, HTML, ("<!doctype html><title>B6:" + marker + "</title>")
                .getBytes(StandardCharsets.UTF_8));
    }

    private static void send(HttpExchange exchange, String contentType, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
    }
}
