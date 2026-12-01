package de.droiddrone.pc;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-12-01 (Q-81, the pilot: "switch"; F-177): the PC's BEEPER on an ArduPilot drone moves the AUX ArduPilot's Drone
 * setup put its Lost Copter Sound on (RCx_OPTION 30) - up while held, low otherwise - with Betaflight's rules: a fresh
 * DISARMED, 10 s at most, never ARM's channel, the mode switch's or one the radio drives. Before, BEEPER was greyed for
 * every ArduPilot drone. No link is started.
 */
class ArduBeeperSessionTest {
    /** AUX12: RC16, ArduPilot's last switch - the frame's index 15. */
    private static final int AUX12_AT = 3 + 12;
    private final long[] now = {1_000_000};
    private final boolean[] ardu = {true}, disarmed = {true};
    private final List<String> events = new ArrayList<>();

    /** The radio: sticks on axes 0-3, ARM (AUX1) on button 0. */
    private RcSession session(String... more) {
        String[] specs = new String[Math.max(5, more.length + 5)];
        for (int i = 0; i < 4; i++) specs[i] = "axis" + i;
        specs[4] = "button0";
        for (int i = 0; i < more.length; i++) specs[5 + i] = more[i];
        RcSession s = new RcSession(new RcSessionTest.NoLink().link, new RcMapper(specs), events::add,
                new RcSession.Inputs(() -> now[0], () -> true, () -> false, () -> disarmed[0], null));
        s.setArduArmGate(4, () -> ardu[0]); // ARM on AUX1, an ArduPilot drone while ardu[0]
        return s;
    }

    private static Joystick.State rest() {
        return new Joystick.State(new float[]{0, 0, 0, -1f}, new boolean[]{false});
    }

    @Test
    void anArduPilotDronesBeeperMovesItsLostCopterSoundAux() {
        RcSession s = session();
        s.setArduBeeper(12);
        assertNull(s.beeperOff(), "set up: it beeps");
        assertEquals(12, s.beeperAux());
        s.onInput(rest());
        assertTrue(s.isRcEnabled());
        short[] f = s.getLastChannels();
        assertEquals(AUX12_AT + 1, f.length, "the frame reaches RC16");
        assertEquals(1000, f[AUX12_AT], "low: no sound");
        for (int i = 8; i < AUX12_AT; i++) assertEquals(0, f[i], "between: not sent (ArduPilot ignores 0 on 9 - 18)");
        s.setBeeper(true);
        s.onInput(rest());
        assertEquals(2000, s.getLastChannels()[AUX12_AT], "held, disarmed: the Lost Copter Sound");
        assertTrue(s.isBeeping());
        assertEquals(1000, s.getLastChannels()[4], "ARM untouched");
        s.setBeeper(false);
        s.onInput(rest());
        assertEquals(1000, s.getLastChannels()[AUX12_AT]);
    }

    @Test
    void itBeepsOnlyOnAFreshDisarmedAndLetsGoAfterTenSeconds() {
        RcSession s = session();
        s.setArduBeeper(12);
        disarmed[0] = false;
        s.setBeeper(true);
        s.onInput(rest());
        assertEquals(1000, s.getLastChannels()[AUX12_AT], "armed or not known: no sound");
        disarmed[0] = true;
        s.onInput(rest());
        assertEquals(2000, s.getLastChannels()[AUX12_AT]);
        now[0] += RcSession.BEEPER_MAX_MS;
        s.onInput(rest());
        assertEquals(1000, s.getLastChannels()[AUX12_AT], "held 10 s: let go");
    }

    @Test
    void notSetUpOrOnAChannelInUseItDoesNothing() {
        RcSession s = session();
        assertEquals(RcSession.ARDU_BEEPER_NOT_SET_UP, s.beeperOff(), "nothing kept by ArduPilot's Drone setup");
        s.setBeeper(true);
        s.onInput(rest());
        assertEquals(8, s.getLastChannels().length, "no AUX moved");
        assertFalse(s.isBeeping());
        s.setArduBeeper(13);
        assertEquals(RcSession.ARDU_BEEPER_NOT_SET_UP, s.beeperOff(), "past RC16: no ArduPilot switch there");
        s.setArduBeeper(1);
        assertTrue(s.beeperOff().contains("in use by ARM"), s.beeperOff());
        s.setModeSwitchIndex(3 + 2);
        s.setArduBeeper(2);
        assertTrue(s.beeperOff().contains("mode switch"), s.beeperOff());
        RcSession radio = session(null, null, null, null, null, null, null, null, null, null, "button1"); // AUX12 on the radio
        radio.setArduBeeper(12);
        assertTrue(radio.beeperOff().contains("radio mapping"), radio.beeperOff());
        radio.setBeeper(true);
        radio.onInput(new Joystick.State(new float[]{0, 0, 0, -1f}, new boolean[]{false, false}));
        assertEquals(1000, radio.getLastChannels()[AUX12_AT], "the radio's own value");
    }

    @Test
    void aBetaflightDroneKeepsAux14AndAnArduPilotOneNeverGetsIt() {
        RcSession s = session();
        s.setBeeperSetUp(true); // Betaflight's BEEPER on AUX14, as Drone setup read it
        s.setArduBeeper(12);
        ardu[0] = false;
        assertEquals(14, s.beeperAux());
        s.setBeeper(true);
        s.onInput(rest());
        short[] f = s.getLastChannels();
        assertEquals(3 + 14 + 1, f.length);
        assertEquals(2000, f[3 + 14], "Betaflight: AUX14");
        assertEquals(0, f[AUX12_AT], "not ArduPilot's");
        ardu[0] = true;
        s.onInput(rest());
        f = s.getLastChannels();
        assertEquals(AUX12_AT + 1, f.length, "ArduPilot: no AUX14 (its RC18)");
        assertEquals(2000, f[AUX12_AT]);
    }
}
