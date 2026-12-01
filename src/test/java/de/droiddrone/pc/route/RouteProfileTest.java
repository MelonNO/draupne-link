package de.droiddrone.pc.route;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** RT-7: the route profile's time and battery as the drones fly them. Made-up flat ground. */
class RouteProfileTest {
    /**
     * D10 (review 2026-11-25): the routes' speed cap is 25 m/s (WPNAV_SPEED, FleetSpeeds) - a 45-degree quad does about
     * 13 m/s (ArduPlan.LEAN_MAX_DEG). The time and battery were worked out at the cap: about twice too hopeful.
     */
    @Test
    void timeAndBatteryAtTheSpeedTheDroneFliesNotItsCap() throws Exception {
        double[] from = Ground.at(0, 0);
        RoutePlanner.Plan p = RoutePlanner.plan(Ground.route(new double[]{1000, 0}), from, false, Ground.flat(100),
                RoutePlanner.Limits.ARDUCOPTER_DEFAULT);
        RouteProfile pr = RouteProfile.of(p, RouteProfile.Battery.DEFAULT, null);
        assertEquals(1000 / 13.0, pr.outS(), 3, "1 km at about 13 m/s");
        assertEquals(pr.outS() * 100 / 23 / 60, pr.outPercent(), 1e-6, "the battery from that time");
        assertEquals(25, RoutePlanner.Limits.ARDUCOPTER_DEFAULT.cruiseMs(), 1e-9, "the grades keep the cap");
    }
}
