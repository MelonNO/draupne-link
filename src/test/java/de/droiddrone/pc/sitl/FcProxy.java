package de.droiddrone.pc.sitl;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;

/**
 * The SITL lab: a phone drone's "USB cable" to its SITL flight controller. The lab holds the one connection to
 * ArduPilot's second port itself; the phone's bench build (BenchFc, through adb reverse) connects here, and a new
 * connection from the phone takes the place of the old one - as plugging the cable in again.
 * <p>
 * Why (2026-11-24): SITL serves one client a port. A connection adb reverse left half-open was kept by one SITL
 * drone as its client, and every later connection of its phone waited in the queue for good - that drone's phone
 * never heard its flight controller. Through this, SITL only ever sees the lab.
 */
final class FcProxy implements AutoCloseable {
    private final ServerSocket server;
    private final int fcPort;
    private volatile Socket fc, phone;
    private volatile boolean open = true;
    private volatile long bytesToPhone, bytesToFc;

    /**
     * The phone's port for SITL instance n: in the instance's own block (5760 + 10n ..), one SITL leaves free. 2026-12-01
     * (lab): the port on the phone's own loopback only (debug.draupne.fc, the adb reverse's phone end). The PC's end is
     * a fresh port each lab (SitlLab.phone: listenPort 0): at a fixed one, a crashed lab's emulator, still running with
     * its adb reverse to it, plugged into every later lab's drone and took its FC from the new phone every ~2.1 s.
     */
    static int port(int instance) {
        return 5766 + 10 * instance;
    }

    /**
     * 2026-12-01 (lab): more take-overs than this within FIGHT_WINDOW_MS - a new phone connection taking the place of one
     * still plugged in - is two phones on one FC port. One phone plugs in again now and then (its FC link restarted, an
     * adb connection left half-open); two fighting take it from each other every ~2.1 s (BenchFc's back-off) - about 9
     * in 10 s in fin-lab.
     */
    static final int FIGHT_MAX = 3;
    static final long FIGHT_WINDOW_MS = 10_000;

    /** 2026-12-01 (lab): the take-overs counted, the last FIGHT_WINDOW_MS of them kept. Any thread. */
    static final class Takeovers {
        private final java.util.ArrayDeque<Long> within = new java.util.ArrayDeque<>();
        private int total;

        /** One more at nowMs. True: more than FIGHT_MAX of them within FIGHT_WINDOW_MS (this one the last). */
        synchronized boolean add(long nowMs) {
            total++;
            within.addLast(nowMs);
            while (!within.isEmpty() && nowMs - within.peekFirst() > FIGHT_WINDOW_MS) within.removeFirst();
            return within.size() > FIGHT_MAX;
        }

        synchronized int total() {
            return total;
        }
    }

    /** 2026-12-01 (lab): who this cable is in what it says ("SITL 60"). */
    private volatile String name;
    private final Takeovers takeovers = new Takeovers();
    /** 2026-12-01 (lab): the fight seen, said once (null: none) - the lab's status (SitlLab.faults) shows it. */
    private volatile String fight;
    private volatile java.util.function.Consumer<String> onFight;
    private final java.util.function.LongSupplier clock;

    /** @param fcPort ArduPilot's port for the phone (ArduSitl.secondPort); listenPort 0: any free one (the lab's since 2026-12-01, tests) */
    FcProxy(int fcPort, int listenPort) throws IOException {
        this(fcPort, listenPort, () -> System.nanoTime() / 1_000_000);
    }

    /** 2026-12-01 (lab): clock: the time in ms the take-overs are counted by (a test's own). */
    FcProxy(int fcPort, int listenPort, java.util.function.LongSupplier clock) throws IOException {
        this.fcPort = fcPort;
        this.clock = clock;
        name = "FC port " + fcPort;
        server = new ServerSocket();
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), listenPort));
        thread(this::acceptLoop, "fcProxyAccept-" + fcPort);
        thread(this::fromFc, "fcProxyFromFc-" + fcPort);
    }

    int port() {
        return server.getLocalPort();
    }

    /** The phone connection plugged in now, by its far end's port (-1: none) - a test waits for the newest. */
    int phonePort() {
        Socket p = phone;
        return p == null ? -1 : p.getPort();
    }

    long bytesToPhone() {
        return bytesToPhone;
    }

    long bytesToFc() {
        return bytesToFc;
    }

    /** 2026-12-01 (lab): its name in what it says (the lab's: "SITL 60"). */
    FcProxy named(String n) {
        name = n;
        return this;
    }

    /** 2026-12-01 (lab): told once, the moment two phones are seen on this FC port (the lab says it loudly). */
    void onFight(java.util.function.Consumer<String> said) {
        onFight = said;
    }

    /** 2026-12-01 (lab): how often a phone connection was taken over by a new one, in all. */
    int takeovers() {
        return takeovers.total();
    }

    /**
     * 2026-12-01 (lab): what is wrong with this cable - two phones on one FC port - or null. Kept once seen: a scene the
     * fight spoilt fails with it, however it ended.
     */
    String fault() {
        String f = fight;
        return f == null ? null : f + " (" + takeovers.total() + " take-overs so far)";
    }

    /** 2026-12-01 (lab): one more take-over; the fight said once it is one. */
    private void tookOver() {
        if (!takeovers.add(clock.getAsLong()) || fight != null) return;
        String f = name + ": two phones on one FC port - its cable (PC port " + port() + ") taken from one phone by another "
                + (FIGHT_MAX + 1) + " times within " + FIGHT_WINDOW_MS / 1000 + " s. Another phone plugs into this drone's FC"
                + " (an emulator left running by a crashed lab, its adb reverse still to this port?): neither keeps its FC.";
        synchronized (this) {
            if (fight != null) return;
            fight = f;
        }
        java.util.function.Consumer<String> s = onFight;
        if (s != null) {
            try {
                s.accept(f);
            } catch (RuntimeException ignored) {
                // the fault stands in fault() all the same
            }
        }
    }

    private static void thread(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.setPriority(Thread.MAX_PRIORITY);
        t.start();
    }

    /**
     * The lab's own connection to ArduPilot, made again whenever it is gone. 2026-11-26 (red
     * thePhonePlugsInAgainAndTheFcSeesOneConnection): made by one thread at a time. The from-FC thread makes it at the
     * start; a phone's first bytes (fromPhone) came while that connect was still under way on a busy PC, found none and
     * made a second. Two connections to SITL: the FC's bytes read from one, the phone's written to the other (the test:
     * "Read timed out", SITL's stand-in accepted 2). SITL itself serves one client a port and queues the other - in the
     * lab one SITL drone's phone and FC deaf to each other, as on 2026-11-24.
     */
    private synchronized Socket fc() throws IOException {
        Socket s = fc;
        if (s != null && !s.isClosed()) return s;
        s = new Socket();
        s.setTcpNoDelay(true);
        s.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), fcPort), 2000);
        fc = s;
        return s;
    }

    private void acceptLoop() {
        while (open) {
            try {
                Socket p = server.accept();
                p.setTcpNoDelay(true);
                Socket old = phone;
                phone = p; // the newest is the cable in now
                if (old != null) {
                    closeQuietly(old);
                    tookOver(); // 2026-12-01 (lab): counted - too many is two phones on this port (fin-lab)
                }
                thread(() -> fromPhone(p), "fcProxyFromPhone-" + fcPort);
            } catch (IOException e) {
                if (!open) return;
            }
        }
    }

    /** ArduPilot's bytes to the phone plugged in now (dropped while none is: a board with its cable out talks to nobody). */
    private void fromFc() {
        byte[] buf = new byte[4096];
        while (open) {
            try {
                InputStream in = fc().getInputStream();
                int n;
                while (open && (n = in.read(buf)) > 0) {
                    Socket p = phone;
                    if (p == null) continue;
                    try {
                        OutputStream o = p.getOutputStream();
                        o.write(buf, 0, n);
                        bytesToPhone += n;
                    } catch (IOException e) {
                        if (phone == p) phone = null;
                        closeQuietly(p);
                    }
                }
                closeQuietly(fc);
            } catch (IOException e) {
                closeQuietly(fc);
                if (!open) return;
                try {
                    Thread.sleep(500);
                } catch (InterruptedException ie) {
                    return;
                }
            }
        }
    }

    /** The phone's bytes to ArduPilot, until this phone connection ends. */
    private void fromPhone(Socket p) {
        byte[] buf = new byte[4096];
        try {
            InputStream in = p.getInputStream();
            int n;
            while (open && phone == p && (n = in.read(buf)) > 0) {
                fc().getOutputStream().write(buf, 0, n);
                bytesToFc += n;
            }
        } catch (IOException e) {
            // the phone pulled the cable, or ArduPilot's connection went (made again by fromFc)
        } finally {
            if (phone == p) phone = null;
            closeQuietly(p);
        }
    }

    private static void closeQuietly(Socket s) {
        if (s == null) return;
        try {
            s.close();
        } catch (IOException ignored) {
            // gone
        }
    }

    @Override
    public void close() {
        open = false;
        try {
            server.close();
        } catch (IOException ignored) {
            // closed
        }
        closeQuietly(phone);
        closeQuietly(fc);
    }
}
