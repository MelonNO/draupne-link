package de.droiddrone.pc.gui;

import de.droiddrone.pc.air.virt.VirtualFleetPhone;

import javax.swing.JMenuItem;
import javax.swing.SwingUtilities;
import java.net.InetSocketAddress;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * 2026-12-01 (Q-79, Q-80): FleetOps with virtual fleet phones on loopback, as FleetReviewLoopbackTest has it - its own
 * controls pressed on Swing's thread, its once-a-second tick. Names and places made up; real time.
 */
final class FleetLoopbackRig implements AutoCloseable {
    static final double LAT = 60.0, LON = 10.0;
    /** The ground (AMSL): not 0 - a home of 0 is "not known" in a fleet report (GUIDED POINT needs it). */
    static final double GROUND = 100;
    final Map<String, VirtualFleetPhone> phones = new LinkedHashMap<>();
    final List<String> log = new CopyOnWriteArrayList<>();
    /** The drone flown here (null: none). */
    volatile String flown = "Lead";
    /** What the pilot answers to FleetOps' questions. */
    volatile boolean yes = true;
    FleetOps ops;

    @Override
    public void close() {
        if (ops != null) ops.close();
        for (VirtualFleetPhone p : phones.values()) p.close();
    }

    /** alt: over the ground. */
    VirtualFleetPhone phone(String id, double e, double n, double alt) throws Exception {
        VirtualFleetPhone p = new VirtualFleetPhone(id, LAT, LON, GROUND, e, n, GROUND + alt, "DD");
        p.copter.climb = 8;
        p.copter.guidedSpeed = 15;
        phones.put(id, p);
        return p;
    }

    VirtualFleetPhone onTheGround(String id, double e, double n) throws Exception {
        VirtualFleetPhone p = phone(id, e, n, 0);
        p.landed();
        return p;
    }

    FleetOps ops() {
        ops = new FleetOps(new FleetOps.Host() {
            public String flownPhone() {
                return flown;
            }

            public InetSocketAddress addressOf(String phone) {
                VirtualFleetPhone p = phones.get(phone);
                return p == null ? null : p.address();
            }

            public String key() {
                return "DD";
            }

            public void log(String line) {
                log.add(line);
            }

            public void alert(String text) {
                log.add("! " + text);
            }

            public void flyNow(String phone) {
                flown = phone;
            }

            public boolean flownArmed() {
                VirtualFleetPhone p = flown == null ? null : phones.get(flown);
                return p != null && p.armed();
            }

            public double[] flownPosition() {
                VirtualFleetPhone p = flown == null ? null : phones.get(flown);
                return p == null ? null : p.latLon();
            }

            public long checkInWaitMs(String phone) {
                return 0;
            }

            public boolean confirm(String question) {
                return yes;
            }

            public de.droiddrone.pc.route.TerrainSource terrain() {
                return (lat, lon) -> GROUND;
            }
        });
        return ops;
    }

    void tick() {
        onSwing(() -> ops.tickReserves());
    }

    void onSwing(Runnable r) {
        try {
            SwingUtilities.invokeAndWait(r);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    <T> T get(Supplier<T> s) {
        Object[] out = new Object[1];
        onSwing(() -> out[0] = s.get());
        @SuppressWarnings("unchecked") T t = (T) out[0];
        return t;
    }

    void until(BooleanSupplier ok, long ms, String what) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            tick();
            if (ok.getAsBoolean()) return;
            Thread.sleep(250);
        }
        fail("waited " + ms / 1000 + " s for: " + what + "\n" + log);
    }

    /** Ticks for a while, as the window does. */
    void ticks(long ms) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            tick();
            Thread.sleep(250);
        }
    }

    void click(String drone, String startsWith) {
        onSwing(() -> ops.allItems(drone).stream().filter(i -> i.getText().startsWith(startsWith)).findFirst()
                .orElseThrow(() -> new AssertionError("no '" + startsWith + "' for " + drone + ": "
                        + ops.allItems(drone).stream().map(JMenuItem::getText).toList())).doClick());
    }

    void mark(String drone) throws Exception {
        click(drone, "SAFE TO AUTOLAUNCH, ADD TO RESERVE");
        until(() -> ops.isMarked(drone), 2000, drone + " marked");
        Thread.sleep(1500); // its report, with where it stands
        tick();
    }

    String state(String drone) {
        return get(() -> ops.stateOf(drone));
    }

    long count(String startsWith) {
        return log.stream().filter(l -> l.startsWith(startsWith)).count();
    }

    /** The lead flown here (holding east of where the group forms) and two followers in the air. */
    void group() throws Exception {
        VirtualFleetPhone lead = phone("Lead", 200, 0, 90);
        lead.copter.pilot(200, 0, GROUND + 90);
        phone("F1", -30, -30, 60);
        phone("F2", 30, 30, 70);
    }

    void form(String... followers) throws Exception {
        for (String f : followers) click(f, "FOLLOW GROUP: add");
        click(followers[0], "FOLLOW GROUP: start");
        until(() -> ops.picture() != null, 10_000, "the group formed");
    }
}
