package de.droiddrone.rover.pi.health;

import de.droiddrone.rover.RoverLanWire;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.PiPart;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Round 8: the setup's check of the rover's router, done from the Pi (it sits on the router's network; the PC may not):
 * on ROVER_SET {@link RoverLanWire#SET_LAN_CHECK} one check on a thread of its own (never the session's, the state's or
 * the stick thread), its answer in ROVER_STATE's extra {@link RoverLanWire#EXTRA_ID} from then on:
 * <ul>
 *   <li>the gateway: the default route of the Pi's own routing table ({@code /proc/net/route}), answering a ping;</li>
 *   <li>the Pi's LAN address on that interface and whether it is set by hand or by DHCP ({@code ip -o -4 addr show dev}:
 *       "dynamic" is DHCP's);</li>
 *   <li>the internet: a TCP connection to a public address (443) opens;</li>
 *   <li>the camera: its video port (the Pi's CAMERA_URL's host and port, RTSP 554 when none is written) opens;</li>
 *   <li>the Pixhawk's network address answers a ping (the plan's 192.168.144.14; a Pixhawk on USB only does not).</li>
 * </ul>
 * Only {@code ping} and {@code ip} are run, each with a timeout; nothing is changed. A virtual rover ({@link #virtual})
 * checks nothing and says so. Plain Java, no AWT.
 */
public final class LanCheck implements PiPart {
    /** Opens a TCP connection (and closes it): true when it was taken. */
    public interface Tcp {
        boolean open(String host, int port, int timeoutMs);
    }

    /** The plan's Pixhawk address (PiCard.PIXHAWK on the PC). */
    public static final String PIXHAWK = "192.168.144.14";
    /** A public address that answers on 443 (Cloudflare's resolver). */
    static final String INTERNET = "1.1.1.1";
    static final int PING_S = 1, TCP_MS = 2000, RUN_MS = 3000;

    static final Tcp SOCKETS = (host, port, ms) -> {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), ms);
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    };

    private final CommandRunner runner;
    private final Path root;
    private final Tcp tcp;
    private final String cameraUrl, pixhawkIp;
    private final boolean virtual;
    private Host host;
    private volatile RoverLanWire.Lan last;
    private volatile boolean running;
    private int count;

    /** The rover's Pi: the system's ping and ip, its own files, its camera stream as its settings name it (null: none). */
    public LanCheck(String cameraUrl) {
        this(CommandRunner.SYSTEM, Path.of("/"), SOCKETS, cameraUrl, PIXHAWK);
    }

    LanCheck(CommandRunner runner, Path root, Tcp tcp, String cameraUrl, String pixhawkIp) {
        this(runner, root, tcp, cameraUrl, pixhawkIp, false);
    }

    private LanCheck(CommandRunner runner, Path root, Tcp tcp, String cameraUrl, String pixhawkIp, boolean virtual) {
        this.runner = runner;
        this.root = root;
        this.tcp = tcp;
        this.cameraUrl = cameraUrl;
        this.pixhawkIp = pixhawkIp;
        this.virtual = virtual;
    }

    /** A virtual rover's: no router, nothing checked, nothing run. */
    public static LanCheck virtual() {
        return new LanCheck(CommandRunner.NONE, null, (h, p, ms) -> false, null, null, true);
    }

    @Override
    public void start(Host host) {
        this.host = host;
    }

    @Override
    public int set(int item, int value, long nowMs) {
        if (item != RoverLanWire.SET_LAN_CHECK) return NOT_MINE;
        if (running) return RoverWire.RESULT_DONE; // one at a time: its answer comes
        running = true;
        RoverLanWire.Lan l = last;
        last = new RoverLanWire.Lan(l == null ? count : l.count(), RoverLanWire.PHASE_RUNNING, 0, 0, 0, 0, 0, 0, 0, "");
        Thread t = new Thread(() -> {
            try {
                last = checkNow();
                Host h = host;
                if (h != null) h.log("LAN check: " + last);
            } catch (RuntimeException e) {
                Host h = host;
                if (h != null) h.log("LAN check failed: " + e);
            } finally {
                running = false;
            }
        }, "roverLanCheck");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
        return RoverWire.RESULT_DONE;
    }

    @Override
    public void fill(RoverWire.State state, long nowMs) {
        RoverLanWire.Lan l = last;
        if (l != null) state.extras.put(RoverLanWire.EXTRA_ID, l.encode());
    }

    /** One check, now, on the caller's thread (a few seconds at most). */
    public synchronized RoverLanWire.Lan checkNow() {
        int n = ++count;
        if (virtual) return new RoverLanWire.Lan(n, RoverLanWire.PHASE_DONE, RoverLanWire.VIRTUAL, 0, 0, 0, 0, 0, 0, "");
        int flags = 0;
        String[] route = defaultRoute();
        String iface = route == null ? "" : route[0];
        String gw = route == null ? null : route[1];
        if (gw != null && ping(gw)) flags |= RoverLanWire.GATEWAY;
        int piIp = 0, prefix = 0;
        if (!iface.isEmpty()) {
            CommandRunner.Result r = runner.run(List.of("ip", "-o", "-4", "addr", "show", "dev", iface), RUN_MS);
            if (r.ok()) {
                for (String line : r.out().split("\\R")) {
                    int at = line.indexOf(" inet ");
                    if (at < 0) continue;
                    String[] w = line.substring(at + 6).trim().split("\\s+");
                    String[] a = w[0].split("/");
                    piIp = RoverLanWire.ip(a[0]);
                    try {
                        prefix = a.length > 1 ? Integer.parseInt(a[1]) : 0;
                    } catch (NumberFormatException e) {
                        prefix = 0;
                    }
                    flags |= line.contains(" dynamic ") ? RoverLanWire.DHCP : RoverLanWire.FIXED;
                    break;
                }
            }
        }
        if (tcp.open(INTERNET, 443, TCP_MS)) flags |= RoverLanWire.INTERNET;
        String camHost = null;
        int camPort = 0;
        if (cameraUrl == null || cameraUrl.isBlank()) {
            flags |= RoverLanWire.NO_CAMERA_URL;
        } else {
            try {
                URI u = URI.create(cameraUrl.trim());
                camHost = u.getHost();
                camPort = u.getPort() > 0 ? u.getPort() : 554;
            } catch (IllegalArgumentException e) {
                flags |= RoverLanWire.NO_CAMERA_URL;
            }
            if (camHost != null && tcp.open(camHost, camPort, TCP_MS)) flags |= RoverLanWire.CAMERA;
        }
        if (pixhawkIp != null && ping(pixhawkIp)) flags |= RoverLanWire.PIXHAWK;
        return new RoverLanWire.Lan(n, RoverLanWire.PHASE_DONE, flags, RoverLanWire.ip(gw), piIp, prefix, RoverLanWire.ip(camHost), camPort,
                RoverLanWire.ip(pixhawkIp), iface);
    }

    private boolean ping(String ip) {
        if (RoverLanWire.ip(ip) == 0) return false; // only an address, never a name or an option
        return runner.run(List.of("ping", "-c", "1", "-W", String.valueOf(PING_S), ip), RUN_MS).ok();
    }

    /** {interface, gateway} of the default route (the lowest metric), null: none. */
    String[] defaultRoute() {
        if (root == null) return null;
        try {
            List<String> lines = Files.readAllLines(root.resolve("proc/net/route"), StandardCharsets.US_ASCII);
            String[] best = null;
            long bestMetric = Long.MAX_VALUE;
            for (String line : lines.subList(Math.min(1, lines.size()), lines.size())) {
                String[] f = line.trim().split("\\s+");
                if (f.length < 8 || !f[1].equals("00000000") || f[2].equals("00000000")) continue;
                long metric = Long.parseLong(f[6]);
                if (metric < bestMetric) {
                    long g = Long.parseLong(f[2], 16); // little-endian
                    best = new String[]{f[0], (g & 255) + "." + (g >> 8 & 255) + "." + (g >> 16 & 255) + "." + (g >> 24 & 255)};
                    bestMetric = metric;
                }
            }
            return best;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
}
