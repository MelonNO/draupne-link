package de.droiddrone.pc.gui;

import de.droiddrone.pc.fleet.VirtualFleet;

import java.net.InetSocketAddress;

/**
 * 2026-11-26 (Q-99 flyable demo, safety): DEMO's wedge and real drones kept apart. While the wedge is up this window's
 * fleet logic (FleetOps) stands on the wedge's made-up level ground; a real drone must never get a floor, route, return
 * height or rally point from it. So, while it is up: no link to a real drone or pilot PC is opened; the fleet logic gets
 * no address of a real phone (and its GroupLink drops anything to one); nothing it works out goes to a real flown drone.
 * And the wedge doesn't come up while a real link is open. The rules here, the window applies them.
 */
final class DemoGate {
    static final String NO_REAL_FLIGHT = "End DEMO to fly a real drone.", NO_REAL_WATCH = "End DEMO to watch a real PC.";
    /** The wedge card's line while a real link holds it back. */
    static final String REAL_LINKED = "A real drone is linked: END LINK, then RESTART.";
    /** ...and while the fleet logic has drones out (a group, a DISPATCH, a call): the gate would cut them off. */
    static final String FLEET_BUSY = "A group or launch is on: end it, then RESTART.";
    /** What the fleet logic's fly-outs and holds say for a real drone flown here meanwhile. */
    static final String NOT_WHILE_DEMO = "not while DEMO runs";

    private DemoGate() {
    }

    /** An address that is no virtual drone's (not loopback), read from the text alone. */
    static boolean real(String ip) {
        return ip != null && !ip.isBlank() && !VirtualFleet.isVirtual(ip);
    }

    /** CONNECT to this address now: null, or why not (the wedge up and the address real). */
    static String connectRefusal(boolean wedgeUp, String ip, boolean watch) {
        if (!wedgeUp || !real(ip)) return null;
        return watch ? NO_REAL_WATCH : NO_REAL_FLIGHT;
    }

    /**
     * Rover work (K): DEMO's vehicles are up - its wedge or its virtual rovers: the same gate for both, no link to a real
     * vehicle or PC meanwhile ({@link #connectRefusal}).
     */
    static boolean vehiclesUp(boolean wedgeUp, boolean roversUp) {
        return wedgeUp || roversUp;
    }

    /** A phone's address as the fleet logic may have it: none for a real one while the wedge is up. */
    static InetSocketAddress reach(boolean wedgeUp, InetSocketAddress a) {
        if (a == null || !wedgeUp) return a;
        return real(a.getHostString()) ? null : a;
    }
}
