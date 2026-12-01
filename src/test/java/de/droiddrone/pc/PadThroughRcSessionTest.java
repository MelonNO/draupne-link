package de.droiddrone.pc;

import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.PadMapper;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.pc.rover.RoverLinkPort;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The pad's frames through the real RC session of a rover, as MainWindow feeds them (onStandIn): live once centred, and
 * the pad's ARM through the ARM gate on the rover's channel (AUX1, frame index 4) - also where the settings saved no ARM
 * switch at all and the window puts the gate there once the vehicle is a rover.
 */
class PadThroughRcSessionTest {
    static final int ARM = 4;
    private final long[] now = {1_000_000};
    private final List<String> events = new ArrayList<>();
    private final RcMapper radioMapping = new RcMapper(new String[]{"axis0", "axis1", "axis2", "axis3", "axis4", "axis5", "axis6", "axis7"});
    private final PadMapper pad = new PadMapper();
    private final RoverWire.State roverState = new RoverWire.State();
    private final RoverLinkPort port = new RoverLinkPort() {
        @Override
        public boolean send(byte packetId, byte[] payload) {
            return true;
        }

        @Override
        public boolean stop() {
            return true;
        }

        @Override
        public boolean go() {
            return true;
        }

        @Override
        public int mode() {
            return RoverRules.MODE_HOLD;
        }

        @Override
        public boolean isGroundVehicle() {
            return true;
        }
    };
    private final DriveInput drive = new DriveInput(port, new DriveInput.Layout(0, PcConfig.THROTTLE_INDEX, ARM, -1), () -> now[0]);

    private RcSession session(boolean gateAtConnect) {
        RcSession s = new RcSession(new RcSessionTest.NoLink().link, radioMapping, events::add,
                new RcSession.Inputs(() -> now[0], () -> true, () -> false, () -> true, null));
        s.setVehicle(() -> ArduVehicle.ROVER);
        if (gateAtConnect) s.setArduArmGate(ARM, () -> true); // fresh settings: Drone setup's default ARM AUX1
        return s;
    }

    private void hold(RcSession s, PadState state, long ms) {
        long end = now[0] + ms;
        while (now[0] <= end) {
            drive.onRoverState(roverState);
            short[] f = drive.tick(pad.next(state, now[0]));
            if (f != null) s.onStandIn(f);
            else s.onInput(null);
            now[0] += 4;
        }
    }

    private void armsThrough(RcSession s) {
        hold(s, PadState.rest(), 100);
        assertTrue(s.isRcEnabled(), "the pad at rest: centred, live - " + events);
        assertEquals(1500, s.lastSent()[PcConfig.THROTTLE_INDEX]);
        assertEquals(ArmThrottleGate.OFF_US, s.lastSent()[ARM]);
        hold(s, PadState.rest().press(PadState.MENU, true), 1100);
        assertEquals(2000, s.lastSent()[ARM], "Menu held a second at rest: ARM reaches the rover - " + events);
        assertNull(s.armHeldWhy());
    }

    @Test
    void freshSettingsTheGateIsOnTheRoversChannel() {
        armsThrough(session(true));
    }

    @Test
    void noArmSwitchSavedTheWindowPutsTheGateThere() {
        RcSession s = session(false);
        s.setArduArmGate(ARM, -1, () -> true); // what MainWindow does once the vehicle is a rover (ROVER_ARM_INDEX)
        armsThrough(s);
    }

    @Test
    void aPadLostMidDriveCentresOnceThenTheSessionStops() {
        RcSession s = session(true);
        hold(s, PadState.rest(), 100);
        hold(s, PadState.rest().with(PadState.RIGHT_TRIGGER, 1f), 100);
        assertEquals(2000, s.lastSent()[PcConfig.THROTTLE_INDEX]);
        short[] last = drive.tick(null);
        s.onStandIn(last);
        assertEquals(1500, s.lastSent()[PcConfig.THROTTLE_INDEX], "centred at once");
        now[0] += 4;
        assertNull(drive.tick(null));
        s.onInput(null);
        assertFalse(s.isRcEnabled(), "then no frames: the rover stops by its link-loss rule");
    }
}
