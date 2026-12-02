package de.droiddrone.rover.pi.health;

import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.PiPart;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.function.Function;

/**
 * The router's 4G signal and data used in ROVER_STATE (extra {@link RoverParkWire#EXTRA_ROUTER}), read through
 * {@link RouterApi} on a thread of its own every {@link #REFRESH_MS} (never more often than every 5 s; never on the
 * stick, video or state threads). NOT PROVEN on a real router: the entry always carries
 * {@link RoverParkWire.Router#UNPROVEN} until it is.
 *
 * <p>The router's read-only user comes from the Pi's settings, never from the repo: {@code router.user},
 * {@code router.password} and (optional) {@code router.url} in {@code <state>/rover.properties} - the file beside the
 * link key, readable by the rover's user only. No user there: nothing is asked, the entry says NO_CREDENTIALS. The
 * password is never logged.
 */
public final class RouterWatch implements PiPart {
    public static final long REFRESH_MS = 10_000, MIN_REFRESH_MS = 5000;
    static final String PROPS = "rover.properties", KEY_URL = "router.url", KEY_USER = "router.user", KEY_PASSWORD = "router.password";

    private final Function<Properties, RouterApi> make;
    private final long refreshMs;
    private Host host;
    private volatile RouterApi api;
    private volatile RouterApi.Reading last;
    private volatile long lastAtMs = -1;
    private volatile int problem; // RoverParkWire.Router flags for what went wrong (NO_CREDENTIALS, LOGIN_REFUSED)
    private volatile String lastError = "";
    private volatile Thread thread;
    private volatile boolean open = true;

    /** The real one: RutosApi from the settings. */
    public RouterWatch() {
        this(p -> new RutosApi(p.getProperty(KEY_URL), p.getProperty(KEY_USER), p.getProperty(KEY_PASSWORD)), REFRESH_MS);
    }

    /** Tests: the API made from the settings by the caller; the refresh never under 5 s. */
    public RouterWatch(Function<Properties, RouterApi> make, long refreshMs) {
        this.make = make;
        this.refreshMs = Math.max(MIN_REFRESH_MS, refreshMs);
    }

    @Override
    public void start(Host host) {
        this.host = host;
        Thread t = new Thread(this::run, "roverRouter");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        thread = t;
        t.start();
    }

    /** Tests: the host without the thread. */
    void host(Host h) {
        host = h;
    }

    long refreshMs() {
        return refreshMs;
    }

    /** One reading now (the watch's thread; tests). */
    void readOnce() {
        try {
            RouterApi a = api;
            if (a == null) {
                Properties p = settings(host == null ? null : host.stateDir());
                if (p.getProperty(KEY_USER, "").isBlank() || p.getProperty(KEY_PASSWORD) == null) {
                    problem = RoverParkWire.Router.NO_CREDENTIALS;
                    return;
                }
                a = make.apply(p);
                api = a;
            }
            RouterApi.Reading r = a.read();
            last = r;
            lastAtMs = now();
            problem = 0;
            lastError = "";
        } catch (RouterApi.NoCredentials e) {
            problem = RoverParkWire.Router.NO_CREDENTIALS;
        } catch (RouterApi.LoginRefused e) {
            problem = RoverParkWire.Router.LOGIN_REFUSED;
            note(e.getMessage());
        } catch (IOException | RuntimeException e) {
            problem = 0;
            note(e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    private void note(String why) {
        if (!why.equals(lastError) && host != null) host.log("router: " + why); // once per new reason
        lastError = why;
    }

    private void run() {
        while (open) {
            readOnce();
            try {
                Thread.sleep(refreshMs);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    @Override
    public void fill(RoverWire.State state, long nowMs) {
        state.extras.put(RoverParkWire.EXTRA_ROUTER, entry(now()).encode());
    }

    /** The entry as it is now. */
    public RoverParkWire.Router entry(long nowMs) {
        RouterApi.Reading r = last;
        int flags = RoverParkWire.Router.UNPROVEN | problem;
        if (r == null) return new RoverParkWire.Router(flags, RoverParkWire.Router.NONE, RoverParkWire.Router.NONE, RoverParkWire.Router.NONE,
                RoverParkWire.Router.NONE, RoverParkWire.Router.NET_UNKNOWN, "", 0, 0, 0);
        flags |= RoverParkWire.Router.READ_OK;
        if (r.connected()) flags |= RoverParkWire.Router.CONNECTED;
        int age = (int) Math.min(65535, Math.max(0, (nowMs - lastAtMs) / 1000));
        return new RoverParkWire.Router(flags, r.rssi(), r.rsrp(), r.rsrq(), r.sinr(), r.network(), r.operator(), age,
                r.txBytes() < 0 ? 0 : r.txBytes() / 1_000_000L, r.rxBytes() < 0 ? 0 : r.rxBytes() / 1_000_000L);
    }

    public String lastError() {
        return lastError;
    }

    /** {@code <state>/rover.properties}; empty when absent or unreadable. */
    static Properties settings(Path stateDir) {
        Properties p = new Properties();
        if (stateDir == null) return p;
        Path f = stateDir.resolve(PROPS);
        if (!Files.isReadable(f)) return p;
        try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
            p.load(r);
        } catch (IOException | RuntimeException ignored) {
            // empty
        }
        return p;
    }

    private static long now() {
        return System.nanoTime() / 1_000_000L;
    }

    @Override
    public void close() {
        open = false;
        Thread t = thread;
        if (t != null) t.interrupt();
    }
}
