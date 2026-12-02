package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import com.MAVLink.common.msg_command_long;
import com.MAVLink.common.msg_rc_channels_override;
import de.droiddrone.common.FcCommand;
import de.droiddrone.common.FcInfo;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.testing.Waits;

import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The PC's own link (ControlLink, the class DRAUPNE Link flies with) against the Pi program on loopback, the Pi's
 * Pixhawk a made-up ArduRover: the handshake, the FC info, the telemetry the PC reads, the sticks on the rover's map,
 * a mode from the mode bar, and the link lost and back.
 */
class RoverPiLoopbackTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    @TempDir
    Path state;
    private FakeArduRover rover;
    private RoverPi pi;
    private ControlLink pc;
    private volatile boolean sticksOn;
    private volatile short[] radio;
    private Thread sticks;

    private void up(boolean unlocked) throws Exception {
        if (unlocked) Files.writeString(state.resolve(RoverLock.FILE), "unlocked");
        PcConfig config = PcConfig.defaults();
        rover = new FakeArduRover();
        RoverPi.Options o = new RoverPi.Options();
        o.bind = LOOP;
        o.allowAnyNetwork = true; // loopback: tests and the bench only
        o.port = 0;
        o.key = config.getKey();
        o.stateDir = state;
        o.outputs = null; // the switched outputs: RoverPiPartsTest
        java.nio.file.Files.writeString(state.resolve(RoverPi.LIMIT_FILE), "100"); // full travel: the tests' figures
        o.name = "RoverAlpha";
        pi = new RoverPi(o, rover).start();
        pc = new ControlLink(config, LOOP, pi.link().localPort(), 0);
        pc.start();
        Waits.waitFor(() -> pc.getState() == ControlLink.State.READY, 10_000, "the link READY");
        PcHello.say(pc, pi); // today's ControlLink says it itself too
        // the PC's rover rules need the vehicle's kind (its FC info and telemetry) before it sends a rover a mode
        Waits.waitFor(() -> pc.isGroundVehicle() && pc.getTelemetry().getPhonePcBuild() == RoverPi.PHONE_LEVEL, 8000, "the PC knows a rover");
    }

    @AfterEach
    void down() throws Exception {
        stopSticks();
        if (pc != null) pc.close();
        if (pi != null) pi.close();
        if (rover != null) rover.close();
    }

    private void startSticks() {
        sticksOn = true;
        sticks = new Thread(() -> {
            while (sticksOn) {
                short[] f = radio;
                if (f != null) pc.sendRc(f);
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "testRoverRadio");
        sticks.setDaemon(true);
        sticks.start();
    }

    private void stopSticks() throws InterruptedException {
        sticksOn = false;
        if (sticks != null) sticks.join(2000);
        sticks = null;
    }

    @Test
    void thePcsLinkSeesAnArduPilotRoverAtTheNewestPhoneLevel() throws Exception {
        up(false);
        Waits.waitFor(() -> pc.getFcInfo() != null, 8000, "the FC info");
        FcInfo f = pc.getFcInfo();
        assertEquals(FcInfo.FC_VARIANT_ARDUPILOT, f.getFcVariant());
        assertEquals(RoverRules.MAV_TYPE_GROUND_ROVER, f.getPlatformType(), "MAV_TYPE from the Pixhawk's heartbeat");
        assertEquals(4, f.getFcVersionMajor());
        assertEquals(7, f.getFcVersionMinor());
        assertEquals(3, f.getFcVersionPatchLevel());
        FcTelemetry t = pc.getTelemetry();
        Waits.waitFor(() -> t.getPhonePcBuild() == RoverPi.PHONE_LEVEL, 5000, "the app version");
        assertEquals(RoverPi.VERSION, t.getPhoneAppVersion());
        rover.mode = RoverRules.MODE_STEERING;
        Waits.waitFor(() -> t.getArduMode() == RoverRules.MODE_STEERING, 3000, "the mode the PC reads");
        Waits.waitFor(() -> t.getStatus() != null && !t.getStatus().armed(), 3000, "DISARMED");
        rover.armed = true;
        Waits.waitFor(() -> t.isArmedNow(de.droiddrone.pc.MonoClock.ms(), 3000), 3000, "ARMED");
    }

    @Test
    void sticksOnTheRoversMapModeFromTheModeBarAndTheLinkLostAndBack() throws Exception {
        up(true);
        // the pilot's frames flow (centred) BEFORE the rover is armed: an armed rover whose session sends no sticks for
        // RoverRules.LINK_LOST_MS is put in HOLD by the Pi's link-loss rule (as it must be), and in HOLD the sticks are
        // neutral - the test raced that rule when the waits below took more than a second
        radio = new short[]{1500, 1500, 1500, 1500, 1000, 1500, 1500, 1500};
        startSticks();
        Waits.waitFor(() -> pi.sticks().frames() > 0, 5000, "the pilot's frames at the Pi");
        rover.armed = true;
        Waits.waitFor(() -> pi.fcLink().armed() && pi.sticks().mapKnown(), 5000, "the Pixhawk armed, its map read");
        Waits.waitFor(() -> pc.getTelemetry().getPhonePcBuild() == RoverPi.PHONE_LEVEL, 5000, "the app version");
        assertEquals(RoverRules.MODE_MANUAL, rover.mode, "frames flowing: no link-loss HOLD");
        // steering, pitch, yaw above the toggle trigger, throttle, AUX1..4 high
        radio = new short[]{1700, 1950, 1990, 1600, 1000, 2000, 2000, 2000};
        Waits.waitFor(() -> {
            msg_rc_channels_override o = rover.lastOverride();
            return o != null && o.chan1_raw == 1700 && o.chan2_raw == 1600;
        }, 5000, "the pilot's steering on channel 1 and throttle on channel 2");
        // the PC's "STICKS n MS": PHONE_STATE ten a second, the newest pilot frame's age when written (frames every 20 ms)
        Waits.waitFor(() -> {
            de.droiddrone.pc.FcTelemetry.PhoneState ps = pc.getTelemetry().getPhoneState();
            return ps != null && ps.rcWriteAgeMs() >= 0 && ps.rcWriteAgeMs() < 100
                    && de.droiddrone.pc.MonoClock.ms() - ps.receivedAt() < 300;
        }, 3000, "PHONE_STATE with the sticks' age under 100 ms");
        for (msg_rc_channels_override o : rover.overrides()) {
            int[] all = FakeArduRover.fields(o);
            for (int c = 3; c <= 18; c++) assertEquals(0xFFFF, all[c - 1], "channel " + c + " left alone");
        }
        // the mode bar: LOITER refused (no self-driving in this build), MANUAL refused off centre, taken centred
        assertFalse(pc.sendFcCommand(FcCommand.mode(RoverRules.MODE_LOITER)), "the PC itself refuses LOITER for a rover");
        PcHello.rawCommand(pc, pi, FcCommand.mode(RoverRules.MODE_LOITER)); // past the PC: the Pi's own refusal
        Waits.waitFor(() -> pc.getTelemetry().getLastCommandAck() != null && pc.getTelemetry().getLastCommandAck().command() == 176
                && pc.getTelemetry().getLastCommandAck().result() == 2, 3000, "LOITER DENIED at the PC");
        rover.mode = RoverRules.MODE_HOLD;
        assertTrue(pc.sendFcCommand(FcCommand.mode(RoverRules.MODE_MANUAL)));
        Thread.sleep(400);
        assertEquals(RoverRules.MODE_HOLD, rover.mode, "MANUAL refused with the throttle at 1600");
        radio = new short[]{1500, 1500, 1500, 1500, 1000, 1500, 1500, 1500};
        Thread.sleep(200);
        assertTrue(pc.sendFcCommand(FcCommand.mode(RoverRules.MODE_MANUAL)));
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_MANUAL, 3000, "MANUAL with the sticks centred");
        Waits.waitFor(() -> pc.getTelemetry().getLastCommandAck() != null && pc.getTelemetry().getLastCommandAck().command() == 176
                && pc.getTelemetry().getLastCommandAck().result() == 0, 3000, "DO_SET_MODE's answer at the PC");
        radio = new short[]{1700, 1950, 1990, 1600, 1000, 2000, 2000, 2000};
        Waits.waitFor(() -> rover.lastOverride().chan2_raw == 1600, 2000, "driving again");

        // the link lost: the pilot's frames stop
        stopSticks();
        long stoppedAt = FcLink.now();
        int before = rover.fromPi.size();
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_HOLD, 3000, "HOLD");
        long holdAt = -1;
        for (int i = before; i < rover.fromPi.size(); i++) {
            com.MAVLink.MAVLinkPacket p = rover.fromPi.get(i);
            if (p.msgid == msg_command_long.MAVLINK_MSG_ID_COMMAND_LONG) {
                msg_command_long c = new msg_command_long(p);
                if (c.command == 176 && Math.round(c.param2) == RoverRules.MODE_HOLD) {
                    holdAt = rover.fromPiAt.get(i)[0];
                    break;
                }
            }
        }
        assertTrue(holdAt > 0, "DO_SET_MODE HOLD sent");
        assertTrue(holdAt - stoppedAt <= 1500, "HOLD within 1.5 s of the last frame: " + (holdAt - stoppedAt) + " ms");
        assertTrue(pi.linkLoss().latched());
        // neutral and steady while the frames are away
        int n0 = rover.overrides().size();
        Thread.sleep(1000);
        List<msg_rc_channels_override> o = rover.overrides();
        assertTrue(o.size() - n0 >= 8, "overrides go on without the pilot: " + (o.size() - n0));
        assertEquals(1500, o.get(o.size() - 1).chan1_raw);
        assertEquals(1500, o.get(o.size() - 1).chan2_raw);
        assertEquals(0, rover.badStickFields.get());

        // frames back: the sticks again, but HOLD stays until the pilot picks a mode
        int modesBefore = rover.commands(176).size();
        startSticks();
        Waits.waitFor(() -> pi.sticks().lastFrameAt() != 0 && FcLink.now() - pi.sticks().lastFrameAt() < 200, 3000, "the pilot's frames again");
        Thread.sleep(300);
        assertEquals(RoverRules.MODE_HOLD, rover.mode);
        assertEquals(1500, rover.lastOverride().chan1_raw, "in HOLD the sticks are neutral (MANUAL is the one driving mode)");
        Thread.sleep(1500);
        assertEquals(RoverRules.MODE_HOLD, rover.mode, "no surprise restart");
        assertEquals(modesBefore, rover.commands(176).size(), "no mode asked by the Pi");
        assertTrue(pi.linkLoss().latched());
        radio = new short[]{1500, 1500, 1500, 1500, 1000, 1500, 1500, 1500}; // MANUAL only with the sticks centred
        Thread.sleep(300);
        assertTrue(pc.sendFcCommand(FcCommand.mode(RoverRules.MODE_MANUAL)));
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_MANUAL, 3000, "the pilot's mode");
        assertFalse(pi.linkLoss().latched());
    }

    @Test
    void lockedTheSticksNeverReachThePixhawk() throws Exception {
        up(false);
        rover.armed = true;
        Waits.waitFor(() -> pi.fcLink().alive() && pi.sticks().mapKnown() && pc.getFcInfo() != null
                && pc.getTelemetry().getPhonePcBuild() == RoverPi.PHONE_LEVEL, 8000, "the Pixhawk, known at the PC");
        radio = new short[]{1700, 1500, 1500, 1600, 1000, 1000, 1000, 1000};
        startSticks();
        Waits.waitFor(() -> pi.sticks().frames() > 20, 5000, "the pilot's frames at the Pi");
        assertTrue(pc.sendFcCommand(FcCommand.mode(RoverRules.MODE_HOLD)));
        Thread.sleep(500);
        assertTrue(rover.overrides().isEmpty());
        assertTrue(rover.commands(176).isEmpty());
        assertEquals(0, rover.mode);
        assertTrue(pi.fcLink().refusedByLock() > 0);
        Waits.waitFor(() -> pc.getTelemetry().getLastCommandAck() != null && pc.getTelemetry().getLastCommandAck().result() == 2,
                3000, "the mode command answered DENIED");
    }
}
