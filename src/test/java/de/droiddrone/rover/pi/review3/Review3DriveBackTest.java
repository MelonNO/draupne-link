package de.droiddrone.rover.pi.review3;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.common.FcCommand;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.pi.RoverLinkLoss;
import de.droiddrone.rover.pi.RoverLinkLoss.Ask;
import de.droiddrone.testing.Waits;

import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Review 3 (independent safety review of the rover's Pi program, 2 Dec): the link-loss drive back must not start once
 * the pilot has switched it off, or after the pilot's own STOP. These tests FAIL on rover-int 132c2488: they prove
 * findings, they are not the fix.
 */
class Review3DriveBackTest {
    static final int MANUAL = RoverRules.MODE_MANUAL, HOLD = RoverRules.MODE_HOLD;
    static final long LAST = 10_000, LOST = LAST + RoverRules.LINK_LOST_MS;

    @TempDir
    Path state;
    private PiRig rig;

    @AfterEach
    void down() {
        if (rig != null) rig.close();
    }

    /**
     * RoverLinkLoss.step's own contract: waitS WAIT_NEVER = "never". The Pi passes drive.waitS() every tick, but once
     * HOLD is shown the class keeps the wait it had then (this.waitS) and never looks at the argument again: the pilot's
     * "driving back OFF" sent during the countdown is ignored and the rover drives off at the old wait's end.
     */
    @Test
    void drivingBackSwitchedOffDuringTheWaitStillDrivesBack() {
        RoverLinkLoss r = new RoverLinkLoss();
        assertEquals(Ask.HOLD, r.step(LOST, LAST, true, MANUAL, 30, false, () -> true, false));
        assertEquals(Ask.NONE, r.step(LOST + 100, LAST, true, HOLD, 30, false, () -> true, false));
        assertEquals(RoverDriveWire.PHASE_WAITING, r.phase());
        // 5 s into the wait the pilot switches driving back OFF: every tick from here says WAIT_NEVER
        Ask last = Ask.NONE;
        for (long t = LOST + 5000; t <= LOST + 100 + 31_000 && last == Ask.NONE; t += 20) {
            last = r.step(t, LAST, true, HOLD, RoverDriveWire.WAIT_NEVER, false, () -> true, false);
        }
        assertEquals(Ask.NONE, last, "driving back was switched OFF during the wait - yet the Pi asks " + last
                + " (phase " + r.phase() + ", drives back " + r.drivesBack() + ")");
    }

    /**
     * The whole Pi: the pilot's stick frames stop (dropped as late by PiLink's own lag cap, or the PC's stick source
     * stopped) while its commands still arrive. During the countdown the pilot switches driving back OFF (ROVER_SET 80 =
     * WAIT_NEVER, taken: drive().waitS() says so) and presses STOP (FcCommand MODE HOLD). The rover must stay in HOLD.
     */
    @Test
    void thePilotsOffAndStopDuringTheCountdownAreIgnored() throws Exception {
        rig = new PiRig().up(state, 5);
        rig.armedIn(MANUAL);
        Thread.sleep(300);
        rig.sending = false; // the frames stop; the session and its commands go on
        Waits.waitFor(() -> rig.fc.mode == HOLD, 3000, "the link-loss HOLD");
        Waits.waitFor(() -> rig.phase() == RoverDriveWire.PHASE_WAITING, 2000, "counting down");
        for (int i = 0; i < 3; i++) {
            rig.pc.set(RoverDriveWire.SET_LINKLOSS_WAIT, RoverDriveWire.WAIT_NEVER);
            rig.pc.raw(FcCommand.mode(HOLD));
            Thread.sleep(100);
        }
        Waits.waitFor(() -> rig.pi.drive().waitS() == RoverDriveWire.WAIT_NEVER, 2000, "the pilot's OFF taken");
        Thread.sleep(6500); // past the old 5 s wait
        assertEquals(0, rig.fc.modeAsks(RoverRules.MODE_SMART_RTL) + rig.fc.modeAsks(RoverRules.MODE_RTL),
                "driving back switched OFF and STOP pressed during the countdown, yet the Pi sent the rover off: mode now "
                        + RoverRules.modeName(rig.fc.mode) + ", phase " + rig.phase());
    }

    /**
     * SMART_RTL asked by the drive back; the pilot's STOP (HOLD) lands before the heartbeat ever shows SMART_RTL. 1.5 s
     * later the Pi takes the HOLD for "SMART_RTL refused" and asks RTL: the STOP is overridden.
     */
    @Test
    void aStopRightAfterTheDriveBackStartsIsOverriddenByRtl() throws Exception {
        rig = new PiRig().up(state, 5);
        rig.armedIn(MANUAL);
        Thread.sleep(300);
        rig.sending = false;
        Waits.waitFor(() -> rig.phase() == RoverDriveWire.PHASE_WAITING, 3000, "counting down");
        rig.fc.ignoreModes = true; // the next mode asked is acknowledged but not shown yet ...
        Waits.waitFor(() -> rig.fc.modeAsks(RoverRules.MODE_SMART_RTL) > 0, 8000, "the drive back asked");
        long holds = rig.fc.modeAsks(HOLD);
        rig.fc.ignoreModes = false;
        rig.pc.raw(FcCommand.mode(HOLD)); // ... and the pilot's STOP comes now
        rig.pc.raw(FcCommand.mode(HOLD));
        Waits.waitFor(() -> rig.fc.modeAsks(HOLD) > holds, 1000, "the STOP reached the Pixhawk");
        Thread.sleep(2500);
        assertEquals(0, rig.fc.modeAsks(RoverRules.MODE_RTL), "the pilot pressed STOP, yet the Pi asked RTL: mode now "
                + RoverRules.modeName(rig.fc.mode));
    }
}
