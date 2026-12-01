package de.droiddrone.pc.air.virt;

import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.pc.PcConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static de.droiddrone.testing.Waits.waitFor;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-26 (Q-99 flyable demo): a flyable virtual fleet phone (DEMO's wedge drones) flown by the PC's real link's
 * stick frames, as ArduPilot's POS HOLD flies a drone - the sticks to a velocity along its heading, the throttle's middle
 * holds its height, yaw turns it, centred it holds where it stopped; ARM on the ground with the throttle down arms it,
 * ARM off in the air lands it (never a fall); and the OSD's telemetry reaches the PC. Loopback, real time.
 */
class VirtualFleetPhoneSticksTest {
    static final double LAT = 60.0, LON = 10.0, GROUND = 0;
    /** The frame: roll, pitch, yaw, throttle, ARM (AUX1), AUX2, AUX3, the mode switch (AUX4). */
    static final int ARM = 4, MODE = 7;
    private static final InetAddress LOOP = InetAddress.getLoopbackAddress();

    private final PcConfig config = PcConfig.defaults();
    private final List<String> log = new CopyOnWriteArrayList<>();
    private VirtualFleetPhone phone;
    private ControlLink link;
    private volatile short[] sticks = centred(2000);
    private volatile boolean sending;
    private Thread radio;

    VirtualFleetPhoneSticksTest() throws java.io.IOException {
    }

    @AfterEach
    void tearDown() throws InterruptedException {
        sending = false;
        if (radio != null) radio.join(1000);
        if (link != null) link.close();
        if (phone != null) phone.close();
    }

    /** The sticks in the middle, the throttle too, POS HOLD on the mode switch; ARM as given. */
    private static short[] centred(int arm) {
        return new short[]{1500, 1500, 1500, 1500, (short) arm, 1000, 1000, 2000};
    }

    private void set(int channel, int us) {
        short[] s = sticks.clone();
        s[channel] = (short) us;
        sticks = s;
    }

    /** The PC's link to it and its frames, 50 a second, as they stand in {@link #sticks}. */
    private void connect() throws Exception {
        link = new ControlLink(config, LOOP, phone.address().getPort(), 0);
        link.setEvents(l -> log.add("LINK: " + l));
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY && phone.inSession(), 10_000, "the session up", log);
        sending = true;
        radio = new Thread(() -> {
            while (sending) {
                link.sendRc(sticks);
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "testRadio");
        radio.setDaemon(true);
        radio.start();
        waitFor(() -> phone.sticksTaken() > 10, 3000, "its frames taken", log);
    }

    private double[] at() {
        synchronized (phone.copter) {
            return new double[]{phone.copter.e, phone.copter.n, phone.copter.u, Math.hypot(phone.copter.ve, phone.copter.vn)};
        }
    }

    private static double apart(double[] a, double[] b) {
        return Math.hypot(a[0] - b[0], a[1] - b[1]);
    }

    /** Held still this long, its place and height kept (within 0.3 m). */
    private void holds(long ms, String what) throws InterruptedException {
        double[] a = at();
        Thread.sleep(ms);
        double[] b = at();
        assertTrue(apart(a, b) < 0.3, what + ": moved " + apart(a, b) + " m");
        assertEquals(a[2], b[2], 0.3, what + ": its height");
    }

    @Test
    void theSticksFlyItAndCentredItHolds() throws Exception {
        phone = new VirtualFleetPhone("Demo", LAT, LON, GROUND, 0, 0, GROUND + 60, config.getKey());
        phone.flyable(ARM, MODE);
        connect();
        Thread.sleep(500);
        holds(1500, "centred at the start");

        set(1, 2000); // pitch forward, full
        Thread.sleep(4000); // at its 3 m/s/s: 12 m/s, 24 m
        double[] fwd = at();
        assertTrue(fwd[1] > 18, "flown north (its heading): " + fwd[1]);
        assertEquals(0, fwd[0], 1.0, "not sideways");
        assertTrue(fwd[3] > 8 && fwd[3] <= de.droiddrone.common.group.FleetSpeeds.LEAD_TOP_MS + 0.5, "at speed, up to the lead's top: " + fwd[3]);
        FcTelemetry t = link.getTelemetry();
        assertNotNull(t.getAttitude(), "attitude on the OSD");
        // the phone turns ArduPilot's pitch (Mavlink: pitch * -10): the OSD reads nose down positive, as Betaflight's
        assertTrue(t.getAttitude().pitchDeg() > 3, "nose down flying forward, as the OSD reads it: " + t.getAttitude());
        assertTrue(t.getGps().speedKmh() > 25, "its ground speed on the OSD: " + t.getGps());
        set(1, 1500);
        Thread.sleep(5500); // it brakes
        holds(2000, "centred after flying");

        set(3, 2000); // throttle up, full
        Thread.sleep(3000);
        double[] up = at();
        assertTrue(up[2] > GROUND + 66, "climbed: " + up[2]);
        set(3, 1500);
        Thread.sleep(2500);
        holds(1500, "the throttle's middle holds its height");

        set(2, 2000); // yaw right, full: about 90 deg in 1 s
        Thread.sleep(1000);
        set(2, 1500);
        double h = phone.headingDeg();
        assertTrue(h > 70 && h < 110, "turned right: " + h);
        double[] before = at();
        set(1, 2000);
        Thread.sleep(3000);
        set(1, 1500);
        double[] after = at();
        assertTrue(after[0] - before[0] > 8, "forward is east now: " + (after[0] - before[0]));
        assertTrue(Math.abs(after[1] - before[1]) < 4, "hardly north: " + (after[1] - before[1]));
        assertTrue(phone.armed(), "armed all the while");
        assertEquals(0, phone.pilotDisarms.get());
        // the OSD's figures as the phone sends them: battery, heading, height over home, the mode
        Thread.sleep(1200);
        assertNotNull(t.getBattery(), "battery on the OSD");
        assertTrue(t.getBattery().volts() > 13 && t.getBattery().volts() < 17, "a 4S pack: " + t.getBattery());
        assertEquals(Math.round(phone.headingDeg()), t.getAttitude().headingDeg(), 3, "its heading");
        assertEquals(after[2] - GROUND, t.getAltitude().meters(), 2, "its height over home");
        assertEquals(VirtualFleetPhone.HOLD_POSHOLD, t.getArduMode(), "POS HOLD, the switch's");
    }

    @Test
    void armedOnTheGroundItTakesOffAndArmOffInTheAirLandsItNeverFalling() throws Exception {
        phone = new VirtualFleetPhone("Demo", LAT, LON, GROUND, 0, 0, GROUND, config.getKey());
        phone.landed();
        phone.flyable(ARM, MODE);
        sticks = centred(1000);
        set(3, 1000); // throttle down
        connect();
        Thread.sleep(600);
        assertFalse(phone.armed(), "ARM off: disarmed");
        set(3, 1500);
        set(ARM, 2000); // ARM with the throttle up: ArduPilot refuses
        Thread.sleep(600);
        assertFalse(phone.armed(), "never armed with the throttle up");
        set(ARM, 1000);
        set(3, 1000);
        Thread.sleep(600);
        set(ARM, 2000);
        waitFor(phone::armed, 2000, "armed: the throttle down, ARM on", log);
        assertEquals(1, phone.pilotArms.get());
        Thread.sleep(500);
        assertTrue(phone.copter.landed, "armed, it waits on the ground");
        set(3, 1900); // throttle up: off the ground
        waitFor(() -> at()[2] > GROUND + 15, 10_000, "up 15 m", log);
        set(3, 1500);
        Thread.sleep(1500);
        set(ARM, 1000); // ARM off in the air: never a disarm there
        double fastestDown = 0;
        long until = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < until && !phone.copter.landed) {
            synchronized (phone.copter) {
                fastestDown = Math.min(fastestDown, phone.copter.vu);
            }
            assertTrue(phone.armed() || phone.copter.landed, "armed until it is down");
            Thread.sleep(20);
        }
        assertTrue(phone.copter.landed, "landed");
        assertTrue(fastestDown >= -phone.copter.landSpeed - 0.5, "it came down at its landing speed, no fall: " + fastestDown);
        waitFor(() -> !phone.armed(), 2000, "disarmed on the ground", log);
        assertEquals(1, phone.pilotDisarms.get());
    }

    /**
     * 2026-11-27 armedOnTheGroundItTakesOffAndArmOffInTheAirLandsItNeverFalling (the whole suite, 6 test JVMs at once:
     * "expected: <1> but was: <0>" for the disarms, the phone seen disarmed): whoever sees its ARM switch's disarm sees
     * it counted. The phone's disarm, as its loop gives it (under the copter's lock), against a reader that looks the
     * moment it shows. Before, it was counted after it showed: this reader caught 20690 in 200000 uncounted.
     */
    @Test
    void aDisarmIsCountedBeforeItShows() throws Exception {
        phone = new VirtualFleetPhone("Demo", LAT, LON, GROUND, 0, 0, GROUND, config.getKey());
        phone.landed();
        java.lang.reflect.Method disarm = VirtualFleetPhone.class.getDeclaredMethod("disarm");
        disarm.setAccessible(true);
        java.lang.reflect.Field armed = VirtualFleetPhone.class.getDeclaredField("armed");
        armed.setAccessible(true);
        int rounds = 100_000;
        java.util.concurrent.atomic.AtomicInteger go = new java.util.concurrent.atomic.AtomicInteger();
        Thread loop = new Thread(() -> {
            try {
                for (int i = 1; i <= rounds && sending; i++) {
                    while (go.get() < i && sending) Thread.onSpinWait();
                    synchronized (phone.copter) {
                        disarm.invoke(phone);
                    }
                }
            } catch (ReflectiveOperationException e) {
                throw new RuntimeException(e);
            }
        }, "testDisarms");
        loop.setDaemon(true);
        sending = true;
        loop.start();
        int uncounted = 0;
        try {
            for (int i = 1; i <= rounds; i++) {
                int before = phone.pilotDisarms.get();
                armed.setBoolean(phone, true);
                go.set(i);
                long until = System.currentTimeMillis() + 5000;
                while (phone.armed() && System.currentTimeMillis() < until) Thread.onSpinWait();
                assertFalse(phone.armed(), "disarmed in round " + i);
                if (phone.pilotDisarms.get() == before) uncounted++;
            }
        } finally {
            sending = false;
            loop.join(5000);
        }
        assertEquals(0, uncounted, "seen disarmed before the disarm was counted, in " + rounds + " disarms");
        assertEquals(rounds, phone.pilotDisarms.get());
    }

    /**
     * 2026-11-27 withNoRadioTheKeysFlyTheLead (the whole suite: the keys' lead 6.6 m north in 4 s, 23 m alone): its loop
     * comes round late - the copter's lock held 60 ms in every 110, as a starved JVM runs its thread - and the sticks fly
     * it in real time all the same: its flight's own clock (the battery, 1 % a second in the air) as the wall clock has
     * it. Before, 2.4 s flown in 4.1 s.
     */
    @Test
    void withItsLoopLateTheSticksStillFlyItInRealTime() throws Exception {
        phone = new VirtualFleetPhone("Demo", LAT, LON, GROUND, 0, 0, GROUND + 60, config.getKey());
        phone.flyable(ARM, MODE);
        connect();
        Thread.sleep(500);
        java.util.concurrent.atomic.AtomicBoolean late = new java.util.concurrent.atomic.AtomicBoolean(true);
        Thread hog = new Thread(() -> {
            while (late.get()) {
                try {
                    synchronized (phone.copter) {
                        Thread.sleep(60);
                    }
                    Thread.sleep(50);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "testLateLoop");
        hog.setDaemon(true);
        double battery0;
        long t0;
        synchronized (phone.copter) {
            phone.copter.drainPerS = 1;
            battery0 = phone.copter.battery;
            t0 = System.nanoTime();
        }
        hog.start();
        set(1, 2000); // pitch forward, full
        Thread.sleep(4000);
        late.set(false);
        hog.join(1000);
        double flownS, wallS;
        double[] fwd = at();
        synchronized (phone.copter) {
            flownS = battery0 - phone.copter.battery;
            wallS = (System.nanoTime() - t0) / 1e9;
        }
        set(1, 1500);
        assertEquals(wallS, flownS, 0.6, "flown in real time with its loop late");
        assertTrue(fwd[1] > 15, "flown north at its sticks' speed: " + fwd[1] + " m in " + wallS + " s");
    }
}
