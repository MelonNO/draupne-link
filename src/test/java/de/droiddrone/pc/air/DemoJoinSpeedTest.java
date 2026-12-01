package de.droiddrone.pc.air;

import de.droiddrone.pc.air.virt.VirtualAirspace;
import de.droiddrone.pc.air.virt.VirtualCopter;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-12-01 (Q-101; the pilot: "fast" - "In DEMO only, the reserves fly twice as fast (the rest as real)"): DEMO's CALL
 * RESERVE took 85 - 97 s to RESERVE ARRIVED, the real join. With DEMO's join speed (GroupController.DEMO_JOIN_SPEED) a
 * joining reserve's own speeds are doubled - the PC's orders for it, and its FC's limits while DEMO has it on its way in
 * (VirtualFleetPhone.reserveSpeed, here as WedgeDemo sets them) - and it is in its place far sooner, separation kept.
 * The drones in their places never fly faster than the real top; outside DEMO (1) nothing changes.
 */
class DemoJoinSpeedTest {
    /** What a join gave: seconds from the call to IN GROUP, the fastest a placed follower flew, the fastest the reserve flew. */
    private record Join(double seconds, double placedTop, double reserveTop, boolean apart, String said) {}

    /**
     * A wedge of two following its hovering lead, DEMO's way: a reserve on the ground 150 m south-west of the group (DEMO's
     * row by the launch point) called in. k: the join speed (1 as real; DEMO's 2) - the PC's, and the reserve's FC limits
     * on its way in, as VirtualFleetPhone has them then.
     */
    private static Join join(double k) {
        VirtualAirspace a = Groups.group(2, 101);
        a.reportEveryMs = 500; // as DEMO's phones report (VirtualFleetPhone): twice a second
        a.gc.setJoinSpeed(k);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, SeparationSuiteTest.leadAlt(a));
        a.run(10);
        double t0 = a.t();
        a.launchReserve("R0", -100, -110, 95);
        VirtualCopter r = a.copters.get("R0");
        double[] real = {r.maxSpeed, r.climb, r.descent, r.accel};
        double placedTop = 0, reserveTop = 0;
        boolean in = false;
        for (int s = 0; s < 6000 && !in; s++) {
            GroupController.Member m = a.gc.members().get("R0");
            boolean onItsWay = m == null || m.state() == GroupController.State.APPROACH; // launching, or joining (FleetOps.joining)
            double f = onItsWay ? k : 1;
            r.maxSpeed = real[0] * f;
            r.climb = real[1] * f;
            r.descent = real[2] * f;
            r.accel = real[3] * f * f;
            a.step();
            for (GroupController.Member o : a.gc.members().values()) {
                VirtualCopter c = a.copters.get(o.id);
                if (c == null) continue;
                double v = Math.hypot(c.ve, c.vn);
                if (o.id.equals("R0")) reserveTop = Math.max(reserveTop, v);
                else if (o.state() == GroupController.State.IN_CELL) placedTop = Math.max(placedTop, v);
            }
            in = a.events.stream().anyMatch(e -> e.contains("IN GROUP R0"));
        }
        assertTrue(in, "k " + k + ": in its place within 10 min - " + a.events);
        assertEquals(3, a.gc.placeOf("R0"), "k " + k + ": at the end");
        a.run(5);
        return new Join(a.t() - 5 - t0, placedTop, reserveTop, a.separated(), Groups.describe(a) + "\n" + a.events);
    }

    @Test
    void demosReserveJoinsTwiceAsFastTheRestAsReal() {
        Join real = join(1), demo = join(GroupController.DEMO_JOIN_SPEED);
        String said = String.format(java.util.Locale.ROOT, "in its place after %.0f s (DEMO) and %.0f s (as real); the reserve at up to"
                + " %.1f / %.1f m/s, the placed drones at up to %.1f / %.1f m/s", demo.seconds(), real.seconds(), demo.reserveTop(),
                real.reserveTop(), demo.placedTop(), real.placedTop());
        System.out.println("Q-101: " + said);
        assertTrue(real.apart(), "as real: " + real.said());
        assertTrue(demo.apart(), "DEMO: " + demo.said());
        assertTrue(demo.seconds() <= 0.65 * real.seconds(), "DEMO's join far sooner: " + said);
        assertTrue(demo.reserveTop() > 1.3 * real.reserveTop(), "the reserve flies faster: " + said);
        assertTrue(demo.placedTop() <= GroupController.TOP_MS + 0.5, "the placed drones never over the real top: " + said);
    }

    @Test
    void theJoinSpeedIsOneUnlessDemoSetsIt() {
        VirtualAirspace a = Groups.group(1, 3);
        assertEquals(1, a.gc.joinSpeed(), 0, "as real by default");
        a.gc.setJoinSpeed(0.5);
        assertEquals(1, a.gc.joinSpeed(), 0, "never slower than real");
        a.gc.setJoinSpeed(Double.NaN);
        assertEquals(1, a.gc.joinSpeed(), 0);
        a.gc.setJoinSpeed(GroupController.DEMO_JOIN_SPEED);
        assertEquals(2, a.gc.joinSpeed(), 0, "DEMO's: twice as fast");
    }
}
