package de.droiddrone.pc;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-24, the pilot: "When connecting to a drone that is armed such a drone loitering the drone gets dissarmed in
 * air". The log: "Link back - FC armed - sticks live." and ArduPilot disarmed by its ARM switch 44 m up - the radio's
 * ARM was off, and the sticks went live as they were.
 */
class RcSessionArmLatchTest {
    private final long[] now = {1_000_000};
    private final List<String> events = new ArrayList<>();
    private final RcMapper five = new RcMapper(new String[]{"axis0", "axis1", "axis2", "axis3", "axis4"});

    private static Joystick.State radio(float throttle, boolean armOn) {
        return new Joystick.State(new float[]{0, 0, 0, throttle, armOn ? 1f : -1f}, new boolean[0]);
    }

    @Test
    void takingOverAnArmedDroneWithArmOffKeepsItArmedUntilArmIsTurnedOn() {
        boolean[] fcArmed = {true}, fcDisarmed = {false};
        RcSession s = new RcSession(new RcSessionTest.NoLink().link, five, events::add,
                new RcSession.Inputs(() -> now[0], () -> true, () -> fcArmed[0], () -> fcDisarmed[0], new ArmSwitch(4, List.of(new int[]{1700, 2100}))));
        s.onInput(radio(0f, false)); // connected to a loitering drone, the radio's ARM off, throttle at centre
        assertTrue(s.isRcEnabled(), "sticks live at once (a withheld frame is a frame of failsafe)");
        assertTrue(s.lastSent()[4] >= 1700, "but ARM goes out ON: not disarmed in the air - " + s.lastSent()[4]);
        assertEquals(RcSession.ARM_LATCH, s.armLatchWhy());
        s.onInput(radio(0f, false));
        assertTrue(s.lastSent()[4] >= 1700, "still kept on");
        s.onInput(radio(0f, true)); // the pilot turns ARM on: the switch is theirs
        assertNull(s.armLatchWhy());
        assertTrue(s.lastSent()[4] >= 1700);
        s.onInput(radio(-1f, false)); // and OFF now disarms, as ever
        assertTrue(s.lastSent()[4] < 1700, "ARM off goes through once the pilot has had it on");
    }

    @Test
    void theRadiosArmOnMeansNothingIsChanged() {
        RcSession s = new RcSession(new RcSessionTest.NoLink().link, five, events::add,
                new RcSession.Inputs(() -> now[0], () -> true, () -> true, () -> false, new ArmSwitch(4, List.of(new int[]{1700, 2100}))));
        s.onInput(radio(0f, true));
        assertNull(s.armLatchWhy());
        assertEquals(2000, s.lastSent()[4]);
    }

    @Test
    void anArduPilotDronesArmChannelToo() {
        // no Betaflight ARM switch known: ArduPilot's ARM on AUX1 (the gate's channel)
        RcSession s = new RcSession(new RcSessionTest.NoLink().link, five, events::add,
                new RcSession.Inputs(() -> now[0], () -> true, () -> true, () -> false, null));
        s.setArduArmGate(4, () -> true);
        s.onInput(radio(0f, false));
        assertTrue(s.isRcEnabled());
        assertEquals(2000, s.lastSent()[4], "kept ON");
        assertEquals(RcSession.ARM_LATCH, s.armLatchWhy());
    }

    /** One tick with the radio's mapping incomplete: a USB blip (RcMapper.map gives null). */
    private static Joystick.State blip() {
        return new Joystick.State(new float[]{0, 0, 0}, new boolean[0]);
    }

    /** S1 (review 2026-11-25): a radio USB blip lost the latch, and ARM went out OFF on the resume - a disarm in the air. */
    @Test
    void aRadioBlipKeepsArmKeptOn() {
        RcSession s = new RcSession(new RcSessionTest.NoLink().link, five, events::add,
                new RcSession.Inputs(() -> now[0], () -> true, () -> true, () -> false, new ArmSwitch(4, List.of(new int[]{1700, 2100}))));
        s.onInput(radio(0f, false)); // taken over armed, the radio's ARM off: kept on
        assertEquals(RcSession.ARM_LATCH, s.armLatchWhy());
        now[0] += 20;
        s.onInput(blip());
        assertFalse(s.isRcEnabled());
        now[0] += 20;
        s.onInput(radio(0f, false)); // back within RESUME_WINDOW_MS
        assertTrue(s.isRcEnabled());
        assertTrue(s.lastSent()[4] >= 1700, "ARM still kept on after the blip - " + s.lastSent()[4]);
        assertEquals(RcSession.ARM_LATCH, s.armLatchWhy());
    }

    @Test
    void aRadioBlipKeepsAnArduPilotDronesArmKeptOn() {
        RcSession s = new RcSession(new RcSessionTest.NoLink().link, five, events::add,
                new RcSession.Inputs(() -> now[0], () -> true, () -> true, () -> false, null));
        s.setArduArmGate(4, () -> true);
        s.onInput(radio(0f, false));
        assertEquals(2000, s.lastSent()[4], "kept ON");
        now[0] += 20;
        s.onInput(null); // the joystick gone for a tick
        now[0] += 20;
        s.onInput(radio(0f, false));
        assertTrue(s.isRcEnabled());
        assertEquals(2000, s.lastSent()[4], "still ON after the blip");
        assertEquals(RcSession.ARM_LATCH, s.armLatchWhy());
    }

    /** S10 (review 2026-11-25): the latch was only a log line - the pilot never saw why ARM OFF did nothing. */
    @Test
    void theLatchIsOnTheOsd() {
        RcSession s = new RcSession(new RcSessionTest.NoLink().link, five, events::add,
                new RcSession.Inputs(() -> now[0], () -> true, () -> true, () -> false, new ArmSwitch(4, List.of(new int[]{1700, 2100}))));
        s.onInput(radio(0f, false));
        assertEquals(RcSession.ARM_LATCH, s.osdWhy(), "on the OSD while ARM is kept on");
        s.onInput(radio(0f, true));
        assertNull(s.osdWhy());
    }

    /**
     * 2026-11-25 (test day, AG-LINK): DISCARD LEAD's new lead of an ArduPilot group (no Betaflight ARM switch; ArduPilot's
     * ARM on AUX1), the radio's ARM off - the pilot flew the old lead with ARM kept on. The link is new: nothing from
     * ArduPilot on it yet, so the ARM gate's "an ArduPilot drone" is not known. The group's word (handedOver) put the
     * sticks live at once, as the radio had them - ARM OFF to a drone in the air (the pilot's SITL: disarmed 44 m up).
     * Its own telemetry decides then, as with a Betaflight ARM switch off.
     */
    @Test
    void anArduPilotNewLeadIsNeverSentTheRadiosArmOffOnTheGroupsWord() {
        boolean[] arduSaid = {false}, fcArmed = {false};
        RcSession s = new RcSession(new RcSessionTest.NoLink().link, five, events::add,
                new RcSession.Inputs(() -> now[0], () -> true, () -> fcArmed[0], () -> false, null, () -> false, RcSession.FC_READ_WAIT_MS));
        s.setArduArmGate(4, () -> arduSaid[0]);
        s.handedOver();
        s.onInput(radio(0f, false));
        assertFalse(s.isRcEnabled() && s.lastSent()[4] <= ArmThrottleGate.ON_ABOVE_US,
                "ARM OFF went out to the armed new lead: " + (s.lastSent() == null ? "-" : s.lastSent()[4]));
        assertEquals("READING FC", s.waitingFor(), "its own telemetry decides");
        now[0] += 1500; // ArduPilot's heartbeats: armed
        arduSaid[0] = true;
        fcArmed[0] = true;
        s.onInput(radio(0f, false));
        assertTrue(s.isRcEnabled());
        assertEquals(2000, s.lastSent()[4], "ARM kept on");
        assertEquals(RcSession.ARM_LATCH, s.armLatchWhy());

        // the radio's ARM on: the group's word as before, live at once
        RcSession on = new RcSession(new RcSessionTest.NoLink().link, five, events::add,
                new RcSession.Inputs(() -> now[0], () -> true, () -> false, () -> false, null, () -> false, RcSession.FC_READ_WAIT_MS));
        on.setArduArmGate(4, () -> false);
        on.handedOver();
        on.onInput(radio(0f, true));
        assertTrue(on.isRcEnabled());
        assertEquals(2000, on.lastSent()[4]);
    }

    @Test
    void aDroneThatDisarmedLetsTheLatchGo() {
        boolean[] fcArmed = {true}, fcDisarmed = {false};
        RcSession s = new RcSession(new RcSessionTest.NoLink().link, five, events::add,
                new RcSession.Inputs(() -> now[0], () -> true, () -> fcArmed[0], () -> fcDisarmed[0], new ArmSwitch(4, List.of(new int[]{1700, 2100}))));
        s.onInput(radio(0f, false));
        assertNotNull(s.armLatchWhy());
        fcArmed[0] = false; // landed, disarmed by itself
        fcDisarmed[0] = true;
        s.onInput(radio(-1f, false));
        assertNull(s.armLatchWhy());
    }

    /**
     * 2026-11-26 (red ArduPilotSticksEndToEndTest.anArmedDroneTakenOverWithArmOffStaysArmed, the whole suite): the sticks
     * were live a moment before ARM was kept on - a look from another thread in between (the window's OSD, that test)
     * read live sticks and no ARM KEPT notice. Looked at from inside that moment (the "sticks live" line): kept already.
     * The log lines in their order as before.
     */
    @Test
    void armIsKeptOnBeforeTheSticksAreLive() {
        RcSession[] s = new RcSession[1];
        List<String> seen = new ArrayList<>();
        s[0] = new RcSession(new RcSessionTest.NoLink().link, five, l -> {
            events.add(l);
            if (l.endsWith("sticks live.")) seen.add(s[0].isRcEnabled() + " " + s[0].osdWhy());
        }, new RcSession.Inputs(() -> now[0], () -> true, () -> true, () -> false, null));
        s[0].setArduArmGate(4, () -> true);
        s[0].onInput(radio(0f, false)); // an armed ArduPilot drone taken over, the radio's ARM off
        assertEquals(List.of("true " + RcSession.ARM_LATCH), seen);
        // 2026-11-27 B12 (Q-99 demo): taken over at its first CONNECT - no link came back, so no "Link back"
        assertEquals(List.of("FC armed - sticks live.", RcSession.ARM_KEPT_LOG), events);
        assertEquals(2000, s[0].lastSent()[4], "kept ON");
    }
}
