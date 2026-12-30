package com.codeatlas.ui;

import com.codeatlas.onboarding.StartHere;
import com.codeatlas.onboarding.model.OnboardingResult;
import com.codeatlas.tools.AtlasToolApi;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * A local, read-only explorer for a scanned repository: search the model, open an
 * entity, and click through its callers, dependencies and data lineage.
 *
 * <p>Security posture, by construction:
 * <ul>
 *   <li><b>Loopback only.</b> The socket is bound to the loopback address, so the
 *       explorer is never reachable from the network.</li>
 *   <li><b>Read-only.</b> It serves views from {@link AtlasToolApi}, which is opened
 *       with database-level read-only access and exposes no mutating operation. Only
 *       {@code GET} is answered; anything else is rejected.</li>
 *   <li><b>No file serving.</b> Every response is rendered from the index, so there
 *       is no path to traverse and no source file is ever served.</li>
 *   <li><b>Offline and self-contained.</b> The CSS and the script are inline; nothing
 *       is fetched from a CDN or any other host, so it works with no network at all.
 *       The script is authorised by a fresh per-response nonce rather than a blanket
 *       {@code 'unsafe-inline'}, so the policy stays strict.</li>
 *   <li><b>Single-user by design.</b> There is deliberately no authentication: the
 *       socket is loopback-only and the view is read-only, so there is no boundary to
 *       authenticate across. A login screen would imply protection this does not
 *       provide.</li>
 * </ul>
 *
 * <p>The JavaScript is progressive enhancement only — search, navigation and the
 * settings all work with scripting disabled, so a locked-down browser degrades
 * rather than breaks.
 */
public final class ExplorerServer implements AutoCloseable {

    /** Renders a graph of the given type as SVG, or explains why it cannot. */
    @FunctionalInterface
    public interface GraphRenderer {
        String svg(String type);
    }

    private static final String THEME_COOKIE = "atlas_theme";
    private static final String SPACING_COOKIE = "atlas_spacing";
    private static final Duration FIRST_WAIT = Duration.ofMillis(1500);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final HttpServer server;
    private final Pages pages;
    private final GraphRenderer graphs;
    private final FutureTask<StartHere> startHere;
    private volatile long startedAt;

    /**
     * @param onboarding prepares the data of the first page. It runs one time, in the background,
     *                   when the server starts, because it can take some seconds. When it fails, the
     *                   first page shows the reason and all other pages work.
     */
    public ExplorerServer(AtlasToolApi api, String repository, int port, GraphRenderer graphs,
                          Supplier<OnboardingResult> onboarding) {
        this.pages = new Pages(api, repository);
        this.graphs = graphs;
        this.startHere = new FutureTask<>(() -> StartHere.of(api, onboarding.get()));
        try {
            // Loopback only: never bound to a routable interface.
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot start the explorer on port " + port, e);
        }
        server.createContext("/", this::handle);
    }

    public void start() {
        startedAt = System.nanoTime();
        Thread preparation = new Thread(startHere, "atlas-start-here");
        preparation.setDaemon(true);
        preparation.start();
        server.start();
    }

    /** The port actually bound (useful when 0 was requested). */
    public int port() {
        return server.getAddress().getPort();
    }

    public String url() {
        return "http://127.0.0.1:" + port() + "/";
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        View view = new View(Theme.from(cookie(exchange, THEME_COOKIE)),
                Spacing.from(cookie(exchange, SPACING_COOKIE)), currentUrl(exchange), newNonce());
        try {
            if (!allowedHost(exchange.getRequestHeaders().getFirst("Host"))) {
                send(exchange, 400, "text/plain; charset=utf-8",
                        "Host must identify the local loopback explorer.", view);
                return;
            }
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                // The explorer is a read-only view; nothing here accepts a mutation.
                send(exchange, 405, "text/plain; charset=utf-8",
                        "Only GET is supported (read-only view).", view);
                return;
            }
            String path = exchange.getRequestURI().getPath();
            Map<String, String> q = query(exchange.getRequestURI().getRawQuery());
            if ("/theme".equals(path)) {
                remember(exchange, THEME_COOKIE, Theme.from(q.get("set")).id(), q.get("next"));
                return;
            }
            if ("/spacing".equals(path)) {
                remember(exchange, SPACING_COOKIE, Spacing.from(q.get("set")).id(), q.get("next"));
                return;
            }
            String html = route(path, q, view);
            send(exchange, html == null ? 404 : 200, "text/html; charset=utf-8",
                    html == null ? pages.notFound(currentUrl(exchange), view) : html, view);
        } catch (RuntimeException e) {
            // A rendering failure must not take the explorer down.
            send(exchange, 500, "text/html; charset=utf-8",
                    "<!DOCTYPE html><html><body><h1>Error</h1><p>"
                            + Html.esc(String.valueOf(e.getMessage())) + "</p></body></html>", view);
        }
    }

    private String route(String path, Map<String, String> q, View view) {
        return switch (path) {
            case "/" -> startHere(view);
            case "/overview" -> pages.overview(view);
            case "/file" -> pages.file(q.getOrDefault("path", ""), readyStartHere(), view);
            case "/search" -> pages.search(q.getOrDefault("q", ""), q.getOrDefault("kind", ""),
                    q.getOrDefault("language", ""), view);
            case "/entity" -> pages.entity(q.getOrDefault("id", ""), view);
            case "/lineage" -> pages.lineage(q.getOrDefault("id", ""),
                    q.getOrDefault("dir", "downstream"), view);
            case "/dead-code" -> pages.deadCode(view);
            case "/complexity" -> pages.complexity(view);
            case "/unresolved" -> pages.unresolved(view);
            case "/map" -> pages.map(q.get("folder"), q.get("file"), view);
            case "/graph" -> {
                String type = q.getOrDefault("type", "architecture");
                yield pages.graph(type, graphs.svg(type), view);
            }
            default -> null;
        };
    }

    /** Waits a moment after the start, so that a small repository never shows the page in between. */
    private String startHere(View view) {
        Duration elapsed = Duration.ofNanos(System.nanoTime() - startedAt);
        try {
            return pages.startHere(startHere.get(Math.max(0, FIRST_WAIT.minus(elapsed).toMillis()),
                    TimeUnit.MILLISECONDS), view);
        } catch (TimeoutException e) {
            return pages.preparing(elapsed, view);
        } catch (ExecutionException e) {
            return pages.notPrepared(e.getCause(), view);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return pages.preparing(elapsed, view);
        }
    }

    /** The data of the first page, or null when it is not ready or could not be prepared. */
    private StartHere readyStartHere() {
        return startHere.state() == Future.State.SUCCESS ? startHere.resultNow() : null;
    }

    // ---- settings (server-side, so they work without JavaScript) ----

    /**
     * Keeps a setting in a cookie and returns to the page the visitor was on.
     *
     * @param value a fixed word from {@link Theme} or {@link Spacing}, never text from the request.
     *              On the way back in, the same class checks the cookie again.
     */
    private static void remember(HttpExchange exchange, String cookie, String value, String next)
            throws IOException {
        exchange.getResponseHeaders().add("Set-Cookie",
                cookie + "=" + value + "; Path=/; Max-Age=31536000; SameSite=Strict; HttpOnly");
        exchange.getResponseHeaders().set("Location", safeNext(next));
        exchange.sendResponseHeaders(302, -1);
        exchange.close();
    }

    /**
     * Where a change of a setting may return to: a path on this server, and nothing else.
     * An absolute or protocol-relative target would turn the explorer into an open
     * redirect, so anything unexpected falls back to the root.
     */
    static String safeNext(String raw) {
        if (raw == null || raw.isEmpty() || !raw.startsWith("/")
                || raw.startsWith("//") || raw.contains("\\")
                || raw.chars().anyMatch(Character::isISOControl)) { // a browser leaves some of them out
            return "/";
        }
        return raw;
    }

    static boolean allowedHost(String raw) {
        if (raw == null || raw.isBlank()) {
            return false;
        }
        String host = raw.trim().toLowerCase(java.util.Locale.ROOT);
        if (host.startsWith("[")) {
            int close = host.indexOf(']');
            return close > 0 && "::1".equals(host.substring(1, close))
                    && validOptionalPort(host.substring(close + 1));
        }
        int colon = host.indexOf(':');
        String name = colon >= 0 ? host.substring(0, colon) : host;
        String port = colon >= 0 ? host.substring(colon) : "";
        return ("localhost".equals(name) || "127.0.0.1".equals(name))
                && validOptionalPort(port);
    }

    private static boolean validOptionalPort(String suffix) {
        if (suffix.isEmpty()) {
            return true;
        }
        if (suffix.length() < 2 || suffix.charAt(0) != ':') {
            return false;
        }
        try {
            int port = Integer.parseInt(suffix.substring(1));
            return port >= 1 && port <= 65535;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** The text of a cookie, which is untrusted, or null. */
    private static String cookie(HttpExchange exchange, String name) {
        for (String header : exchange.getRequestHeaders().getOrDefault("Cookie", List.of())) {
            for (String pair : header.split(";")) {
                String[] kv = pair.trim().split("=", 2);
                if (kv.length == 2 && name.equals(kv[0].trim())) {
                    return kv[1];
                }
            }
        }
        return null;
    }

    private static String currentUrl(HttpExchange exchange) {
        String path = exchange.getRequestURI().getPath();
        String raw = exchange.getRequestURI().getRawQuery();
        return raw == null || raw.isBlank() ? path : path + "?" + raw;
    }

    /** A fresh nonce per response — reusing one would defeat the policy. */
    private static String newNonce() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> out = new HashMap<>();
        if (raw == null || raw.isBlank()) {
            return out;
        }
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            out.put(decode(pair.substring(0, eq)), decode(pair.substring(eq + 1)));
        }
        return out;
    }

    private static String decode(String s) {
        try {
            return URLDecoder.decode(s, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return s; // a malformed escape is treated as literal text, never fatal
        }
    }

    private static void send(HttpExchange exchange, int status, String contentType, String body, View view)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        // Layered protection: nothing may load from another host, and only this
        // response's own inline script — named by its nonce — may run.
        exchange.getResponseHeaders().set("Content-Security-Policy",
                "default-src 'none'; script-src 'nonce-" + view.nonce() + "'; "
                        + "style-src 'unsafe-inline'; img-src data:; form-action 'self'; "
                        + "base-uri 'none'; frame-ancestors 'none'");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.getResponseHeaders().set("Referrer-Policy", "no-referrer");
        exchange.getResponseHeaders().set("Cross-Origin-Resource-Policy", "same-origin");
        exchange.getResponseHeaders().set("Permissions-Policy", "camera=(), microphone=(), geolocation=()");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    /** A renderer that reports graphs are unavailable, for callers without a model. */
    public static GraphRenderer noGraphs(String reason) {
        return type -> "<p class=\"empty\">" + Html.esc(reason) + "</p>";
    }

    /** Wraps a renderer so a graph failure shows as a message rather than a 500. */
    public static GraphRenderer safely(Function<String, String> renderer) {
        return type -> {
            try {
                return renderer.apply(type);
            } catch (RuntimeException e) {
                return "<p class=\"empty\">Graph unavailable: " + Html.esc(String.valueOf(e.getMessage()))
                        + "</p>";
            }
        };
    }
}
