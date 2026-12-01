package de.droiddrone.pc.air;

import de.droiddrone.common.FleetStatus;
import de.droiddrone.common.group.GeoLocal;
import de.droiddrone.common.group.Traffic;
import de.droiddrone.common.group.FollowerBrain;
import de.droiddrone.pc.air.virt.VirtualCopter;
import de.droiddrone.pc.air.virt.VirtualFleetPhone;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Fleet PRD FD-1 / FL-1 / AC-37 on the wire: the PC's GroupLink and virtual phones (the phone's fleet role with a
 * kinematic copter) over real UDP on loopback - FOLLOW GROUP formed from where the drones are, every follower taking
 * its orders, separation kept all the while, and one follower cut off holding by itself while the rest go on. Places
 * and names are made up; real time, about 15 s.
 */
class GroupLinkLoopbackTest {
    static final double LAT = 60.0, LON = 10.0, GROUND = 0;
    private final List<VirtualFleetPhone> phones = new ArrayList<>();
    private GroupLink link;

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

    /** Formed, flown, apart: in the normal suite. */
    @Test
    void aGroupIsFormedAndFlownApart() throws Exception {
        flown(false);
    }

    /**
     * One follower cut off for 4 s while the group flies. Before the single drones' give-way (Orca, 2026-11-23) the pairs
     * came to 9.4 m sideways and 8.9 m in height here; with it, 3 of 3 runs kept apart.
     */
    @Test
    void aFollowerCutOffKeepsApart() throws Exception {
        flown(true);
    }

    /**
     * AC-13 (2026-11-25 WEDGE): a reserve whose approach layer would be over the ceiling is refused - never flown there.
     * Floor 60 m, two followers: the point at 70, rank 1 at 80, the over-layer at 90 under a 95 m ceiling; a reserve's
     * approach layer a step over that, at 100 m. Before, the window gave such a reserve the group's next layer all the same.
     */
    @Test
    void aReserveOverTheCeilingIsRefused() throws Exception {
        link = new GroupLink("DD", new GroupLink.Listener() {
            public void event(String text) {
            }

            public void newLead(String drone) {
            }
        });
        link.setParams(GroupDesign.with(AirParams.defaults(), 20, 10, 20, 120, 100, 60, 95));
        phone("Lead", 150, 0, 80).copter.pilot(150, 0, 80);
        phone("F1", -20, 0, 70);
        phone("F2", 20, 0, 80);
        List<String> all = List.of("Lead", "F1", "F2");
        link.track(all);
        long until = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < until && all.stream().anyMatch(d -> link.status(d) == null)) Thread.sleep(50);
        assertNull(link.form("Lead", List.of("F1", "F2"), GROUND), "formed");
        assertEquals(GROUND + 100, link.nextApproachAlt(), 1e-9, "the next approach layer at 100 m");
        assertFalse(link.addReserve("R1", 80, Double.NaN, 0), "over the 95 m ceiling: refused");
        assertFalse(link.members().contains("R1"), "and not taken: " + link.members());
        assertTrue(link.addReserve("R2", 80, GROUND + 95, 0), "a layer given (checked where given out): taken");
        assertTrue(link.members().contains("R2"), link.members().toString());
    }

    /**
     * F-169 (2026-11-25): FOLLOW GROUP lays the rally points' line from where the lead is - no follower's rally point
     * within two protection radii of that spot. Before, the point's was the spot itself: cut off, it came home and down
     * where the lead may still hover.
     */
    @Test
    void followGroupGivesNoRallyPointUnderTheLead() throws Exception {
        link = new GroupLink("DD", new GroupLink.Listener() {
            public void event(String text) {
            }

            public void newLead(String drone) {
            }
        });
        VirtualFleetPhone lead = phone("Lead", 0, 110, 100);
        synchronized (lead.copter) {
            lead.copter.pilot(0, 110, 100);
        }
        String[] names = {"F1", "F2", "F3", "F4"};
        double[][] at = {{-30, -30, 60}, {30, -30, 70}, {-30, 30, 80}, {30, 30, 90}};
        for (int i = 0; i < names.length; i++) phone(names[i], at[i][0], at[i][1], at[i][2]);
        List<String> all = new ArrayList<>(List.of(names));
        all.add("Lead");
        link.track(all);
        long until = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < until && all.stream().anyMatch(d -> link.status(d) == null)) Thread.sleep(50);
        assertNull(link.form("Lead", List.of(names), GROUND), "formed");
        until = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < until && link.followerRallies().size() < names.length) Thread.sleep(50);
        assertEquals(names.length, link.followerRallies().size(), "every follower's rally point");
        FleetStatus ls = link.status("Lead");
        double need = 2 * AirParams.defaults().radiusM();
        for (var e : link.followerRallies().entrySet()) {
            double d = GeoLocal.distance(ls.lat, ls.lon, e.getValue()[0], e.getValue()[1]);
            assertTrue(d >= need - 0.5, e.getKey() + "'s rally point " + d + " m from where the lead was at FOLLOW GROUP");
        }
    }

    /**
     * F-171 (2026-11-25, the pilot's Q-62: "keep: it goes home; the group lets it go"): ArduPilot takes the follower in
     * place 2 home by itself (its fence, a failsafe: fcRtl) while the group follows its lead. The group lets it go: said
     * once, no more GROUP orders, never a CLEAR, its RTL kept to the end; the wave fills place 2; nobody comes within 8 m
     * sideways and 8 m in height of anybody (its climb too); it stays on the lead's and the others' TRAFFIC; the group
     * goes on with the lead. Before, its orders went on, its place stayed held and the group slowed as it drifted off.
     */
    @Test
    void aFollowerOnArduPilotsOwnWayHomeIsLetGo() throws Exception {
        List<String> events = new CopyOnWriteArrayList<>();
        link = new GroupLink("DD", new GroupLink.Listener() {
            public void event(String text) {
                events.add(text);
            }

            public void newLead(String drone) {
                events.add("NEW LEAD " + drone);
            }
        });
        AirParams p = AirParams.defaults();
        VirtualFleetPhone lead = phone("Lead", 120, 0, 100);
        synchronized (lead.copter) {
            lead.copter.pilot(120, 0, 100);
        }
        String[] names = {"F1", "F2", "F3", "F4", "F5"};
        double[][] at = {{-30, -30, 60}, {30, -30, 70}, {-30, 30, 80}, {30, 30, 90}, {0, -45, 75}};
        List<VirtualFleetPhone> followers = new ArrayList<>();
        for (int i = 0; i < names.length; i++) followers.add(phone(names[i], at[i][0], at[i][1], at[i][2]));
        List<String> all = new ArrayList<>(List.of(names));
        all.add("Lead");
        link.track(all);
        long until = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < until && all.stream().anyMatch(d -> link.status(d) == null)) Thread.sleep(50);
        assertNull(link.form("Lead", List.of(names), GROUND), "formed");
        // the lead flies north at 4 m/s from the start: the group catches up and follows
        long start = System.currentTimeMillis();
        Runnable flyLead = () -> {
            double t = (System.currentTimeMillis() - start) / 1000.0;
            synchronized (lead.copter) {
                lead.copter.pilot(120, 4 * t, 100);
            }
        };
        until = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < until && !Arrays.stream(names).allMatch(d -> link.memberState(d) == GroupController.State.IN_CELL)) {
            flyLead.run();
            Thread.sleep(100);
        }
        for (String d : names) assertEquals(GroupController.State.IN_CELL, link.memberState(d), d + " in its place: " + events);
        for (int i = 0; i < 30; i++) { // following
            flyLead.run();
            Thread.sleep(100);
        }
        String two;
        synchronized (link) {
            two = Arrays.stream(names).filter(d -> link.controller().placeOf(d) == 2).findFirst().orElse(null);
        }
        assertNotNull(two, "a follower in place 2");
        VirtualFleetPhone home = followers.get(Arrays.asList(names).indexOf(two));
        double[] c0 = link.centreNow(), l0 = lead.latLon();
        home.fcRtl(); // ArduPilot's own RTL (its fence): the phone asked none
        long letGoAt = -1;
        int ordersThen = -1;
        boolean leadHasIt = false, othersHaveIt = false, filled = false;
        double worst = Double.MAX_VALUE;
        String worstPair = "";
        long end = System.currentTimeMillis() + 40_000;
        while (System.currentTimeMillis() < end) {
            flyLead.run();
            long now = System.currentTimeMillis();
            if (letGoAt < 0 && events.contains("ON ITS WAY HOME " + two)) letGoAt = now;
            if (letGoAt > 0 && ordersThen < 0 && now - letGoAt > 600) ordersThen = home.groupOrders.get(); // what was on the way
            int mode = home.fcMode();
            assertTrue(mode == RTL || mode == LAND, "its RTL kept: mode " + mode);
            for (int i = 0; i < phones.size(); i++) { // the protection: 8 m sideways and 8 m in height (Q-57)
                for (int j = i + 1; j < phones.size(); j++) {
                    VirtualCopter a = phones.get(i).copter, b = phones.get(j).copter;
                    if (a.landed || b.landed) continue;
                    double h = Math.hypot(a.e - b.e, a.n - b.n), v = Math.abs(a.u - b.u);
                    double s = Math.max(h / p.radiusM(), v / p.vertM());
                    if (s < worst) {
                        worst = s;
                        worstPair = a.id + "-" + b.id + " " + Math.round(h * 10) / 10.0 + " m / " + Math.round(v * 10) / 10.0 + " m";
                    }
                }
            }
            if (!home.copter.landed && now - letGoAt > 1500 && letGoAt > 0) {
                leadHasIt |= has(lead, two, home);
                othersHaveIt |= has(followers.get(Arrays.asList(names).indexOf(two) == 0 ? 1 : 0), two, home);
            }
            synchronized (link) {
                for (String d : names) {
                    if (!d.equals(two) && link.controller().placeOf(d) == 2 && link.controller().members().get(d).state() == GroupController.State.IN_CELL) filled = true;
                }
            }
            Thread.sleep(100);
        }
        assertTrue(letGoAt > 0, "let go: " + events);
        assertEquals(1, events.stream().filter(e -> e.equals("ON ITS WAY HOME " + two)).count(), "said once: " + events);
        assertFalse(link.members().contains(two), "no member any more: " + link.members());
        assertEquals(ordersThen, home.groupOrders.get(), "no GROUP orders after it was let go");
        assertEquals(0, home.clears.get(), "never a CLEAR");
        assertTrue(filled, "the wave filled place 2: " + events);
        assertTrue(worst >= 1, "nobody inside the protection: " + worstPair);
        assertTrue(leadHasIt, "on the lead's TRAFFIC, where it is");
        assertTrue(othersHaveIt, "on the others' TRAFFIC");
        assertTrue(events.stream().noneMatch(e -> e.startsWith("Group: ")), "the tick never throws: " + events);
        // the group went on with its lead: no stop for it (AC-40)
        double[] c1 = link.centreNow(), l1 = lead.latLon();
        double went = GeoLocal.distance(c0[0], c0[1], c1[0], c1[1]), leadWent = GeoLocal.distance(l0[0], l0[1], l1[0], l1[1]);
        assertTrue(went >= 0.5 * leadWent, "the group followed: " + went + " m, the lead " + leadWent + " m");
    }

    private static final int RTL = 6, LAND = 9;

    /** The drone's TRAFFIC has this one, heard (not predicted), within 15 m of where it is. */
    private static boolean has(VirtualFleetPhone to, String id, VirtualFleetPhone it) {
        Traffic t = to.traffic;
        if (t == null) return false;
        long a = Traffic.address(id);
        Traffic.Entry e = t.entries.stream().filter(x -> x.address == a).findFirst().orElse(null);
        if (e == null || (e.flags & Traffic.PREDICTED) != 0) return false;
        double[] ll = it.latLon();
        return Math.hypot(GeoLocal.east(ll[0], ll[1], e.lat, e.lon), GeoLocal.north(ll[0], ll[1], e.lat, e.lon)) < 15;
    }

    /**
     * 2026-11-30: in its place for the cut - within this of it sideways and in height (the controller's own band is 2 m
     * and 1.5 m on reports up to half a second old; at 6 m/s that is 3 m).
     */
    static final double IN_PLACE_M = 3;

    private void flown(boolean cutOne) throws Exception {
        List<String> events = new CopyOnWriteArrayList<>();
        link = new GroupLink("DD", new GroupLink.Listener() {
            public void event(String text) {
                events.add(text);
            }

            public void newLead(String drone) {
                events.add("NEW LEAD " + drone);
            }
        });
        VirtualFleetPhone lead = phone("Lead", 150, 0, 80);
        lead.copter.pilot(150, 0, 80);
        List<VirtualFleetPhone> followers = new ArrayList<>();
        String[] names = {"F1", "F2", "F3", "F4"};
        double[][] at = {{-30, -30, 60}, {30, -30, 70}, {-30, 30, 80}, {30, 30, 90}};
        for (int i = 0; i < names.length; i++) followers.add(phone(names[i], at[i][0], at[i][1], at[i][2]));
        List<String> all = new ArrayList<>(List.of(names));
        all.add("Lead");
        link.track(all);
        long until = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < until && all.stream().anyMatch(d -> link.status(d) == null)) Thread.sleep(50);
        for (String d : all) assertNotNull(link.status(d), d + " reported");

        assertNull(link.form("Lead", List.of(names), GROUND), "formed");
        GroupLink.Picture pic = link.picture(); // G4: what the map draws
        // 2026-11-25 WEDGE: the hull round its places and shafts, turned with it; the zones measured from that hull
        assertTrue(pic.hull().size() >= 3, "a polygon: " + pic.hull().size());
        assertTrue(pic.outsideM(pic.lat(), pic.lon()) <= 0, "its centre inside its hull");
        assertTrue(pic.keepOutM() > 0 && pic.leashM() > pic.keepOutM());
        assertEquals(4, pic.followers());
        assertEquals("Lead", pic.lead());
        double closest = Double.MAX_VALUE;
        long end = System.currentTimeMillis() + 8000;
        while (System.currentTimeMillis() < end) {
            closest = Math.min(closest, closestBreach(phones));
            Thread.sleep(100);
        }
        for (VirtualFleetPhone f : followers) assertTrue(f.isFollower(), "a follower now: " + f.copter.id);
        assertTrue(closest > 0, "no pair inside 10 m sideways and 10 m in height: " + closest);
        assertTrue(events.stream().anyMatch(e -> e.startsWith("FOLLOW GROUP")), events.toString());
        assertTrue(events.stream().noneMatch(e -> e.startsWith("Group: ")), "the tick never throws: " + events);
        trafficToEveryDrone(lead, followers);
        if (!cutOne) return;

        // 2026-11-30 (Q-98's follow-up; the suite's red, 19.3 m): F2 is cut while it flies in its place with the group at a
        // steady 6 m/s - the case this check can hold for. The PC has a cut-off follower where it comes to rest (LINK
        // LOST: its last report carried on for its phone's 1 s of silence, then braking at 3 m/s/s - AC-11's target from
        // then on), so while it still flies on and brakes it is ahead of it by what is left of that: 6 + 3 m at 6 m/s (its
        // braking way, half a second's flight after its last report), 16 m at 10 m/s. Before, F2 was cut at a fixed
        // 10.6 s after FOLLOW GROUP formed round drones 50 - 64 m from their places: still closing on its place at 6 -
        // 10 m/s, speeding up (reported 6.7 m/s, asked 13) or braking (10, asked 6.5), its rest 4 - 8 m off the PC's. With
        // the model flying GUIDED at the velocity asked (VirtualCopter, Q-98) 3 runs of 4 came to 15.2 - 16.4 m with no
        // load (6 % fast before: 10 - 12 m). Now the lead flies on at 6 m/s and F2 is cut once every follower has flown
        // 2 s in its place with the group at 3 - 7.5 m/s: in the model 14 - 18 s after the lead set off (40 s allowed).
        // The check itself is as it was
        synchronized (lead.copter) {
            lead.copter.pilotSpeed = 6;
            lead.copter.pilot(2150, 0, 80);
        }
        long steadySince = -1, steadyBy = System.currentTimeMillis() + 40_000;
        while (System.currentTimeMillis() < steadyBy && (steadySince < 0 || System.currentTimeMillis() - steadySince < 2000)) {
            closest = Math.min(closest, closestBreach(phones));
            boolean inPlaces = true;
            double groupMs;
            synchronized (link) { // the tick's lock: the controller as one tick left it
                GroupController g = link.controller();
                groupMs = g.velocity().length();
                for (VirtualFleetPhone f : followers) {
                    double[] place = g.cellPlace(f.copter.id);
                    inPlaces &= place != null && Math.hypot(f.copter.e - place[0], f.copter.n - place[1]) < IN_PLACE_M
                            && Math.abs(f.copter.u - place[2]) < IN_PLACE_M;
                }
            }
            if (inPlaces && groupMs > 3 && groupMs < 7.5) {
                if (steadySince < 0) steadySince = System.currentTimeMillis();
            } else {
                steadySince = -1;
            }
            Thread.sleep(100);
        }
        assertTrue(steadySince > 0 && System.currentTimeMillis() - steadySince >= 2000,
                "the group follows its lead at its 6 m/s, every follower in its place: " + events);

        // F2 cut off: it holds by itself (its brain's HOLD), the others carry on following
        VirtualFleetPhone cut = followers.get(1);
        cut.setLink(false);
        end = System.currentTimeMillis() + 4000;
        long f2 = Traffic.address("F2");
        boolean predicted = false, alwaysThere = true;
        double worstH = 0;
        long cutAt = System.currentTimeMillis();
        while (System.currentTimeMillis() < end) {
            closest = Math.min(closest, closestBreach(phones));
            Traffic t = lead.traffic;
            Traffic.Entry e = t == null ? null : t.entries.stream().filter(x -> x.address == f2).findFirst().orElse(null);
            if (System.currentTimeMillis() - cutAt > 1200) alwaysThere &= e != null; // the TRAFFIC sent once a second
            if (e != null && (e.flags & Traffic.PREDICTED) != 0) {
                predicted = true;
                double[] ll = cut.latLon();
                double h = Math.hypot(GeoLocal.east(ll[0], ll[1], e.lat, e.lon), GeoLocal.north(ll[0], ll[1], e.lat, e.lon));
                worstH = Math.max(worstH, h);
                assertTrue(h < 15, "AC-11: the cut-off one where its plan has it, " + h + " m off");
            }
            Thread.sleep(100);
        }
        assertTrue(alwaysThere, "AC-11: the cut-off follower stays on the lead's ADS-B");
        assertTrue(predicted, "AC-11: sent where its exit plan has it (PREDICTED) while unheard");
        System.out.printf(java.util.Locale.ROOT, "AC-11: the cut-off one %.1f m from where the PC had it at most%n", worstH);
        cut.setLink(true);
        Thread.sleep(1500);
        FleetStatus s = link.status("F2");
        assertNotNull(s);
        assertTrue(s.phase == FollowerBrain.HOLD || s.phase == FollowerBrain.NORMAL, "held, then back with the group: phase " + s.phase);
        assertTrue(closest > 0, "separation kept through the cut: " + closest);
        assertTrue(events.stream().anyMatch(e -> e.startsWith("FOLLOW GROUP")), events.toString());
    }

    /**
     * FD-8 / AC-11: the lead and each follower get TRAFFIC about once a second - every other drone of the group, never
     * itself, each where its copter is (within what a second's flight and the report's rounding allow).
     */
    private void trafficToEveryDrone(VirtualFleetPhone lead, List<VirtualFleetPhone> followers) throws Exception {
        List<VirtualFleetPhone> all = new ArrayList<>(followers);
        all.add(lead);
        int[] before = all.stream().mapToInt(p -> p.trafficCount.get()).toArray();
        Thread.sleep(2600);
        for (int i = 0; i < all.size(); i++) {
            VirtualFleetPhone p = all.get(i);
            int got = p.trafficCount.get() - before[i];
            assertTrue(got >= 2 && got <= 4, p.copter.id + ": TRAFFIC once a second, " + got + " in 2.6 s");
            Traffic t = p.traffic;
            assertNotNull(t, p.copter.id);
            assertEquals(all.size() - 1, t.entries.size(), p.copter.id + ": every other drone");
            for (VirtualFleetPhone o : all) {
                long a = Traffic.address(o.copter.id);
                Traffic.Entry e = t.entries.stream().filter(x -> x.address == a).findFirst().orElse(null);
                if (o == p) {
                    assertNull(e, p.copter.id + " never gets itself");
                    continue;
                }
                assertNotNull(e, p.copter.id + " gets " + o.copter.id);
                double[] ll = o.latLon();
                double h = Math.hypot(GeoLocal.east(ll[0], ll[1], e.lat, e.lon), GeoLocal.north(ll[0], ll[1], e.lat, e.lon));
                assertTrue(h < 15, o.copter.id + " for " + p.copter.id + ": " + h + " m off");
                assertTrue(Math.abs(e.altAmsl - o.copter.u) < 8, o.copter.id + " height: " + e.altAmsl + " vs " + o.copter.u);
                assertEquals(0, e.flags & Traffic.PREDICTED, "heard, so not predicted");
            }
        }
    }

    /**
     * The smallest margin of any pair against the separation rule: positive while every pair is at least 10 m apart
     * sideways or 10 m apart in height (less 0.5 m for the stacked columns, as the suite allows), negative inside both.
     */
    static double closestBreach(List<VirtualFleetPhone> ps) {
        double worst = Double.MAX_VALUE;
        for (int i = 0; i < ps.size(); i++) {
            for (int j = i + 1; j < ps.size(); j++) {
                var a = ps.get(i).copter;
                var b = ps.get(j).copter;
                double h = Math.hypot(a.e - b.e, a.n - b.n), v = Math.abs(a.u - b.u);
                double margin = Math.max(h - 10, v - 9.5);
                worst = Math.min(worst, margin);
            }
        }
        return worst;
    }
}
