package de.droiddrone.pc.launch;

import de.droiddrone.common.ArduLinkLossRule;
import de.droiddrone.common.launch.LaunchSequence;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static de.droiddrone.pc.launch.LaunchSequenceTest.order;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25 (test day, AG-PHONE): a reserve flown by hand after its climb - AUTOLAUNCH's HOLDING drone, a dispatched
 * drone at YOUR TURN - whose pilot's link then goes. Nothing ended the launch until the drone disarmed, so the phone's
 * ArduLinkLoss kept running the launch's rule for it (LOITER after 12 s of the commander's silence, RTL after 2 min)
 * in place of the pilot's (LOITER 1 s into the pilot's silence) - and the commander's TRACK, every 5 s to every phone,
 * kept that rule from ever acting: the drone flew on with the pilot's last sticks. A pilot's session after the climb
 * now hands the drone to the pilot's rules; the launch's state (what the PC shows) is left as it is.
 */
class ReservePilotedTest {
    /** ArduLinkLoss's choice each tick, as the phone makes it: the launch's rule while under way, else the pilot's. */
    static int phoneTick(LaunchSequence seq, ArduLinkLossRule launchRule, ArduLinkLossRule pilotRule, long now,
                         long commanderHeardAt, long pcHeardAt, boolean inSession) {
        if (!inSession && seq.underWay()) {
            boolean applies = LaunchSequence.launchRuleApplies(seq.state(), false);
            pilotRule.tick(now, now, true, 0, true, false); // stands aside
            return launchRule.tick(now, applies ? commanderHeardAt : now, true, 0, true, false);
        }
        return pilotRule.tick(now, pcHeardAt, true, 0, true, false);
    }

    @Test
    void aReserveFlownByHandHasThePilotsBrakeWhenItsPilotsLinkGoes() {
        LaunchSequenceTest.Phone p = ReserveJoinsTest.onTheWay(); // up, HOLDING at its approach layer
        assertTrue(p.seq.underWay());
        ArduLinkLossRule launchRule = new ArduLinkLossRule(LaunchSequence.LOST_BRAKE_AFTER_MS, LaunchSequence.LOST_HOME_AFTER_MS);
        ArduLinkLossRule pilotRule = new ArduLinkLossRule();
        long t0 = p.t, commander = t0, pc = 0;
        // the pilot connects and flies it for a minute (the phone's tick sees the session: LaunchRunner tells the sequence)
        for (long now = t0; now < t0 + 60_000; now += 100) {
            p.seq.piloted();
            pc = now;
            if ((now - t0) % 5000 == 0) commander = now; // TRACK
            assertEquals(ArduLinkLossRule.NONE, phoneTick(p.seq, launchRule, pilotRule, now, commander, pc, true));
        }
        assertFalse(p.seq.underWay(), "the pilot's now: the launch's rules stand aside");
        assertEquals(LaunchSequence.ON_THE_WAY, p.seq.state(), "the launch's state as it was (the PC's word for it)");
        // the pilot's link lost; the commander's TRACK still comes every 5 s
        long lost = pc, braked = -1;
        for (long now = lost + 100; now < lost + 15_000; now += 100) {
            if ((now - t0) % 5000 == 0) commander = now;
            int a = phoneTick(p.seq, launchRule, pilotRule, now, commander, lost, false);
            if (a == ArduLinkLossRule.BRAKE && braked < 0) braked = now;
        }
        assertTrue(braked >= lost + ArduLinkLossRule.BRAKE_AFTER_MS && braked <= lost + ArduLinkLossRule.BRAKE_AFTER_MS + 100,
                "LOITER 1 s into the pilot's silence (was: never, TRACK kept the launch's rule quiet): " + (braked - lost));
    }

    @Test
    void aSessionDuringTheClimbChangesNothingAndANewLaunchStartsUnpiloted() {
        LaunchSequenceTest.Phone c = new LaunchSequenceTest.Phone(LaunchChecksTest.mark());
        c.take(c.seq.order(order(7, 12), c.t));
        c.seq.fcReady(true);
        c.run(9000, false, null);
        assertEquals(LaunchSequence.CLIMBING, c.seq.state());
        c.seq.piloted();
        assertTrue(c.seq.underWay(), "the climb is the phone's own (AL-14), a session or not");
        c.run(40_000, false, null);
        assertEquals(LaunchSequence.ON_THE_WAY, c.seq.state());
        assertTrue(c.seq.underWay(), "the climb's session doesn't count: none since");
        c.seq.piloted();
        assertFalse(c.seq.underWay());
        // landed and disarmed, marked again, called again: a launch of its own, under way again
        LaunchSequenceTest.Phone n = ReserveJoinsTest.onTheWay();
        n.seq.piloted();
        n.armed = false;
        n.take(n.seq.tick(n.t + 50, LaunchChecksTest.level(), false, null));
        assertTrue(n.seq.finished(), "disarmed after its climb: the launch is over");
        n.seq.setMark(LaunchChecksTest.mark());
        n.t += 100_000;
        n.take(n.seq.order(order(7, 13), n.t));
        assertTrue(n.seq.underWay(), "a new call: the launch's own rules again");
        assertFalse(LaunchSequence.linkLossApplies(LaunchSequence.CLIMBING));
    }

    /** The phone's LaunchRunner tells the sequence of the session and asks it whether it is under way. */
    @Test
    void thePhoneTellsTheSequenceOfThePilotsSession() throws Exception {
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.exists(root.resolve("settings.gradle"))) root = root.getParent();
        String runner = Files.readString(root.resolve("flight-app/overlay/Flight/src/main/java/de/droiddrone/flight/LaunchRunner.java"),
                StandardCharsets.UTF_8).replaceAll("\\s+", " ");
        assertTrue(runner.contains("if (udp.inSession()) seq.piloted();"), "LaunchRunner.tick tells the sequence of a pilot's session");
        assertTrue(runner.contains("boolean underWay() { synchronized (seqLock) { return seq.underWay();"), "and asks it");
    }
}
