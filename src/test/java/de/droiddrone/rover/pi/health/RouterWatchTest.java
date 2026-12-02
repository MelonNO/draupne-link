package de.droiddrone.rover.pi.health;

import com.sun.net.httpserver.HttpServer;
import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.park.ParkHost;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The router's 4G reader against a made-up RutOS on loopback (HTTP; the real router is HTTPS with its own certificate)
 * and the sample answers in the test resources - shaped after the RutOS API as Teltonika's client library reads it,
 * NOT recorded from the rover's router (that is the coordinator's step on the real one).
 */
class RouterWatchTest {
    static String sample(String name) throws IOException {
        try (InputStream in = RouterWatchTest.class.getResourceAsStream(name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** A RutOS on loopback: login for the read-only user, modems/status with the token; the second token goes stale once. */
    static final class FakeRouter implements AutoCloseable {
        final HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        final List<String> calls = Collections.synchronizedList(new ArrayList<>());
        final AtomicInteger logins = new AtomicInteger();
        volatile String status;
        volatile boolean staleOnce;

        FakeRouter(String status) throws IOException {
            this.status = status;
            server.createContext("/api/login", x -> {
                String body = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                calls.add("POST /api/login");
                boolean ok = body.contains("\"username\":\"watch\"") && body.contains("\"password\":\"made-up\"");
                String a = ok ? "{\"success\":true,\"data\":{\"username\":\"watch\",\"token\":\"tok" + logins.incrementAndGet() + "\",\"expires\":299}}"
                        : "{\"success\":false,\"errors\":[{\"code\":121,\"error\":\"Login failed\",\"source\":\"login\"}]}";
                send(x, ok ? 200 : 401, a);
            });
            server.createContext("/api/modems/status", x -> {
                String auth = x.getRequestHeaders().getFirst("Authorization");
                calls.add("GET /api/modems/status " + auth);
                if (staleOnce && "Bearer tok1".equals(auth)) {
                    staleOnce = false;
                    send(x, 200, "{\"success\":false,\"errors\":[{\"code\":123,\"error\":\"Invalid JWT token\"}]}");
                    return;
                }
                if (auth == null || !auth.startsWith("Bearer tok")) {
                    send(x, 401, "{\"success\":false,\"errors\":[{\"code\":120,\"error\":\"Unauthorized access\"}]}");
                    return;
                }
                send(x, 200, this.status);
            });
            server.start();
        }

        static void send(com.sun.net.httpserver.HttpExchange x, int code, String body) throws IOException {
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("Content-Type", "application/json");
            x.sendResponseHeaders(code, b.length);
            x.getResponseBody().write(b);
            x.close();
        }

        String url() {
            return "http://" + server.getAddress().getAddress().getHostAddress() + ":" + server.getAddress().getPort();
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    @Test
    void theSampleAnswerReadsAsThePrimaryModems() throws Exception {
        RouterApi.Reading r = RutosApi.parseModems(sample("rutos-modems-status.json"));
        assertTrue(r.connected());
        assertEquals(-61, r.rssi());
        assertEquals(-97, r.rsrp());
        assertEquals(-11, r.rsrq());
        assertEquals(8, r.sinr());
        assertEquals(RoverParkWire.Router.NET_5G_NSA, r.network());
        assertEquals("Example Net", r.operator());
        assertEquals(123456789L, r.txBytes());
        assertEquals(2345678901L, r.rxBytes());
    }

    @Test
    void notAvailableIsNotKnownAndDisconnectedSaysSo() throws Exception {
        RouterApi.Reading r = RutosApi.parseModems(sample("rutos-modems-no-signal.json"));
        assertFalse(r.connected());
        assertEquals(RoverParkWire.Router.NONE, r.rsrp());
        assertEquals(RoverParkWire.Router.NET_4G, r.network());
        assertEquals("", r.operator());
        assertEquals(-1, r.txBytes());
        assertThrows(IOException.class, () -> RutosApi.parseModems("{\"success\":false,\"errors\":[{\"code\":100,\"error\":\"x\"}]}"));
        assertThrows(IOException.class, () -> RutosApi.parseModems("<html>"));
    }

    @Test
    void theNetworkNames() {
        assertEquals(RoverParkWire.Router.NET_5G_SA, RutosApi.network("5G-SA"));
        assertEquals(RoverParkWire.Router.NET_5G_NSA, RutosApi.network("5G NSA"));
        assertEquals(RoverParkWire.Router.NET_4G, RutosApi.network("LTE"));
        assertEquals(RoverParkWire.Router.NET_3G, RutosApi.network("WCDMA"));
        assertEquals(RoverParkWire.Router.NET_2G, RutosApi.network("EDGE"));
        assertEquals(RoverParkWire.Router.NET_UNKNOWN, RutosApi.network(null));
    }

    @Test
    void loginTokenReadAndANewLoginWhenTheSessionGoesStale() throws Exception {
        try (FakeRouter fake = new FakeRouter(sample("rutos-modems-status.json"))) {
            RutosApi api = new RutosApi(fake.url() + "/", "watch", "made-up");
            assertEquals(-97, api.read().rsrp());
            assertEquals(List.of("POST /api/login", "GET /api/modems/status Bearer tok1"), fake.calls);
            api.read();
            assertEquals(1, fake.logins.get(), "the token is kept while it lasts");
            fake.staleOnce = true; // the router forgot the session (restarted)
            fake.calls.clear();
            assertEquals(-97, api.read().rsrp());
            assertEquals(List.of("GET /api/modems/status Bearer tok1", "POST /api/login", "GET /api/modems/status Bearer tok2"), fake.calls);
            RutosApi wrong = new RutosApi(fake.url(), "watch", "wrong");
            assertThrows(RouterApi.LoginRefused.class, wrong::read);
        }
    }

    @Test
    void theCredentialsComeFromThePisSettingsAndNoUserMeansNothingAsked(@TempDir Path dir) throws Exception {
        try (FakeRouter fake = new FakeRouter(sample("rutos-modems-status.json"))) {
            ParkHost host = new ParkHost(dir);
            List<Properties> made = new ArrayList<>();
            RouterWatch none = new RouterWatch(p -> {
                made.add(p);
                return new RutosApi(p.getProperty("router.url"), p.getProperty("router.user"), p.getProperty("router.password"));
            }, 60_000);
            none.host(host);
            none.readOnce();
            assertTrue(made.isEmpty(), "no settings file: no API made");
            assertTrue(fake.calls.isEmpty(), "nothing asked");
            RoverParkWire.Router e = none.entry(0);
            assertTrue(e.has(RoverParkWire.Router.NO_CREDENTIALS));
            assertTrue(e.has(RoverParkWire.Router.UNPROVEN));
            assertFalse(e.has(RoverParkWire.Router.READ_OK));

            Files.writeString(dir.resolve("rover.properties"), "key=made-up-link-key\nrouter.url=" + fake.url() + "\nrouter.user=watch\nrouter.password=made-up\n");
            RouterWatch w = new RouterWatch(p -> new RutosApi(p.getProperty("router.url"), p.getProperty("router.user"), p.getProperty("router.password")), 60_000);
            w.host(host);
            w.readOnce();
            RoverWire.State s = new RoverWire.State();
            w.fill(s, 0);
            RoverParkWire.Router r = RoverParkWire.Router.decode(s.extra(RoverParkWire.EXTRA_ROUTER));
            assertTrue(r.has(RoverParkWire.Router.READ_OK) && r.has(RoverParkWire.Router.CONNECTED) && r.has(RoverParkWire.Router.UNPROVEN));
            assertEquals(-97, r.rsrp());
            assertEquals(123, r.txMb());
            assertEquals(2345, r.rxMb());
            assertEquals("Example Net", r.operator());
            assertTrue(String.join("\n", host.log).indexOf("made-up") < 0, "the password is never logged");

            Files.writeString(dir.resolve("rover.properties"), "router.url=" + fake.url() + "\nrouter.user=watch\nrouter.password=wrong\n");
            RouterWatch refused = new RouterWatch(p -> new RutosApi(p.getProperty("router.url"), p.getProperty("router.user"), p.getProperty("router.password")), 60_000);
            refused.host(host);
            refused.readOnce();
            assertTrue(refused.entry(0).has(RoverParkWire.Router.LOGIN_REFUSED));
            assertTrue(String.join("\n", host.log).indexOf("wrong") < 0, "nor the wrong one");
        }
    }

    @Test
    void neverMoreOftenThanEveryFiveSeconds() {
        RouterWatch w = new RouterWatch(p -> null, 100);
        assertEquals(RouterWatch.MIN_REFRESH_MS, w.refreshMs());
    }
}
