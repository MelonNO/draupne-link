package de.droiddrone.pc.gui;

import de.droiddrone.common.launch.LaunchSequence;
import de.droiddrone.common.launch.LaunchWire;
import de.droiddrone.common.launch.PreArmCheck;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 2 (2026-11-25, test day, AG-PHONE): the phone now says its launch's state every second while it runs, and for
 * 10 s after it ended (LaunchSequence.repeat) - one lost datagram no longer hides NOT LAUNCHED or LAUNCH FAILED (FA17).
 * The PC's side of it: a word of an earlier call, or of a mark the drone no longer holds, is old. Before, a repeated old
 * NOT LAUNCHED dropped the mark the pilot had just set again, and stopped a new call's order going (pending). Names
 * made up.
 */
class LaunchStatusRepeatTest {
    static LaunchWire.Status status(int callId, int markId, int state, int reason) {
        LaunchWire.Status s = new LaunchWire.Status();
        s.callId = callId;
        s.markId = markId;
        s.state = state;
        s.reason = reason;
        return s;
    }

    /** FleetOps with its reserve queue up (one CALL RESERVE made: an armed drone nobody pilots was called). */
    static FleetOps ops(List<String> log) {
        FleetOps f = new FleetOps(new FleetOps.Host() {
            public String flownPhone() {
                return "MobileLima";
            }

            public java.net.InetSocketAddress addressOf(String phone) {
                return null;
            }

            public String key() {
                return "DD";
            }

            public void log(String line) {
                log.add(line);
            }

            public void alert(String text) {
                log.add("! " + text);
            }

            public void flyNow(String phone) {
            }

            public double[] flownPosition() {
                return new double[]{61.19, 11.36};
            }

            public List<FleetOps.Airborne> airborne() {
                return List.of(new FleetOps.Airborne("MobileRomeo", 61.191, 11.36));
            }
        });
        f.callOne();
        return f;
    }

    static void onSwing(Runnable r) throws Exception {
        SwingUtilities.invokeAndWait(r);
    }

    @Test
    void aRepeatedOldNotLaunchedNeverDropsAFreshMark() throws Exception {
        List<String> log = new ArrayList<>();
        FleetOps f = ops(log);
        f.markForTests("MobileSierra", 5, 61.2, 11.4);
        f.orderSentForTests("MobileSierra", 7); // call 7, for mark 5
        LaunchWire.Status low = status(7, 5, LaunchSequence.NOT_LAUNCHED, PreArmCheck.LOW_BATTERY);
        onSwing(() -> f.launchStatusForTests("MobileSierra", low));
        assertFalse(f.isMarked("MobileSierra"), "NOT LAUNCHED: no longer marked here, as before");
        // the pilot marks it again (a new mark id) while its phone still says the old call's word
        f.markForTests("MobileSierra", 6, 61.2, 11.4);
        for (int i = 0; i < 3; i++) onSwing(() -> f.launchStatusForTests("MobileSierra", low));
        assertTrue(f.isMarked("MobileSierra"), "the fresh mark stays");
        // a new call went for the new mark: a word of the old call is old too, mark or not
        f.orderSentForTests("MobileSierra", 8);
        onSwing(() -> f.launchStatusForTests("MobileSierra", status(7, 6, LaunchSequence.NOT_LAUNCHED, PreArmCheck.LOW_BATTERY)));
        assertTrue(f.isMarked("MobileSierra"), "an earlier call's word changes nothing");
        // the new call's own NOT LAUNCHED counts, once and again (its repeats change nothing more)
        LaunchWire.Status now = status(8, 6, LaunchSequence.NOT_LAUNCHED, PreArmCheck.NO_GPS);
        onSwing(() -> f.launchStatusForTests("MobileSierra", now));
        assertFalse(f.isMarked("MobileSierra"));
        int alerts = (int) log.stream().filter(s -> s.contains("MobileSierra")).count();
        onSwing(() -> f.launchStatusForTests("MobileSierra", now));
        assertEquals(alerts, (int) log.stream().filter(s -> s.contains("MobileSierra")).count(), "a repeat says nothing new: " + log);
        f.close();
    }
}
