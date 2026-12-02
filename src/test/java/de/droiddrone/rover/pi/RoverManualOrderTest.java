package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.rover.RoverRules;
import de.droiddrone.testing.Waits;

import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The change into MANUAL in every order the pieces can come in: the Pi's own MANUAL (asked with the pilot's frames
 * centred) owes nothing whether its heartbeat comes before or after the off-centre frames; a change the Pi did not ask
 * for owes one centred frame. Each step is driven by hand (frames, heartbeats) - nothing waits on the wall clock but
 * the heartbeat reaching FcLink.
 */
class RoverManualOrderTest {
    @TempDir
    Path state;
    private FakeArduRover rover;
    private FcLink fc;
    private RoverSticks sticks;

    @BeforeEach
    void up() throws Exception {
        rover = new FakeArduRover();
        rover.heartbeatMs = 100_000; // heartbeats only when the test sends them (after the first)
        rover.mode = RoverRules.MODE_HOLD;
        rover.armed = true;
        RoverLock lock = new RoverLock(state);
        lock.set(false);
        fc = new FcLink(rover, lock).start();
        sticks = new RoverSticks(fc, new RoverLinkLoss(), 4);
        Waits.waitFor(() -> fc.alive() && sticks.mapKnown(), 5000, "the map");
        modeIs(RoverRules.MODE_HOLD);
    }

    @AfterEach
    void down() {
        fc.close();
        rover.close();
    }

    /** The Pixhawk's heartbeat with this mode, and FcLink has it. */
    private void modeIs(int mode) throws Exception {
        rover.mode = mode;
        rover.heartbeat();
        Waits.waitFor(() -> fc.mode() == mode && fc.armed(), 3000, "mode " + mode + " heard");
    }

    /** A pilot frame now, and the frame the Pi builds from it: {steering, throttle} as sent. */
    private int[] frame(int steer, int throttle) {
        long now = FcLink.now();
        short[] f = {(short) steer, 1500, 1500, (short) throttle, 1000, 1500, 1500, 1500};
        sticks.frame(f, f.length, now);
        synchronized (sticks) {
            int[] o = sticks.fields(now);
            return new int[]{o[0], o[1]};
        }
    }

    @Test
    void ownManualConfirmedBeforeTheOffCentreFrames() throws Exception {
        assertArrayEquals(new int[]{1500, 1500}, frame(1500, 1500), "HOLD: neutral");
        sticks.manualGranted(FcLink.now()); // the pilot's MANUAL forwarded (its frames centred)
        modeIs(RoverRules.MODE_MANUAL); // ack and heartbeat back before the pilot moves
        assertArrayEquals(new int[]{1700, 1650}, frame(1700, 1650));
        assertFalse(sticks.centreOwed());
    }

    @Test
    void offCentreFramesBeforeTheHeartbeatShowsTheOwnManual() throws Exception {
        frame(1500, 1500);
        sticks.manualGranted(FcLink.now());
        assertArrayEquals(new int[]{1500, 1500}, frame(1700, 1650), "still HOLD: neutral");
        modeIs(RoverRules.MODE_MANUAL); // the heartbeat comes after the pilot pushed the trigger
        assertArrayEquals(new int[]{1700, 1650}, frame(1700, 1650), "the Pi's own MANUAL owes nothing");
        assertFalse(sticks.centreOwed());
    }

    @Test
    void manualShownBeforeTheOwnCommandWentOut() throws Exception {
        frame(1500, 1500);
        modeIs(RoverRules.MODE_MANUAL); // MANUAL from somewhere else, just before the pilot's own GO
        assertArrayEquals(new int[]{1500, 1500}, frame(1700, 1650), "a change the Pi did not ask for: neutral");
        assertTrue(sticks.centreOwed());
        // the pilot's GO: allowed only with the frames centred - that centred frame pays what was owed
        assertArrayEquals(new int[]{1500, 1500}, frame(1500, 1500));
        sticks.manualGranted(FcLink.now());
        assertFalse(sticks.centreOwed());
        assertArrayEquals(new int[]{1700, 1650}, frame(1700, 1650));
    }

    @Test
    void aSecondManualWhileInManualChangesNothing() throws Exception {
        frame(1500, 1500);
        sticks.manualGranted(FcLink.now());
        modeIs(RoverRules.MODE_MANUAL);
        assertArrayEquals(new int[]{1700, 1650}, frame(1700, 1650));
        sticks.manualGranted(FcLink.now()); // the command's second copy
        modeIs(RoverRules.MODE_MANUAL);
        assertArrayEquals(new int[]{1650, 1600}, frame(1650, 1600));
        assertFalse(sticks.centreOwed());
    }

    @Test
    void aChangeThePiDidNotAskForOwesOneCentredFrame() throws Exception {
        frame(1500, 1500);
        modeIs(RoverRules.MODE_MANUAL);
        assertArrayEquals(new int[]{1500, 1500}, frame(1700, 1650));
        assertArrayEquals(new int[]{1500, 1500}, frame(1700, 1650), "still owed");
        frame(1500, 1500);
        assertArrayEquals(new int[]{1700, 1650}, frame(1700, 1650), "paid by one centred frame");
    }

    @Test
    void anOwnManualLongAgoCoversNoLaterChange() throws Exception {
        frame(1500, 1500);
        sticks.manualGranted(FcLink.now() - RoverSticks.MANUAL_GRANT_MS - 1); // refused or lost back then
        modeIs(RoverRules.MODE_MANUAL);
        assertArrayEquals(new int[]{1500, 1500}, frame(1700, 1650));
        assertTrue(sticks.centreOwed());
    }
}
