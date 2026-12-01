package de.droiddrone.pc.air;

import de.droiddrone.common.FleetStatus;
import de.droiddrone.common.group.FollowerBrain;
import de.droiddrone.common.group.GeoLocal;
import de.droiddrone.pc.air.virt.VirtualFleetPhone;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25 (test day, AG-FLEET): FOLLOW GROUP on the wire - the PC's GroupLink and virtual phones (the phone's fleet
 * role, kinematic copters) over UDP on loopback, the lead flown off east so the group follows. Names and places made up;
 * real time.
 */
class GroupLinkTestDayLoopbackTest {
    static final double LAT = 60.0, LON = 10.0, GROUND = 0;
    private final List<VirtualFleetPhone> phones = new ArrayList<>();
    private final List<String> events = new CopyOnWriteArrayList<>();
    private GroupLink link;

    @BeforeEach
    void open() throws Exception {
        link = new GroupLink("DD", new GroupLink.Listener() {
            public void event(String text) {
                events.add(text);
            }

            public void newLead(String drone) {
                events.add("NEW LEAD " + drone);
            }
        });
    }

    @AfterEach
    void close() {
        if (link != null) link.close();
        for (VirtualFleetPhone p : phones) p.close();
    }

    private VirtualFleetPhone phone(String id, double e, double n, double alt) throws Exception {
        VirtualFleetPhone p = new VirtualFleetPhone(id, LAT, LON, GROUND, e, n, alt, "DD");
        phones.add(p);
        link.phone(id, p.address());
        return p;
    }

    private double groupSpeed() {
        double[] c = link.centreNow();
        return c == null ? 0 : Math.hypot(c[2], c[3]);
    }

    private double groupEast() {
        double[] c = link.centreNow();
        return c == null ? Double.NaN : GeoLocal.east(LAT, LON, c[0], c[1]);
    }

    /** The lead and three followers formed (all tracked, with these too), then the lead flown off east. */
    private List<VirtualFleetPhone> formAndFollow(String... alsoTracked) throws Exception {
        VirtualFleetPhone lead = phone("Lead", 150, 0, 80);
        lead.copter.pilot(150, 0, 80);
        String[] names = {"F1", "F2", "F3"};
        double[][] at = {{-30, -30, 60}, {30, -30, 70}, {-30, 30, 80}};
        List<VirtualFleetPhone> followers = new ArrayList<>();
        for (int i = 0; i < names.length; i++) followers.add(phone(names[i], at[i][0], at[i][1], at[i][2]));
        List<String> all = new ArrayList<>(List.of(names));
        all.add("Lead");
        all.addAll(List.of(alsoTracked));
        link.track(all);
        long until = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < until && all.stream().anyMatch(d -> link.status(d) == null)) Thread.sleep(50);
        assertNull(link.form("Lead", List.of(names), GROUND), "formed");
        Thread.sleep(4000); // into their cells
        synchronized (lead.copter) {
            lead.copter.pilot(3000, 0, 80); // the pilot flies off east: the group follows
        }
        until = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < until && groupSpeed() < 3) Thread.sleep(100);
        assertTrue(groupSpeed() >= 3, "the group follows: " + groupSpeed() + " m/s " + events);
        return followers;
    }

    /**
     * AC-40: a follower that stops - its phone hears the PC no more (4G lost one way: its reports still come) and holds
     * in LOITER where it is - stops the whole group until it follows again. Before, the PC took every follower with a
     * fleet role for one following, whatever it did (HOLD too): the group flew on and left it behind.
     */
    @Test
    void aFollowerHoldingStopsTheGroup() throws Exception {
        List<VirtualFleetPhone> followers = formAndFollow();
        followers.get(0).deaf = true;
        long until = System.currentTimeMillis() + 4000;
        while (System.currentTimeMillis() < until) {
            FleetStatus s = link.status("F1");
            if (s != null && s.phase == FollowerBrain.HOLD) break;
            Thread.sleep(100);
        }
        assertEquals(FollowerBrain.HOLD, link.status("F1").phase, "F1 holds by itself, heard all the while");
        until = System.currentTimeMillis() + 8000;
        while (System.currentTimeMillis() < until && groupSpeed() > 0.5) Thread.sleep(100);
        assertTrue(groupSpeed() <= 0.5, "the group stops for it: " + groupSpeed() + " m/s " + events);
    }

    /**
     * FL-12: the group follows the lead over a drone standing on the ground (a reserve marked SAFE TO AUTOLAUNCH, a drone
     * landed) - far under its floor - and doesn't stop short of it. (A code review suspected it would: the link hands
     * every drone it has heard to the group as a column to keep off. It passes as it is.)
     */
    @Test
    void theGroupFollowsOverADroneOnTheGround() throws Exception {
        VirtualFleetPhone r = phone("R1", 300, 0, GROUND);
        r.landed();
        formAndFollow("R1");
        long until = System.currentTimeMillis() + 90_000;
        while (System.currentTimeMillis() < until && !(groupEast() > 420)) Thread.sleep(200);
        assertTrue(groupEast() > 420, "the group's centre past the drone on the ground: " + Math.round(groupEast()) + " m east " + events);
    }
}
