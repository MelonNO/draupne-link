package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_rc_channels_override;
import de.droiddrone.pc.rover.PadMapper;
import de.droiddrone.pc.rover.PadReading;
import de.droiddrone.pc.rover.PadState;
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

/**
 * Round 7, "Starting to reverse is too slow": nothing on OUR side starts reverse later or weaker than forwards. The PC's
 * pad mapping gives the mirror of RT for LT, also when one trigger is let go and the other pressed in the same poll; the
 * Pi sends the reverse value in its very next override (no ramp, no neutral in between, no "at rest" wait) and asks the
 * same share of ArduRover's range backwards as forwards - in MANUAL and SPEED, at the limits 15, 40 and 100 %, on the
 * real rover's RC2 range (1101 / 1500 / 1901, dead zone 30). The ramps that follow are ArduRover's (RoverReverseStartSitlTest).
 */
class RoverReverseStartTest {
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

    private void up() throws Exception {
        rover = new FakeArduRover();
        rover.params.put("RC1_DZ", 30f);
        rover.params.put("RC2_DZ", 30f);
        rover.params.put("RC2_MIN", 1101f);
        rover.params.put("RC2_MAX", 1901f);
        rover.params.put("RC2_TRIM", 1500f);
        Files.writeString(state.resolve(RoverPi.LIMIT_FILE), "40");
        RoverPi.Options o = new RoverPi.Options();
        o.bind = InetAddress.getLoopbackAddress();
        o.allowAnyNetwork = true; // loopback: tests only
        o.port = 0;
        o.key = "k";
        o.stateDir = state;
        o.outputs = null;
        pi = new RoverPi(o, rover).start();
        Waits.waitFor(() -> pi.fcLink().alive() && pi.sticks().mapKnown() && pi.fcLink().param("RC2_DZ") != null, 5000, "the map");
        pc = new RawPc(new InetSocketAddress(InetAddress.getLoopbackAddress(), pi.link().localPort()), InetAddress.getLoopbackAddress(), "k");
        long end = FcLink.now() + 5000;
        while (!pi.link().roverAware() && FcLink.now() < end) {
            if (!pi.link().inSession()) pc.connect();
            Thread.sleep(60);
            pc.hello(RoverWire.VERSION);
            Thread.sleep(60);
        }
        assertTrue(pi.link().roverAware(), "the PC's hello");
        rover.armed = true;
        rover.heartbeat();
        Waits.waitFor(() -> pi.fcLink().armed(), 3000, "armed");
    }

    /** The PC's frames at the app's pace (every 4 ms) for ms: steering centred, ARM on. */
    private void frames(int throttle, long ms) throws Exception {
        long end = FcLink.now() + ms;
        do {
            pc.sticks(1500, 1500, 1500, throttle, 2000);
            Thread.sleep(4);
        } while (FcLink.now() < end);
    }

    /** The throttle (channel 2) of every override written since t (FcLink's clock), as {time, value}. */
    private java.util.List<long[]> throttleSince(long t) {
        java.util.List<long[]> l = new java.util.ArrayList<>();
        for (int i = 0; i < rover.fromPi.size() && i < rover.fromPiAt.size(); i++) {
            MAVLinkPacket p = rover.fromPi.get(i);
            long at = rover.fromPiAt.get(i)[0];
            if (at < t || p.msgid != msg_rc_channels_override.MAVLINK_MSG_ID_RC_CHANNELS_OVERRIDE) continue;
            l.add(new long[]{at, new msg_rc_channels_override(p).chan2_raw});
        }
        return l;
    }

    /** ArduPilot's throttle input, percent, for an RC2 value on the real rover's range. */
    static double inputPct(long rc2) {
        if (rc2 > 1530) return 100.0 * (Math.min(1901, rc2) - 1530) / (1901 - 1530);
        if (rc2 < 1470) return -100.0 * (1470 - Math.max(1101, rc2)) / (1470 - 1101);
        return 0;
    }

    /** What one change of the PC's throttle gave: the first override that differs from before, and how late. */
    record Change(long firstUs, long lateMs, long settledUs, int between) {}

    /** From {@code from} (held 300 ms) to {@code to} in one frame; the overrides of the next 200 ms. */
    private Change change(int from, int to) throws Exception {
        frames(from, 300);
        long before = throttleSince(FcLink.now() - 60).stream().mapToLong(a -> a[1]).reduce((a, b) -> b).orElse(-1);
        long t = FcLink.now();
        frames(to, 200);
        java.util.List<long[]> after = throttleSince(t);
        assertFalse(after.isEmpty(), "overrides after the change");
        long settled = after.get(after.size() - 1)[1];
        long first = -1, late = -1;
        int between = 0;
        for (long[] a : after) {
            if (a[1] == before) continue;
            if (first < 0) {
                first = a[1];
                late = a[0] - t;
            }
            if (a[1] != settled) between++;
        }
        return new Change(first, late, settled, between);
    }

    @Test
    void thePiSendsReverseAtOnceAndAsFarAsForwardsInManualAndSpeed() throws Exception {
        up();
        for (int mode : new int[]{RoverRules.MODE_MANUAL, RoverRules.MODE_ACRO}) {
            rover.mode = mode;
            rover.heartbeat();
            Waits.waitFor(() -> pi.fcLink().mode() == mode, 3000, "mode " + mode);
            frames(1500, 300); // a centred frame after the change of mode (owed: the Pi did not ask it)
            // SPEED reads RC2's range when it first drives (RoverSticks.acroThrottle)
            Waits.waitFor(() -> pi.fcLink().param("RC2_MIN") != null && pi.fcLink().param("RC2_MAX") != null
                    && pi.fcLink().param("RC2_TRIM") != null, 3000, "RC2's range");
            for (int pct : new int[]{15, 40, 100}) {
                pi.sticks().limitPct(pct);
                String at = RoverRules.modeName(mode) + " " + pct + " %: ";
                Change fs = change(1500, 2000), rs = change(1500, 1000), ra = change(2000, 1000), fa = change(1000, 2000);
                System.out.println(at + "forwards from still " + fs + ", reverse from still " + rs + ", reverse after forwards "
                        + ra + ", forwards after reverse " + fa);
                for (Change c : new Change[]{fs, rs, ra, fa}) {
                    assertEquals(c.settledUs(), c.firstUs(), at + "the first override after the change carries the full value: " + c);
                    assertEquals(0, c.between(), at + "nothing between (no neutral, no ramp, no wait): " + c);
                    assertTrue(c.lateMs() >= 0 && c.lateMs() <= RoverSticks.MIN_GAP_MS + 25, at + "sent with the next frame: " + c);
                }
                assertEquals(rs.settledUs(), ra.settledUs(), at + "reverse after forwards = reverse from still");
                assertEquals(fs.settledUs(), fa.settledUs(), at + "forwards after reverse = forwards from still");
                assertTrue(fs.settledUs() > 1530 && rs.settledUs() < 1470, at + "both past ArduRover's dead zone: " + fs + " " + rs);
                assertEquals(inputPct(fs.settledUs()), -inputPct(rs.settledUs()), 1.0,
                        at + "the same share of ArduRover's range backwards as forwards: " + fs + " " + rs);
            }
        }
    }

    @Test
    void thePadGivesTheMirrorForLtAlsoWhenTheTriggersCrossInOnePoll() {
        PadMapper m = new PadMapper();
        for (PadMapper.Curves c : new PadMapper.Curves[]{PadMapper.Curves.STRAIGHT, new PadMapper.Curves(PadMapper.Curves.SOFT, 0)}) {
            m.curves(c);
            long now = 1000;
            m.next(PadState.rest(), now); // both triggers seen out
            for (float in : new float[]{0.1f, 0.3f, 0.5f, 0.8f, 1f}) {
                float axis = -1f + 2f * in;
                int fwd = m.next(PadState.rest().with(PadState.RIGHT_TRIGGER, axis), now += 4).throttleUs();
                PadReading crossed = m.next(PadState.rest().with(PadState.LEFT_TRIGGER, axis), now += 4); // RT out, LT in: one poll
                int rev = crossed.throttleUs();
                assertTrue(fwd > 1500 && rev < 1500, "trigger " + in + " (curve " + c.trigger() + "): " + fwd + " / " + rev);
                assertEquals(0, (fwd - 1500) + (rev - 1500), 1, "LT the mirror of RT, trigger " + in + ": " + fwd + " / " + rev);
                assertFalse(crossed.triggersReleased(), "the crossing poll is a pressed trigger, never 'released'");
            }
        }
    }
}
