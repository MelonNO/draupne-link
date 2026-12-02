package de.droiddrone.pc;

import de.droiddrone.pc.ControlLink.Tier;
import de.droiddrone.pc.ControlLink.VideoMode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A ground vehicle's video tiers (the coordinator's decision, 2 Dec): a rover on mobile data sits behind the operator's
 * address translation, so Tailscale's relay is its normal path - it carried the camera's 720p H.265 at full rate with
 * nothing lost. For a rover the relay alone never means bad coverage mode; what is measured does: stalls, lost or
 * damaged frames, a low bitrate when one is reported. Drones keep the relay rule (TierPolicyTest, unchanged).
 */
class RoverTierPolicyTest {
    static final int TOP = 4_000_000;
    static final long TICK = 50;
    final TierPolicy p = new TierPolicy();
    long now = 100_000;

    /** The rover's Pi reports no bitrate (0): only the link's own measures count. */
    static TierPolicy.Link link(boolean relayed, long sincePongMs, double frameLoss) {
        return new TierPolicy.Link(sincePongMs, 0, TOP, relayed, false, 0.2, false, frameLoss);
    }

    Tier run(long ms, TierPolicy.Link l) {
        for (long end = now + ms; now < end; now += TICK) p.tick(now, VideoMode.AUTO, l);
        return p.tier();
    }

    void stalls(int n, boolean relayed) {
        for (int i = 0; i < n; i++) {
            p.tick(now, VideoMode.AUTO, link(relayed, TierPolicy.STALL_EVENT_MS + 1, 0));
            now += TICK;
            p.tick(now, VideoMode.AUTO, link(relayed, 20, 0));
            now += TICK;
        }
    }

    @Test
    void aRoverOverTheRelayWithACleanLinkKeepsTheCamerasOwnStream() {
        p.groundVehicle(true);
        p.sessionStart(now, VideoMode.AUTO);
        assertEquals(Tier.NORMAL, run(120_000, link(true, 20, 0)), "relayed, clean: two minutes and still the normal picture");
    }

    @Test
    void aDroneOverTheRelayStillGoesToBadCoverageMode() {
        p.sessionStart(now, VideoMode.AUTO);
        assertEquals(Tier.ROBUST, run(2 * TICK, link(true, 20, 0)), "drones unchanged");
        TierPolicy q = new TierPolicy();
        q.groundVehicle(false);
        q.sessionStart(now, VideoMode.AUTO);
        assertNotNull(q.tick(now, VideoMode.AUTO, link(true, 20, 0)));
        assertEquals(Tier.ROBUST, q.tier());
    }

    @Test
    void measuredLossSendsARoverToTheSmallStreamOnEitherPath() {
        for (boolean relayed : new boolean[]{true, false}) {
            TierPolicy fresh = new TierPolicy();
            fresh.groundVehicle(true);
            fresh.sessionStart(now, VideoMode.AUTO);
            long t = now;
            Tier tier = Tier.NORMAL;
            for (long end = t + TierPolicy.LOSSY_AFTER_MS + 2 * TICK; t < end; t += TICK) {
                fresh.tick(t, VideoMode.AUTO, link(relayed, 20, 0.25));
                tier = fresh.tier();
            }
            assertEquals(Tier.ROBUST, tier, (relayed ? "relayed" : "direct") + ", 25 % of frames damaged for 5 s");
        }
    }

    @Test
    void stallsSendARoverToTheSmallStreamAndCalmBringsItBack() {
        p.groundVehicle(true);
        p.sessionStart(now, VideoMode.AUTO);
        run(1000, link(true, 20, 0));
        stalls(TierPolicy.STALLS_FOR_ROBUST, true);
        assertEquals(Tier.ROBUST, p.tier(), "three stalls in 30 s");
        assertEquals(Tier.ROBUST, run(TierPolicy.ROBUST_HOLD_MS - 1000, link(true, 20, 0)), "held while the calm is short");
        assertEquals(Tier.NORMAL, run(2000, link(true, 20, 0)), "relayed but calm for the hold: back to the camera's own stream");
    }

    @Test
    void lossThatGoesOnKeepsTheSmallStreamAndItsEndBringsTheCameraBack() {
        p.groundVehicle(true);
        p.sessionStart(now, VideoMode.AUTO);
        assertEquals(Tier.ROBUST, run(TierPolicy.LOSSY_AFTER_MS + 2 * TICK, link(true, 20, 0.3)));
        assertEquals(Tier.ROBUST, run(TierPolicy.ROBUST_HOLD_MS * 2, link(true, 20, 0.3)), "still losing: held");
        assertEquals(Tier.NORMAL, run(TierPolicy.ROBUST_HOLD_MS + 2 * TICK, link(true, 20, 0)), "clean for the hold: back");
    }

    @Test
    void aChosenTierHoldsForARoverToo() {
        p.groundVehicle(true);
        p.sessionStart(now, VideoMode.ROBUST);
        for (long end = now + 30_000; now < end; now += TICK) p.tick(now, VideoMode.ROBUST, link(true, 20, 0));
        assertEquals(Tier.ROBUST, p.tier(), "VIDEO > ROBUST chosen: held whatever the link");
    }
}
