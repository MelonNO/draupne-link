package de.droiddrone.pc.rover;

import de.droiddrone.pc.Joystick;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static de.droiddrone.pc.rover.PadState.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The independent review of 2026-12-02: each finding in the pad's and the rover buttons' own code as a test that
 * failed before its fix. Made-up pads and links.
 */
class RoverReviewTest {
    /** A link that keeps the order of what went (GO, HOLD, SET n) and can hold a GO up. */
    static final class OrderPort implements RoverLinkPort {
        final List<String> sent = Collections.synchronizedList(new ArrayList<>());
        volatile int mode = RoverRules.MODE_HOLD;
        volatile CountDownLatch goEntered, goRelease;

        @Override
        public boolean send(byte packetId, byte[] payload) {
            if (packetId == RoverWire.ROVER_SET) sent.add("SET " + RoverWire.Set.decode(payload, 0, payload.length).item);
            return true;
        }

        @Override
        public boolean stop() {
            sent.add("HOLD");
            return true;
        }

        @Override
        public boolean go() {
            CountDownLatch in = goEntered, out = goRelease;
            if (in != null) in.countDown();
            if (out != null) {
                try {
                    out.await(2, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            sent.add("GO");
            return true;
        }

        @Override
        public int mode() {
            return mode;
        }

        @Override
        public boolean isGroundVehicle() {
            return true;
        }

        long count(String what) {
            synchronized (sent) {
                return sent.stream().filter(what::equals).count();
            }
        }
    }

    final OrderPort port = new OrderPort();
    long now = 10_000;
    final DriveInput drive = new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now, 300);
    final PadMapper mapper = new PadMapper();

    static RoverWire.State state(boolean armed) {
        RoverWire.State s = new RoverWire.State();
        s.flags = armed ? RoverWire.FLAG_ARMED : 0;
        s.throttleLimitPct = 40;
        for (int i = 0; i < RoverWire.AUX_COUNT; i++) s.aux[i] = RoverWire.POS_OFF;
        return s;
    }

    short[] hold(PadState s, long ms) {
        short[] f = null;
        long end = now + ms;
        while (true) {
            f = drive.tick(mapper.next(s, now));
            if (now >= end) return f;
            now = Math.min(end, now + 4);
        }
    }

    /**
     * A1: the joystick thread decides on GO and is sending it when the window's STOP comes. The STOP must wait for that
     * GO and go after it (so HOLD wins) - before, HOLD went first and the late GO put the rover in MANUAL.
     */
    @Test
    void a1_aStopDuringTheGoGoesAfterIt() throws Exception {
        hold(PadState.rest(), 20);
        drive.onRoverState(state(false));
        hold(PadState.rest().press(MENU, true), 1000); // ARM
        drive.onRoverState(state(true));
        port.goEntered = new CountDownLatch(1);
        port.goRelease = new CountDownLatch(1);
        Thread pad = new Thread(() -> drive.tick(mapper.next(PadState.rest(), now)), "testPad"); // Menu up: the auto GO
        pad.start();
        assertTrue(port.goEntered.await(2, TimeUnit.SECONDS), "the GO is being sent");
        Thread window = new Thread(() -> drive.stop("Mode bar"), "testWindow");
        window.start();
        Thread.sleep(150); // the STOP is pressed while the GO is on its way
        port.goRelease.countDown();
        pad.join(2000);
        window.join(2000);
        assertEquals(List.of("GO", "HOLD"), port.sent.stream().filter(x -> x.equals("GO") || x.equals("HOLD")).toList(),
                "HOLD after the GO: the rover holds");
    }

    /** A1: STOP between ARM and ARMED - no GO follows, whatever comes later. */
    @Test
    void a1_noGoAfterAStopBetweenArmAndArmed() {
        hold(PadState.rest(), 20);
        drive.onRoverState(state(false));
        hold(PadState.rest().press(MENU, true), 1000);
        assertTrue(drive.armOn());
        drive.stop("Mode bar");
        drive.onRoverState(state(true));
        hold(PadState.rest(), 500);
        assertEquals(0, port.count("GO"));
    }

    /**
     * A2: a pad whose triggers say 0 (47 %) until first used: centred throttle until BOTH have read released, then the
     * real figures; ARM refused meanwhile with the word for it.
     */
    @Test
    void a2_untrustedTriggersGiveACentredThrottle() {
        PadMapper fresh = new PadMapper();
        PadState zeros = PadState.rest().with(LEFT_TRIGGER, 0f).with(RIGHT_TRIGGER, 0f);
        assertEquals(1500, fresh.next(zeros, 0).throttleUs());
        PadReading one = fresh.next(zeros.with(RIGHT_TRIGGER, -1f), 10); // the right one reads right now, the left not
        assertEquals(1500, one.throttleUs(), "one trigger still at its driver's 0: no 237 us off centre");
        assertFalse(one.triggersUsable());
        PadReading both = fresh.next(PadState.rest(), 20);
        assertTrue(both.triggersUsable());
        assertEquals(2000, fresh.next(PadState.rest().with(RIGHT_TRIGGER, 1f), 30).throttleUs(), "trusted: full forward");
        fresh.lost();
        assertEquals(1500, fresh.next(PadState.rest().with(RIGHT_TRIGGER, 1f), 40).throttleUs(), "back after a loss: trusted again only at rest");
    }

    @Test
    void a2_untrustedTriggersGiveNoThrottleAndAskNoStep() {
        // round 3 (the pilot: "not trigger button needed"): the A2 rule stays, silently - an untrusted trigger gives no
        // throttle (a2_untrustedTriggersGiveACentredThrottle) - but asks no step: ARM goes with the sticks at rest
        drive.onRoverState(state(false));
        PadState zeros = PadState.rest().with(LEFT_TRIGGER, 0f).with(RIGHT_TRIGGER, 0f);
        short[] f = hold(zeros.press(MENU, true), 1500);
        assertEquals(1500, f[3], "no throttle from the untrusted triggers");
        assertTrue(drive.armOn(), "no trigger step before arming");
        assertTrue(drive.sticksCentred(), "at rest as far as the rover can tell");
    }

    /** A2: one physical pad - a second of the same kind is never read as it; the first gone, the next is taken afresh. */
    @Test
    void a2_oneJoystickIdOnly() {
        Joystick.Info first = new Joystick.Info(0, "Xbox Controller", "same-guid"), second = new Joystick.Info(1, "Xbox Controller", "same-guid");
        List<Joystick.Info> there = new ArrayList<>(List.of(first, second));
        PadState[] states = {PadState.rest(), PadState.rest().with(RIGHT_TRIGGER, 1f)};
        GamepadInput g = new GamepadInput(new GamepadInput.Source() {
            @Override
            public List<Joystick.Info> pads() {
                return List.copyOf(there);
            }

            @Override
            public PadState read(Joystick.Info pad) {
                for (Joystick.Info i : there) if (i.id() == pad.id()) return states[i.id()];
                return null; // that id is gone - never another pad with the same GUID
            }

            @Override
            public boolean isPad(Joystick.Info device) {
                return true;
            }
        });
        assertEquals(1500, g.poll(null, 0).throttleUs(), "the first pad at rest");
        there.remove(first);
        assertNull(g.poll(null, 10), "the first gone: lost, not the second read as it");
        PadReading next = g.poll(null, 2000);
        assertNotNull(next, "the second taken afresh");
        assertEquals(1500, next.throttleUs(), "its trigger held down: not trusted until it has read released");
    }

    /** A4: STOP sent again every 300 ms until the rover says HOLD; STOP NOT CONFIRMED after 3 s, then every second. */
    @Test
    void a4_stopRepeatedUntilHold() {
        port.mode = RoverRules.MODE_MANUAL;
        drive.onRoverState(state(true));
        hold(PadState.rest(), 20);
        drive.stop("Panel");
        hold(PadState.rest(), 1000);
        assertTrue(port.count("HOLD") >= 4, "again every 300 ms: " + port.count("HOLD"));
        assertNull(drive.alarm());
        drive.onRoverState(state(true));
        hold(PadState.rest(), 2100);
        assertEquals(DriveInput.STOP_NOT_CONFIRMED, drive.alarm());
        long at3s = port.count("HOLD");
        drive.onRoverState(state(true));
        hold(PadState.rest(), 2000);
        assertTrue(port.count("HOLD") >= at3s + 2, "then every second while it drives");
        port.mode = RoverRules.MODE_HOLD;
        hold(PadState.rest(), 100);
        assertNull(drive.alarm(), "HOLD read: confirmed");
        long done = port.count("HOLD");
        hold(PadState.rest(), 1500);
        assertEquals(done, port.count("HOLD"), "no more once held");
    }

    /** A4: a STOP the link refused at first (no version record yet) still goes once it is taken. */
    @Test
    void a4_aStopRefusedAtFirstGoesLater() {
        int[] tries = {0};
        RoverLinkPort early = new RoverLinkPort() {
            @Override
            public boolean send(byte packetId, byte[] payload) {
                return true;
            }

            @Override
            public boolean stop() {
                return ++tries[0] > 2; // refused twice, then taken
            }

            @Override
            public boolean go() {
                return true;
            }

            @Override
            public int mode() {
                return tries[0] > 2 ? RoverRules.MODE_HOLD : RoverRules.MODE_MANUAL;
            }

            @Override
            public boolean isGroundVehicle() {
                return true;
            }
        };
        DriveInput d = new DriveInput(early, DriveInput.Layout.DEFAULT, () -> now, 1);
        d.stop("Pad");
        for (int i = 0; i < 300; i++) {
            now += 4;
            d.service();
        }
        assertTrue(tries[0] >= 3, "sent again until taken: " + tries[0]);
    }

    /** A4: DISARM asked again every 2 s while the rover still says ARMED - not one 2 s burst. */
    @Test
    void a4_disarmAskedUntilDisarmed() {
        drive.onRoverState(state(true));
        hold(PadState.rest(), 20);
        drive.disarm("Panel");
        for (int i = 0; i < 4; i++) {
            drive.onRoverState(state(true));
            hold(PadState.rest(), 1500);
        }
        long asked = port.sent.stream().filter(("SET " + RoverWire.SET_DISARM)::equals).count();
        assertTrue(asked > 10, "every 200 ms while in flight, and asked again after each give-up: " + asked);
        long before = asked;
        drive.onRoverState(state(false));
        hold(PadState.rest(), 3000);
        RoverWire.State still = state(false);
        drive.onRoverState(still);
        hold(PadState.rest(), 2500);
        long after = port.sent.stream().filter(("SET " + RoverWire.SET_DISARM)::equals).count();
        assertTrue(after - before <= 12, "disarmed: no new requests (the one in flight runs out): " + (after - before));
    }

    /** A9: requests asked while the link was out never go when it comes back - DISARM does. */
    @Test
    void a9_anOutageDropsWhatWasAskedButDisarm() {
        drive.onRoverState(state(true)); // armed: the DISARM is wanted
        hold(PadState.rest(), 20);
        port.sent.clear();
        drive.setThrottleLimit(60);
        drive.setLock(true);
        drive.disarm("Panel");
        hold(PadState.rest(), DriveInput.STATE_FRESH_MS + 500); // no rover state for 2.5 s: the link is out
        port.sent.clear();
        drive.onRoverState(state(true));
        hold(PadState.rest(), 1000);
        List<String> after;
        synchronized (port.sent) {
            after = List.copyOf(port.sent);
        }
        assertFalse(after.contains("SET " + RoverWire.SET_THROTTLE_LIMIT), "the old limit never goes: " + after);
        assertFalse(after.contains("SET " + RoverWire.SET_LOCK), "nor the old lock: " + after);
        assertTrue(after.contains("SET " + RoverWire.SET_DISARM), "DISARM still goes: " + after);
    }

    /** A5: a controller change while sticks go out - one centred frame (ARM as it went) before the gap. */
    @Test
    void a5_aCentredFrameBeforeEveryGap() {
        RoverDrivingTest.FakePads pads = new RoverDrivingTest.FakePads();
        pads.there = false;
        RoverDriving.Pick[] pick = {RoverDriving.Pick.AUTO};
        RoverDriving rd = new RoverDriving(port, drive, new GamepadInput(pads), () -> pick[0], () -> now);
        short[] radioFrame = {1700, 1500, 1500, 1800, 2000, 1500, 1500, 1500};
        Joystick.State radio = new Joystick.State(new float[8], new boolean[8]);
        assertNull(rd.poll(radio, RoverDrivingTest.RADIO), "the radio drives as before");
        drive.radioSticks(radioFrame);
        pads.there = true; // a pad plugged in while the radio drives (AUTO: the pad's turn)
        now += 1000;
        RoverDriving.Out o = rd.poll(radio, RoverDrivingTest.RADIO);
        assertNotNull(o);
        assertNotNull(o.frame(), "not just silence: the rover would keep 1800 up to a second");
        assertEquals(1500, o.frame()[0]);
        assertEquals(1500, o.frame()[3]);
        assertEquals(2000, o.frame()[4], "ARM as it went");
        now += 4;
        assertNull(rd.poll(radio, RoverDrivingTest.RADIO).frame(), "then the gap");
    }

    /** A5: the radio unplugged while it drives - one centred frame before the sticks stop. */
    @Test
    void a5_aRadioUnpluggedCentresFirst() {
        RoverDrivingTest.FakePads pads = new RoverDrivingTest.FakePads();
        pads.there = false;
        RoverDriving rd = new RoverDriving(port, drive, new GamepadInput(pads), () -> RoverDriving.Pick.AUTO, () -> now);
        Joystick.State radio = new Joystick.State(new float[8], new boolean[8]);
        assertNull(rd.poll(radio, RoverDrivingTest.RADIO));
        drive.radioSticks(new short[]{1500, 1500, 1500, 1900, 2000, 1500, 1500, 1500});
        now += 4;
        RoverDriving.Out o = rd.poll(null, null); // unplugged
        assertNotNull(o);
        assertEquals(1500, o.frame()[3]);
        now += 4;
        assertNull(rd.poll(null, null), "then the radio's path: no input, the session stops");
    }
}
