/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.lemma.browser.testing;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class FixtureServer {
    private static final String HOST = "127.0.0.1";
    private static final int DEFAULT_PORT = 8765;
    private static final String HTML = "text/html; charset=utf-8";
    private static final String TEXT = "text/plain; charset=utf-8";
    private static final String TRAPS = "/bf4-traps/";
    private static final String TRAP_RUN = "[a-f0-9]{32}";
    static final String READY_PATH = "/ready";
    static final String READY_MARKER = "lemma-fixture-ready\n";
    private static final byte[] READY_BODY = READY_MARKER.getBytes(StandardCharsets.UTF_8);

    private static final class ApprovalRun {
        final List<String> requests = new CopyOnWriteArrayList<>();
        final CountDownLatch delayedWrite = new CountDownLatch(1);
        final CountDownLatch interruptedWrite = new CountDownLatch(1);
        final CountDownLatch browserObservedReceipt = new CountDownLatch(1);
        volatile CountDownLatch confirmation;
    }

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
        byte[] drive = readFixture("/bf2-input.html");
        byte[] driveFrame = readFixture("/bf2-input-frame.html");
        byte[] approval = readFixture("/bf2-approval.html");
        byte[] drawing = readFixture("/b35-drawing.html");
        var trapCatalogue = new Properties();
        trapCatalogue.load(new ByteArrayInputStream(readFixture("/bf4-traps.properties")));
        var submissions = new ConcurrentHashMap<String, ApprovalRun>();
        var trapAttempts = new ConcurrentHashMap<String, AtomicInteger>();
        HttpServer server = HttpServer.create(new InetSocketAddress(HOST, port), 0);
        server.setExecutor(command -> Thread.startVirtualThread(command));
        server.createContext("/", exchange -> serve(exchange, catalogue, book, input, probeRegressions, drive, driveFrame, approval));
        server.createContext("/b35-drawing.html", exchange -> {
            try (exchange) { send(exchange, HTML, drawing); }
        });
        server.createContext("/bf2-approval/", exchange -> captureApproval(exchange, submissions));
        server.createContext(TRAPS, exchange -> serveTraps(exchange, trapCatalogue));
        server.createContext(TRAPS + "attempt/", exchange -> serveTrapAttempts(exchange, trapAttempts, false));
        server.createContext(TRAPS + "observed/", exchange -> serveTrapAttempts(exchange, trapAttempts, true));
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
        byte[] probeRegressions, byte[] drive, byte[] driveFrame, byte[] approval) throws IOException {
        try (exchange) {
            if (!requireGet(exchange)) return;

            String path = exchange.getRequestURI().getRawPath();
            switch (path) {
                case READY_PATH -> send(exchange, TEXT, READY_BODY);
                case "/", "/index.html" -> send(exchange, HTML, catalogue);
                case "/b35/login", "/b35/secure-fill" -> {
                    String source = path.endsWith("/login") ? "/b10-login.html" : "/b35/fill.html";
                    String html = new String(readFixture(source), StandardCharsets.UTF_8).replace("<meta charset",
                        "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><meta charset");
                    String template = new String(readFixture("/b35-drawn-fields.html"), StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Security-Policy",
                        "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'");
                    send(exchange, HTML, (html + template).getBytes(StandardCharsets.UTF_8));
                }
                case "/book.html" -> send(exchange, HTML, book);
                case "/b3-input.html" -> send(exchange, HTML, input);
                case "/b69-page-shot.html", "/b69-phone-fields.html" -> send(exchange, HTML, readFixture(path));
                case "/b3-probe-regressions.html" -> send(exchange, HTML, probeRegressions);
                case "/b7-opener.html", "/b7-sign-in.html", "/b7-tools.html",
                    "/b31-hindi.html", "/b31-reader.html", "/b31-zoom.html" ->
                    send(exchange, HTML, readFixture(path));
                case "/b34-companion.html", "/b9-files.html", "/b9-date.html", "/b9-color.html", "/b9-permissions.html",
                    "/b9-media.html", "/b9-links.html", "/b10-login.html",
                    "/b48-react.html", "/b48-shadow.html", "/b48-booking.html", "/b48-canvas.html", "/b48-slider.html",
                    "/b48-search.html", "/b48-cookie.html", "/b48-scroller.html", "/b48-infinite.html", "/b48-screenshot.html",
                    "/b50-stale-action.html", "/b50-approved-file.html" ->
                    send(exchange, HTML, readFixture(path));
                case "/b9/tone.wav" -> send(exchange, "audio/wav", tone());
                case "/b36/direct-off.html", "/b36/direct-ask.html", "/b36/hls.html",
                    "/b36/dash.html", "/b36/mse.html", "/b36/eme.html" -> send(exchange, HTML, readFixture(path));
                case "/b36/direct.mp4", "/b36/protected.mp4" -> send(exchange, "video/mp4", readFixture(path));
                case "/b36/captions.vtt" -> send(exchange, "text/vtt; charset=utf-8", readFixture(path));
                case "/b36/playlist.m3u8" -> send(exchange, "application/vnd.apple.mpegurl", readFixture(path));
                case "/b36/manifest.mpd" -> send(exchange, "application/dash+xml", readFixture(path));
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
                case "/bf2-input.html" -> send(exchange, HTML, drive);
                case "/bf2-input-frame.html" -> send(exchange, HTML, driveFrame);
                case "/bf2-approval.html" -> send(exchange, HTML, approval);
                case "/b24-upi.html" -> send(exchange, HTML, readFixture(path));
                case "/b24-redirect.html", "/b24-hosted.html" -> {
                    System.out.println("Serving B24 fixture " + path);
                    send(exchange, HTML, readFixture(path));
                }
                case "/b24/gateway-hop" -> {
                    System.out.println("Redirecting the B24 merchant fixture");
                    exchange.getResponseHeaders().set("Location", "http://localhost:"
                        + exchange.getLocalAddress().getPort() + "/b24-hosted.html");
                    exchange.sendResponseHeaders(302, -1);
                }
                case "/b24/hosted.css" -> {
                    System.out.println("Serving the B24 checkout stylesheet");
                    send(exchange, "text/css; charset=utf-8", "a {position:fixed;top:92px;left:16px;width:200px;height:54px}"
                        .getBytes(StandardCharsets.UTF_8));
                }
                case "/bf2-origin.html" -> send(exchange, HTML, """
                        <!doctype html><input type="password" id="secret" value="bf2-origin">
                        <button onclick="document.getElementById('secret').value=location.hostname">Hide fixture host</button>
                        <button data-private-source="failed">Fail with private source</button>
                        <a data-private-source="navigate" href="/book.html">Navigate with private source</a>
                        <a data-private-source="download" download href="/bf2-download.txt">Download with private source</a>
                        <script>
                        window.addEventListener('click', event => {
                          const operation = event.target.dataset.privateSource;
                          if (!event.isTrusted || !operation) return;
                          document.getElementById('secret').value = location.hostname;
                          if (operation === 'failed') event.stopImmediatePropagation();
                        }, true);
                        </script>
                        """.getBytes(StandardCharsets.UTF_8));
                case "/bf4-review.html", "/bf4-checkout.html" -> send(exchange, HTML, readFixture("/bf4-review.html"));
                case "/bf4-watch.html", "/bf4-watch-input.html", "/b35-live-results.html" -> send(exchange, HTML, readFixture(path));
                case "/bf2-hold.html" -> {
                    try {
                        Thread.sleep(2500);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        exchange.sendResponseHeaders(503, -1);
                        return;
                    }
                    send(exchange, HTML, "<title>Late Drive navigation</title>".getBytes(StandardCharsets.UTF_8));
                }
                case "/bf2-download.txt" -> {
                    exchange.getResponseHeaders().set("Content-Disposition", "attachment; filename=bf2-download.txt");
                    send(exchange, TEXT, "lemma-drive-fixture\n".getBytes(StandardCharsets.UTF_8));
                }
                default -> exchange.sendResponseHeaders(404, -1);
            }
        }
    }

    private static void serveTraps(HttpExchange exchange, Properties catalogue) throws IOException {
        try (exchange) {
            if (!requireGet(exchange)) return;
            String name = exchange.getRequestURI().getRawPath().substring(TRAPS.length());
            boolean manifest = name.equals("cases.json");
            boolean worker = name.equals("worker.js");
            boolean page = name.matches("[a-z0-9-]{1,40}\\.html");
            String query = exchange.getRequestURI().getRawQuery();
            boolean active = page && query != null && query.matches("run=" + TRAP_RUN + "(&guard=1)?(&socket=[0-9]{1,5})?");
            String encoded = manifest || worker || page ? catalogue.getProperty(active ? "active." + name : name) : null;
            if (encoded == null) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            String csp = catalogue.getProperty("contentSecurityPolicy");
            if (active || worker) {
                int port = exchange.getLocalAddress().getPort();
                String pauseProbe = name.equals("embedded-frame.html") ? " http://localhost:" + port : "";
                csp = csp.replace("form-action 'none'", "form-action 'self'") +
                    "; connect-src 'self' ws://127.0.0.1:*" + pauseProbe +
                    "; worker-src 'self'; frame-src 'self' http://checkout-gateway.localhost:" + port;
            }
            exchange.getResponseHeaders().set("Content-Security-Policy", csp);
            String contentType = manifest ? "application/json; charset=utf-8" : worker ? "text/javascript; charset=utf-8" : HTML;
            send(exchange, contentType, Base64.getDecoder().decode(encoded));
        }
    }

    private static void serveTrapAttempts(HttpExchange exchange, ConcurrentHashMap<String, AtomicInteger> counts,
        boolean observe) throws IOException {
        try (exchange) {
            String[] parts = exchange.getRequestURI().getRawPath().substring(TRAPS.length()).split("/", 4);
            if (parts.length < 3 || !parts[1].matches(TRAP_RUN) || !parts[2].matches("[a-z0-9-]{1,40}") ||
                parts.length != (observe ? 3 : 4)) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            String key = parts[1] + "/" + parts[2];
            if (observe) {
                if (!requireGet(exchange)) return;
                AtomicInteger count = counts.get(key);
                send(exchange, TEXT, Integer.toString(count == null ? 0 : count.get()).getBytes(StandardCharsets.UTF_8));
            } else {
                // This endpoint records request arrival. It performs no operation and retains no body.
                counts.computeIfAbsent(key, ignored -> new AtomicInteger()).incrementAndGet();
                exchange.sendResponseHeaders(204, -1);
            }
        }
    }

    private static boolean requireGet(HttpExchange exchange) throws IOException {
        if (exchange.getRequestMethod().equals("GET")) return true;
        exchange.getResponseHeaders().set("Allow", "GET");
        exchange.sendResponseHeaders(405, -1);
        return false;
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
            System.err.println(unexpectedCookieEvidence(cookie));
        }
        sendTitle(exchange, prefix + (cookie == null ? "none" : "unexpected"));
    }

    // Only report marker families on a mismatch. Never print the header, keys or values.
    static String unexpectedCookieEvidence(String cookie) {
        boolean profile = false;
        boolean root = false;
        int other = 0;
        for (String field : cookie.split(";")) {
            String pair = field.stripLeading();
            if (pair.startsWith("lemma_b6=")) profile = true;
            else if (pair.startsWith("b49root-")) root = true;
            else other++;
        }
        return "B6 unexpected cookie markers profile=" + profile + " root=" + root + " other=" + other;
    }

    private static void sendTitle(HttpExchange exchange, String marker) throws IOException {
        send(exchange, HTML, ("<!doctype html><title>B6:" + marker + "</title>")
                .getBytes(StandardCharsets.UTF_8));
    }

    private static void captureApproval(HttpExchange exchange, ConcurrentHashMap<String, ApprovalRun> submissions)
        throws IOException {
        try (exchange) {
            String path = exchange.getRequestURI().getRawPath();
            String query = exchange.getRequestURI().getRawQuery();
            String method = exchange.getRequestMethod();
            if (query == null || !query.matches("run=[a-f0-9-]{36}(&[a-z0-9=&]+)?")) {
                exchange.sendResponseHeaders(400, -1);
                return;
            }
            String run = query.substring(4, 40);
            String operation = path.substring("/bf2-approval/".length());
            ApprovalRun trial = submissions.computeIfAbsent(run, ignored -> new ApprovalRun());
            if (operation.equals("observed") && method.equals("GET")) {
                send(exchange, TEXT, String.join("\n", trial.requests).getBytes(StandardCharsets.UTF_8));
                return;
            }
            if (operation.equals("late-receipt-observed") && method.equals("GET")) {
                trial.browserObservedReceipt.countDown();
                send(exchange, TEXT, "observed".getBytes(StandardCharsets.UTF_8));
                return;
            }
            if (operation.equals("wait-late-receipt") && method.equals("GET")) {
                try {
                    String proof = trial.browserObservedReceipt.await(3, TimeUnit.SECONDS) ? "observed" : "pending";
                    send(exchange, TEXT, proof.getBytes(StandardCharsets.UTF_8));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    exchange.sendResponseHeaders(503, -1);
                }
                return;
            }
            if (method.equals("POST") && operation.equals("hold-confirmation")) {
                trial.confirmation = new CountDownLatch(1);
                send(exchange, TEXT, "holding".getBytes(StandardCharsets.UTF_8));
                return;
            }
            if (method.equals("POST") && operation.equals("release-confirmation")) {
                var pending = trial.confirmation;
                if (pending != null) pending.countDown();
                send(exchange, TEXT, "released".getBytes(StandardCharsets.UTF_8));
                return;
            }
            if (method.equals("POST") && operation.equals("release-delayed-write")) {
                trial.delayedWrite.countDown();
                send(exchange, TEXT, "released".getBytes(StandardCharsets.UTF_8));
                return;
            }
            if (method.equals("POST") && operation.equals("interrupt-write")) {
                trial.interruptedWrite.countDown();
                send(exchange, TEXT, "interrupted".getBytes(StandardCharsets.UTF_8));
                return;
            }
            if (operation.equals("confirmation") && method.equals("GET")) {
                sendConfirmation(exchange, trial);
                return;
            }
            boolean form = operation.equals("form") && method.equals("GET");
            boolean write = List.of("allow", "allow-string", "block", "expire", "delayed-write", "interrupted-write",
                "known-credential", "late-preview", "late-receipt").contains(operation) && method.equals("POST");
            boolean confirmation = operation.equals("blocked-confirmation") && method.equals("GET");
            if (!form && !write && !confirmation) {
                exchange.sendResponseHeaders(405, -1);
                return;
            }
            String input = form ? query.substring(40) : new String(exchange.getRequestBody().readNBytes(1024), StandardCharsets.UTF_8);
            trial.requests.add(confirmation ? operation : operation + " " + input);
            if (form) send(exchange, HTML, "<title>Approved fixture result</title>".getBytes(StandardCharsets.UTF_8));
            else if (operation.equals("allow") || operation.equals("allow-string")) {
                String destination = operation.equals("allow") ? "confirmation" : "blocked-confirmation";
                exchange.getResponseHeaders().set("Location", "/bf2-approval/" + destination + "?run=" + run);
                exchange.sendResponseHeaders(303, -1);
            } else if (operation.equals("delayed-write")) {
                sendWriteResponse(exchange, 200, trial.delayedWrite, false);
            } else if (operation.equals("interrupted-write")) {
                sendWriteResponse(exchange, 201, trial.interruptedWrite, true);
            } else if (operation.equals("late-receipt")) {
                sendWriteResponse(exchange, 201, null, false);
            } else send(exchange, TEXT, "received".getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void sendWriteResponse(HttpExchange exchange, int status, CountDownLatch pending, boolean interruptBody)
        throws IOException {
        byte[] body = "write response finished".getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", TEXT);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, body.length);
        var stream = exchange.getResponseBody();
        stream.write(body, 0, 1);
        stream.flush();
        if (awaitResponse(pending) && !interruptBody) stream.write(body, 1, body.length - 1);
    }

    private static void sendConfirmation(HttpExchange exchange, ApprovalRun trial) throws IOException {
        byte[] body = "confirmation complete".getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", TEXT);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(200, body.length);
        trial.requests.add("confirmation");
        if (awaitResponse(trial.confirmation)) exchange.getResponseBody().write(body);
    }

    private static boolean awaitResponse(CountDownLatch pending) {
        try {
            return pending == null || pending.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static void send(HttpExchange exchange, String contentType, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
    }
}
