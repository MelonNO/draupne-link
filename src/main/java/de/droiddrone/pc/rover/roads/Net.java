package de.droiddrone.pc.rover.roads;

import java.net.ConnectException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/**
 * One request to a road data server, the way all of them are asked: never while the held flag is up (this PC's
 * PossiblyFlying: looked at before and while the request is under way - one in flight is dropped), never longer than
 * the deadline (the answer included), a gap between requests, a busy server asked again after each of the waits, and
 * every failure a plain sentence naming the server.
 */
final class Net {
    static final String HELD = "Not while a vehicle is armed: roads kept on this PC only.";

    /** The answer's body (HTTP 200), or why there is none. */
    record Got(String body, String fail) {
        boolean ok() {
            return fail == null;
        }
    }

    private final String userAgent;
    private final BooleanSupplier held;
    private final Duration deadline;
    private final long gapMs;
    private final long[] busyWaitsMs;
    private final HttpClient http;
    private long lastRequest;

    Net(String userAgent, BooleanSupplier held, Duration deadline, long gapMs, long[] busyWaitsMs) {
        this.userAgent = userAgent;
        this.held = held;
        this.deadline = deadline;
        this.gapMs = gapMs;
        this.busyWaitsMs = busyWaitsMs.clone();
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(Math.min(10_000, deadline.toMillis())))
                .followRedirects(HttpClient.Redirect.NORMAL).build();
    }

    boolean held() {
        return held.getAsBoolean();
    }

    static String busy(String who) {
        return cap(who) + " is too busy. Try again in a minute.";
    }

    static String late(String who) {
        return cap(who) + " did not answer in time. Try again later.";
    }

    static String cap(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    /** The request (its User-Agent and timeout are set here), asked again while the server is busy. */
    Got get(HttpRequest.Builder req, String who) {
        req.timeout(deadline).header("User-Agent", userAgent);
        Got g = once(req.build(), who);
        for (int i = 0; !g.ok() && g.fail().equals(busy(who)) && i < busyWaitsMs.length; i++) {
            String w = pause(busyWaitsMs[i]);
            g = w != null ? new Got(null, w) : once(req.build(), who);
        }
        return g;
    }

    /** A wait before asking a busy server again; null when waited, else why it stopped (armed meanwhile). */
    private String pause(long ms) {
        long end = System.nanoTime() + ms * 1_000_000;
        try {
            while (System.nanoTime() < end) {
                if (held()) return HELD;
                Thread.sleep(Math.max(1, Math.min(200, (end - System.nanoTime()) / 1_000_000)));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "Stopped.";
        }
        return held() ? HELD : null;
    }

    private Got once(HttpRequest req, String who) {
        try {
            synchronized (this) {
                long wait = lastRequest + gapMs - System.currentTimeMillis();
                if (wait > 0) Thread.sleep(wait);
                lastRequest = System.currentTimeMillis();
            }
            if (held()) return new Got(null, HELD);
            CompletableFuture<HttpResponse<String>> f = http.sendAsync(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            long end = System.nanoTime() + deadline.toNanos();
            HttpResponse<String> r = null;
            while (r == null) {
                if (held()) {
                    f.cancel(true);
                    return new Got(null, HELD);
                }
                long left = end - System.nanoTime();
                if (left <= 0) {
                    f.cancel(true);
                    return new Got(null, late(who));
                }
                try {
                    r = f.get(Math.min(TimeUnit.NANOSECONDS.toMillis(left) + 1, 200), TimeUnit.MILLISECONDS);
                } catch (TimeoutException e) {
                    // still waiting: the held flag and the deadline again
                }
            }
            int code = r.statusCode();
            if (code == 429 || code == 502 || code == 503 || code == 504) return new Got(null, busy(who));
            if (code != 200) return new Got(null, cap(who) + " answered with error " + code + ".");
            return new Got(r.body(), null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Got(null, "Stopped.");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof HttpTimeoutException && !(e.getCause() instanceof java.net.http.HttpConnectTimeoutException)) {
                return new Got(null, late(who));
            }
            if (e.getCause() instanceof ConnectException) return new Got(null, "No connection to " + who + ".");
            return new Got(null, "No connection to " + who + ".");
        } catch (IllegalArgumentException e) {
            return new Got(null, cap(who) + "'s address is not valid.");
        }
    }
}
