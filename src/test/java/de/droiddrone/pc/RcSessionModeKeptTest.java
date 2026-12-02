package de.droiddrone.pc;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Q-4 (2026-11-25, the pilot): taking over an ArduPilot drone in the air keeps its mode until the pilot moves the mode
 * switch - ArduPilot takes the switch's position at the first frames when it differs, and a drone loitering, taken over
 * with the switch at ACRO, went manual at once. Until the switch moves, the mode channel goes out as RC override's
 * "ignore" (UINT16_MAX); the OSD says MODE KEPT while the drone's mode differs from the switch's.
 * <p>
 * F-215 / Q-94 (2026-11-26, the SITL lab): the hold ended at the first frame the switch was out of its band, and that frame
 * went out - MobileLima's flick from POS HOLD through ACRO and back (0.28 s at the bottom) rolled it into the ground at
 * 24.5 m/s. Now no position the switch passes reaches an ArduPilot drone in the air (RcSession.MODE_SETTLE_MS), the hold
 * ends only once the switch stands at POS HOLD or LOITER (RcSession.HOLD_ENDS_AT), and that mode goes by command too.
 * 2026-12-01 (Q-94, the pilot's answer "settled"): the hold ends at any position once it has stood MODE_SETTLE_MS - ACRO
 * and STABILIZE included. 2026-12-01 (Q-87): a phone app before pc.65 gets no "ignore" - the switch's position, as
 * before Q-4, and PHONE TOO OLD said.
 */
class RcSessionModeKeptTest {
    /** AUX1 ARM (4), AUX4 the mode switch (7). */
    static final int MODE = 7;
    static final short KEPT = RcSession.MODE_CHANNEL_KEPT;
    private final long[] now = {1_000_000};
    private final List<String> events = new ArrayList<>();
    /** The modes the session sent by command for the mode switch (setModeCommand). */
    private final List<Integer> commands = new ArrayList<>();
    private final RcMapper eight = new RcMapper(new String[]{"axis0", "axis1", "axis2", "axis3", "axis4", "axis5", "axis6", "axis7"});

    /** modeSwitch -1: ACRO's band (1000), 0: STABILIZE's (1500), 1: POS HOLD's (2000). */
    private static Joystick.State radio(boolean arm, float modeSwitch) {
        return new Joystick.State(new float[]{0, 0, 0, 0f, arm ? 1f : -1f, 0, -1f, modeSwitch}, new boolean[0]);
    }

    /** The same with the throttle at the bottom (on the ground). */
    private static Joystick.State radioLow(boolean arm, float modeSwitch) {
        return new Joystick.State(new float[]{0, 0, 0, -1f, arm ? 1f : -1f, 0, -1f, modeSwitch}, new boolean[0]);
    }

    /** ARM on, the sticks as given (axes -1 .. 1: roll, pitch, yaw, throttle), the mode switch at a value in µs. */
    private static Joystick.State sticks(float roll, float pitch, float throttle, int modeUs) {
        return new Joystick.State(new float[]{roll, pitch, 0, throttle, 1f, 0, -1f, (modeUs - 1500) / 500f}, new boolean[0]);
    }

    private RcSession session(boolean[] armed, boolean[] disarmed, boolean ardu) {
        RcSession s = new RcSession(new RcSessionTest.NoLink().link, eight, events::add,
                new RcSession.Inputs(() -> now[0], () -> true, () -> armed[0], () -> disarmed[0], null));
        s.setArduArmGate(4, () -> ardu);
        s.setModeSwitchIndex(MODE);
        s.setModeKeptFcMode(() -> ArduModes.LOITER);
        s.setModeCommand(commands::add);
        return s;
    }

    /** The frame's mode channel for ms, one frame every 20 ms; each frame's value as it went out, appended to sent. */
    private void hold(RcSession s, Joystick.State state, long ms, List<Short> sent) {
        for (long t = 0; t < ms; t += 20) {
            now[0] += 20;
            s.onInput(state);
            sent.add(s.lastSent()[MODE]);
        }
    }

    /**
     * Q-4, F-215: taken over at ACRO, kept while the switch is on its way. 2026-12-01 (Q-94, the pilot's answer
     * "settled": "Yes, any position - once it has stood still ~0.4 s"): STABILIZE ends it once it has stood
     * MODE_SETTLE_MS - its value out and STABILIZE by command. Before, STABILIZE never ended it (only POS HOLD or LOITER).
     */
    @Test
    void anArmedDroneTakenOverKeepsItsModeUntilTheSwitchStandsAnywhere() {
        boolean[] armed = {true}, disarmed = {false};
        RcSession s = session(armed, disarmed, true);
        s.onInput(radio(true, -1f)); // loitering, taken over with the switch at ACRO
        assertTrue(s.isRcEnabled());
        assertEquals(KEPT, s.lastSent()[MODE], "the mode channel: ignore - not ACRO");
        assertEquals(RcSession.MODE_KEPT, s.modeKeptWhy(), "on the OSD");
        assertEquals("MODE KEPT - MOVE THE MODE SWITCH", RcSession.MODE_KEPT, "Q-94: any position ends it, none named");
        assertTrue(events.contains(RcSession.MODE_KEPT_LOG), events.toString());
        now[0] += 20;
        s.onInput(radio(true, -1f));
        assertEquals(KEPT, s.lastSent()[MODE], "still kept");
        assertEquals(2000, s.lastSent()[4], "ARM as the radio has it");
        List<Short> sent = new ArrayList<>();
        hold(s, radio(true, 0f), RcSession.MODE_SETTLE_MS, sent); // the pilot moves the switch to the middle: on its way
        assertTrue(sent.stream().allMatch(v -> v == KEPT), "not stood long enough yet: " + sent);
        assertEquals(RcSession.MODE_KEPT, s.modeKeptWhy(), "the OSD still says so");
        assertEquals(List.of(), commands);
        now[0] += 20;
        s.onInput(radio(true, 0f));
        assertEquals(1500, s.lastSent()[MODE], "stood MODE_SETTLE_MS at STABILIZE: the switch's again (Q-94)");
        assertEquals(List.of(ArduModes.STABILIZE), commands, "and STABILIZE by command: ArduPilot's own value may be 1500 already");
        assertNull(s.modeKeptWhy());
        assertTrue(events.contains("Mode switch at STABILIZE: the mode is the switch's again."), events.toString());
        sent.clear();
        hold(s, radio(true, 1f), 1000, sent); // and to POS HOLD on purpose, the hold over: the switch's own
        assertEquals(2000, s.lastSent()[MODE], "a mode chosen outside a hold, once it stands");
        int settledAt = (int) (RcSession.MODE_SETTLE_MS / 20); // frames 20 ms apart, the first at the move
        assertEquals(1500, (short) sent.get(settledAt - 1), "not before it stood MODE_SETTLE_MS: " + sent);
        assertEquals(2000, (short) sent.get(settledAt), sent.toString());
        assertEquals(List.of(ArduModes.STABILIZE), commands, "outside a hold the switch's own channel: nothing by command");
    }

    /**
     * 2026-12-01 (Q-94, the pilot: "any position - once it has stood still ~0.4 s", ACRO included): taken over at POS
     * HOLD, the switch down to ACRO and left there - the hold ends at ACRO once it has stood, ACRO by command; a flick
     * through ACRO (under MODE_SETTLE_MS) still ends nothing (F-215). Before, ACRO never ended a hold.
     */
    @Test
    void acroThatStandsEndsTheHoldAFlickThroughItDoesNot() {
        boolean[] armed = {true}, disarmed = {false};
        RcSession s = session(armed, disarmed, true);
        List<Short> sent = new ArrayList<>();
        s.onInput(radio(true, 1f)); // taken over at POS HOLD: kept
        hold(s, radio(true, 1f), 1000, sent);
        hold(s, radio(true, -1f), RcSession.MODE_SETTLE_MS - 100, sent); // a flick down
        hold(s, radio(true, 1f), RcSession.MODE_SETTLE_MS - 100, sent); // and up, not stood yet
        assertTrue(sent.stream().allMatch(v -> v == KEPT), "a flick ends nothing: " + sent);
        assertEquals(List.of(), commands);
        sent.clear();
        hold(s, radio(true, -1f), RcSession.MODE_SETTLE_MS + 200, sent); // down to ACRO, and it stays there
        assertEquals(1000, s.lastSent()[MODE], "ACRO stood MODE_SETTLE_MS: the hold is over (Q-94)");
        assertEquals(List.of(ArduModes.ACRO), commands, "ACRO by command too");
        assertFalse(sent.subList(0, (int) (RcSession.MODE_SETTLE_MS / 20) - 1).contains((short) 1000), "not before it stood: " + sent);
        assertNull(s.modeKeptWhy());
    }

    /**
     * MobileLima, the SITL lab 2026-11-26 12:54:12 - 12:54:21 (link-20261126-125412.csv): DISCARD LEAD's new lead, flown
     * out of the group in GUIDED, the pilot's roll and pitch half out (nothing in GUIDED), the switch at POS HOLD all the
     * way. At 12:54:20.12 the flick: 0.28 s at the bottom, up again. Before F-215 the frame at the bottom ended the hold and
     * went out: ACRO 1042.288 to 1042.568 in ArduPilot's log, 24.5 m/s into the ground. Now not one frame of it goes out.
     */
    @Test
    void limaReplayAFlickThroughAcroNeverReachesArduPilot() {
        boolean[] armed = {true}, disarmed = {false};
        RcSession s = session(armed, disarmed, true);
        s.setModeKeptFcMode(() -> ArduModes.GUIDED);
        s.handedOver();
        float roll = (1792 - 1500) / 500f, pitch = (1792 - 1500) / 500f, throttle = (1488 - 1500) / 500f;
        List<Short> sent = new ArrayList<>();
        s.onInput(sticks(roll, pitch, throttle, 2000)); // the new lead's sticks live, its mode kept
        assertTrue(events.contains(RcSession.MODE_KEPT_LOG), events.toString());
        hold(s, sticks(roll, pitch, throttle, 2000), 8000, sent); // flown out in GUIDED, the sticks half out
        hold(s, sticks(roll, pitch, throttle, 1000), 280, sent); // the flick: ACRO's band
        int back = sent.size();
        hold(s, sticks(roll, pitch, throttle, 2000), 1500, sent);
        assertTrue(sent.stream().allMatch(v -> v == KEPT || v == 2000), "never ACRO, never STABILIZE: " + sent);
        int firstOut = sent.indexOf((short) 2000);
        assertTrue(firstOut >= back + RcSession.MODE_SETTLE_MS / 20 - 1, "the hold ends only once POS HOLD stood MODE_SETTLE_MS: frame "
                + firstOut + ", back at " + back);
        assertEquals(List.of(ArduModes.POSHOLD), commands, "POS HOLD by command, once (its channel stood at 2000 through the hold)");
        assertTrue(Math.abs(s.lastSent()[0] - 1792) <= 1, "the sticks as they are: " + s.lastSent()[0]);
        assertTrue(events.contains("Mode switch at POS HOLD: the mode is the switch's again."), events.toString());
    }

    /**
     * MobileNovember (12:46:59, 0.36 s in the middle, the throttle at the bottom: STABILIZE, then POS HOLD at motor idle -
     * 15 m/s into the ground) and MobileMike (12:51:38, 0.5 s in the middle): flicks through the middle in a hold.
     * November's 0.36 s never goes out (F-215). 2026-12-01 (Q-94, the pilot: "any position - once it has stood still
     * ~0.4 s"): Mike's 0.5 s has stood - STABILIZE ends the hold there, by command, then POS HOLD is the switch's own.
     */
    @Test
    void novemberAndMikeReplaysTheMiddleReachesArduPilotOnlyOnceItStood() {
        for (long middleMs : new long[]{360, 500}) {
            boolean[] armed = {true}, disarmed = {false};
            commands.clear();
            RcSession s = session(armed, disarmed, true);
            List<Short> sent = new ArrayList<>();
            s.onInput(sticks(0, 0, -1f, 2000)); // taken over in the air, the throttle at the bottom (dead in GUIDED)
            hold(s, sticks(0, 0, -1f, 2000), 4000, sent);
            hold(s, sticks(0, 0, -1f, 1500), middleMs, sent);
            hold(s, sticks(0, 0, -1f, 2000), 1000, sent);
            if (middleMs < RcSession.MODE_SETTLE_MS) {
                assertTrue(sent.stream().allMatch(v -> v == KEPT || v == 2000), middleMs + " ms in the middle: " + sent);
                assertFalse(sent.contains((short) 1500));
                assertEquals(List.of(ArduModes.POSHOLD), commands, middleMs + " ms: POS HOLD by command once it stood");
            } else {
                int firstMiddle = sent.indexOf((short) 1500);
                assertTrue(firstMiddle >= 0, middleMs + " ms: STABILIZE stood - the hold's end (Q-94): " + sent);
                assertTrue(sent.subList(0, firstMiddle).stream().allMatch(v -> v == KEPT), sent.toString());
                assertEquals(2000, s.lastSent()[MODE], "then POS HOLD, the switch's own once it stood");
                assertEquals(List.of(ArduModes.STABILIZE), commands, middleMs + " ms: STABILIZE by command at the hold's end, then none");
            }
        }
    }

    /**
     * The lab's 12:56:50 flick on MobileNovember: POS HOLD, the middle, the bottom, the middle, POS HOLD - about 0.1, 0.4,
     * 0.1 s. In a hold not one step goes out; ACRO stood 0.4 s and ends nothing (Q-94); POS HOLD does.
     */
    @Test
    void aFlickDownToTheBottomAndUpEndsTheHoldOnlyAtPosHold() {
        boolean[] armed = {true}, disarmed = {false};
        RcSession s = session(armed, disarmed, true);
        List<Short> sent = new ArrayList<>();
        s.onInput(sticks(0, 0, 0.36f, 2000));
        hold(s, sticks(0, 0, 0.36f, 2000), 1000, sent);
        hold(s, sticks(0, 0, 0.36f, 1500), 100, sent);
        hold(s, sticks(0, 0, 0.36f, 1000), 400, sent);
        hold(s, sticks(0, 0, 0.36f, 1500), 100, sent);
        assertTrue(sent.stream().allMatch(v -> v == KEPT), "still kept: " + sent);
        assertEquals(List.of(), commands, "ACRO stood 0.4 s: no hold's end, nothing by command");
        hold(s, sticks(0, 0, 0.36f, 2000), 1000, sent);
        assertTrue(sent.stream().allMatch(v -> v == KEPT || v == 2000), sent.toString());
        assertEquals(2000, s.lastSent()[MODE]);
        assertEquals(List.of(ArduModes.POSHOLD), commands);
    }

    /**
     * No hold (flown from the ground), in the air in GUIDED (the lab's 12:59:01 on MobileNovember: a GUIDED POINT, the
     * switch flicked to the bottom and up to take it back - ArduPilot went ACRO for 0.28 s). The switch's last value goes
     * out all through the flick; back where it was, ArduPilot sees no change - POS HOLD by command. Not again when it
     * shows POS HOLD already.
     */
    @Test
    void outsideAHoldAFlickReselectsTheSwitchsModeByCommand() {
        boolean[] armed = {false}, disarmed = {true};
        int[] fcMode = {ArduModes.STABILIZE};
        RcSession s = session(armed, disarmed, true);
        s.setModeKeptFcMode(() -> fcMode[0]);
        s.onInput(radioLow(false, 1f)); // on the ground, the switch up
        assertTrue(s.isRcEnabled());
        assertEquals(2000, s.lastSent()[MODE]);
        armed[0] = true;
        disarmed[0] = false;
        fcMode[0] = ArduModes.GUIDED; // flying, a GUIDED POINT
        List<Short> sent = new ArrayList<>();
        hold(s, radio(true, 1f), 2000, sent);
        assertNull(s.modeKeptWhy(), "no hold: flown from the ground");
        hold(s, radio(true, -1f), 280, sent); // the flick
        hold(s, radio(true, 1f), 1000, sent);
        assertTrue(sent.stream().allMatch(v -> v == 2000), "the switch's value as it last went out, all through: " + sent);
        assertEquals(List.of(ArduModes.POSHOLD), commands, "back where it was: POS HOLD by command");
        assertTrue(events.contains("Mode switch back at POS HOLD: POS HOLD by command."), events.toString());
        fcMode[0] = ArduModes.POSHOLD;
        hold(s, radio(true, 0f), 200, sent);
        hold(s, radio(true, 1f), 1000, sent);
        assertEquals(List.of(ArduModes.POSHOLD), commands, "it shows POS HOLD already: nothing sent");
    }

    /**
     * No hold, in the air: a move on purpose goes out once it stands MODE_SETTLE_MS - the switch's own STABILIZE, its
     * channel's value, never by command. A flick back to STABILIZE over a mode set from here (RTL) is LOITER by command
     * (Q-94: never STABILIZE or ACRO by command).
     */
    @Test
    void outsideAHoldAModeChosenOnPurposeGoesOutOnceItStands() {
        boolean[] armed = {false}, disarmed = {true};
        int[] fcMode = {ArduModes.POSHOLD};
        RcSession s = session(armed, disarmed, true);
        s.setModeKeptFcMode(() -> fcMode[0]);
        s.onInput(radioLow(false, 1f));
        armed[0] = true;
        disarmed[0] = false;
        List<Short> sent = new ArrayList<>();
        hold(s, radio(true, 1f), 500, sent);
        sent.clear();
        hold(s, radio(true, 0f), 1000, sent);
        int firstMiddle = sent.indexOf((short) 1500);
        assertEquals(RcSession.MODE_SETTLE_MS / 20, firstMiddle, "STABILIZE once it stood MODE_SETTLE_MS: " + sent);
        assertTrue(sent.subList(0, firstMiddle).stream().allMatch(v -> v == 2000), sent.toString());
        assertEquals(List.of(), commands, "the switch's own: nothing by command");
        fcMode[0] = ArduModes.RTL; // RTL from the OSD
        hold(s, radio(true, -1f), 200, sent); // a flick down and back to the middle
        hold(s, radio(true, 0f), 1000, sent);
        assertFalse(sent.contains((short) 1000), "never ACRO: " + sent);
        assertEquals(List.of(ArduModes.LOITER), commands, "STABILIZE never by command: LOITER");
    }

    /**
     * F-215's rule as a property: random flicks - every band for under MODE_SETTLE_MS - on an armed ArduPilot drone. The
     * mode channel out is always a band the switch has stood in MODE_SETTLE_MS, as a reference worked out here says;
     * nothing else ever. In a hold: "ignore" until it ends - 2026-12-01 (Q-94): at any band once it stood there.
     */
    @Test
    void randomDwellsUnderTheSettleTimeNeverReachArduPilot() {
        Random rnd = new Random(215);
        int[] bandsUs = {1000, 1300, 1450, 1500, 1700, 2000};
        for (int run = 0; run < 200; run++) {
            boolean inHold = run % 2 == 1;
            boolean[] armed = {true}, disarmed = {false};
            commands.clear();
            RcSession s = session(armed, disarmed, true);
            if (!inHold) { // flown from the ground: the switch's value has gone out once
                armed[0] = false;
                disarmed[0] = true;
                s.onInput(new Joystick.State(new float[]{0, 0, 0, -1f, -1f, 0, -1f, 1f}, new boolean[0]));
                armed[0] = true;
                disarmed[0] = false;
            } else {
                s.onInput(radio(true, 1f)); // taken over in the air at POS HOLD: kept
            }
            int refBand = RcSession.modeBand(2000), curBand = refBand;
            long curSince = now[0];
            boolean ended = false;
            int holdEndMode = -1; // 2026-12-01 (Q-94): the mode the hold ended at - by command once, whatever it is
            int steps = 3 + rnd.nextInt(12);
            for (int k = 0; k < steps; k++) {
                int us = bandsUs[rnd.nextInt(bandsUs.length)];
                long dwell = k == steps - 1 ? 1000 : 20 + 20 * rnd.nextInt((int) (RcSession.MODE_SETTLE_MS / 20) - 1);
                for (long t = 0; t < dwell; t += 20) {
                    now[0] += 20;
                    int b = RcSession.modeBand(us);
                    if (b != curBand) {
                        curBand = b;
                        curSince = now[0];
                    }
                    if (now[0] - curSince >= RcSession.MODE_SETTLE_MS) refBand = curBand;
                    s.onInput(new Joystick.State(new float[]{0, 0, 0, 0f, 1f, 0, -1f, (us - 1500) / 500f}, new boolean[0]));
                    short out = s.lastSent()[MODE];
                    if (inHold && !ended) {
                        if (out == KEPT) continue;
                        ended = true;
                        // 2026-12-01 (Q-94): a hold ends at any band - the one the switch stood in MODE_SETTLE_MS
                        assertEquals(refBand, RcSession.modeBand(out), "run " + run + ": a hold ends only where the switch stood");
                        holdEndMode = RcSession.modeAt(out);
                    }
                    assertNotEquals(KEPT, out, "run " + run);
                    assertEquals(refBand, RcSession.modeBand(out), "run " + run + " step " + k + ": only a band that stood MODE_SETTLE_MS");
                }
            }
            // 2026-12-01 (Q-94): the hold's end by command at its own mode, first; every other only a mode HOLD_ENDS_AT has
            for (int j = 0; j < commands.size(); j++) {
                int c = commands.get(j);
                if (j == 0 && inHold && c == holdEndMode) continue;
                assertTrue(RcSession.holdEndsAt(c), "run " + run + ": by command only " + c + " - never ACRO or STABILIZE but at a hold's end");
            }
            if (inHold) assertEquals(holdEndMode, (int) commands.get(0), "run " + run + ": the hold's end by command");
        }
    }

    @Test
    void theOsdSaysNothingWhileTheDronesModeIsTheSwitchs() {
        boolean[] armed = {true}, disarmed = {false};
        RcSession s = session(armed, disarmed, true);
        s.setModeKeptFcMode(() -> ArduModes.POSHOLD);
        s.onInput(radio(true, 1f)); // the switch at POS HOLD, the drone in POS HOLD
        assertEquals(KEPT, s.lastSent()[MODE]);
        assertNull(s.modeKeptWhy(), "nothing to say: the same mode");
    }

    @Test
    void aDisarmedDroneTakesTheSwitchAsEver() {
        boolean[] armed = {false}, disarmed = {true};
        RcSession s = session(armed, disarmed, true);
        s.onInput(radioLow(false, -1f)); // on the ground, throttle low, ARM off
        assertTrue(s.isRcEnabled());
        assertEquals(1000, s.lastSent()[MODE], "the switch's value as it is");
        assertNull(s.modeKeptWhy());
        armed[0] = true; // armed later in this session: still the switch's
        disarmed[0] = false;
        now[0] += 20;
        s.onInput(radioLow(true, -1f));
        assertEquals(1000, s.lastSent()[MODE]);
        disarmed[0] = true; // F-215: landed and disarmed again - no settling on the ground, the radio's at once
        armed[0] = false;
        now[0] += 20;
        s.onInput(radioLow(false, 1f));
        assertEquals(2000, s.lastSent()[MODE]);
        now[0] += 20;
        s.onInput(radioLow(false, 0f));
        assertEquals(1500, s.lastSent()[MODE], "on the ground: as the radio has it");
        assertEquals(List.of(), commands);
    }

    @Test
    void landedAndDisarmedTheSwitchIsThePilotsAgain() {
        boolean[] armed = {true}, disarmed = {false};
        RcSession s = session(armed, disarmed, true);
        s.onInput(radio(true, -1f));
        assertEquals(KEPT, s.lastSent()[MODE]);
        armed[0] = false;
        disarmed[0] = true;
        now[0] += 20;
        s.onInput(radio(true, -1f));
        assertEquals(1000, s.lastSent()[MODE]);
        assertNull(s.modeKeptWhy());
        assertEquals(List.of(), commands, "landed: nothing by command");
    }

    @Test
    void neverInABetaflightFrame() {
        boolean[] armed = {true}, disarmed = {false};
        RcSession s = session(armed, disarmed, false); // no ArduPilot telemetry: a Betaflight drone
        s.onInput(radio(true, -1f));
        assertEquals(1000, s.lastSent()[MODE]);
        assertNull(s.modeKeptWhy());
        now[0] += 20;
        s.onInput(radio(true, 0f)); // F-215: a Betaflight frame as the radio has it, at once
        assertEquals(1500, s.lastSent()[MODE]);
        assertEquals(List.of(), commands);
    }

    /**
     * 2026-11-25 (test day, AG-REVIEW): the new lead with the radio's ARM off waits for its own telemetry (READING FC),
     * and the pilot moves the mode switch meanwhile. F-118 counts that as the pilot's mode - the way out stops, "the
     * pilot's mode stands" - but the hold was decided only as the sticks went live, after the move: the mode channel
     * went "ignore", and the mode the pilot asked never reached the drone. F-215: the switch still on its way as the
     * sticks go live (20 ms after the move) is kept, as any take-over - and ends once POS HOLD has stood, by command too.
     */
    @Test
    void aMoveBeforeTheSticksWentLiveIsThePilotsMode() {
        boolean[] armed = {false}, disarmed = {false};
        RcSession s = new RcSession(new RcSessionTest.NoLink().link, eight, events::add,
                new RcSession.Inputs(() -> now[0], () -> true, () -> armed[0], () -> disarmed[0], null, () -> false, RcSession.FC_READ_WAIT_MS));
        s.setArduArmGate(4, () -> true);
        s.setModeSwitchIndex(MODE);
        s.setModeKeptFcMode(() -> ArduModes.LOITER);
        s.setModeCommand(commands::add);
        long discardedAt = now[0];
        s.handedOver();
        s.onInput(radio(false, -1f)); // ARM off: not live on the group's word, its own telemetry decides
        assertFalse(s.isRcEnabled());
        now[0] += 20;
        s.onInput(radio(false, 1f)); // the pilot moves the switch to POS HOLD
        assertFalse(s.isRcEnabled());
        assertTrue(s.pilotAskedModeSince(discardedAt), "F-118: the pilot asked a mode - the way out stops for it");
        armed[0] = true; // its telemetry is in: armed
        now[0] += 20;
        s.onInput(radio(false, 1f));
        assertTrue(s.isRcEnabled());
        assertEquals(KEPT, s.lastSent()[MODE], "F-215: still on its way - nothing of it out yet");
        List<Short> sent = new ArrayList<>();
        hold(s, radio(false, 1f), RcSession.MODE_SETTLE_MS, sent);
        assertEquals(2000, s.lastSent()[MODE], "the mode the pilot asked goes out, not \"ignore\"");
        assertEquals(List.of(ArduModes.POSHOLD), commands, "and by command");
        assertNull(s.modeKeptWhy());
    }

    /** F-215: the pilot's move before the sticks went live, stood at POS HOLD by then - no hold, its value and its mode at once. */
    @Test
    void aMoveThatStandsAtPosHoldBeforeTheSticksWentLiveGoesOutAtOnce() {
        boolean[] armed = {false}, disarmed = {false};
        RcSession s = new RcSession(new RcSessionTest.NoLink().link, eight, events::add,
                new RcSession.Inputs(() -> now[0], () -> true, () -> armed[0], () -> disarmed[0], null, () -> false, RcSession.FC_READ_WAIT_MS));
        s.setArduArmGate(4, () -> true);
        s.setModeSwitchIndex(MODE);
        s.setModeKeptFcMode(() -> ArduModes.LOITER);
        s.setModeCommand(commands::add);
        s.handedOver();
        s.onInput(radio(false, -1f));
        now[0] += 20;
        s.onInput(radio(false, 1f)); // moved
        now[0] += RcSession.MODE_SETTLE_MS;
        s.onInput(radio(false, 1f)); // stood
        armed[0] = true;
        now[0] += 20;
        s.onInput(radio(false, 1f));
        assertTrue(s.isRcEnabled());
        assertEquals(2000, s.lastSent()[MODE]);
        assertEquals(List.of(ArduModes.POSHOLD), commands, "the first value after nothing: by command too");
        assertNull(s.modeKeptWhy());
    }

    @Test
    void theGroupsNewLeadKeepsItsModeBeforeItsTelemetryIsIn() {
        boolean[] armed = {false}, disarmed = {false};
        RcSession s = new RcSession(new RcSessionTest.NoLink().link, eight, events::add,
                new RcSession.Inputs(() -> now[0], () -> true, () -> armed[0], () -> disarmed[0], null, () -> false, RcSession.FC_READ_WAIT_MS));
        s.setArduArmGate(4, () -> false); // nothing from ArduPilot on the new link yet
        s.setModeSwitchIndex(MODE);
        s.handedOver();
        s.onInput(radio(true, -1f)); // ARM on, the switch at ACRO
        assertTrue(s.isRcEnabled(), "the group's word: live at once");
        assertEquals(KEPT, s.lastSent()[MODE], "not ACRO to the lead leaving its group in GUIDED");
    }

    /** F-215: the link log's "sent" column - the frame as it went out, the hold's "ignore" as 65535; nothing while not live. */
    @Test
    void theSentFrameIsWhatWentOut() {
        boolean[] armed = {true}, disarmed = {false};
        RcSession s = session(armed, disarmed, true);
        assertNull(s.sentFrame(), "nothing out yet");
        s.onInput(radio(true, 1f));
        assertEquals(2000, s.getLastChannels()[MODE], "the radio's frame");
        assertEquals(KEPT, s.sentFrame()[MODE], "as it went out");
        assertTrue(LinkLog.sentFrame(s.sentFrame()).endsWith(" 65535"), LinkLog.sentFrame(s.sentFrame()));
    }

    /** F-215: by command only POS HOLD or LOITER where the pilot didn't stand the switch there (2026-12-01 Q-94: a hold's end at any). */
    @Test
    void holdsEndAtPosHoldOrLoiterOnly() {
        assertTrue(RcSession.holdEndsAt(ArduModes.POSHOLD));
        assertTrue(RcSession.holdEndsAt(ArduModes.LOITER));
        assertFalse(RcSession.holdEndsAt(ArduModes.ACRO));
        assertFalse(RcSession.holdEndsAt(ArduModes.STABILIZE));
        assertEquals(ArduModes.LOITER, RcSession.byCommand(ArduModes.ACRO));
        assertEquals(ArduModes.LOITER, RcSession.byCommand(ArduModes.STABILIZE));
        assertEquals(ArduModes.POSHOLD, RcSession.byCommand(ArduModes.POSHOLD));
        assertEquals(-1, RcSession.byCommand(-1));
        assertTrue(RcSession.MODE_SETTLE_MS > 200, "longer than ArduPilot's own switch debounce");
    }

    /**
     * 2026-12-01 (Q-87, the pilot: "asbefore"; F-191): a phone app without F-191's fix fails every frame carrying "ignore"
     * - no sticks at all. With such a phone, a take-over in the air keeps nothing: the switch's position goes out (as
     * before Q-4), never "ignore", and the log and the OSD say 'Phone app too old to keep the mode - update it.' (the OSD
     * until the switch moves, at most 10 s). Before, the old phone got "ignore" and lost the sticks.
     */
    @Test
    void anOldPhoneAppGetsTheSwitchAsBeforeAndIsTold() {
        boolean[] armed = {true}, disarmed = {false};
        RcSession s = session(armed, disarmed, true);
        s.setPhoneKeepsMode(() -> RcSession.phoneKeepsMode(64)); // the released pc.64 (DRAUPNE Link 1.0.73)
        List<Short> sent = new ArrayList<>();
        s.onInput(radio(true, 1f)); // taken over in the air at POS HOLD
        sent.add(s.lastSent()[MODE]);
        assertTrue(s.isRcEnabled());
        assertEquals(2000, s.lastSent()[MODE], "the switch's position, not \"ignore\"");
        assertTrue(events.contains(RcSession.PHONE_TOO_OLD), events.toString());
        assertFalse(events.contains(RcSession.MODE_KEPT_LOG), events.toString());
        assertEquals("Drone app too old to keep the mode - update it.", RcSession.PHONE_TOO_OLD);
        assertEquals(RcSession.PHONE_TOO_OLD, s.modeKeptWhy(), "on the OSD");
        hold(s, radio(true, 1f), 2000, sent);
        assertEquals(RcSession.PHONE_TOO_OLD, s.modeKeptWhy(), "still, 2 s on");
        hold(s, radio(true, 0f), 1000, sent); // the pilot moves the switch: the OSD has said enough
        assertNull(s.modeKeptWhy());
        assertFalse(sent.contains(KEPT), "never \"ignore\" to an old phone app: " + sent);
        assertEquals(1500, s.lastSent()[MODE], "the switch's, once it stood (F-215's settling as ever)");
        assertEquals(1, events.stream().filter(RcSession.PHONE_TOO_OLD::equals).count(), "said once");
        assertEquals(List.of(), commands, "nothing by command: as before Q-4");
    }

    /** 2026-12-01 (Q-87): the OSD's line goes after 10 s even if the switch never moves. */
    @Test
    void theOldPhoneLineLeavesTheOsdAfterTenSeconds() {
        boolean[] armed = {true}, disarmed = {false};
        RcSession s = session(armed, disarmed, true);
        s.setPhoneKeepsMode(() -> false);
        s.onInput(radio(true, -1f));
        assertEquals(1000, s.lastSent()[MODE]);
        List<Short> sent = new ArrayList<>();
        hold(s, radio(true, -1f), RcSession.PHONE_TOO_OLD_OSD_MS - 100, sent);
        assertEquals(RcSession.PHONE_TOO_OLD, s.modeKeptWhy());
        hold(s, radio(true, -1f), 200, sent);
        assertNull(s.modeKeptWhy());
        assertFalse(sent.contains(KEPT), sent.toString());
    }

    /** 2026-12-01 (Q-87): a phone app found too old while a mode is kept: the switch's from the next frame, said once. */
    @Test
    void aPhoneFoundTooOldInAHoldGetsTheSwitchFromTheNextFrame() {
        boolean[] armed = {true}, disarmed = {false}, keeps = {true};
        RcSession s = session(armed, disarmed, true);
        s.setPhoneKeepsMode(() -> keeps[0]);
        s.onInput(radio(true, 1f));
        assertEquals(KEPT, s.lastSent()[MODE], "a new phone app: the mode kept (Q-4)");
        keeps[0] = false;
        List<Short> sent = new ArrayList<>();
        hold(s, radio(true, 1f), 200, sent);
        assertFalse(sent.contains(KEPT), sent.toString());
        assertEquals(2000, s.lastSent()[MODE]);
        assertEquals(1, events.stream().filter(RcSession.PHONE_TOO_OLD::equals).count(), events.toString());
        assertEquals(RcSession.PHONE_TOO_OLD, s.modeKeptWhy());
    }

    /** 2026-12-01 (Q-87): a Betaflight drone's take-over says nothing of the phone's age (no mode is kept there anyway). */
    @Test
    void aBetaflightTakeOverSaysNothingOfThePhonesAge() {
        boolean[] armed = {true}, disarmed = {false};
        RcSession s = session(armed, disarmed, false);
        s.setPhoneKeepsMode(() -> false);
        s.onInput(radio(true, -1f));
        assertFalse(events.contains(RcSession.PHONE_TOO_OLD), events.toString());
        assertNull(s.modeKeptWhy());
    }

    /**
     * 2026-12-01 (Q-87): which phone apps pass "ignore" on - F-191's fix came in 2.3.0-pc.58-fleet, whose number main's
     * released pc.58 to pc.64 share without it; the fleet's next number, pc.65, is the first that tells it. A version not
     * known (-1) counts as old.
     */
    @Test
    void thePhoneAppsThatKeepTheMode() {
        assertEquals(65, ControlLink.MODE_KEEP_MIN_PC_BUILD);
        assertFalse(RcSession.phoneKeepsMode(FcTelemetry.pcBuild("2.3.0-pc.64")), "released with 1.0.73, no F-191 fix");
        assertFalse(RcSession.phoneKeepsMode(FcTelemetry.pcBuild("2.3.0-pc.58")));
        assertFalse(RcSession.phoneKeepsMode(FcTelemetry.pcBuild(null)), "not said yet");
        assertFalse(RcSession.phoneKeepsMode(FcTelemetry.pcBuild("2.3.0")), "too old to say");
        assertTrue(RcSession.phoneKeepsMode(FcTelemetry.pcBuild("2.3.0-pc.65-fleet")));
        assertTrue(RcSession.phoneKeepsMode(FcTelemetry.pcBuild("2.3.0-pc.66-beta")));
        assertTrue(RcSession.phoneKeepsMode(FcTelemetry.pcBuild(de.droiddrone.pc.air.virt.VirtualFleetPhone.APP_VERSION)),
                "the virtual phones keep it (the loopback tests' take-overs)");
    }

    /**
     * 2026-12-01 (Q-95, the pilot: "keep"): ACRO stays on two of the mode switch's six positions - ACRO, ACRO, STABILIZE,
     * STABILIZE, POS HOLD, POS HOLD - so a 3-position switch is ACRO down, STABILIZE in the middle, POS HOLD up.
     */
    @Test
    void acroIsKeptOnItsTwoPositions() {
        assertArrayEquals(new int[]{ArduModes.ACRO, ArduModes.ACRO, ArduModes.STABILIZE, ArduModes.STABILIZE,
                ArduModes.POSHOLD, ArduModes.POSHOLD}, de.droiddrone.pc.setup.ardu.ArduPlan.DEFAULT_MODES);
        assertEquals(ArduModes.ACRO, RcSession.modeAt(1000));
        assertEquals(ArduModes.ACRO, RcSession.modeAt(1300));
        assertEquals(ArduModes.STABILIZE, RcSession.modeAt(1500));
        assertEquals(ArduModes.POSHOLD, RcSession.modeAt(2000));
        assertEquals(ArduModes.ACRO, de.droiddrone.pc.setup.ardu.ArduPlan.Choices.defaults(1).flightModes()[1]);
    }
}
