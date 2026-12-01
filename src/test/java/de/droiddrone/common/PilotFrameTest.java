package de.droiddrone.common;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * F-202 (2026-11-26, the pilot's WEDGE session in the SITL lab): MobileOscar, MobileLima and MobileNovember - each flown
 * by the pilot on the ground and disarmed with the ARM switch off, then rested, marked SAFE TO AUTOLAUNCH and called -
 * were disarmed by ArduPilot in the air the moment they became followers (ARM by AUXSWITCH at 44 m, "SIM Hit ground at
 * 19.8 m/s"): the follower's hold sent the switches of the last frame the pilot had ever sent that phone.
 */
class PilotFrameTest {
    private static final short ARM_OFF = 1000, ARM_ON = 2000, MODE_LOW = 1000;

    /** A frame as the PC sends it: roll, pitch, yaw, throttle, then AUX1 = ARM, AUX2 = the mode switch. */
    private static short[] frame(short arm, short mode, short throttle) {
        return new short[]{1500, 1500, 1500, throttle, arm, mode, 1000, 1000};
    }

    @Test
    void aGroundSessionsFrameIsNoHoldInTheAir() {
        PilotFrame p = new PilotFrame();
        // the pilot on the ground: connected, disarmed, ARM off - the frames come while the FC says DISARMED
        p.taken(frame(ARM_OFF, MODE_LOW, (short) 1000), false);
        assertNull(p.last(), "a frame taken while disarmed is not kept");
        // AUTOLAUNCH armed it later, nobody flying it: the hold has the sticks only - the ARM switch left alone
        int[] f = RcOverride.fields(PilotFrame.hold(p.last()));
        assertArrayEquals(new int[]{1500, 1500, 1500, 1500}, java.util.Arrays.copyOf(f, 4), "the four sticks centred");
        for (int i = 4; i < 8; i++) assertEquals(RcOverride.IGNORE, f[i], "channel " + (i + 1) + " ignored - never ARM off");
        for (int i = 8; i < RcOverride.FIELDS; i++) assertEquals(0, f[i], "channel " + (i + 1) + " ignored");
    }

    @Test
    void aFrameOfThisFlightKeepsItsSwitchesUntilTheDisarm() {
        PilotFrame p = new PilotFrame();
        p.taken(frame(ARM_ON, (short) 1500, (short) 1700), true); // flown in the air: ARM on
        short[] hold = PilotFrame.hold(p.last());
        assertEquals(ARM_ON, hold[4], "this flight's ARM stays on");
        assertEquals(1500, hold[5], "the mode switch where it was");
        assertEquals(1500, hold[3], "the throttle centred: the height held");
        // landed and disarmed (the phone sees it): the frame of that flight is gone
        p.disarmedSeen();
        assertNull(p.last());
        // a frame on the ground afterwards (DISARMED) doesn't come back either
        p.taken(frame(ARM_OFF, MODE_LOW, (short) 1000), false);
        assertNull(p.last());
    }

    /**
     * F-202 follow-up (2026-11-26, ArduPilot's log of MobileLima): its last frame from the pilot was DISCARD LEAD's press
     * (AUX5, channel 9 at 2000), and the hold kept repeating it - ArduPilot's channel 9 stayed at 2000. A momentary switch
     * pressed in the last frame goes at rest in the hold; ARM, the mode switch and the latched switches stay.
     */
    @Test
    void aMomentarySwitchPressedInTheLastFrameIsLetGoInTheHold() {
        // roll, pitch, yaw, throttle, AUX1 ARM, AUX2 mode, AUX3, AUX4, AUX5 DISCARD LEAD, AUX6 CALL RESERVE, AUX7 latched, AUX8
        short[] last = {1400, 1600, 1500, 1650, ARM_ON, 1500, 1000, 1800, 2000, 1900, 2000, 1000};
        PilotFrame p = new PilotFrame();
        p.taken(last, true);
        short[] hold = PilotFrame.hold(p.last());
        assertArrayEquals(new short[]{1500, 1500, 1500, 1500}, java.util.Arrays.copyOf(hold, 4), "the sticks centred");
        assertEquals(ARM_ON, hold[4], "ARM kept");
        assertEquals(1500, hold[5], "the mode switch kept");
        assertEquals(1000, hold[6]);
        assertEquals(1800, hold[7], "a latched switch kept");
        assertEquals(PilotFrame.MOMENTARY_IDLE, hold[8], "DISCARD LEAD let go (channel 9)");
        assertEquals(PilotFrame.MOMENTARY_IDLE, hold[9], "CALL RESERVE let go (channel 10)");
        assertEquals(2000, hold[10], "AUX7 kept");
        assertEquals(1000, hold[11]);
        assertEquals(2000, last[8], "the frame itself untouched");
        int[] f = RcOverride.fields(hold);
        assertEquals(1000, f[8], "ArduPilot gets channel 9 at rest - not ignored (it would keep the press)");
        // at rest already, or not driven (ignore): as it was
        short[] calm = last.clone();
        calm[8] = 988;
        calm[9] = (short) 0xFFFF;
        short[] h2 = PilotFrame.hold(calm);
        assertEquals(988, h2[8]);
        assertEquals(RcOverride.IGNORE, RcOverride.fields(h2)[9]);
        // a short frame (no AUX5 / AUX6): nothing added
        assertEquals(8, PilotFrame.hold(frame(ARM_ON, (short) 1500, (short) 1500)).length);
    }

    /** The momentary channels are where the PC's radio switches send them: frame channel 3 + AUX (FleetSwitches). */
    @Test
    void theMomentaryChannelsAreThePcsFleetSwitches() {
        assertArrayEquals(new int[]{3 + de.droiddrone.pc.FleetSwitches.DEFAULT_DISCARD_LEAD_AUX, 3 + de.droiddrone.pc.FleetSwitches.DEFAULT_CALL_RESERVE_AUX},
                PilotFrame.MOMENTARY);
    }

    /** Both holds take the frame through PilotFrame, and the phone keeps only an ARMED frame and forgets it at a DISARMED. */
    @Test
    void thePhonesHoldsUseOnlyThisFlightsFrame() throws Exception {
        // the project's root: the tests run in build/test-work (as PhoneFleetRoleSourceTest)
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.exists(root.resolve("settings.gradle"))) root = root.getParent();
        assertNotNull(root, "the project's root");
        Path flight = root.resolve("flight-app/overlay/Flight/src/main/java/de/droiddrone/flight");
        String fleetRole = Files.readString(flight.resolve("FleetRole.java"));
        String linkLoss = Files.readString(flight.resolve("ArduLinkLoss.java"));
        String udp = Files.readString(flight.resolve("Udp.java"));
        assertTrue(fleetRole.contains("PilotFrame.hold(udp.lastPilotFrame())"), "the follower's hold");
        assertTrue(linkLoss.contains("PilotFrame.hold(u.lastPilotFrame())"), "the link-loss hold");
        assertTrue(udp.contains("pilotFrame.taken(f, FcArmedState.of(msp, mavlink) == FcArmedState.ARMED)"), "kept only ARMED");
        assertTrue(udp.contains("if (armed == FcArmedState.DISARMED) pilotFrame.disarmedSeen();"), "forgotten at DISARMED");
        assertFalse(udp.contains("lastPilotFrame = f"), "no other keeping of the frame");
    }
}
