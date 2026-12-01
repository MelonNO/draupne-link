package de.droiddrone.pc;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 2026-11-24, the pilot: "GPS rescue button does nothing" - on an ArduPilot drone it is RTL now. */
class RcSessionRescueTest {
    private final long[] now = {1_000_000};
    private final List<String> events = new ArrayList<>();
    /** AUX1 ARM (4), AUX2 modes (5), AUX4 GPS rescue (7). */
    private final RcMapper eight = new RcMapper(new String[]{"axis0", "axis1", "axis2", "axis3", "axis4", "axis5", "axis6", "axis7"});

    private static Joystick.State radio(boolean arm, float modeSwitch, boolean rescue) {
        return new Joystick.State(new float[]{0, 0, 0, 0f, arm ? 1f : -1f, modeSwitch, -1f, rescue ? 1f : -1f}, new boolean[0]);
    }

    @Test
    void rescueOnIsRtlAndOffGivesTheModeSwitchsModeBack() {
        boolean[] armed = {true};
        List<Integer> modes = new ArrayList<>();
        RcSession s = new RcSession(new RcSessionTest.NoLink().link, eight, events::add,
                new RcSession.Inputs(() -> now[0], () -> true, () -> armed[0], () -> !armed[0], null));
        s.setArduArmGate(4, () -> true);
        s.setArduRescue(7, 5, modes::add);
        s.onInput(radio(true, 1f, false)); // flying, mode switch up (POS HOLD), rescue off
        assertEquals(List.of(), modes, "nothing at the start");
        s.onInput(radio(true, 1f, true));
        assertEquals(List.of(ArduModes.RTL), modes, "rescue on: RTL");
        s.onInput(radio(true, 1f, true));
        assertEquals(1, modes.size(), "once");
        s.onInput(radio(true, 1f, false));
        assertEquals(List.of(ArduModes.RTL, ArduModes.POSHOLD), modes, "off: the mode switch's mode (up = POS HOLD)");
        armed[0] = false;
        s.onInput(radio(false, 1f, true));
        assertEquals(2, modes.size(), "disarmed: nothing sent");
    }

    /**
     * F-134 (2026-11-25, the lab's BTR scene): GPS RESCUE flipped on during DISCARD LEAD's hand-over. The new lead's
     * session started with the switch already on - its first position, no flip - and no RTL went out. Now the new session
     * starts from the old one's position, and counts the new lead as armed for it as for its sticks.
     */
    @Test
    void gpsRescueFlippedDuringAHandOverSendsRtlToTheNewLead() {
        List<Integer> modes = new ArrayList<>();
        // the old lead's session: rescue off
        RcSession old = new RcSession(new RcSessionTest.NoLink().link, eight, events::add,
                new RcSession.Inputs(() -> now[0], () -> true, () -> true, () -> false, null));
        old.setArduArmGate(4, () -> true);
        old.setArduRescue(7, 5, m -> { });
        old.onInput(radio(true, 1f, false));
        assertEquals(Boolean.FALSE, old.rescueSwitch());
        // the new lead's session: its FC's armed state not known yet, its group says it flies
        RcSession s = new RcSession(new RcSessionTest.NoLink().link, eight, events::add,
                new RcSession.Inputs(() -> now[0], () -> true, () -> false, () -> false, null));
        s.setArduArmGate(4, () -> true);
        s.setArduRescue(7, 5, modes::add);
        long discardedAt = now[0];
        s.carryRescueSwitch(old.rescueSwitch());
        s.handedOver();
        s.onInput(radio(true, 1f, true)); // the pilot flipped GPS RESCUE on during the hand-over
        assertEquals(List.of(ArduModes.RTL), modes, "RTL to the new lead");
        assertTrue(s.pilotAskedModeSince(discardedAt), "Q-37: a flip after DISCARD LEAD is the pilot's mode");
        // without the carry (as before): the first position, nothing sent
        List<Integer> before = new ArrayList<>();
        RcSession b = new RcSession(new RcSessionTest.NoLink().link, eight, events::add,
                new RcSession.Inputs(() -> now[0], () -> true, () -> false, () -> false, null));
        b.setArduArmGate(4, () -> true);
        b.setArduRescue(7, 5, before::add);
        b.handedOver();
        b.onInput(radio(true, 1f, true));
        assertEquals(List.of(), before, "a switch already on at a plain connect: nothing (Q-9 asks)");
    }

    /** As MainWindow wires an ArduPilot drone: the mode switch (AUX2) watched for Q-4's hold, GPS RESCUE on AUX4. */
    private RcSession arduSession(boolean[] armed, boolean[] disarmed, List<Integer> modes) {
        RcSession s = new RcSession(new RcSessionTest.NoLink().link, eight, events::add,
                new RcSession.Inputs(() -> now[0], () -> true, () -> armed[0], () -> disarmed[0], null));
        s.setArduArmGate(4, () -> true);
        s.setModeSwitchIndex(5);
        s.setArduRescue(7, 5, modes::add);
        return s;
    }

    /**
     * Q-36 (2026-11-25, the pilot: "LOITER"): GPS RESCUE off while a drone taken over in the air keeps its mode (Q-4)
     * sent the mode switch's mode - ACRO here, perhaps with the throttle low: the very case Q-4 keeps out. LOITER now,
     * until the pilot moves the mode switch; from then on the switch's mode, as before.
     */
    @Test
    void gpsRescueOffWhileTheTakenOverModeIsKeptIsLoiter() {
        boolean[] armed = {true}, disarmed = {false};
        List<Integer> modes = new ArrayList<>();
        RcSession s = arduSession(armed, disarmed, modes);
        s.onInput(radio(true, -1f, false)); // taken over in the air, the mode switch at ACRO: its mode kept
        assertEquals(RcSession.MODE_CHANNEL_KEPT, s.lastSent()[5], "Q-4's hold");
        now[0] += 20;
        s.onInput(radio(true, -1f, true));
        assertEquals(List.of(ArduModes.RTL), modes, "on: RTL");
        now[0] += 20;
        s.onInput(radio(true, -1f, false));
        assertEquals(List.of(ArduModes.RTL, ArduModes.LOITER), modes, "off: LOITER, not the switch's ACRO");
        assertTrue(events.contains("GPS RESCUE off: LOITER (mode kept)."), events.toString());
        assertEquals(ArduModes.LOITER, s.pilotModeNow(), "F-118's sending again: LOITER too");
        assertEquals(RcSession.MODE_CHANNEL_KEPT, s.lastSent()[5], "still kept");
        // the pilot moves the switch (POS HOLD): F-215 (2026-11-26) the hold ends once it has stood there MODE_SETTLE_MS,
        // POS HOLD by command (before: at the first frame, and nothing sent)
        for (long t = 0; t < RcSession.MODE_SETTLE_MS; t += 20) {
            now[0] += 20;
            s.onInput(radio(true, 1f, false));
            assertEquals(RcSession.MODE_CHANNEL_KEPT, s.lastSent()[5], "on its way: still kept");
            assertEquals(ArduModes.LOITER, s.pilotModeNow(), "and the pilot's mode LOITER");
        }
        now[0] += 20;
        s.onInput(radio(true, 1f, false));
        assertEquals(2000, s.lastSent()[5]);
        now[0] += 20;
        s.onInput(radio(true, 1f, true));
        now[0] += 20;
        s.onInput(radio(true, 1f, false));
        // 2026-11-26 (lab-1710): flipped within ArduPilot's switch debounce of the 2000 that just went out, a flip's mode
        // waits that out (RcSession.RESCUE_AFTER_MODE_OUT_MS) - on and off again meanwhile: the off's alone, after it
        assertEquals(List.of(ArduModes.RTL, ArduModes.LOITER, ArduModes.POSHOLD), modes, "the hold's end by command; the flips wait");
        for (long t = 0; t < RcSession.RESCUE_AFTER_MODE_OUT_MS; t += 20) {
            now[0] += 20;
            s.onInput(radio(true, 1f, false));
        }
        assertEquals(List.of(ArduModes.RTL, ArduModes.LOITER, ArduModes.POSHOLD, ArduModes.POSHOLD), modes,
                "the switch moved: off is its mode again");
        assertEquals(ArduModes.POSHOLD, s.pilotModeNow());
    }

    /**
     * ArduPilot's mode as the lab's SITL changes it (Copter 4.7): a command sets it at once; the mode channel (RC override,
     * "ignore" keeps the value it had) sets the mode of its band once a new band has stood 200 ms (RC_Channel's switch
     * debounce, SWITCH_DEBOUNCE_TIME_MS) - over any mode a command set meanwhile.
     */
    private static final class ArduModeModel {
        int mode;
        short ch;
        int band, debounceBand;
        long edgeAt;
        final List<String> said = new ArrayList<>();

        ArduModeModel(int mode, short ch) {
            this.mode = mode;
            this.ch = ch;
            band = debounceBand = RcSession.modeBand(ch);
        }

        void command(int m, long t) {
            mode = m;
            said.add(t + " " + ArduModes.name(m, 2) + " by GCS");
        }

        void frame(short v, long t) {
            if (v != RcSession.MODE_CHANNEL_KEPT) ch = v;
            int b = RcSession.modeBand(ch);
            if (b == band) {
                debounceBand = b;
            } else if (b != debounceBand) {
                debounceBand = b;
                edgeAt = t;
            } else if (t - edgeAt >= 200) {
                band = b;
                mode = RcSession.modeAt(ch);
                said.add(t + " " + ArduModes.name(mode, 2) + " by RC");
            }
        }
    }

    /**
     * 2026-11-26 (lab-1710, lab-unattended): MobileAlpha left in the air (STANDBY MODE, its phone's LOITER), taken over with
     * PILOT UAV (its mode kept), the mode switch up to end the hold - POS HOLD by command and the switch's 2000 out
     * (17:34:07.667) - and GPS RESCUE flipped 56 ms later: RTL by command (ArduPilot 17:34:07.037), then ArduPilot's own
     * switch debounce gave POS HOLD by RC 171 ms after it (17:34:07.208). It hung in POS HOLD 5 min with GPS RESCUE on.
     * GPS RESCUE's RTL now waits out ArduPilot's debounce of the change: ArduPilot ends in RTL.
     */
    @Test
    void gpsRescueRightAfterTheHoldsEndStillTakesItHome() {
        boolean[] armed = {true}, disarmed = {false};
        ArduModeModel ardu = new ArduModeModel(ArduModes.LOITER, (short) 1500); // its phone's LOITER; the middle (STABILIZE) as it was left
        RcSession s = new RcSession(new RcSessionTest.NoLink().link, eight, events::add,
                new RcSession.Inputs(() -> now[0], () -> true, () -> armed[0], () -> disarmed[0], null));
        s.setArduArmGate(4, () -> true);
        s.setModeSwitchIndex(5);
        s.setArduRescue(7, 5, m -> ardu.command(m, now[0]));
        s.setModeKeptFcMode(() -> ardu.mode);
        // PILOT UAV, the ARM switch off (the latch), the mode switch in the middle: its mode kept
        java.util.function.Consumer<Joystick.State> frame = st -> {
            now[0] += 20;
            s.onInput(st);
            ardu.frame(s.lastSent()[5], now[0]);
        };
        frame.accept(radio(false, 0f, false));
        assertTrue(events.contains(RcSession.MODE_KEPT_LOG), events.toString());
        for (int k = 0; k < 50; k++) frame.accept(radio(false, 0f, false));
        assertEquals(ArduModes.LOITER, ardu.mode, "kept: " + ardu.said);
        // the mode switch up: the hold ends once it has stood MODE_SETTLE_MS
        long up = now[0];
        while (!events.contains("Mode switch at POS HOLD: the mode is the switch's again.") && now[0] - up < 2000) frame.accept(radio(false, 1f, false));
        assertEquals(ArduModes.POSHOLD, ardu.mode, "the hold's end: POS HOLD by command - " + ardu.said);
        // GPS RESCUE 56 ms later (the scene, as soon as ArduPilot showed POS HOLD)
        frame.accept(radio(false, 1f, false));
        frame.accept(radio(false, 1f, false));
        frame.accept(radio(false, 1f, true));
        assertTrue(events.contains("GPS RESCUE on: RTL."), events.toString());
        for (int k = 0; k < 100; k++) frame.accept(radio(false, 1f, true)); // 2 s
        assertEquals(ArduModes.RTL, ardu.mode, "GPS RESCUE takes it home: " + ardu.said);
        assertEquals(ArduModes.RTL, s.pilotModeNow());
        long rtls = ardu.said.stream().filter(x -> x.endsWith("RTL by GCS")).count();
        assertEquals(1, rtls, "RTL sent once: " + ardu.said);
    }

    /**
     * 2026-11-26 (lab-1710): GPS RESCUE flipped while the mode switch is still on its way to POS HOLD (its hold not over
     * yet) is the pilot's latest ask - RTL at once, and once more after the hold's end has put the switch's band on the
     * channel and ArduPilot's debounce has taken it. An RTL flipped long before the switch moved is not asked again.
     */
    @Test
    void gpsRescueWhileTheSwitchSettlesIsAskedAgainAfterTheChannelsChange() {
        boolean[] armed = {true}, disarmed = {false};
        ArduModeModel ardu = new ArduModeModel(ArduModes.LOITER, (short) 1500);
        RcSession s = new RcSession(new RcSessionTest.NoLink().link, eight, events::add,
                new RcSession.Inputs(() -> now[0], () -> true, () -> armed[0], () -> disarmed[0], null));
        s.setArduArmGate(4, () -> true);
        s.setModeSwitchIndex(5);
        s.setArduRescue(7, 5, m -> ardu.command(m, now[0]));
        s.setModeKeptFcMode(() -> ardu.mode);
        java.util.function.Consumer<Joystick.State> frame = st -> {
            now[0] += 20;
            s.onInput(st);
            ardu.frame(s.lastSent()[5], now[0]);
        };
        for (int k = 0; k < 20; k++) frame.accept(radio(false, 0f, false));
        for (int k = 0; k < 10; k++) frame.accept(radio(false, 1f, false)); // up, 200 ms: not stood yet
        frame.accept(radio(false, 1f, true)); // GPS RESCUE now
        assertEquals(ArduModes.RTL, ardu.mode, ardu.said.toString());
        for (int k = 0; k < 100; k++) frame.accept(radio(false, 1f, true));
        assertEquals(ArduModes.RTL, ardu.mode, "home after the hold's end and ArduPilot's debounce: " + ardu.said);
        // the pilot takes it back with the switch (down and up again): the switch's mode, RTL not asked again
        for (int k = 0; k < 30; k++) frame.accept(radio(false, 0f, true));
        for (int k = 0; k < 60; k++) frame.accept(radio(false, 1f, true));
        assertEquals(ArduModes.POSHOLD, ardu.mode, "the switch moved since: its mode - " + ardu.said);
    }

    /**
     * F-215 (2026-11-26): GPS RESCUE off in the moment the mode switch is on its way (a flick down) is the mode where the
     * switch stands - POS HOLD - never the ACRO it passes; and the channel keeps POS HOLD's value.
     */
    @Test
    void gpsRescueOffMidFlickIsTheModeWhereTheSwitchStands() {
        boolean[] armed = {false}, disarmed = {true};
        List<Integer> modes = new ArrayList<>();
        RcSession s = arduSession(armed, disarmed, modes);
        s.onInput(new Joystick.State(new float[]{0, 0, 0, -1f, -1f, 1f, -1f, -1f}, new boolean[0])); // on the ground, the switch up
        assertTrue(s.isRcEnabled());
        armed[0] = true;
        disarmed[0] = false;
        now[0] += 20;
        s.onInput(radio(true, 1f, false));
        now[0] += 20;
        s.onInput(radio(true, 1f, true)); // RTL
        now[0] += 20;
        s.onInput(radio(true, -1f, true)); // the mode switch on its way down
        now[0] += 20;
        s.onInput(radio(true, -1f, false)); // GPS RESCUE off in that moment
        assertEquals(List.of(ArduModes.RTL, ArduModes.POSHOLD), modes, "where the switch stands, not the ACRO it passes");
        assertEquals(2000, s.lastSent()[5], "the channel: POS HOLD's value until ACRO stands");
    }

    /**
     * Q-36: started on the ground (no hold), off is the mode switch's mode, as before - F-215 / Q-94 (2026-11-26): by
     * command only POS HOLD or LOITER. The switch at STABILIZE: LOITER (this test said STABILIZE before F-215); the switch's
     * own STABILIZE stands on its channel, a move of the switch gives it.
     */
    @Test
    void gpsRescueOffWithNoModeKeptIsTheSwitchsModeNeverStabilizeByCommand() {
        boolean[] armed = {false}, disarmed = {true};
        List<Integer> modes = new ArrayList<>();
        RcSession s = arduSession(armed, disarmed, modes);
        s.onInput(new Joystick.State(new float[]{0, 0, 0, -1f, -1f, 0f, -1f, -1f}, new boolean[0])); // on the ground
        assertTrue(s.isRcEnabled());
        armed[0] = true;
        disarmed[0] = false;
        now[0] += 20;
        s.onInput(radio(true, 0f, false)); // flying, the switch at STABILIZE
        now[0] += 20;
        s.onInput(radio(true, 0f, true));
        now[0] += 20;
        s.onInput(radio(true, 0f, false));
        assertEquals(List.of(ArduModes.RTL, ArduModes.LOITER), modes);
        assertTrue(events.contains("GPS RESCUE off: LOITER - STABILIZE only by the mode switch."), events.toString());
        assertEquals(ArduModes.LOITER, s.pilotModeNow(), "F-118's sending again: LOITER too, never STABILIZE");
        assertEquals(1500, s.lastSent()[5], "the switch's own value stands on its channel");
    }

    /**
     * Q-36 in a hand-over: GPS RESCUE (on at DISCARD LEAD) turned off before the new lead's sticks went live - its mode is
     * kept from the same frame: LOITER, not the switch's ACRO.
     */
    @Test
    void gpsRescueOffDuringAHandOverIsLoiterForTheNewLead() {
        boolean[] armed = {false}, disarmed = {false}; // its FC's state not known yet, its group says it flies
        List<Integer> modes = new ArrayList<>();
        RcSession s = arduSession(armed, disarmed, modes);
        s.carryRescueSwitch(true);
        s.handedOver();
        s.onInput(radio(true, -1f, false)); // off during the hand-over, the mode switch at ACRO
        assertEquals(List.of(ArduModes.LOITER), modes, "LOITER to the new lead, not ACRO");
        assertTrue(s.isRcEnabled());
        assertEquals(RcSession.MODE_CHANNEL_KEPT, s.lastSent()[5], "and its mode kept");
    }

    /**
     * Q-37 (2026-11-25, the pilot): GPS RESCUE already on when DISCARD LEAD is pressed (the old lead sent home with it)
     * counted as the pilot's mode for the new lead - its way out ended, and 3 s later it got RTL. Not now: nothing is sent
     * for it and it is no mode asked (its way out goes on); the next flip counts, as before.
     */
    @Test
    void aGpsRescueAlreadyOnAtDiscardLeadIsNoModeAskedOfTheNewLead() {
        List<Integer> oldModes = new ArrayList<>(), modes = new ArrayList<>();
        RcSession old = arduSession(new boolean[]{true}, new boolean[]{false}, oldModes);
        old.onInput(radio(true, 1f, false));
        now[0] += 20;
        old.onInput(radio(true, 1f, true)); // the old lead sent home
        assertEquals(List.of(ArduModes.RTL), oldModes);
        now[0] += 5000;
        long discardedAt = now[0]; // DISCARD LEAD
        RcSession s = arduSession(new boolean[]{false}, new boolean[]{false}, modes);
        s.carryRescueSwitch(old.rescueSwitch());
        s.handedOver();
        s.onInput(radio(true, 1f, true));
        now[0] += 20;
        s.onInput(radio(true, 1f, true));
        assertTrue(s.isRcEnabled());
        assertEquals(List.of(), modes, "nothing sent for it");
        assertFalse(s.pilotAskedModeSince(discardedAt), "no mode asked: its way out goes on");
        now[0] += 20;
        s.onInput(radio(true, 1f, false)); // the next flip counts
        assertTrue(s.pilotAskedModeSince(discardedAt), "a flip since DISCARD LEAD: the pilot's mode");
        assertEquals(List.of(ArduModes.LOITER), modes, "Q-36: its taken-over mode kept - LOITER");
        now[0] += 20;
        s.onInput(radio(true, 1f, true));
        assertEquals(List.of(ArduModes.LOITER, ArduModes.RTL), modes);
        assertEquals(ArduModes.RTL, s.pilotModeNow());
    }

    /**
     * Q-37: GPS RESCUE on since before DISCARD LEAD, and the pilot moves the mode switch since - the pilot's mode (F-118's
     * sending again) is the switch's, not RTL for the old switch.
     */
    @Test
    void anOldGpsRescueIsNotThePilotsModeOverTheModeSwitchMovedSince() {
        List<Integer> modes = new ArrayList<>();
        long discardedAt = now[0];
        RcSession s = arduSession(new boolean[]{false}, new boolean[]{false}, modes);
        s.carryRescueSwitch(true);
        s.handedOver();
        s.onInput(radio(true, -1f, true));
        now[0] += 20;
        s.onInput(radio(true, 1f, true)); // the mode switch moved: POS HOLD
        assertTrue(s.pilotAskedModeSince(discardedAt));
        // F-215 (2026-11-26): kept until POS HOLD has stood MODE_SETTLE_MS - LOITER meanwhile (before: POS HOLD at once)
        assertEquals(ArduModes.LOITER, s.pilotModeNow(), "on its way: the kept mode's LOITER");
        for (long t = 0; t < RcSession.MODE_SETTLE_MS; t += 20) {
            now[0] += 20;
            s.onInput(radio(true, 1f, true));
        }
        assertEquals(ArduModes.POSHOLD, s.pilotModeNow(), "the switch's mode");
        assertEquals(List.of(ArduModes.POSHOLD), modes, "the hold's end by command; nothing sent for GPS RESCUE");
        now[0] += 20;
        s.onInput(radio(true, 1f, false));
        now[0] += 20;
        s.onInput(radio(true, 1f, true)); // flipped again: RTL is the pilot's latest
        assertEquals(ArduModes.RTL, s.pilotModeNow());
    }

    @Test
    void theModeSwitchsBands() {
        assertEquals(ArduModes.ACRO, RcSession.modeAt(1000));
        assertEquals(ArduModes.STABILIZE, RcSession.modeAt(1500));
        assertEquals(ArduModes.POSHOLD, RcSession.modeAt(2000));
    }
}
