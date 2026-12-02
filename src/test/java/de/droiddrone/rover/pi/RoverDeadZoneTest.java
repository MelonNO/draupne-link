package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.testing.Waits;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The channels' dead zones (RCn_DZ): travel starts at the zone's edge, after the arming rule, the limit and the interlock. */
class RoverDeadZoneTest {
    @TempDir
    Path state;
    private FakeArduRover rover;
    private RoverPi pi;
    private RawPc pc;

    @AfterEach
    void down() {
        if (pc != null) pc.close();
        if (pi != null) pi.close();
        if (rover != null) {
            assertEquals(0, rover.badStickFields.get());
            rover.close();
        }
    }

    /** The rule's own numbers: out = 1500 +/- (dz + |x| (span - dz) / span), span = limit % of 500. */
    @Test
    void theMapping() {
        // dz 0: unchanged
        assertEquals(1530, RoverSticks.deadZone(1530, 0, 200));
        // exactly centred stays exactly 1500, also within 2 us
        for (int dz : new int[]{0, 30}) for (int span : new int[]{25, 200, 500}) {
            assertEquals(1500, RoverSticks.deadZone(1500, dz, span));
            assertEquals(1502, RoverSticks.deadZone(1502, dz, span) == 1502 ? 1502 : -1);
            assertEquals(1498, RoverSticks.deadZone(1498, dz, span));
        }
        // limit 40 % (span 200), dz 30: the first step leaves the zone, the end stays the limit's end
        assertEquals(1500 + 30 + Math.round(3 * 170 / 200f), RoverSticks.deadZone(1503, 30, 200));
        assertEquals(1530 + Math.round(30 * 170 / 200f), RoverSticks.deadZone(1530, 30, 200), "a 15 % trigger at 40 %: past the zone");
        assertEquals(1700, RoverSticks.deadZone(1700, 30, 200), "full trigger at 40 %: the limit's end");
        assertEquals(1300, RoverSticks.deadZone(1300, 30, 200), "full reverse at 40 %");
        assertEquals(1500 - 30 - Math.round(100 * 170 / 200f), RoverSticks.deadZone(1400, 30, 200));
        // limit 100 % (span 500)
        assertEquals(2000, RoverSticks.deadZone(2000, 30, 500));
        assertEquals(1000, RoverSticks.deadZone(1000, 30, 500));
        assertEquals(1500 + 30 + Math.round(250 * 470 / 500f), RoverSticks.deadZone(1750, 30, 500));
        // limit 5 % (span 25, narrower than the zone): |x| past the edge
        assertEquals(1555, RoverSticks.deadZone(1525, 30, 25));
        assertEquals(1445, RoverSticks.deadZone(1475, 30, 25));
        assertEquals(1535, RoverSticks.deadZone(1505, 30, 25));
        // never beyond 1000..2000
        assertEquals(2000, RoverSticks.deadZone(2000, 200, 100));
        assertEquals(1000, RoverSticks.deadZone(1000, 200, 100));
    }

    private void up(float dzSteer, float dzThrottle, boolean steerReversed, boolean throttleReversed, int limit) throws Exception {
        rover = new FakeArduRover();
        if (!Float.isNaN(dzSteer)) rover.params.put("RC1_DZ", dzSteer);
        if (!Float.isNaN(dzThrottle)) rover.params.put("RC2_DZ", dzThrottle);
        rover.params.put("RC1_REVERSED", steerReversed ? 1f : 0f);
        rover.params.put("RC2_REVERSED", throttleReversed ? 1f : 0f);
        Files.writeString(state.resolve(RoverLock.FILE), "unlocked");
        Files.writeString(state.resolve(RoverPi.LIMIT_FILE), String.valueOf(limit));
        RoverPi.Options o = new RoverPi.Options();
        o.bind = InetAddress.getLoopbackAddress();
        o.allowAnyNetwork = true; // loopback: tests and the bench only
        o.port = 0;
        o.key = "k";
        o.stateDir = state;
        o.outputs = null;
        pi = new RoverPi(o, rover).start();
        Waits.waitFor(() -> pi.fcLink().alive() && pi.sticks().mapKnown(), 5000, "the map");
        pc = new RawPc(new InetSocketAddress(InetAddress.getLoopbackAddress(), pi.link().localPort()), InetAddress.getLoopbackAddress(), "k");
        long end = FcLink.now() + 5000;
        while (!pi.link().roverAware() && FcLink.now() < end) {
            if (!pi.link().inSession()) pc.connect();
            Thread.sleep(60);
            pc.hello(RoverWire.VERSION);
            Thread.sleep(60);
        }
        rover.armed = true;
        rover.heartbeat();
        Waits.waitFor(() -> pi.fcLink().armed(), 3000, "armed");
    }

    private int[] drive(int steer, int throttle) throws Exception {
        long end = FcLink.now() + 300;
        do {
            pc.sticks(steer, 1500, 1500, throttle, 1000);
            Thread.sleep(20);
        } while (FcLink.now() < end);
        Thread.sleep(60);
        int[] f = FakeArduRover.fields(rover.lastOverride());
        return new int[]{f[0], f[1]};
    }

    @Test
    void onTheWireBothSensesAfterTheLimit() throws Exception {
        up(30, 30, false, true, 40); // throttle reversed on the Pixhawk
        Waits.waitFor(() -> pi.fcLink().param("RC2_DZ") != null, 3000, "RC2_DZ read");
        int[] o = drive(1500, 1500);
        assertArrayEquals(new int[]{1500, 1500}, o, "exactly centred stays exactly 1500, mirrored or not");
        o = drive(1600, 1575); // steering 100 right, a 15 % trigger: 1530 after the 40 % limit
        assertEquals(1500 + 30 + Math.round(100 * 470 / 500f), o[0], "steering past its zone (span 500)");
        assertEquals(3000 - (1530 + Math.round(30 * 170 / 200f)), o[1], "throttle past its zone, then mirrored");
        o = drive(1000, 1000); // full left, full reverse
        assertEquals(1000, o[0]);
        assertEquals(3000 - 1300, o[1], "full reverse at 40 %: the limit's end, mirrored");
    }

    @Test
    void unknownDeadZonesNeverHoldTheSticksBack() throws Exception {
        up(Float.NaN, Float.NaN, true, false, 100);
        int[] o = drive(1600, 1600);
        assertEquals(1400, o[0], "steering mirrored, no zone known: as it was");
        assertEquals(1600, o[1]);
    }

    @Test
    void zeroZoneAndFivePercent() throws Exception {
        up(0, 30, false, false, 5);
        int[] o = drive(1600, 2000); // full trigger at 5 %: 1525 -> past the 30 us zone
        assertEquals(1600, o[0], "dz 0: unchanged");
        assertEquals(1555, o[1]);
        o = drive(1500, 1000);
        assertEquals(1445, o[1]);
    }

    @Test
    void theArmingRuleJudgesTheFramesOwnValues() {
        assertTrue(RoverRules.safeToArm(1500, 1500));
        assertFalse(RoverRules.safeToArm(1500, 1575), "a 15 % trigger: not centred, whatever the zone makes of it");
    }
}
