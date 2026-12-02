package de.droiddrone.pc.rover;

import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static de.droiddrone.pc.rover.PadState.*;
import static org.junit.jupiter.api.Assertions.*;

/** The pad as the rover gets it: the stick frame, ARM / STOP / disarm holds, the outputs, the camera, a lost pad. */
class DriveInputTest {
    /** A link that keeps what it was given. */
    static final class FakePort implements RoverLinkPort {
        final List<byte[]> aims = new ArrayList<>();
        final List<RoverWire.Set> sets = new ArrayList<>();
        int stops, gos;
        boolean ground = true;
        /** The vehicle's mode as the link would say it (-1: not known). */
        int mode = RoverRules.MODE_HOLD;
        final List<String> events = new ArrayList<>();

        @Override
        public boolean send(byte packetId, byte[] payload) {
            if (packetId == RoverWire.ROVER_AIM) aims.add(payload);
            else if (packetId == RoverWire.ROVER_SET) sets.add(RoverWire.Set.decode(payload, 0, payload.length));
            else fail("unknown packet " + packetId);
            return true;
        }

        @Override
        public boolean stop() {
            stops++;
            return true;
        }

        @Override
        public boolean go() {
            gos++;
            return true;
        }

        @Override
        public int mode() {
            return mode;
        }

        @Override
        public boolean isGroundVehicle() {
            return ground;
        }

        long disarms() {
            return sets.stream().filter(x -> x.item == RoverWire.SET_DISARM).count();
        }

        @Override
        public void event(String line) {
            events.add(line);
        }

        RoverWire.Aim lastAim() {
            byte[] p = aims.get(aims.size() - 1);
            return RoverWire.Aim.decode(p, 0, p.length);
        }
    }

    final FakePort port = new FakePort();
    long now = 10_000;
    final DriveInput drive = new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now, 500);
    final PadMapper mapper = new PadMapper();

    /** The pad as it comes: at rest first, so its triggers are trusted (A2 has its own test). */
    @org.junit.jupiter.api.BeforeEach
    void rested() {
        mapper.next(PadState.rest(), now);
    }

    static RoverWire.State state(boolean armed, boolean locked) {
        RoverWire.State s = new RoverWire.State();
        s.flags = (armed ? RoverWire.FLAG_ARMED : 0) | (locked ? RoverWire.FLAG_LOCKED : 0) | RoverWire.FLAG_FC_LINK;
        s.throttleLimitPct = 40;
        for (int i = 0; i < RoverWire.AUX_COUNT; i++) s.aux[i] = RoverWire.POS_OFF;
        return s;
    }

    short[] tick(PadState s) {
        return drive.tick(mapper.next(s, now));
    }

    /** Holds this pad state from now for ms, a poll each 4 ms (the RC rate); the last frame. */
    short[] hold(PadState s, long ms) {
        short[] f = null;
        long end = now + ms;
        while (true) {
            f = tick(s);
            if (now >= end) return f;
            now = Math.min(end, now + 4);
        }
    }

    @Test
    void theFrameAtRest() {
        short[] f = tick(PadState.rest());
        assertEquals(8, f.length);
        assertEquals(1500, f[0], "steering on roll");
        assertEquals(1500, f[1]);
        assertEquals(1500, f[2]);
        assertEquals(1500, f[3], "throttle centre: stopped");
        assertEquals(1000, f[4], "ARM low");
        for (int i = 5; i < 8; i++) assertEquals(1500, f[i], "the rest of AUX at the centre");
    }

    @Test
    void sticksGoWhereTheLayoutSays() {
        short[] f = tick(PadState.rest().with(LEFT_X, 1f).with(RIGHT_TRIGGER, 1f));
        assertEquals(2000, f[0]);
        assertEquals(2000, f[3]);
        DriveInput other = new DriveInput(port, new DriveInput.Layout(0, 3, 9, 6), () -> now, 1);
        short[] g = other.tick(new PadMapper().next(PadState.rest(), now));
        assertEquals(10, g.length);
        assertEquals(1000, g[9], "ARM on AUX6");
        assertEquals(2000, g[6], "PREARM held on");
        assertEquals(1500, g[4]);
    }

    @Test
    void menuHeldAFullSecondArms() {
        drive.onRoverState(state(false, false));
        PadState menu = PadState.rest().press(MENU, true);
        short[] f = hold(menu, 996);
        assertEquals(1000, f[4], "not before the full second");
        assertFalse(drive.armOn());
        now += 4;
        f = tick(menu);
        assertEquals(2000, f[4]);
        assertTrue(drive.armOn());
        f = tick(PadState.rest());
        assertEquals(2000, f[4], "ARM stays on after Menu is let go");
    }

    @Test
    void armIsRefusedWithATriggerPressed() {
        drive.onRoverState(state(false, false));
        short[] f = hold(PadState.rest().press(MENU, true).with(RIGHT_TRIGGER, -0.5f), 1500);
        assertEquals(1000, f[4]);
        assertEquals("ARM refused: release triggers", drive.note(now));
        // both triggers pressed alike: throttle 1500, still no rest
        f = hold(PadState.rest(), 20);
        f = hold(PadState.rest().press(MENU, true).with(RIGHT_TRIGGER, 1f).with(LEFT_TRIGGER, 1f), 1500);
        assertEquals(1500, f[3]);
        assertEquals(1000, f[4]);
    }

    @Test
    void armIsRefusedWithTheSteeringOffCentre() {
        drive.onRoverState(state(false, false));
        short[] f = hold(PadState.rest().press(MENU, true).with(LEFT_X, 0.5f), 1500);
        assertEquals(1000, f[4]);
        assertEquals("ARM refused: centre steering", drive.note(now));
    }

    @Test
    void aTriggerTouchedDuringTheHoldNeedsANewPress() {
        drive.onRoverState(state(false, false));
        PadState menu = PadState.rest().press(MENU, true);
        hold(menu, 500);
        tick(menu.with(RIGHT_TRIGGER, 0f));
        short[] f = hold(menu, 1500);
        assertEquals(1000, f[4], "the hold broke: going back to rest does not finish it");
        hold(PadState.rest(), 20);
        drive.onRoverState(state(false, false)); // states come 5 a second; this test's clock ran past the last
        f = hold(menu, 1000);
        assertEquals(2000, f[4], "a fresh press, a full second at rest: ARM");
    }

    @Test
    void armIsRefusedWithoutARoverStateOrWhileLocked() {
        short[] f = hold(PadState.rest().press(MENU, true), 1200);
        assertEquals(1000, f[4]);
        assertEquals("ARM refused: no rover state", drive.note(now));
        hold(PadState.rest(), 20);
        drive.onRoverState(state(false, true));
        f = hold(PadState.rest().press(MENU, true), 1200);
        assertEquals(1000, f[4], "locked: never armed");
        // round 3 (the Menu ladder): Menu held on a locked rover is UNLOCK, not ARM - one act per press
        assertEquals("UNLOCK", drive.note(now));
        assertTrue(port.sets.stream().anyMatch(x -> x.item == RoverWire.SET_LOCK && x.value == 0));
    }

    @Test
    void viewIsStopAtOnceAndHeldTwoSecondsDisarms() {
        drive.onRoverState(state(false, false));
        hold(PadState.rest().press(MENU, true), 1000);
        assertTrue(drive.armOn());
        drive.onRoverState(state(true, false));
        hold(PadState.rest(), 20);
        PadState view = PadState.rest().press(VIEW, true);
        short[] f = tick(view);
        assertEquals(1, port.stops, "STOP on the press");
        assertEquals(2000, f[4]);
        f = hold(view, 1990);
        assertEquals(2000, f[4], "not disarmed before two seconds");
        assertEquals(1, port.stops, "STOP once per press");
        now += 10;
        f = tick(view);
        assertEquals(1000, f[4], "held two seconds: ARM low");
        assertFalse(drive.armOn());
        hold(PadState.rest(), 20);
        tick(view);
        assertEquals(2, port.stops);
    }

    @Test
    void armNotTakenByTheRoverGoesLowAgain() {
        drive.onRoverState(state(false, false));
        hold(PadState.rest().press(MENU, true), 1000);
        assertTrue(drive.armOn());
        for (int i = 0; i < 16; i++) { // the rover keeps saying DISARMED
            drive.onRoverState(state(false, false));
            hold(PadState.rest(), 200);
        }
        assertFalse(drive.armOn(), "never armed: ARM low, so the next ARM is a new one");
    }

    @Test
    void lockedWhileArmOnTakesArmDown() {
        drive.onRoverState(state(false, false));
        hold(PadState.rest().press(MENU, true), 1000);
        drive.onRoverState(state(false, true));
        assertFalse(drive.armOn(), "an ARM left on would arm it at the unlock");
    }

    @Test
    void outputButtonsAskForTheOtherEndOfWhatTheRoverSays() {
        RoverWire.State s = state(false, false);
        s.aux[RoverWire.LIGHTS] = RoverWire.POS_ON;
        s.aux[RoverWire.FRONT_DIFF] = RoverWire.POS_OFF;
        s.aux[RoverWire.REAR_DIFF] = RoverWire.POS_BETWEEN;
        s.aux[RoverWire.GEAR] = RoverWire.POS_UNKNOWN;
        drive.onRoverState(s);
        port.sets.clear();
        tick(PadState.rest().press(A, true));
        assertEquals(1, port.sets.size());
        assertEquals(RoverWire.LIGHTS, port.sets.get(0).item);
        assertEquals(0, port.sets.get(0).value, "lights on: asks for off");
        RoverWire.State answered = state(false, false);
        answered.aux[RoverWire.LIGHTS] = RoverWire.POS_OFF;
        answered.aux[RoverWire.REAR_DIFF] = RoverWire.POS_BETWEEN;
        answered.aux[RoverWire.GEAR] = RoverWire.POS_UNKNOWN;
        answered.lastSetSeq = port.sets.get(0).seq;
        answered.lastSetResult = RoverWire.RESULT_DONE;
        drive.onRoverState(answered);
        tick(PadState.rest().press(X, true));
        RoverWire.Set front = port.sets.get(port.sets.size() - 1);
        assertEquals(RoverWire.FRONT_DIFF, front.item);
        assertEquals(1, front.value, "open: asks for locked");
        answered.lastSetSeq = front.seq;
        drive.onRoverState(answered);
        tick(PadState.rest().press(B, true));
        RoverWire.Set rear = port.sets.get(port.sets.size() - 1);
        assertEquals(RoverWire.REAR_DIFF, rear.item);
        assertEquals(0, rear.value, "between: asks for the off end");
        answered.lastSetSeq = rear.seq;
        drive.onRoverState(answered);
        int before = port.sets.size();
        tick(PadState.rest().press(Y, true));
        assertEquals(before, port.sets.size(), "gear position unknown: nothing asked");
        assertEquals("Gear: position unknown", drive.note(now));
    }

    /**
     * The real rover (2026-12-02): the lights' output reads unknown until its channel is first driven - A asked nothing
     * and the lights never came on. Unknown lights ask for ON; unknown diffs and gear still ask nothing.
     */
    @Test
    void unknownLightsAskForOnUnknownDiffsAndGearAskNothing() {
        RoverWire.State s = state(false, false);
        for (int i = 0; i < RoverWire.AUX_COUNT; i++) s.aux[i] = RoverWire.POS_UNKNOWN;
        drive.onRoverState(s);
        port.sets.clear();
        tick(PadState.rest().press(A, true));
        assertEquals(1, port.sets.size());
        assertEquals(RoverWire.LIGHTS, port.sets.get(0).item);
        assertEquals(1, port.sets.get(0).value, "unknown lights: ON");
        RoverWire.State answered = state(false, false);
        for (int i = 0; i < RoverWire.AUX_COUNT; i++) answered.aux[i] = RoverWire.POS_UNKNOWN;
        answered.lastSetSeq = port.sets.get(0).seq;
        answered.lastSetResult = RoverWire.RESULT_DONE;
        drive.onRoverState(answered);
        int before = port.sets.size();
        tick(PadState.rest().press(X, true));
        tick(PadState.rest().press(B, true));
        tick(PadState.rest().press(Y, true));
        assertEquals(before, port.sets.size(), "unknown diffs and gear: nothing asked");
        RoverWire.State between = state(false, false);
        between.aux[RoverWire.LIGHTS] = RoverWire.POS_BETWEEN;
        drive.onRoverState(between);
        tick(PadState.rest());
        tick(PadState.rest().press(A, true));
        assertEquals(0, port.sets.get(port.sets.size() - 1).value, "between: still the off end");
    }

    @Test
    void outputButtonsDoNothingWithoutAFreshState() {
        tick(PadState.rest().press(A, true));
        assertTrue(port.sets.isEmpty());
        drive.onRoverState(state(false, false));
        tick(PadState.rest());
        port.sets.clear();
        now += DriveInput.STATE_FRESH_MS + 1;
        tick(PadState.rest().press(A, true));
        assertTrue(port.sets.isEmpty(), "an old state says nothing");
    }

    @Test
    void theSessionStartsAtTheStartLimitOnlyWhenDisarmed() {
        RoverWire.State s = state(false, false);
        s.throttleLimitPct = 100;
        drive.onRoverState(s);
        assertEquals(1, port.sets.size());
        assertEquals(RoverWire.SET_THROTTLE_LIMIT, port.sets.get(0).item);
        assertEquals(40, port.sets.get(0).value);
        FakePort p2 = new FakePort();
        DriveInput armedAtStart = new DriveInput(p2, DriveInput.Layout.DEFAULT, () -> now, 1);
        RoverWire.State a = state(true, false);
        a.throttleLimitPct = 100;
        armedAtStart.onRoverState(a);
        assertTrue(p2.sets.isEmpty(), "an armed rover's limit is never changed unasked");
    }

    @Test
    void limitAndLockGoAsSets() {
        drive.onRoverState(state(false, true));
        drive.setThrottleLimit(3);
        assertEquals(5, port.sets.get(port.sets.size() - 1).value, "5 % at least");
        RoverWire.State ack = state(false, true);
        ack.lastSetSeq = port.sets.get(port.sets.size() - 1).seq;
        ack.lastSetResult = RoverWire.RESULT_DONE;
        drive.onRoverState(ack);
        assertTrue(drive.setLock(false));
        RoverWire.Set unlock = port.sets.get(port.sets.size() - 1);
        assertEquals(RoverWire.SET_LOCK, unlock.item);
        assertEquals(0, unlock.value);
        DriveInput fresh = new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now, 1);
        fresh.onRoverState(state(true, false));
        assertFalse(fresh.setLock(false), "never unlocked armed");
    }

    @Test
    void aimIsPacedAndEndsWithOneZero() {
        PadState right = PadState.rest().with(RIGHT_X, 1f);
        hold(right, 1000);
        int moving = port.aims.size();
        assertTrue(moving >= 19 && moving <= 21, "20 a second at most: " + moving);
        assertEquals(100, port.lastAim().yawRate);
        hold(PadState.rest(), 200);
        assertEquals(moving + 1, port.aims.size(), "one all-zero, then quiet");
        RoverWire.Aim stop = port.lastAim();
        assertEquals(0, stop.yawRate);
        assertEquals(0, stop.pitchRate);
        assertEquals(0, stop.zoomRate);
        hold(PadState.rest(), 1000);
        assertEquals(moving + 1, port.aims.size());
    }

    @Test
    void zoomAndLookForward() {
        hold(PadState.rest().press(RB, true), 100);
        assertEquals(100, port.lastAim().zoomRate);
        hold(PadState.rest(), 100);
        int n = port.aims.size();
        tick(PadState.rest().press(RIGHT_THUMB, true));
        hold(PadState.rest().press(RIGHT_THUMB, true), 100);
        assertEquals(n + 1, port.aims.size(), "one LOOK FORWARD per click");
        assertTrue(port.lastAim().lookForward);
        drive.lookForward(); // the screen's button, the pad still in use
        hold(PadState.rest(), 100);
        assertTrue(port.lastAim().lookForward);
    }

    @Test
    void aLostPadCentresTheSticksOnceThenTheFramesStop() {
        drive.onRoverState(state(false, false));
        hold(PadState.rest().with(RIGHT_TRIGGER, 1f).with(LEFT_X, -1f).with(RIGHT_X, 1f), 100);
        short[] lost = drive.tick(null);
        assertNotNull(lost);
        assertEquals(1500, lost[0]);
        assertEquals(1500, lost[3]);
        assertEquals(1500, drive.throttleUs());
        assertNull(drive.tick(null), "then no frames: the rover stops by its link-loss rule");
        now += 100;
        assertNull(drive.tick(null));
        assertEquals(0, port.lastAim().yawRate, "the camera stopped too");
        assertTrue(port.events.contains("Pad lost: sticks centred, then stopped."));
    }

    @Test
    void anArmHoldDoesNotSurviveALoss() {
        drive.onRoverState(state(false, false));
        PadState menu = PadState.rest().press(MENU, true);
        hold(menu, 600);
        drive.tick(null);
        mapper.lost();
        short[] f = hold(menu, 1500);
        assertEquals(1000, f[4], "Menu still held after the pad came back is not a press");
    }

    // ------------------------------------------------------------------ round 2: GO, DISARM

    /** ARM by the pad: Menu held a second, let go; the rover says ARMED in HOLD - then GO, once. */
    @Test
    void oneHoldArmsAndThenGoesOnce() {
        drive.onRoverState(state(false, false));
        hold(PadState.rest().press(MENU, true), 1100);
        assertTrue(drive.armOn());
        assertEquals(0, port.gos, "no GO while Menu is still held");
        hold(PadState.rest(), 100);
        assertEquals(0, port.gos, "no GO before the rover says ARMED");
        drive.onRoverState(state(true, false));
        hold(PadState.rest(), 100);
        assertEquals(1, port.gos, "ARMED, Menu let go, sticks at rest, in HOLD: GO");
        port.mode = RoverRules.MODE_MANUAL;
        for (int i = 0; i < 10; i++) {
            drive.onRoverState(state(true, false));
            hold(PadState.rest(), 300);
        }
        assertEquals(1, port.gos, "GO never again by itself");
        assertNotEquals("GO refused", drive.note(now));
    }

    @Test
    void goNeverWithATriggerPressedOrTheSteeringOff() {
        drive.onRoverState(state(false, false));
        hold(PadState.rest().press(MENU, true), 1000);
        drive.onRoverState(state(true, false));
        hold(PadState.rest().with(RIGHT_TRIGGER, 0f), 200); // let go of Menu with a trigger pressed
        assertEquals(0, port.gos);
        assertEquals("No GO: centre sticks", drive.note(now));
        hold(PadState.rest(), 500);
        assertEquals(0, port.gos, "the automatic GO is over: Menu again for GO");
        // Menu held for GO, the steering off centre: refused for the whole press
        drive.onRoverState(state(true, false));
        hold(PadState.rest().press(MENU, true).with(LEFT_X, 0.6f), 1500);
        assertEquals(0, port.gos);
        assertEquals("No GO: centre sticks", drive.note(now));
        hold(PadState.rest(), 20);
        drive.onRoverState(state(true, false));
        hold(PadState.rest().press(MENU, true).with(LEFT_TRIGGER, 1f), 1500);
        assertEquals(0, port.gos, "nor with the reverse trigger");
        hold(PadState.rest(), 20);
        drive.onRoverState(state(true, false));
        hold(PadState.rest().press(MENU, true), 1000);
        assertEquals(1, port.gos, "at rest a full second: GO");
    }

    @Test
    void afterAStopMenuIsGoAgain() {
        drive.onRoverState(state(false, false));
        hold(PadState.rest().press(MENU, true), 1000);
        drive.onRoverState(state(true, false));
        hold(PadState.rest(), 100);
        assertEquals(1, port.gos);
        port.mode = RoverRules.MODE_MANUAL;
        hold(PadState.rest().press(VIEW, true), 100); // STOP
        assertEquals(1, port.stops);
        port.mode = RoverRules.MODE_HOLD;
        hold(PadState.rest(), 20);
        drive.onRoverState(state(true, false));
        hold(PadState.rest().press(MENU, true), 999);
        assertEquals(1, port.gos, "not before the full second");
        now += 1;
        tick(PadState.rest().press(MENU, true));
        assertEquals(2, port.gos);
        assertTrue(drive.armOn(), "GO leaves ARM as it is");
        hold(PadState.rest().press(MENU, true), 2000);
        assertEquals(2, port.gos, "one GO per press");
    }

    @Test
    void aStopRightAfterArmEndsTheGoToCome() {
        drive.onRoverState(state(false, false));
        hold(PadState.rest().press(MENU, true), 1000);
        tick(PadState.rest().press(VIEW, true));
        drive.onRoverState(state(true, false));
        hold(PadState.rest(), 500);
        assertEquals(0, port.gos, "STOP pressed: no GO by itself after it");
    }

    @Test
    void goRefusedWhenTheModeStaysHold() {
        drive.onRoverState(state(false, false));
        hold(PadState.rest().press(MENU, true), 1000);
        drive.onRoverState(state(true, false));
        hold(PadState.rest(), 20);
        assertEquals(1, port.gos);
        hold(PadState.rest(), 1900);
        assertNotEquals("GO refused", drive.note(now));
        drive.onRoverState(state(true, false));
        hold(PadState.rest(), 200);
        assertEquals("GO refused", drive.note(now));
        assertEquals(1, port.gos, "refused: not sent again");
    }

    @Test
    void noGoWithTheModeUnknownOrAlreadyDriving() {
        port.mode = -1;
        drive.onRoverState(state(false, false));
        hold(PadState.rest().press(MENU, true), 1000);
        drive.onRoverState(state(true, false));
        hold(PadState.rest(), 100);
        assertEquals(0, port.gos);
        assertEquals("No GO: mode unknown", drive.note(now));
        port.mode = RoverRules.MODE_MANUAL;
        assertFalse(drive.goOffered());
        assertFalse(drive.go());
        assertEquals("No GO: already driving", drive.note(now));
    }

    @Test
    void viewHeldDisarmsBySetAlsoWhenOurArmIsOff() {
        drive.onRoverState(state(true, false)); // armed by someone else (a take-over, a restart): our ARM is off
        assertFalse(drive.armOn());
        port.sets.clear();
        hold(PadState.rest().press(VIEW, true), 2000);
        assertEquals(1, port.disarms(), "SET_DISARM goes: the ARM channel has no edge to give");
        RoverWire.Set d = port.sets.get(port.sets.size() - 1);
        hold(PadState.rest().press(VIEW, true), 400);
        assertTrue(port.disarms() >= 2, "repeated until answered");
        RoverWire.State answered = state(false, false);
        answered.lastSetSeq = d.seq;
        answered.lastSetResult = RoverWire.RESULT_DONE;
        drive.onRoverState(answered);
        long n = port.disarms();
        hold(PadState.rest(), 1000);
        assertEquals(n, port.disarms(), "answered: no more");
    }

    @Test
    void disarmGoesAheadOfAnythingAsked() {
        RoverWire.State s = state(true, false);
        drive.onRoverState(s);
        drive.toggle(RoverWire.LIGHTS);
        drive.toggle(RoverWire.GEAR);
        port.sets.clear();
        drive.disarm("Screen");
        assertEquals(RoverWire.SET_DISARM, port.sets.get(0).item, "sent at once, not after the lights");
        assertFalse(drive.armOn());
    }

    @Test
    void theScreensGoTakesTheRadiosSticksWhenTheRadioDrives() {
        drive.onRoverState(state(true, false));
        assertFalse(drive.goOffered(), "no sticks known: no GO");
        short[] radio = new short[8];
        java.util.Arrays.fill(radio, (short) 1500);
        drive.radioSticks(radio);
        assertTrue(drive.goOffered());
        radio = radio.clone();
        radio[3] = 1000; // full reverse on a rover
        drive.radioSticks(radio);
        assertFalse(drive.goOffered());
        assertFalse(drive.go());
        assertEquals(0, port.gos);
        radio[3] = 1500;
        drive.radioSticks(radio);
        assertTrue(drive.go());
        assertEquals(1, port.gos);
    }

    @Test
    void noArmWhileStopIsHeld() {
        drive.onRoverState(state(false, false));
        short[] f = hold(PadState.rest().press(VIEW, true).press(MENU, true), 1500);
        assertEquals(1000, f[4]);
        assertFalse(drive.armOn());
        assertEquals(1, port.stops, "the STOP goes, the ARM does not");
    }

    @Test
    void theRoversArmedWordKeepsArmOn() {
        drive.onRoverState(state(false, false));
        hold(PadState.rest().press(MENU, true), 1000);
        for (int i = 0; i < 20; i++) {
            drive.onRoverState(state(true, false));
            hold(PadState.rest(), 200);
        }
        assertTrue(drive.armOn(), "armed and saying so: ARM stays on");
        for (int i = 0; i < 20; i++) {
            drive.onRoverState(state(false, false));
            hold(PadState.rest(), 200);
        }
        assertFalse(drive.armOn(), "disarmed by the rover (its 30 s rule): ARM low, the next ARM a new one");
        assertTrue(port.events.contains("Rover disarmed: pad ARM off."), port.events.toString());
    }
}
