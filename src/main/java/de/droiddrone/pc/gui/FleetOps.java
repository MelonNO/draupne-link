package de.droiddrone.pc.gui;

import de.droiddrone.common.FleetStatus;
import de.droiddrone.pc.FleetSwitches;
import de.droiddrone.pc.air.GroupLink;

import javax.swing.JMenuItem;
import javax.swing.SwingUtilities;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Fleet PRD G1, FL-1, FL-6, FL-14, GU-2, GU-6 in the window: FOLLOW GROUP from the FLEET rows' and the map's right-click
 * menu - the drone this PC flies is the lead; drones added there follow it - DISCARD LEAD from the radio's switch (the
 * new lead connected at once: the pilot's sticks go to it), the floor -/+ 5 m, the group's events in the log, the
 * critical ones with the alert sound. One group at a time.
 */
final class FleetOps {
    static final double FLOOR_STEP_M = 5, FLOOR_MIN_M = 10, FLOOR_WARN_M = 120;

    /** What it needs of the window. */
    interface Host {
        /** The phone this PC flies now (an ArduPilot drone's), or null. */
        String flownPhone();

        /**
         * 2026-11-27 Q-99 demo, shared world (the pilot's window, 07:52: "CALL RESERVE: no group, and no drone flown here
         * with a known place." while MobileWhiskey, a Betaflight drone with its GPS, was flown): the drone this PC flies now
         * whatever its flight controller, or null - for CALL RESERVE's why (only an ArduPilot drone leads a group: its
         * phone's fleet reports are what the group follows) and never to be called itself. Default: the ArduPilot one.
         */
        default String flownAny() {
            return flownPhone();
        }

        /** The drone this PC flies says ARMED now (DISCARD LEAD without a group). */
        default boolean flownArmed() {
            return false;
        }

        /** F-197: a drone is flown here (the pilot's link) whose flight controller isn't identified yet. */
        default boolean flownNotKnownYet() {
            return false;
        }

        /**
         * 2026-11-30 F-239: this PC's own link to the drone's phone - {ms since its phone took the link's Config, ms since
         * its FC's data last came on it (Long.MAX_VALUE: none yet)}; null: no link to it here, or its FC isn't ArduPilot.
         */
        default long[] fcLinkAges(String phone) {
            return null;
        }

        /**
         * The drone this PC flies: up to heightM over its home where it is, and hold there (GUIDED) - DISCARD LEAD without
         * a group. Null when ArduPilot took it, else why not.
         */
        default String holdAbove(double heightM) {
            return "not on this PC";
        }

        /**
         * F-114 (2026-11-25): the drone flown here - if it is still this one - to a place at a height above sea level, at
         * this speed, while it is in GUIDED: a reposition through the pilot link that never changes its mode (GuidedPoint.
         * flyOut). Null when ArduPilot took it, else why not. Never on Swing's thread.
         */
        default String flyOutTo(String drone, double lat, double lon, double altAmsl, double speedMs) {
            return "not on this PC";
        }

        /** As above; takeGuided: "change to GUIDED" with it (F-114, the lab retest: GuidedPoint.takeGuidedBack). */
        default String flyOutTo(String drone, double lat, double lon, double altAmsl, double speedMs, boolean takeGuided) {
            return flyOutTo(drone, lat, lon, altAmsl, speedMs);
        }

        /** As above; takeGuided asked right before the reposition goes (F-118: never over a mode the pilot asked meanwhile). */
        default String flyOutTo(String drone, double lat, double lon, double altAmsl, double speedMs,
                                java.util.function.BooleanSupplier takeGuided) {
            return flyOutTo(drone, lat, lon, altAmsl, speedMs, takeGuided.getAsBoolean());
        }

        /**
         * F-118: the mode the pilot asked of the radio (RcSession.pilotModeNow: RTL, LOITER while a taken-over mode is
         * kept - Q-36 - or the mode switch's) sent again to the drone flown here - a way out that took GUIDED back landed
         * after it. False: nothing known to send.
         */
        default boolean pilotModeAgain() {
            return false;
        }

        /**
         * F-114 (the lab retest): the drone flown here left GUIDED only for the mode the radio's switch stands at, and the
         * pilot hasn't moved the switch since (MonoClock ms) - its way out may take GUIDED back. Any thread.
         */
        default boolean takeGuidedBack(long sinceMonoMs) {
            return false;
        }

        /** F-152: ArduPilot's mode at the radio's mode switch position now (-1: not known). Any thread. */
        default int pilotSwitchMode() {
            return -1;
        }

        /**
         * F-118: the pilot asked a mode of the radio since then (MonoClock ms) - the mode switch moved or GPS RESCUE
         * flipped: DISCARD LEAD's new lead is the pilot's now. Q-37 (2026-11-25, the pilot): GPS RESCUE already on at
         * DISCARD LEAD is no ask - the new lead is flown out as usual. Any thread.
         */
        default boolean pilotAskedMode(long sinceMonoMs) {
            return false;
        }

        /** Where the drone this PC flies is now {lat, lon}; null: not known (CALL RESERVE without a group, 2026-11-24). */
        default double[] flownPosition() {
            return null;
        }

        /** A phone's address on the link (its name's), or null. */
        InetSocketAddress addressOf(String phone);

        String key();

        void log(String line);

        /** A critical alert (GU-6): banner and sound. */
        void alert(String text);

        /** Fly this drone now (the session goes to it). */
        void flyNow(String phone);

        /**
         * FL-6 / FL-5: the group's new lead - the sticks go to it now, no question asked (E4), the link to the old lead
         * ends; flying says its report is fresh, armed and in the air.
         */
        default void handOver(String phone, boolean flying) {
            flyNow(phone);
        }

        /** Fleet AL-7: wake this phone at its next check-in (FLEET's NORMAL mode, queued). */
        default void wake(String phone) {
        }

        /** How long until this phone's next check-in: 0 awake or listening, -1 not known. */
        default long checkInWaitMs(String phone) {
            return -1;
        }

        /** The pilot's yes to a question (AL-2); false: no. */
        default boolean confirm(String question) {
            return false;
        }

        /** The drone is marked OUT OF ACTION on this PC. */
        default boolean outOfAction(String phone) {
            return false;
        }

        /** Where a dispatch's routes take the ground from: the offline store (TerrainStore.onDisk). */
        default de.droiddrone.pc.route.TerrainSource terrain() {
            return de.droiddrone.pc.route.TerrainStore.onDisk();
        }

        /** The drone this PC flies to an ArduPilot mode (FcCommand); false: not sent. */
        /** A drone's place as this PC knows it without a fleet report (its name reply, its last known place); null. */
        default double[] knownPlace(String phone) {
            return null;
        }

        /** Drones armed with nobody at their sticks (the name service's fresh word): reserves that need no launch. */
        default List<Airborne> airborne() {
            return List.of();
        }

        /** Its battery is low (FLEET's card: the pack per cell, or the phone's). */
        default boolean lowBattery(String phone) {
            return false;
        }

        default boolean flownMode(int mode) {
            return false;
        }

        /** F-116: the drone flown here's mode as fresh telemetry shows it (ArduModes; -1: not known). */
        default int flownArduMode() {
            return -1;
        }

        /** The Terrarium height tiles (the map's tile cache; its disk only while a drone here may fly); null: none. */
        default de.droiddrone.pc.route.TerrainFill.Lookup terrainTiles() {
            return null;
        }

        /** FD-9: the dispatch preview's question with its own title; false: no. */
        default boolean confirmTitled(String title, String text) {
            return confirm(text);
        }

        /** C3: the drone's camera on demand (a small window). */
        default void view(String phone) {
        }

        /** The elevation service, for terrain a dispatch's routes lack (null: none - the offline store only). */
        default de.droiddrone.pc.map.Elevation elevation() {
            return null;
        }

        /** AL-11: the drone's GPS fix as its last check-in said: 1 fix, 0 none, -1 not known. */
        default int gpsFix(String phone) {
            return -1;
        }

        /**
         * 2026-11-30 (suspected issues 4 and 6): the drone's flight controller type as FLEET has it (AP-1: ARDU, BTFL ...,
         * as last connected here); null: not known.
         */
        default String fcType(String phone) {
            return null;
        }

        /** 2026-11-30 (suspected issue 6): FLEET reads the drone LOST - armed when last heard, not heard since. */
        default boolean lost(String phone) {
            return false;
        }

        /**
         * GU-8: this PC only watches - a spectator of a pilot PC, or observing idle drones. It shows the fleet (the map,
         * FLEET, the OSD) and commands none of it: no right-click fleet items, no DISPATCH, no CALL RESERVE.
         */
        default boolean watchOnly() {
            return false;
        }

        /**
         * 2026-11-26 (Q-99 flyable demo, safety): only virtual (loopback) drones may be reached now - DEMO's wedge runs, and
         * this fleet logic's ground (terrain, elevation) is its made-up level ground. Nothing goes to any other drone
         * meanwhile: GroupLink drops it, and a drone without a virtual address is never chosen or planned for.
         */
        default boolean virtualOnly() {
            return false;
        }

        /**
         * I-015: every drone phone the window knows (FLEET's list): asked for their reports at this PC's start, their
         * roles learned back from them.
         */
        default List<String> fleetPhones() {
            return List.of();
        }

        /**
         * This phone is filed asleep here (deep sleep, overwatch) until heard awake: Q-7's calibration waits for it (the
         * lab, 2026-11-25: a phone that has just taken its sleep still reports a few seconds).
         */
        default boolean asleep(String phone) {
            return false;
        }

        /**
         * This phone rests (standby, deep sleep, overwatch - always listening too) or a wake is queued for its call: a
         * reserve's launch waits for it awake (I-013 gives it up only once its order went to it awake).
         */
        default boolean resting(String phone) {
            return asleep(phone);
        }

        /** A value typed by the pilot (shown with the value now); null: cancelled. */
        default String ask(String question, String now) {
            return null;
        }

        /** FL-9: the group designer, opened on these settings; the pilot's settings back, or null: cancelled. */
        default de.droiddrone.pc.air.AirParams design(de.droiddrone.pc.air.AirParams now) {
            return null;
        }
    }

    // ------------------------------------------------------------------ area C: DISPATCH

    /** One drone's dispatch under way: its leg, its route's block, how far it got. */
    private static final class Sent {
        final de.droiddrone.pc.route.Dispatch.Leg leg;
        final int block;
        final long launchAt;
        double homeLat = Double.NaN, homeLon = Double.NaN; // where it left from (FD-2: its battery home)
        /** Its route's height above the ground (its DISPATCH's base and its layer); NaN: not known. */
        double routeM = Double.NaN;
        boolean uploaded, launched, started;
        long sentAt;
        /** D6: when MISSION_START first and last went (0: not yet), and whether its report has said AUTO (or it is over). */
        long startFirstAt, startLastAt;
        boolean startDone;

        Sent(de.droiddrone.pc.route.Dispatch.Leg leg, int block, long launchAt) {
            this.leg = leg;
            this.block = block;
            this.launchAt = launchAt;
        }
    }

    private final java.util.Map<String, Sent> dispatched = new java.util.LinkedHashMap<>();
    private int nextBlock = de.droiddrone.pc.route.RouteSender.randomId(); // new at every start: the phone keeps old block ids

    /**
     * The next route / rally block number, 1..65535. 2026-11-25 (test day, AG-FLEET): after 65535 it was 0 - "none" in
     * the phone's report and "no call" in a launch status (a dispatch's call id is its block): that dispatch's launch
     * words were taken for a mark's answer, and its route never started.
     */
    private int nextBlock() {
        int b = nextBlock++ & 0xffff;
        return b != 0 ? b : nextBlock++ & 0xffff;
    }
    static final double DISPATCH_HEIGHT_M = 60;
    /** A dispatched drone this close to its slot, standing still, is there (YOUR TURN). */
    static final double SLOT_REACHED_M = 15;

    /**
     * D5 (review 2026-11-25): the drones of a DISPATCH being planned or previewed - before, only those already sent were
     * left out, and a second click while the first planned (slow in flight) planned and sent the same drones again.
     */
    private final Set<String> planning = new java.util.HashSet<>();

    /** The map's right-click on a place: DISPATCH every drone marked SAFE TO AUTOLAUNCH there (FD-3). */
    List<JMenuItem> placeItems(double lat, double lon) {
        List<JMenuItem> out = new ArrayList<>();
        if (host.watchOnly()) return out; // GU-8
        int n = 0;
        for (String d : marked.keySet()) if (!dispatched.containsKey(d) && !planning.contains(d)) n++;
        if (n == 0) return out;
        JMenuItem go = new JMenuItem("DISPATCH " + n + " marked drone" + (n == 1 ? "" : "s") + " here (" + Math.round(dispatchHeightM()) + " m above ground)");
        go.addActionListener(e -> dispatch(lat, lon));
        out.add(go);
        return guarded(out);
    }

    /** FD-3: each a slot, a layer and a terrain route of its own, staggered launches; at the slot it holds (YOUR TURN). */
    void dispatch(double lat, double lon) {
        if (host.watchOnly() || closed) return; // GU-8; nothing after close
        List<de.droiddrone.pc.route.Dispatch.Drone> drones = new ArrayList<>();
        java.util.Map<String, double[]> rallyTo = new java.util.HashMap<>();
        java.util.Map<String, double[]> stands = new java.util.HashMap<>(); // {lat, lon, its home's height AMSL}
        GroupLink l;
        try {
            l = ensureLink();
        } catch (java.io.IOException e) {
            host.alert("DISPATCH: " + e.getMessage());
            return;
        }
        for (String d : marked.keySet()) {
            if (dispatched.containsKey(d) || planning.contains(d)) continue; // D5: sent, or being planned
            if (outOfReach(d)) { // Q-99 (safety): no route over DEMO's made-up ground for a real drone
                host.alert("DISPATCH: " + d + " left out - DEMO runs.");
                continue;
            }
            FleetStatus s = l.status(d);
            if (s == null || !s.has(FleetStatus.GNSS)) {
                host.alert("DISPATCH: " + d + " hasn't reported a position with a fix - left out.");
                continue;
            }
            stands.put(d, new double[]{s.lat, s.lon, s.homeAmsl}); // its route's heights are over its home
            drones.add(new de.droiddrone.pc.route.Dispatch.Drone(d, s.lat, s.lon, s.homeAmsl));
            Rally r = rallyAt(d, s.lat, s.lon); // AC-10 / RT-9: the way home goes to it
            rallyTo.put(d, new double[]{r.lat, r.lon});
        }
        if (drones.isEmpty()) return;
        // AC-2: layers of its own - above those of drones still out from an earlier DISPATCH (and of one still being
        // planned), and above the follower group's layers and its reserves' approach layers while a group flies
        int firstLayer = layersPlannedTo;
        double height = dispatchHeightM();
        for (java.util.Map.Entry<String, Sent> e : dispatched.entrySet()) {
            FleetStatus st = l.status(e.getKey());
            if (st != null && st.has(FleetStatus.LANDED) && e.getValue().started) continue; // back down
            // by its height over this DISPATCH's base, not its layer's number (2026-11-25, test day, AG-FLEET: the base is
            // higher while a group flies - D1 and D2 sent then at 80 and 90 m, the group ended, D3 got 60 + 2 layers: 80 m)
            double over = Double.isNaN(e.getValue().routeM) ? e.getValue().leg.layerM() : e.getValue().routeM - height;
            firstLayer = Math.max(firstLayer, (int) Math.floor(over / de.droiddrone.pc.route.Dispatch.LAYER_M + 1e-6) + 1);
        }
        int first = firstLayer;
        layersPlannedTo = first + drones.size();
        plansRunning++;
        Set<String> names = new java.util.HashSet<>();
        for (de.droiddrone.pc.route.Dispatch.Drone d : drones) names.add(d.name());
        planning.addAll(names); // D5: not offered or planned again until sent or called off
        host.log("DISPATCH: planning " + drones.size() + " drone" + (drones.size() == 1 ? "" : "s") + " ...");
        de.droiddrone.pc.route.TerrainSource terrain = host.terrain();
        Thread t = new Thread(() -> {
            try {
                for (int attempt = 0; attempt < FILL_ROUNDS; attempt++) {
                    try {
                        List<de.droiddrone.pc.route.Dispatch.Leg> legs = de.droiddrone.pc.route.Dispatch.plan(drones, lat, lon, height,
                                terrain, de.droiddrone.pc.route.RoutePlanner.Limits.ARDUCOPTER_DEFAULT, rallyTo, first);
                        java.util.Map<String, double[]> starts = new java.util.HashMap<>();
                        for (de.droiddrone.pc.route.Dispatch.Drone d : drones) starts.put(d.name(), new double[]{d.lat(), d.lon()});
                        // 2026-11-25 (test day, AG-FLEET): as a reserve's launch (heightOff, the pilot's rule of 2026-11-24) -
                        // a drone whose home height is off the map's ground where it stands flies its route's heights over
                        // the wrong home: 30 m over the map, its whole route 30 m lower over the ground; 0 (its phone's "not
                        // known yet") where the ground is 100 m, 100 m higher. Before, it was sent
                        java.util.Map<String, Double> off = new java.util.HashMap<>();
                        for (java.util.Map.Entry<String, double[]> e : stands.entrySet()) {
                            double o = e.getValue()[2] - heightOr(terrain, e.getValue());
                            if (!Double.isNaN(o) && Math.abs(o) > HEIGHT_OFF_M) off.put(e.getKey(), o);
                        }
                        List<de.droiddrone.pc.route.Dispatch.Leg> going = new ArrayList<>(legs);
                        going.removeIf(g -> off.containsKey(g.name()));
                        SwingUtilities.invokeLater(() -> {
                            for (java.util.Map.Entry<String, Double> e : off.entrySet()) {
                                planning.remove(e.getKey());
                                if (marked.containsKey(e.getKey()) && stands.get(e.getKey())[2] != 0) // off: as a reserve's; not known yet: may go later
                                    unmark(e.getKey(), "height " + Math.round(Math.abs(e.getValue())) + " m off the map");
                                problem(stands.get(e.getKey())[2] == 0 ? "DISPATCH: " + e.getKey() + " left out - its home height isn't known yet."
                                        : "DISPATCH: " + e.getKey() + " left out - its height is " + Math.round(Math.abs(e.getValue())) + " m "
                                        + (e.getValue() > 0 ? "over" : "under") + " the map's ground (barometer / GPS). Restart its FC on the ground.");
                            }
                            if (going.isEmpty()) {
                                planning.removeAll(names);
                                planDone();
                                return;
                            }
                            // FD-9: the preview first - OK sends, CANCEL doesn't
                            boolean go = host.confirmTitled("DISPATCH", previewText(preview(going, starts::get)));
                            planning.removeAll(names);
                            if (go) begin(going, starts, height);
                            else host.log("DISPATCH called off.");
                            planDone();
                        });
                        return;
                    } catch (de.droiddrone.pc.route.RoutePlanner.MissingTerrain m) {
                        int n = m.nodes().size();
                        // D5: how far it got - in flight the terrain lookup is slow, and the pilot saw nothing meanwhile
                        SwingUtilities.invokeLater(() -> host.log("DISPATCH: looking up " + n + " terrain heights ..."));
                        if (attempt == FILL_ROUNDS - 1 || !fillTerrain(terrain, m.nodes())) {
                            SwingUtilities.invokeLater(() -> {
                                host.alert("DISPATCH: the terrain there isn't known (" + n + " heights"
                                        + (de.droiddrone.pc.PossiblyFlying.now() ? "; slowed in flight - try again" : "") + ").");
                                planning.removeAll(names);
                                planDone();
                            });
                            return;
                        }
                    }
                }
            } catch (RuntimeException e) { // a plan that can't be made: said, and its drones may be dispatched again
                SwingUtilities.invokeLater(() -> {
                    host.alert("DISPATCH: can't plan - " + e.getMessage());
                    planning.removeAll(names);
                    planDone();
                });
            }
        }, "dispatchPlan");
        t.setDaemon(true);
        t.start();
    }

    /**
     * A plan's missing terrain into the store (off the Swing thread): the height tiles first - a tile at a time, from
     * the disk while a drone here may fly - then the height service for the rest. False: nothing to fill it with.
     */
    private boolean fillTerrain(de.droiddrone.pc.route.TerrainSource terrain, List<double[]> nodes) {
        if (!(terrain instanceof de.droiddrone.pc.route.TerrainStore store)) return false;
        de.droiddrone.pc.route.TerrainFill.Lookup tiles = host.terrainTiles();
        de.droiddrone.pc.map.Elevation el = host.elevation();
        if (tiles == null && el == null) return false;
        // false when nothing was found: asking again would find nothing more
        return de.droiddrone.pc.route.TerrariumLookup.fill(store, nodes, tiles, el == null ? null : de.droiddrone.pc.route.TerrainFill.of(el)) > 0;
    }

    /**
     * Fill rounds before a plan gives up: each plan that still misses terrain names the next nodes (a terrain-following
     * route widens once it knows the ground - 2026-11-24: DISPATCH stopped after one round, "the terrain there isn't
     * known (25 heights)", with the heights on this PC's disk all along). Stops early when a round finds nothing.
     */
    static final int FILL_ROUNDS = 8;

    /** DISPATCH plans being made (and the layers they hold until their legs are dispatched or called off). */
    private int plansRunning, layersPlannedTo;

    private void planDone() {
        if (--plansRunning <= 0) {
            plansRunning = 0;
            layersPlannedTo = 0;
        }
    }

    /**
     * FD-3 / AC-2: the route height of a DISPATCH - 60 m above the ground, or while a follower group flies, two layers
     * above its top layer and a reserve's approach layer (before, dispatched drones flew in the group's own layers).
     */
    double dispatchHeightM() {
        GroupLink l = link;
        if (l == null || !l.active()) return DISPATCH_HEIGHT_M;
        de.droiddrone.pc.air.AirParams d = design();
        return Math.max(DISPATCH_HEIGHT_M, de.droiddrone.pc.air.GroupDesign.topM(d, l.members().size(), 1) + d.layerM());
    }

    private void begin(List<de.droiddrone.pc.route.Dispatch.Leg> legs, java.util.Map<String, double[]> starts, double baseM) {
        long now = de.droiddrone.pc.MonoClock.ms();
        int sent = 0;
        for (de.droiddrone.pc.route.Dispatch.Leg leg : legs) {
            // D4 (review 2026-11-25): the plan and the preview take a while - its mark gone meanwhile, or launched or in the
            // group since: left out (before, sent all the same, and its dispatch never finished)
            String why = leftOut(leg.name(), now);
            if (why != null) {
                host.alert("DISPATCH: " + leg.name() + " left out - " + why + ".");
                continue;
            }
            sent++;
            Sent s = new Sent(leg, nextBlock(), now + Math.round(leg.launchAfterS() * 1000));
            s.routeM = baseM + leg.layerM();
            double[] from = starts.get(leg.name());
            if (from != null) {
                s.homeLat = from[0];
                s.homeLon = from[1];
            }
            dispatched.put(leg.name(), s);
            host.wake(leg.name());
            FleetStatus st = link == null ? null : link.status(leg.name()); // RT-9 / FD-6: its return height, the others again
            soloOut(leg.name(), leg.slotLat(), leg.slotLon(), st == null ? 0 : st.homeAmsl,
                    Double.isNaN(leg.rtlMinM()) ? DISPATCH_HEIGHT_M + leg.layerM() : leg.rtlMinM());
            sendRoute(leg.name(), s);
        }
        if (sent > 0) host.log("DISPATCH: " + sent + " drones, each its own slot and layer; launches " + Math.round(de.droiddrone.pc.route.Dispatch.STAGGER_S) + " s apart.");
    }

    /** D4: why a planned leg's drone can't be dispatched now (null: it can) - no longer marked, launching, in the group. */
    private String leftOut(String d, long now) {
        if (!marked.containsKey(d)) return "no longer marked";
        Long statusAt = launchAt.get(d); // an old launch's last word is not a launch now
        if (pending.containsKey(d) || dispatched.containsKey(d) || launchOnly.contains(d)
                || statusAt != null && now - statusAt < STALE_REPORT_MS && launching(d)) return "launching";
        GroupLink l = link;
        if (l != null && l.memberState(d) != null) return "in the group";
        return null;
    }

    private void sendRoute(String drone, Sent s) {
        GroupLink l = link;
        InetSocketAddress a = host.addressOf(drone);
        if (l == null || a == null) return;
        if (!rallyReady(drone, de.droiddrone.pc.MonoClock.ms())) return; // AC-10: its rally point first (tickRallies sends it)
        l.phone(drone, a);
        // each part its own datagram: the phone reads 1100 bytes of one, a 111-item route in one was cut and lost
        for (byte[] part : de.droiddrone.common.MissionBlock.packets(s.block, de.droiddrone.common.MissionUpload.TYPE_MISSION, s.leg.mission().items())) {
            l.command(drone, part);
        }
        s.sentAt = de.droiddrone.pc.MonoClock.ms();
    }

    /** Once a second: each dispatch on to its next step. */
    void tickDispatch(long now) {
        GroupLink l = link;
        if (l == null) return;
        for (java.util.Map.Entry<String, Sent> e : new ArrayList<>(dispatched.entrySet())) {
            String d = e.getKey();
            Sent s = e.getValue();
            FleetStatus st = l.status(d);
            if (!s.uploaded) {
                if (st != null && st.routeBlock == s.block && st.routeState == de.droiddrone.common.MissionUpload.DONE) {
                    s.uploaded = true;
                    host.log("DISPATCH: " + d + "'s route is on the drone, read back.");
                } else if (st != null && st.routeBlock == s.block && st.routeState == de.droiddrone.common.MissionUpload.FAILED) {
                    host.alert("DISPATCH: " + d + "'s route upload failed.");
                    soloBack(d);
                    // D4 (review 2026-11-25): not launched, its dispatch is over - before, the entry stayed: FLEET said
                    // HOLDING for a drone on the ground, its modes NOT NOW, its layer counted by every later DISPATCH
                    dispatched.remove(d);
                } else if (now - s.sentAt >= 1000) {
                    sendRoute(d, s);
                }
                continue;
            }
            if (!s.launched && now >= s.launchAt) {
                Marked m = marked.get(d);
                if (m == null) {
                    // D4: its mark gone before its launch (the pilot, moved, refused by its phone) - before, it waited for good
                    soloBack(d);
                    dispatched.remove(d);
                    problem("DISPATCH: " + d + " not launched - no longer marked.");
                    continue;
                }
                de.droiddrone.common.launch.LaunchWire.Order o = new de.droiddrone.common.launch.LaunchWire.Order();
                o.markId = m.markId();
                o.callId = s.block;
                o.approachHeightM = s.leg.climbToM();
                o.floorM = Math.min(floorM, s.leg.climbToM());
                o.columnLat = st == null ? m.lat() : st.lat;
                o.columnLon = st == null ? m.lon() : st.lon;
                pending.put(d, o);
                sendOrder(d);
                s.launched = true;
                host.log("DISPATCH: " + d + " launching (climbs to " + Math.round(s.leg.climbToM()) + " m).");
            }
            if (s.started) startAgain(l, d, s, st, now);
        }
    }

    /** D6: MISSION_START is sent again this often until the drone's report says AUTO, for START_GIVE_UP_MS at most. */
    static final long START_AGAIN_MS = 1000, START_GIVE_UP_MS = 10_000;

    /**
     * D6 (review 2026-11-25): MISSION_START is one datagram - lost, the drone held at its launch layer in GUIDED for good.
     * Sent again while it holds there in GUIDED (not once the pilot or a failsafe has it), until its report says AUTO;
     * after START_GIVE_UP_MS the pilot is told (log, sound, OSD).
     */
    private void startAgain(GroupLink l, String d, Sent s, FleetStatus st, long now) {
        if (s.startDone || s.startFirstAt == 0) return;
        if (st != null && st.mode == de.droiddrone.pc.ArduModes.AUTO) {
            s.startDone = true;
            return;
        }
        boolean held = st == null || st.mode == 255 || st.mode == de.droiddrone.pc.ArduModes.GUIDED;
        if (!held || st != null && st.has(FleetStatus.PILOTED) || d.equalsIgnoreCase(String.valueOf(host.flownPhone()))) {
            s.startDone = true; // another mode (the pilot's, a failsafe's): left to it
            return;
        }
        if (now - s.startFirstAt >= START_GIVE_UP_MS) {
            s.startDone = true;
            problem("DISPATCH: " + d + " AUTO NOT TAKEN - it holds at its layer. TAKE CONTROL.");
            return;
        }
        if (now - s.startLastAt < START_AGAIN_MS) return;
        l.command(d, de.droiddrone.common.FcCommand.simple(de.droiddrone.common.FcCommand.MISSION_START));
        s.startLastAt = now;
    }

    /**
     * The climb done at its own layer (ON THE WAY): the route starts (AUTO). Called from onLaunchStatus. AC-4: straight
     * up in its own column to its layer first - before, the route started at the follower floor (~40 m, passedFloor)
     * and climbed the rest along the way, through the layers of drones sent before it: of 10 SITL drones one passed 2 m
     * beside another holding at its slot, 3 m under it.
     */
    private boolean dispatchClimbed(String drone, de.droiddrone.common.launch.LaunchWire.Status st) {
        Sent s = dispatched.get(drone);
        boolean atLayer = st.state >= de.droiddrone.common.launch.LaunchSequence.ON_THE_WAY
                && st.state <= de.droiddrone.common.launch.LaunchSequence.IN_GROUP;
        // only this dispatch's own launch (2026-11-25, review R11: a drone holding from an AUTOLAUNCH said ON THE WAY for
        // that call, and its route was started - before it was even on the drone)
        if (s == null || s.started || !atLayer || st.callId != s.block) return s != null;
        GroupLink l = link;
        if (l == null) return true;
        l.command(drone, de.droiddrone.common.FcCommand.simple(de.droiddrone.common.FcCommand.MISSION_START));
        s.started = true;
        s.startFirstAt = s.startLastAt = de.droiddrone.pc.MonoClock.ms(); // D6: again until its report says AUTO
        marked.remove(drone);
        host.log("DISPATCH: " + drone + " TRANSIT to its slot. At the end it holds: YOUR TURN.");
        return true;
    }

    /** FD-4: TAKE CONTROL of a dispatched drone (the sticks to it, centred pickup: it holds in LOITER at its slot). */
    private void takeControlItems(String phone, List<JMenuItem> out) {
        Sent s = dispatched.get(phone);
        if (s == null || !s.started) return;
        JMenuItem take = new JMenuItem("TAKE CONTROL: " + phone);
        take.addActionListener(e -> host.flyNow(phone));
        out.add(take);
    }

    // ------------------------------------------------------------------ area F: reserves

    /** A drone marked SAFE TO AUTOLAUNCH: its mark id, where it was and when (ms) it was marked. */
    record Marked(int markId, double lat, double lon, long at) {}

    /** AL-11: a fresh mark whose phone reports no fix this soon was refused by the phone (LaunchRunner). */
    static final long MARK_ANSWER_MS = 5000;

    private final java.util.Map<String, Marked> marked = new java.util.LinkedHashMap<>();
    private final java.util.Set<String> joined = new java.util.HashSet<>();
    /** AL-10: the group each reserve joined (a new or no group: it joins whoever is the lead now). */
    private final java.util.Map<String, de.droiddrone.pc.air.GroupController> joinedTo = new java.util.HashMap<>();
    private final java.util.Set<String> forming = new java.util.HashSet<>(), holdSaid = new java.util.HashSet<>();
    /** Reserves past the floor the group refused - no layer under the ceiling (AC-13): said once each. */
    private final java.util.Set<String> noLayerSaid = new java.util.HashSet<>();
    /** Reserves that reached their place: followers like the others from then on (a group ended holds them too). */
    private final java.util.Set<String> settled = new java.util.HashSet<>();

    private void noteSettled() {
        GroupLink l = link;
        // the view of the last tick (GU-9): the controller's own maps are the tick thread's - this ran on Swing's thread
        if (l == null || !l.active()) return;
        for (String d : joined) {
            de.droiddrone.pc.air.GroupController.State st = l.memberState(d);
            // a reserve in its place arrived - flying (the lab, 2026-11-25: one asleep on the ground "ARRIVED"). Q-66: one
            // given up that joined all the same gets IN GROUP too - its held column and layer are freed (the queue)
            if (!inFormation(st) || !flyingNow(d) || !settled.add(d)) continue;
            // AL-9: in its place - its call is over (Q-33: said ARRIVED once the group has closed on its lead, arrivedNow).
            // The phone's own launch status stays ON THE WAY (nothing on it knows the group's places): before, FLEET said ON
            // THE WAY for good and the OSD kept it in its reserve list.
            de.droiddrone.common.launch.LaunchWire.Status was = launches.get(d);
            if (reserves != null && was != null) {
                de.droiddrone.common.launch.LaunchWire.Status in = new de.droiddrone.common.launch.LaunchWire.Status();
                in.callId = was.callId;
                in.markId = was.markId;
                in.state = de.droiddrone.common.launch.LaunchSequence.IN_GROUP;
                in.passedFloor = in.armed = in.connected = true;
                GroupLink.Picture p = l.picture();
                handle(reserves.onStatus(de.droiddrone.pc.MonoClock.ms(), d, in, reserveList(true), p == null ? 0 : p.lat(), p == null ? 0 : p.lon()));
            }
        }
    }

    /**
     * Q-33 (2026-11-25, the pilot: "Say it only once the group has closed on the lead"): a called reserve has arrived -
     * in its place, flying, and its group closed on the lead by the group's own measure (the lead within the leash of the
     * group's edge, no catch-up under way: GroupController.closedOnLead). The lab: a woken reserve formed its group round
     * itself at its own post, 340 m from the lead, and was said ARRIVED 1 s later; the group then closed on the lead.
     * A lead that flies away keeps it unsaid.
     */
    private boolean arrivedNow(String drone) {
        GroupLink l = link;
        // 2026-11-26 (F-222, lab-1710: "RESERVE ARRIVED MobileBravo" at 17:30:37.2, 6 m over its place, still on its launch
        // climb; it settled 9 s later): and it has stood in its place, height included, for PlaceDwell.STEADY_MS (2 s) -
        // the group's IN_CELL alone came at once for a group formed round it, or as it passed through its place
        return l != null && l.active() && inFormation(l.memberState(drone)) && flyingNow(drone) && l.closedOnLead()
                && l.inPlaceForMs(drone, de.droiddrone.pc.MonoClock.ms()) >= de.droiddrone.pc.air.PlaceDwell.STEADY_MS;
    }

    /** In its place (the controller's IN_CELL state, the wedge's IN PLACE event; either name stands). */
    static boolean inFormation(de.droiddrone.pc.air.GroupController.State st) {
        return st != null && (st.name().equals("IN_CELL") || st.name().equals("IN_PLACE"));
    }

    /**
     * Q-33: a reserve in its place whose group ended - or that left it (the lead now, landed, gone) - before the group
     * closed on its lead never arrived: its call is over all the same (before, its place ended it). Else it stayed on the
     * OSD's reserve list for good. Q-65 (2026-11-25, the pilot: "log"): said in one log line - before, nothing was.
     */
    private void endUnarrived() {
        if (reserves == null) return;
        GroupLink l = link;
        for (de.droiddrone.pc.launch.ReserveQueue.Call c : reserves.active()) {
            if (!c.inGroup() || l != null && l.active() && l.memberState(c.name) != null) continue;
            reserves.over(c.name);
            host.log(c.name + " IN GROUP - NOT ARRIVED");
        }
    }
    private final java.util.Map<String, Long> orderSentAt = new java.util.HashMap<>();
    private final java.util.Map<String, de.droiddrone.common.launch.LaunchWire.Order> pending = new java.util.HashMap<>();
    private de.droiddrone.pc.launch.ReserveQueue reserves;
    private final ColumnsFree columnsFree = new ColumnsFree();
    private int nextMark = (int) (System.nanoTime() & 0x3fffffff) + 1;

    private GroupLink ensureLink() throws java.io.IOException {
        // closed (the tour or DEMO ended, its show with it): a late call (the tour's DISPATCH timer, a reserve tick)
        // made a new GroupLink - its socket and threads - that nothing ever closed
        if (closed) throw new java.io.IOException("the fleet controls are closed");
        if (link == null) link = new GroupLink(host.key(), new GroupLink.Listener() {
            public void event(String text) {
                SwingUtilities.invokeLater(() -> {
                    osdEvent(text, de.droiddrone.pc.MonoClock.ms()); // TRAFFIC on the OSD too, while it lasts (2026-11-24)
                    if (critical(text)) host.alert(text);
                    else host.log(text);
                });
            }

            public void newLead(String drone) {
                Runnable r = () -> { // FL-6: the sticks first, the word after
                    GroupLink l = link;
                    host.handOver(drone, l != null && l.reportsFlying(drone, de.droiddrone.pc.MonoClock.ms()));
                    takenOver = drone; // F-207: the next DISCARD LEAD waits until this take-over has settled
                    takenOverAt = de.droiddrone.pc.MonoClock.ms();
                    host.alert("NEW LEAD: " + drone);
                };
                if (SwingUtilities.isEventDispatchThread()) r.run(); // DISCARD LEAD: here already
                else SwingUtilities.invokeLater(r); // FL-5: the group's tick
            }

            public void launchStatus(String drone, de.droiddrone.common.launch.LaunchWire.Status s) {
                SwingUtilities.invokeLater(() -> onLaunchStatus(drone, s));
            }
        });
        link.virtualOnly(host::virtualOnly); // 2026-11-26 (Q-99 flyable demo, safety): the central gate (GroupLink.send)
        // 2026-12-01 (Q-101, the pilot: "fast"): while DEMO's wedge is up its reserves join twice as fast; else as real
        link.joinSpeed(() -> host.virtualOnly() ? de.droiddrone.pc.air.GroupController.DEMO_JOIN_SPEED : 1);
        return link;
    }

    /**
     * 2026-11-26 (Q-99 flyable demo, safety): this drone is out of this fleet logic's reach now - only virtual drones may
     * be reached (DEMO's wedge: the ground is made up) and it has no virtual address. It is never chosen, planned for or
     * sent anything meanwhile.
     */
    private boolean outOfReach(String drone) {
        return host.virtualOnly() && host.addressOf(drone) == null;
    }

    /**
     * 2026-11-26 (Q-99 flyable demo, safety): this fleet logic has drones out now - a group, a DISPATCH, a reserve's call or
     * launch. DEMO's wedge doesn't come up then: its gate would cut them off mid-flight, and its ground is made up.
     */
    boolean busy() {
        if (active() || !dispatched.isEmpty() || !pending.isEmpty()) return true;
        for (de.droiddrone.common.launch.LaunchWire.Status s : launches.values()) if (onItsWay(s)) return true;
        return false;
    }

    /** AL-1 / AL-2: marked on the pilot's word that it can climb straight up to the floor with nothing above it. */
    private void mark(String phone) {
        mark(phone, true);
    }

    /** Why this drone can't be marked now by the PC's own checks (landed, OUT OF ACTION, a fix), or null. */
    private String markRefusal(String phone) {
        GroupLink known = link;
        FleetStatus now = known == null ? null : known.status(phone);
        // FA1: a landed drone only - one whose fleet report says armed (a follower, a dispatched drone) is not marked
        // here (its phone would refuse; the PC took it as a reserve all the same and could call it)
        boolean disarmed = now == null || known.heardAgoMs(phone, de.droiddrone.pc.MonoClock.ms()) > 3000 // an old report: not known
                || !now.has(FleetStatus.ARMED) || now.has(FleetStatus.LANDED);
        // 2026-11-30 (suspected issue 6): nor one FLEET reads LOST (armed when last heard, not heard since: no report says
        // otherwise - its phone never answered, and the PC kept the mark), nor one FLEET knows to fly another FC than
        // ArduPilot (MarkRules' rule, asked here as if every drone flew ArduPilot - its phone refused every mark)
        if (host.lost(phone)) disarmed = false;
        String why = de.droiddrone.pc.launch.MarkRules.refusal(disarmed, arduPilotOrUnknown(phone), host.outOfAction(phone));
        return why != null ? why : de.droiddrone.pc.launch.ReserveRules.markRefusal(fixOf(phone)); // AL-11
    }

    /**
     * 2026-11-30 (suspected issues 5 and 6): why the right-click greys SAFE TO AUTOLAUNCH and AUTOLAUNCH, in a word or two
     * (null: offered). LOST - AL-1 takes a landed drone only, a LOST one was armed when last heard; not ArduPilot - the
     * launch is ArduPilot's GUIDED take-off (MarkRules), by FLEET's type (AP-1); no GPS fix (AL-11). A type not known
     * (never connected here) is offered: its phone checks.
     */
    private String launchGreyed(String phone) {
        if (host.lost(phone)) return "lost";
        if (!arduPilotOrUnknown(phone)) return "not ArduPilot";
        return de.droiddrone.pc.launch.ReserveRules.markRefusal(fixOf(phone));
    }

    /** 2026-11-30: FLEET's type for the drone is ArduPilot, or not known (never connected here: its phone decides). */
    private boolean arduPilotOrUnknown(String phone) {
        String fc = host.fcType(phone);
        return fc == null || fc.isEmpty() || de.droiddrone.common.FcInfo.ARDUPILOT_ID.equals(fc);
    }

    /**
     * As above; say false (F-210, the BTR scenario's setup): a refusal isn't said here - it is returned, for the caller to
     * say once. Null: marked. F-208 (2026-11-26): every refusal names its drone - "SAFE TO AUTOLAUNCH: Not known landed
     * ..." named none.
     */
    private String mark(String phone, boolean say) {
        if (say) scenarioMarks.remove(phone.toLowerCase(java.util.Locale.ROOT)); // the pilot's own mark: its refusals said
        String why = markRefusal(phone);
        if (why != null) {
            if (say) host.alert("SAFE TO AUTOLAUNCH: " + phone + " - " + why);
            return why;
        }
        // 2026-11-24, the pilot: "Dont give the pop up when setting a drone as safe to autolaunch just set it as safe"
        InetSocketAddress a = host.addressOf(phone);
        if (a == null) {
            if (say) host.alert("SAFE TO AUTOLAUNCH: " + phone + " isn't reachable now.");
            return "isn't reachable now.";
        }
        try {
            GroupLink l = ensureLink();
            l.phone(phone, a);
            int id = nextMark++;
            // 2026-11-30 F-239: no FC data on this PC's link to it (its phone may be reopening its FC's port after our
            // Config, and refuses a mark then): held, and sent once its FC's data comes (resendMarks)
            boolean held = fcStale(phone);
            if (held) fcHeld.put(phone, new FcHold());
            else {
                fcHeld.remove(phone);
                l.command(phone, de.droiddrone.common.FleetCmd.mark(id, floorM));
            }
            l.track(List.of(phone));
            FleetStatus s = l.status(phone);
            // 2026-11-25 (test day, AG-FLEET): an old report says nothing of where it stands now - carried to its spot
            // while nobody heard it, its first fresh report then dropped the mark ("moved 60 m"). Its place comes with
            // its first fresh report (dropMovedMarks), as a drone's marked before any report
            if (s != null && l.heardAgoMs(phone, de.droiddrone.pc.MonoClock.ms()) > REPORTING_MS) s = null;
            forget(phone); // on the ground again: what it did before (a dispatch, a launch, a group it joined) is over
            marked.put(phone, new Marked(id, s == null ? Double.NaN : s.lat, s == null ? Double.NaN : s.lon, de.droiddrone.pc.MonoClock.ms()));
            markSentAt.put(phone, de.droiddrone.pc.MonoClock.ms()); // again every MARK_RESEND_MS until its phone answers
            // F-209: resting (deep sleep, overwatch): its first reports once woken come before its fix - no refusal
            if (host.resting(phone)) markedResting.add(phone);
            else markedResting.remove(phone);
            markRefused.remove(phone.toLowerCase(java.util.Locale.ROOT));
            // F-210: the scenario's marks again and again (its phone refused): said once
            if (say || saidMarked.add(phone.toLowerCase(java.util.Locale.ROOT))) {
                host.log("SAFE TO AUTOLAUNCH: " + phone + " marked (its phone checks it is level, landed, with a fix).");
                if (held) host.log("SAFE TO AUTOLAUNCH: " + phone + " - sent once its FC's data comes."); // F-239
            }
            return null;
        } catch (java.io.IOException e) {
            if (say) host.alert("SAFE TO AUTOLAUNCH: " + phone + " - " + e.getMessage());
            return e.getMessage();
        }
    }

    /** F-209: drones marked while resting - a no-fix report just after they wake is no refusal of the mark. */
    private final Set<String> markedResting = new java.util.HashSet<>();
    /** F-210: the scenario's drones (lower case) whose "marked" was said, and their phones' refusals said (name#reason). */
    private final Set<String> saidMarked = new java.util.HashSet<>(), scenarioRefusals = new java.util.HashSet<>();
    /** F-210: the drones (lower case) the BTR scenario marks, and each one's last refusal by its phone. */
    private final Set<String> scenarioMarks = new java.util.HashSet<>();
    private final java.util.Map<String, String> markRefused = new java.util.HashMap<>();

    /**
     * A drone marked again (landed, disarmed) starts afresh: before, a drone once dispatched was never offered to
     * DISPATCH or CALL RESERVE again (it stayed "dispatched"), and a reserve that had once settled in a group never
     * joined one again when called a second time (it stayed "settled").
     */
    /** The right-click's words (2026-11-24, the pilot: "safe to autolaunch, add to reserve"). */
    static final String MARK_ITEM = "SAFE TO AUTOLAUNCH, ADD TO RESERVE", UNMARK_ITEM = "REMOVE FROM RESERVE",
            AUTOLAUNCH_ITEM = "AUTOLAUNCH";

    /** AUTOLAUNCH's drones: straight up to the floor over themselves, holding there in no group. */
    private final java.util.Set<String> launchOnly = new java.util.HashSet<>();
    private final java.util.Set<String> heldSaid = new java.util.HashSet<>();

    /** A launch of it is on now (called, on its way, holding): no second AUTOLAUNCH. */
    private boolean launching(String phone) {
        if (pending.containsKey(phone) || dispatched.containsKey(phone)) return true;
        de.droiddrone.common.launch.LaunchWire.Status s = launches.get(phone);
        return s != null && s.state != de.droiddrone.common.launch.LaunchSequence.IDLE
                && !(s.state == de.droiddrone.common.launch.LaunchSequence.NOT_LAUNCHED
                || s.state == de.droiddrone.common.launch.LaunchSequence.LAUNCH_FAILED
                || s.state == de.droiddrone.common.launch.LaunchSequence.CANCELLED);
    }

    /**
     * 2026-12-01 (Q-101, the pilot: "fast"): a reserve on its way into the group now - its call's launch on (not AUTOLAUNCH's
     * hold, not a DISPATCH), or joining (APPROACH) - and not yet in its place. DEMO's wedge flies it twice as fast
     * (WedgeDemo). Swing thread (the launches are its).
     */
    boolean joining(String drone) {
        if (drone == null || dispatched.containsKey(drone) || launchOnly.contains(drone)) return false;
        GroupLink l = link;
        de.droiddrone.pc.air.GroupController.State in = l == null ? null : l.memberState(drone);
        if (in != null) return in == de.droiddrone.pc.air.GroupController.State.APPROACH;
        return launching(drone) && !launchOver(drone);
    }

    /**
     * F-207: its launch is over though its last launch word stays - its call ended here (settled: in its place, or the
     * pilot's), or its phone said IN GROUP - and no new one is on (an order waiting, a DISPATCH).
     */
    private boolean launchOver(String phone) {
        if (pending.containsKey(phone) || dispatched.containsKey(phone)) return false;
        de.droiddrone.common.launch.LaunchWire.Status s = launches.get(phone);
        return settled.contains(phone) || s != null && s.state == de.droiddrone.common.launch.LaunchSequence.IN_GROUP;
    }

    /**
     * AUTOLAUNCH from the map (2026-11-24, the pilot: "Make it possible to autolaunch a drone from the map ... even if it
     * was not marked as safe to autolaunch ... the overlay the same as ... from pressing the button on the controller.
     * After the autolaunch the drone should just loiter at its min height"): marked SAFE TO AUTOLAUNCH if it isn't (no
     * question), then called as CALL RESERVE calls - the same checks, beeps, mini-view and reserve status on the OSD -
     * but up to the floor over itself, where it holds (in no group). Its phone's own checks still stop it (not level,
     * no fix, low battery ...).
     */
    /**
     * The lab's BTR scenario (LabBtrScenario): this drone marked SAFE TO AUTOLAUNCH, as the right-click does. F-210
     * (2026-11-26, the pilot's SITL session: the setup marked the drones it sent home every 16 s while they flew, each
     * refusal an alert with sound): nothing is said here - why not is returned (MarkRules.NOT_LANDED: it flies), for the
     * scenario to wait quietly or say it once; its phone's refusals of these marks are said once each (markAnswer).
     * Null: marked, or marked already.
     */
    String markForScenario(String phone) {
        if (host.watchOnly() || closed) return "watching only";
        if (isMarked(phone)) return null;
        scenarioMarks.add(phone.toLowerCase(java.util.Locale.ROOT));
        return mark(phone, false);
    }

    /** F-210: its phone's last refusal of a mark ("MOVED", "NO GPS" ...), until it takes one; null: none. */
    String markRefusedBy(String phone) {
        return phone == null ? null : markRefused.get(phone.toLowerCase(java.util.Locale.ROOT));
    }

    /** F-210: the BTR scenario ended - its drones' marks are the pilot's again (their refusals said each time). */
    void scenarioEnded() {
        scenarioMarks.clear();
        scenarioRefusals.clear();
        saidMarked.clear();
    }

    void autolaunch(String phone) {
        if (host.watchOnly() || closed || launching(phone)) return;
        if (!isMarked(phone)) mark(phone);
        if (!isMarked(phone)) return; // not marked: said why
        // marked a moment ago: its place comes with its first report - the launch waits for it (2026-11-24: called at
        // once it was "NO RESERVE", and nothing climbed)
        if (!reserveReady(phone)) {
            autolaunchWaiting.put(phone, de.droiddrone.pc.MonoClock.ms());
            askReports(phone); // marked earlier: its phone reported for 15 s then and nothing since - asked now
            host.wake(phone); // asleep it hears no TRACK: woken at its next check-in (2026-11-25, review R12)
            host.log("AUTOLAUNCH: " + phone + " - waiting for its first report.");
            return;
        }
        autolaunchWaiting.remove(phone);
        Marked m = marked.get(phone);
        GroupLink l = link;
        FleetStatus s = l == null ? null : l.status(phone);
        double[] here = s != null && s.has(FleetStatus.GNSS) ? new double[]{s.lat, s.lon}
                : m != null && !Double.isNaN(m.lat()) ? new double[]{m.lat(), m.lon()} : null;
        // asleep and not heard since this PC started: where the PC knows it (its name reply), as CALL RESERVE's list
        // has it (2026-11-25, review R12: the list said ready, and AUTOLAUNCH "its place isn't known")
        if (here == null) here = host.knownPlace(phone);
        // 2026-12-01 (Q-79): a GUIDED POINT's launch goes straight up and holds - its point next, not the formation
        if (active() && !launchToPoint.containsKey(phone)) { // a formation is up: it launches and joins it, as CALL RESERVE's reserve does
            host.log("AUTOLAUNCH: " + phone + " - up and into the formation.");
            callReserves(1, java.util.Set.of(phone.toLowerCase(java.util.Locale.ROOT)));
            de.droiddrone.common.launch.LaunchWire.Order called = pending.get(phone);
            if (called != null) autolaunchCalls.put(phone, called.callId); // AG-REVIEW: the pilot's pick, never given up
            return;
        }
        if (here == null) {
            problem("AUTOLAUNCH: " + phone + " - its place isn't known (no fix reported).");
            return;
        }
        launchOnly.add(phone);
        heldSaid.remove(phone);
        // 2026-11-27 lab-group-buttons (lab-0100): the height its call gives it - the floor, or a layer step over each
        // other one out with no group (AC-2 / AC-5). Before, the floor always: "up to 40 m" for drones sent to 50 and 60
        host.log("AUTOLAUNCH: " + phone + " - up to " + Math.round(autolaunchHeight(phone)) + " m over itself, then holds.");
        callReserves(1, java.util.Set.of(phone.toLowerCase(java.util.Locale.ROOT)), here);
    }

    /**
     * 2026-11-27 lab-group-buttons: the height (m over itself) AUTOLAUNCH with no formation up takes this drone to now -
     * the floor, or a layer step over each other drone out with no group (ColumnsFree.soloLayer, as its call works it
     * out); the floor when none is under the ceiling (its call then says NO LAYER FREE).
     */
    private double autolaunchHeight(String phone) {
        double h = columnsFree.soloLayer(phone, floorM);
        return Double.isNaN(h) ? floorM : h;
    }

    /** 2026-11-27 lab-group-buttons: the height (m over itself) an AUTOLAUNCH holds at - its call's; the floor if none. */
    private double heldAt(String drone) {
        double h = columnsFree.soloOf(drone);
        return Double.isNaN(h) ? floorM : h;
    }

    /**
     * 2026-11-25 (test day, AG-REVIEW): AUTOLAUNCH's calls into a running formation (drone, call id). I-013 never gives
     * up the pilot's pick, but took the picks from launchOnly - AUTOLAUNCH's hold only: such a drone silent 20 s was
     * cancelled and another reserve, one the pilot never picked, launched in its place.
     */
    private final java.util.Map<String, Integer> autolaunchCalls = new java.util.HashMap<>();

    /** AUTOLAUNCHes waiting for the drone's first report, since when (MonoClock ms). */
    private final java.util.Map<String, Long> autolaunchWaiting = new java.util.LinkedHashMap<>();
    static final long AUTOLAUNCH_WAIT_MS = 15_000;

    /** Asks a drone's phone for its fleet reports (its place, fix, battery) - as FOLLOW GROUP's start does. */
    private void askReports(String phone) {
        InetSocketAddress a = host.addressOf(phone);
        if (a == null) return;
        try {
            GroupLink l = ensureLink();
            l.phone(phone, a);
            l.track(List.of(phone));
        } catch (java.io.IOException e) {
            host.log("AUTOLAUNCH: " + e.getMessage());
        }
    }

    /** It is a reserve CALL RESERVE could call now: marked, its place and fix known. */
    private boolean reserveReady(String phone) {
        for (de.droiddrone.pc.launch.ReserveChoice.Reserve r : reserveList(false))
            if (r.name().equalsIgnoreCase(phone)) return r.ready();
        return false;
    }

    /** Once a second: a waiting AUTOLAUNCH goes when its drone has reported, or says why it can't. */
    private void tickAutolaunch(long now) {
        for (java.util.Map.Entry<String, Long> e : new ArrayList<>(autolaunchWaiting.entrySet())) {
            String d = e.getKey();
            if (!isMarked(d)) {
                autolaunchWaiting.remove(d);
            } else if (reserveReady(d)) {
                autolaunchWaiting.remove(d);
                autolaunch(d);
            } else if (now - e.getValue() > AUTOLAUNCH_WAIT_MS) {
                autolaunchWaiting.remove(d);
                GroupLink l = link;
                FleetStatus st = l == null ? null : l.status(d);
                problem("AUTOLAUNCH: " + d + (st == null ? " - no report from it (not reachable?)." : " - no GPS fix reported."));
            } else if ((now - e.getValue()) % 3000 < 1000) {
                askReports(d); // asked again every few seconds (UDP: one may be lost)
            }
        }
    }

    private void forget(String phone) {
        launchOnly.remove(phone);
        heldSaid.remove(phone);
        dispatched.remove(phone);
        launches.remove(phone);
        if (phone != null) unheardLaunches.remove(phone.toLowerCase(java.util.Locale.ROOT));
        joined.remove(phone);
        joinedTo.remove(phone);
        settled.remove(phone);
        holdSaid.remove(phone);
        noLayerSaid.remove(phone);
        pending.remove(phone);
        orderSentAt.remove(phone);
        drains.remove(phone);
    }

    private void unmark(String phone) {
        unmark(phone, null);
    }

    /** The mark off - here and on its phone; why (null: the pilot) said in the log. */
    private void unmark(String phone, String why) {
        Marked was = marked.remove(phone);
        fcHeld.remove(phone); // 2026-11-30 F-239: a held mark goes with it
        GroupLink l = link;
        if (l != null) l.command(phone, de.droiddrone.common.FleetCmd.mark(0, floorM));
        // Q-32 (2026-11-25): a phone not heard now (a reserve given up for no answer) misses that one clear - it goes
        // again once its reports say it still holds the mark (resendMarks); nothing here waits for it
        if (was != null) clearedMarks.put(phone, new long[]{was.markId(), de.droiddrone.pc.MonoClock.ms(), de.droiddrone.pc.MonoClock.ms()});
        host.log("SAFE TO AUTOLAUNCH cleared: " + phone + (why == null ? "" : " - " + why + "."));
    }

    /** Marks taken off here, until its phone's reports say it no longer holds it: {mark id, cleared at, last sent} (ms). */
    private final java.util.Map<String, long[]> clearedMarks = new java.util.HashMap<>();

    /** This mark id of this drone was taken off here (its phone may still say it holds it). */
    private boolean clearedHere(String drone, int markId) {
        long[] c = clearedMarks.get(drone);
        return c != null && c[0] == markId;
    }

    /** A marked drone's fresh report farther than this from where it was marked: it was moved, the mark is off (AL-4). */
    static final double MARK_MOVED_M = de.droiddrone.common.launch.LaunchMark.MOVED_M;

    /**
     * AL-4 (2026-11-24, the pilot: "auto remove autolaunch tag when the drone is moved"): a marked drone moved more than
     * MARK_MOVED_M from where it was marked (its fresh report, with a fix), or armed while this PC flies it, is no longer
     * SAFE TO AUTOLAUNCH - its badge goes and its phone forgets the mark. Not a drone this PC launched or sent (its
     * launch clears the mark itself).
     */
    private void dropMovedMarks(long now) {
        GroupLink l = link;
        for (java.util.Map.Entry<String, Marked> e : new ArrayList<>(marked.entrySet())) {
            String d = e.getKey();
            if (pending.containsKey(d) || launches.containsKey(d) || dispatched.containsKey(d)) continue;
            if (d.equalsIgnoreCase(String.valueOf(host.flownPhone())) && host.flownArmed()) {
                unmark(d, "armed by the pilot");
                continue;
            }
            FleetStatus s = l == null ? null : l.status(d);
            if (s == null || !s.has(FleetStatus.GNSS) || l.heardAgoMs(d, now) > 5000) continue;
            Marked m = e.getValue();
            if (Double.isNaN(m.lat()) || Double.isNaN(m.lon())) { // marked before its first report: from here on
                marked.put(d, new Marked(m.markId(), s.lat, s.lon, m.at()));
                continue;
            }
            double moved = de.droiddrone.common.group.GeoLocal.distance(m.lat(), m.lon(), s.lat, s.lon);
            if (moved > MARK_MOVED_M) unmark(d, "moved " + Math.round(moved) + " m");
        }
    }

    /** GROUP DESIGN's settings as the pilot would leave them (tests). */
    void setDesignForTests(de.droiddrone.pc.air.AirParams p) {
        design = p;
        floorM = Math.max(FLOOR_MIN_M, p.floorM());
    }

    /** Mark answers already said (name#markId): each once. */
    private final Set<String> markAnswered = new java.util.HashSet<>();

    /** Marks sent and not answered yet: when last sent (MonoClock ms). */
    private final java.util.Map<String, Long> markSentAt = new java.util.HashMap<>();
    /**
     * 2026-11-24: a MARK went once - a phone asleep (deep sleep, overwatch) between its check-in windows never heard it,
     * and the PC listed it marked; its launch order then came back MARK GONE. Sent again this often until its phone
     * answers (taken or refused), for at most MARK_RESEND_FOR_MS.
     */
    static final long MARK_RESEND_MS = 3000, MARK_RESEND_FOR_MS = 30 * 60_000L;

    /** Since when each marked drone has been reporting (MonoClock ms; none: not reporting now). */
    private final java.util.Map<String, Long> reportingSince = new java.util.HashMap<>();
    /** A drone heard this lately is reporting now (its phone reports twice a second while tracked). */
    static final long REPORTING_MS = 3000;
    /**
     * A launch order waits for its mark's answer at most this long once the phone reports - by then a mark sent again
     * (MARK_RESEND_MS) has reached it awake; an older app that never answers gets the order then.
     */
    static final long MARK_WAIT_MS = MARK_RESEND_MS + 2000;

    /** Its phone took its mark (the answer came). */
    boolean markTaken(String drone) {
        Marked m = marked.get(drone);
        return m != null && markAnswered.contains(drone + "#" + m.markId() + "+");
    }

    /** Once a second: the marks no answer came for, again (a sleeping phone hears them in its window). */
    private void resendMarks(long now) {
        GroupLink l = link;
        if (l == null) return;
        for (java.util.Map.Entry<String, Marked> e : new ArrayList<>(marked.entrySet())) {
            String d = e.getKey();
            Marked m = e.getValue();
            if (l.heardAgoMs(d, now) > REPORTING_MS) reportingSince.remove(d); // asleep, or gone quiet
            else reportingSince.putIfAbsent(d, now);
            boolean answered = markAnswered.contains(d + "#" + m.markId() + "+") || markAnswered.contains(d + "#" + m.markId() + "-");
            if (answered || now - m.at() > MARK_RESEND_FOR_MS) {
                markSentAt.remove(d);
                continue;
            }
            // 2026-11-30 F-239: held for its FC's data - sent at once when it has come; past the settle time, a refusal
            // stands as its phone said it, and a mark never sent goes all the same (its phone says what it says)
            FcHold h = fcHeld.get(d);
            if (h != null && h.waiting) {
                if (!fcRead(d, h)) {
                    if (now - m.at() <= MARK_FC_SETTLE_MS) continue;
                    if (h.refusals > 0) {
                        fcHeld.remove(d);
                        refused(d, h.reason);
                        continue;
                    }
                }
                h.waiting = false;
                markSentAt.remove(d);
            }
            Long at = markSentAt.get(d);
            if (at != null && now - at < MARK_RESEND_MS) continue;
            InetSocketAddress a = host.addressOf(d);
            if (a == null) continue;
            l.phone(d, a);
            l.command(d, de.droiddrone.common.FleetCmd.mark(m.markId(), floorM));
            markSentAt.put(d, now);
        }
        // Q-32: a mark taken off while its phone wasn't heard: the clear again while its fresh reports still carry it, so
        // its card and its phone agree (a PC started again would else take that mark back from it, I-015)
        for (java.util.Map.Entry<String, long[]> e : new ArrayList<>(clearedMarks.entrySet())) {
            String d = e.getKey();
            long[] c = e.getValue();
            FleetStatus s = l.status(d);
            if (marked.containsKey(d) || now - c[1] > MARK_RESEND_FOR_MS) {
                clearedMarks.remove(d); // marked again (its new mark goes), or long enough
                continue;
            }
            if (s == null || l.heardAgoMs(d, now) > REPORTING_MS) continue; // not heard: nothing to wait for
            if (s.markId != c[0]) {
                clearedMarks.remove(d); // its phone let go of it
                continue;
            }
            InetSocketAddress a = host.addressOf(d);
            if (a == null || now - c[2] < MARK_RESEND_MS) continue;
            l.phone(d, a);
            l.command(d, de.droiddrone.common.FleetCmd.mark(0, floorM));
            c[2] = now;
        }
    }

    /**
     * Its phone's answer to SAFE TO AUTOLAUNCH (2026-11-24: five overwatching drones refused their marks - "no 3D fix" -
     * and the PC showed them marked; CALL RESERVE then found nobody): refused, the mark is off here too and the OSD says
     * why; a mark its phone cleared since (moved) the same.
     */
    void markAnswer(String drone, de.droiddrone.common.launch.LaunchWire.Status s) {
        Marked m = marked.get(drone);
        if (m == null || m.markId() != s.markId) return; // an older mark's answer
        if (!markAnswered.add(drone + "#" + s.markId + (s.markValid ? "+" : "-"))) return;
        String id = drone.toLowerCase(java.util.Locale.ROOT);
        if (s.markValid) {
            fcHeld.remove(drone); // F-239
            markRefused.remove(id);
            saidMarked.remove(id);
            host.log("SAFE TO AUTOLAUNCH: " + drone + "'s phone took it.");
            return;
        }
        // 2026-11-30 F-239: refused because its phone hadn't read its FC again yet - held, and sent again once fresh FC
        // data has come (resendMarks); the answer to that send counts again
        if (fcAgain(drone, m, s.reason)) {
            markAnswered.remove(drone + "#" + s.markId + "-");
            return;
        }
        fcHeld.remove(drone);
        refused(drone, s.reason);
    }

    /** Its phone's refusal of its mark stands: the mark off here too, and why said (F-239: out of markAnswer). */
    private void refused(String drone, int reason) {
        String id = drone.toLowerCase(java.util.Locale.ROOT);
        marked.remove(drone);
        autolaunchWaiting.remove(drone);
        launchOnly.remove(drone);
        String why = de.droiddrone.common.launch.LaunchSequence.reasonWord(reason);
        markRefused.put(id, why.isEmpty() ? "REFUSED" : why);
        // F-210 (2026-11-26): the BTR scenario marks again while it waits - its phone's same refusal said once (it was an
        // alert with sound every 16 s: "SAFE TO AUTOLAUNCH off: MobileOscar moved.")
        if (scenarioMarks.contains(id) && !scenarioRefusals.add(id + "#" + reason)) return;
        if (reason == de.droiddrone.common.launch.PreArmCheck.MOVED) problem("SAFE TO AUTOLAUNCH off: " + drone + " moved.");
        else problem("SAFE TO AUTOLAUNCH refused by " + drone + (why.isEmpty() ? "." : ": " + why + "."));
    }

    // ------------------------------------------------------------------ F-239: a mark while its phone reads its FC again

    /**
     * F-239 (2026-11-30, the lab's lab-group-discard-no-group): right after this PC's Config the phone reopens its FC's
     * port (Udp.checkConfigUpdate -> serial.restart) and takes no mark until the FC's first heartbeat on it - "not an
     * ArduPilot FC", sent as FC UNHEALTHY. That night the gap was 1.6 s; a mark in it was dropped here for good and the
     * scene waited 90 s. Now a mark waits for its FC's data on this PC's link, and one refused that way soon after the
     * link came up (or while its FC data is old) goes again once fresh FC data has come since: at most MARK_FC_TRIES
     * times, within LaunchSequence.FC_SETTLE_MS of the mark (the settle CHECKING gives an FC just woken). Every phone
     * app: nothing new is asked of the phone. Else, and for a drone not linked here, the refusal is said as before.
     */
    static final int MARK_FC_TRIES = 3;
    static final long MARK_FC_SETTLE_MS = de.droiddrone.common.launch.LaunchSequence.FC_SETTLE_MS;
    /** F-239: FC data older than this is stale (the window's FC LOST: its phone forwards it 20 times a second). */
    static final long FC_FRESH_MS = 1500;

    /** F-239: a mark held for its FC's data - refusals so far and the last one's reason, FC data wanted newer than (MonoClock ms; 0: any). */
    private static final class FcHold {
        int refusals, reason;
        long dataAfter;
        /** Not sent yet: it goes once its FC's data is fresh. */
        boolean waiting = true;
    }

    private final java.util.Map<String, FcHold> fcHeld = new java.util.HashMap<>();

    /** F-239: the refusal that means "its FC not read" (the phone's LaunchRunner.mark: not an ArduPilot FC). */
    static boolean fcNotRead(int reason) {
        return reason == de.droiddrone.common.launch.PreArmCheck.FC_UNHEALTHY;
    }

    /** F-239: no fresh FC data on this PC's link to it now; false: fresh, or no link to it here. */
    private boolean fcStale(String drone) {
        long[] f = host.fcLinkAges(drone);
        return f != null && f[1] > FC_FRESH_MS;
    }

    /** F-239: its mark is held for its FC's data now. */
    private boolean fcWaiting(String drone) {
        FcHold h = fcHeld.get(drone);
        return h != null && h.waiting;
    }

    /** F-239: fresh FC data on this PC's link, come since the hold began - or no link to it here (any more). */
    private boolean fcRead(String drone, FcHold h) {
        long[] f = host.fcLinkAges(drone);
        if (f == null) return true;
        return f[1] <= FC_FRESH_MS && de.droiddrone.pc.MonoClock.ms() - f[1] > h.dataAfter;
    }

    /** F-239: this refusal held, to go again (resendMarks) - true; false: it stands. */
    private boolean fcAgain(String drone, Marked m, int reason) {
        if (!fcNotRead(reason)) return false;
        FcHold h = fcHeld.get(drone);
        if (h != null && h.waiting) return true; // its answer to an earlier send: the next one is waited for already
        long[] f = host.fcLinkAges(drone);
        long now = de.droiddrone.pc.MonoClock.ms();
        if (f == null || !(f[0] < MARK_FC_SETTLE_MS || f[1] > FC_FRESH_MS)) return false; // not linked here, or settled long since
        int refusals = h == null ? 0 : h.refusals;
        if (refusals >= MARK_FC_TRIES || now - m.at() > MARK_FC_SETTLE_MS) return false;
        FcHold again = h == null ? new FcHold() : h;
        again.refusals = refusals + 1;
        again.reason = reason;
        again.dataAfter = now;
        again.waiting = true;
        fcHeld.put(drone, again);
        host.log("SAFE TO AUTOLAUNCH: " + drone + "'s phone hasn't read its FC yet - sending again.");
        return true;
    }

    /** The group link opened (tests: the commands a fake phone hears go out on it). */
    void linkForTests() throws java.io.IOException {
        ensureLink();
    }

    /** Marked as the PC keeps it, without its phone (tests): place NaN as when marked asleep with no report. */
    void markForTests(String phone, int markId, double lat, double lon) {
        marked.put(phone, new Marked(markId, lat, lon, de.droiddrone.pc.MonoClock.ms()));
    }

    /** The id of the mark this PC holds for the drone; 0: not marked (tests). */
    int markIdForTests(String phone) {
        Marked m = marked.get(phone);
        return m == null ? 0 : m.markId();
    }

    /** DISCARD LEAD's new lead is leaving the group now (tests). */
    boolean handingOverForTests() {
        GroupLink l = link;
        return l != null && l.handingOver();
    }

    /** An order or a cancel waits for this drone's phone (tests). */
    boolean pendingForTests(String drone) {
        return pending.containsKey(drone);
    }

    /** The call id of the order or cancel waiting for this drone's phone; -1: none (tests). */
    int pendingCallForTests(String drone) {
        de.droiddrone.common.launch.LaunchWire.Order o = pending.get(drone);
        return o == null ? -1 : o.callId;
    }

    /** A launch status from a drone's phone, as its link hands it on (tests; Swing's thread). */
    void launchStatusForTests(String drone, de.droiddrone.common.launch.LaunchWire.Status s) {
        onLaunchStatus(drone, s);
    }

    /** This call's order went to the drone's phone, as sendOrder notes it (tests). */
    void orderSentForTests(String drone, int callId) {
        callSent.put(drone, callId);
    }

    /** A drone's last fleet report (tests). */
    FleetStatus statusForTests(String drone) {
        GroupLink l = link;
        return l == null ? null : l.status(drone);
    }

    /** A drone's state in the group as of the last tick, or null (tests). */
    de.droiddrone.pc.air.GroupController.State memberStateForTests(String drone) {
        GroupLink l = link;
        return l == null ? null : l.memberState(drone);
    }

    boolean isMarked(String phone) {
        return marked.containsKey(phone);
    }

    /** In the follower group behind a lead, not the lead itself (the map's follower sign, 2026-11-24). */
    boolean isFollower(String phone) {
        GroupLink l = link;
        if (l == null || !l.active() || phone == null) return false;
        if (phone.equalsIgnoreCase(String.valueOf(l.lead()))) return false;
        for (String m : l.members()) if (m.equalsIgnoreCase(phone)) return true;
        return false;
    }

    /**
     * 2026-11-27 B9 (Q-99 demo; the DEMO bench scene, demo-2357: the followers' signs jumped 48-69 m in half a second, the
     * drones never more than 9 m): where a drone of the group is by its newest group report - a member (a reserve on its
     * way in too), the group's lead, a reserve called to it that is still launching - as {lat, lon, wall ms when heard};
     * null: none of those, no report, or one without a fix. Its phone reports twice a second; the name scan, which the
     * map's signs went by, every 5 s. Swing thread (the launches are its).
     */
    double[] groupPlace(String drone, long nowWall) {
        GroupLink l = link;
        if (l == null || drone == null) return null;
        boolean ofGroup = l.memberState(drone) != null || drone.equalsIgnoreCase(String.valueOf(l.lead()))
                || l.active() && launches.containsKey(drone) && !launchOnly.contains(drone); // an AUTOLAUNCH alone: no group
        if (!ofGroup) return null;
        FleetStatus s = l.status(drone);
        long ago = l.heardAgoMs(drone, de.droiddrone.pc.MonoClock.ms());
        if (s == null || ago == Long.MAX_VALUE || !s.has(FleetStatus.GNSS) || Double.isNaN(s.lat) || Double.isNaN(s.lon)
                || s.lat == 0 && s.lon == 0) return null; // no fix: the scan's place stands
        return new double[]{s.lat, s.lon, nowWall - ago};
    }

    /** AL-11: the drone's 3D fix - its fleet report when there is one, else its check-in (ReserveRules). */
    private int fixOf(String phone) {
        GroupLink l = link;
        FleetStatus s = l == null ? null : l.status(phone);
        // a report gone stale says nothing of the fix now - a reserve asleep sends none (2026-11-24): the check-in's word
        if (s != null && l.heardAgoMs(phone, de.droiddrone.pc.MonoClock.ms()) > STALE_REPORT_MS) s = null;
        return de.droiddrone.pc.launch.ReserveRules.fix(s, host.gpsFix(phone));
    }

    /** A fleet report older than this is not the drone's state now (it sleeps, or went quiet). */
    static final long STALE_REPORT_MS = 30_000;

    /** 2026-11-26: launched drones (lower case) not heard for {@link #STALE_REPORT_MS} - said once; FLEET's NOT HEARD. */
    private final Set<String> unheardLaunches = new java.util.HashSet<>();

    /**
     * 2026-11-26 (lab-0530, lab-btr: Bravo's phone stopped 4 s after AUTOLAUNCH armed it - its emulator died - and for
     * 10 min GROUP FLIGHT kept it ON THE WAY and FLEET on its way, nothing said): a drone its phone said armed for its
     * launch (a called reserve, an AUTOLAUNCH), not in the group (the group says LINK LOST of its members), not flown
     * here, not heard for {@link #STALE_REPORT_MS} - neither a report nor its launch's word. Said once, in the log and on
     * the OSD, until it is heard again; FLEET says NOT HEARD meanwhile. Never taken as down: armed as far as anyone
     * knows - its call, its column and layer, GROUP FLIGHT's row and the traffic round it stand as they were.
     */
    void tickUnheardLaunches(long now) {
        GroupLink l = link;
        Set<String> quiet = new java.util.HashSet<>();
        for (java.util.Map.Entry<String, de.droiddrone.common.launch.LaunchWire.Status> e : new ArrayList<>(launches.entrySet())) {
            String d = e.getKey();
            if (!launchedAlone(d, e.getValue(), l) || launchSilenceMs(d, l, now) < STALE_REPORT_MS) continue;
            String key = d.toLowerCase(java.util.Locale.ROOT);
            quiet.add(key);
            if (unheardLaunches.add(key)) {
                String said = d + " not heard for " + STALE_REPORT_MS / 1000 + " s since its launch - may be flying";
                host.log(said);
                osdNotice(said);
            }
        }
        unheardLaunches.retainAll(quiet); // heard again, in the group, ended: said again if it goes quiet again
    }

    /** Armed for its launch by its phone's word, its launch not over, nobody else watching its link (see above). */
    private boolean launchedAlone(String d, de.droiddrone.common.launch.LaunchWire.Status s, GroupLink l) {
        if (s == null || !onItsWay(s) || !(s.armed || s.state >= de.droiddrone.common.launch.LaunchSequence.CLIMBING)) return false;
        if (l != null && l.active() && l.memberState(d) != null) return false;
        return !d.equalsIgnoreCase(String.valueOf(host.flownPhone())) && !dispatched.containsKey(d) && !settled.contains(d);
    }

    /** How long since its phone last said anything this PC heard: a fleet report or a launch status (ms). */
    private long launchSilenceMs(String d, GroupLink l, long now) {
        long reported = l == null ? Long.MAX_VALUE : l.heardAgoMs(d, now);
        Long at = launchAt.get(d);
        return Math.min(reported, at == null ? Long.MAX_VALUE : Math.max(0, now - at));
    }

    /** FLEET's word for a launched drone gone quiet (2026-11-26). */
    static final String NOT_HEARD = "NOT HEARD";

    /** Where CALL RESERVE sends its drones now: the group, else the drone flown here (its place known); null: nowhere. */
    private double[] callTo() {
        GroupLink.Picture group = picture();
        if (group != null) return new double[]{group.lat(), group.lon()};
        return host.flownPhone() == null ? null : host.flownPosition();
    }

    /**
     * D14 (review 2026-11-25): why CALL RESERVE would call nobody now, or null - the decision callReserves makes, for
     * GROUP FLIGHT's button and the lead's menu item: somewhere to go, then an armed drone nobody pilots (no mark needed)
     * or a marked reserve with a fix. Before, the button followed the marks alone: grey with "none marked" though a drone
     * in the air would come, offered with no group and nothing flown here, then refused.
     */
    String callRefusalNow() {
        if (host.watchOnly()) return "watching only";
        double[] to = callTo();
        if (to == null) return nowhereWhy(); // 2026-11-27 Q-99 demo, shared world: why, by name
        if (nearestAirborne(to, List.of()) != null) return null;
        return callRefusal();
    }

    /**
     * 2026-11-27 Q-99 demo, shared world (07:52, MobileWhiskey): why CALL RESERVE has nowhere to send a reserve - no group,
     * and the drone flown here can't have one formed round it. The PC had its place (its GPS: "Position: drone GPS."):
     * the call stopped because only an ArduPilot drone leads a group (FOLLOW GROUP's rule - the group follows its lead's
     * fleet reports, which only ArduPilot's phone sends; AL-1: the launch is ArduPilot's). Before, "no drone flown here
     * with a known place" for that drone too - its place was known.
     */
    private String nowhereWhy() {
        String any = host.flownAny();
        if (any == null) return "no group, and no drone flown here";
        if (host.flownPhone() == null) return "no group, and " + any + " can't lead one: not ArduPilot";
        return "no group, and " + any + "'s place isn't known (no GPS)";
    }

    /** AL-11: why CALL RESERVE is greyed out now, or null. */
    private String callRefusal() {
        List<Integer> fixes = new ArrayList<>();
        List<String> piloted = new ArrayList<>();
        for (String d : marked.keySet()) {
            if (dispatched.containsKey(d)) continue;
            if (pilotedNow(d)) piloted.add(d); // 2026-11-27: no reserve (pilotedNow) - said when it is the only one marked
            else fixes.add(fixOf(d));
        }
        if (fixes.isEmpty() && !piloted.isEmpty()) return "only " + String.join(", ", piloted) + " marked - piloted";
        return de.droiddrone.pc.launch.ReserveRules.callRefusal(fixes);
    }

    /**
     * 2026-11-27 (the pilot's SITL demo, 08:53): a drone a pilot has now is no reserve - flown here, or its fresh fleet
     * report says PILOTED (another PC's link). Its phone takes no launch order while a pilot's link is up (FleetRole:
     * LAUNCH only out of a session) and never answers one. PILOT UAV had woken MobilePapa from OVERWATCH (still SAFE TO
     * AUTOLAUNCH from 08:22); CALL RESERVE x2 then called MobileOscar and MobilePapa itself - "MobilePapa NO ANSWER -
     * CALLING MobileNovember" 20 s after its order, while the pilot had armed it and flew it. Its mark stays (AL-4: it
     * comes off when the pilot arms it): called again once nobody pilots it.
     */
    private boolean pilotedNow(String d) {
        if (d.equalsIgnoreCase(String.valueOf(host.flownPhone()))) return true;
        GroupLink l = link;
        FleetStatus s = l == null ? null : l.status(d);
        // fresh only: a session that ended a moment ago leaves no PILOTED report behind for long (a phone reports twice a second)
        return s != null && s.has(FleetStatus.PILOTED) && l.heardAgoMs(d, de.droiddrone.pc.MonoClock.ms()) <= REPORTING_MS;
    }

    /** Every marked reserve; forCall: CALL RESERVE's choice - one too low on battery to launch isn't ready (AUTOLAUNCH's is: its phone says why). */
    private java.util.List<de.droiddrone.pc.launch.ReserveChoice.Reserve> reserveList(boolean forCall) {
        java.util.List<de.droiddrone.pc.launch.ReserveChoice.Reserve> out = new ArrayList<>();
        GroupLink l = link;
        String flown = host.flownAny();
        for (java.util.Map.Entry<String, Marked> e : marked.entrySet()) {
            if (dispatched.containsKey(e.getKey())) continue; // on its way somewhere else
            if (outOfReach(e.getKey())) continue; // Q-99 (safety): a real reserve marked before DEMO - never called meanwhile
            // 2026-11-27 Q-99 demo, shared world (safety; DEMO's drones all start marked, the pilot takes one with PILOT
            // UAV): never the drone flown here - its mark comes off only once it is armed (dropMovedMarks), and a call
            // before that, nearest of all, sent its phone a launch while the pilot held its sticks
            if (e.getKey().equalsIgnoreCase(String.valueOf(flown))) continue;
            Marked m = e.getValue();
            FleetStatus s = l == null ? null : l.status(e.getKey());
            double lat = s != null ? s.lat : m.lat(), lon = s != null ? s.lon : m.lon();
            if (Double.isNaN(lat) || Double.isNaN(lon)) { // marked asleep (no report yet): where the PC last knew it
                double[] k = host.knownPlace(e.getKey());
                if (k != null) {
                    lat = k[0];
                    lon = k[1];
                }
            }
            boolean ready = !host.outOfAction(e.getKey()) && !Double.isNaN(lat)
                    && fixOf(e.getKey()) != de.droiddrone.pc.launch.ReserveRules.NO_FIX // AL-11
                    && !(forCall && tooLowToLaunch(e.getKey()))
                    && !(forCall && pilotedNow(e.getKey())); // 2026-11-27: the pilot's own drone never answers a call
            out.add(new de.droiddrone.pc.launch.ReserveChoice.Reserve(e.getKey(), true, m.markId(), lat, lon,
                    host.checkInWaitMs(e.getKey()), approachFor(e.getKey()), ready));
        }
        return out;
    }

    /**
     * AL-3 before the call (2026-11-25, test day, AG-FLEET): its battery as last heard is under what its phone launches
     * with (PreArmCheck's minimum), or FLEET shows it LOW BATTERY (a sleeper's check-in) - as an airborne reserve's. Before,
     * the battery was never looked at: the nearest was called, its phone refused it (NOT LAUNCHED - LOW BATTERY) and the
     * next was called only then - for a reserve asleep, a whole check-in later.
     */
    private boolean tooLowToLaunch(String phone) {
        if (host.lowBattery(phone)) return true;
        GroupLink l = link;
        FleetStatus s = l == null ? null : l.status(phone);
        if (s == null || s.battery == 255 || l.heardAgoMs(phone, de.droiddrone.pc.MonoClock.ms()) > STALE_REPORT_MS) return false;
        return s.battery < de.droiddrone.common.launch.PreArmCheck.DEFAULT_MIN_BATTERY_PERCENT;
    }

    /** AC-5: its own approach layer above the group (the group's next), in metres above its take-off point. */
    private double approachFor(String phone) {
        GroupLink l = link;
        if (l == null || !l.active() || Double.isNaN(l.nextApproachAlt())) return floorM + 20;
        FleetStatus s = l.status(phone);
        double home = s == null ? 0 : s.homeAmsl;
        return Math.max(floorM, l.nextApproachAlt() - home);
    }

    /** CALL RESERVE (AL-5): each press one more drone - the one that would be there first. */
    void callReserve() {
        // GU-8: a watching PC calls nobody; 2026-11-27 Q-99 demo, shared world: nothing after close (as callOne) - this way
        // may go on to callReserves now, which opens the group's link
        if (host.watchOnly() || closed) return;
        // 2026-11-27 Q-99 demo, shared world: refused only when the call has nowhere to go (nowhereWhy, by name) - with no
        // group but an ArduPilot drone flown here with its place known it goes to that drone, as the radio's switch and
        // GROUP FLIGHT's button do (callReserves); before, this way said "no drone flown here with a known place" then too
        if (picture() == null && callTo() == null) {
            problem("CALL RESERVE: " + nowhereWhy() + ".");
            return;
        }
        callReserves(1); // the soonest, in the air or on the ground
    }

    /**
     * CALL RESERVE pressed n times in a row (2026-11-24, the pilot: "pressed two times the two closest are called, three
     * times the three closest"): n calls, each the soonest to arrive of those not called yet (ReserveQueue.press), until
     * one is refused (NO RESERVE / NO LAYER FREE: the rest would be too).
     */
    /** Where the last CALL RESERVE sent its drones (the group, or with none yet the drone flown here); null: none yet. */
    private double[] calledTo;

    void callReserves(int n) {
        callReserves(n, null);
    }

    /** As above; only: the drones (lower case names) it may call, null: any marked one. */
    private void callReserves(int n, java.util.Set<String> only) {
        callReserves(n, only, null);
    }

    /** As above; here: where it goes (AUTOLAUNCH: straight up over itself), null: the group or the drone flown here. */
    private void callReserves(int n, java.util.Set<String> only, double[] here) {
        if (host.watchOnly()) return; // GU-8
        if (n > 1) host.log("CALL RESERVE x" + n + ": the " + n + " soonest.");
        // where they go: the group, or - none yet - the drone this PC flies (2026-11-24, the pilot: "add a fastest drone
        // to follow the current drone"; it said "no follower group to join"). The first reserve past the floor then
        // forms the group round that drone (AL-10, joinReserve's NEW_GROUP).
        double[] to = here;
        if (to == null) {
            to = callTo(); // D14: the same place as callRefusalNow's
            if (to == null) {
                problem("CALL RESERVE: " + nowhereWhy() + "."); // 2026-11-27 Q-99 demo, shared world: why, by name
                return;
            }
            if (picture() == null) {
                try {
                    ensureLink(); // the reserves' reports come in by it, and the group is formed on it
                } catch (java.io.IOException e) {
                    problem("CALL RESERVE: " + e.getMessage());
                    return;
                }
                // only when one will come (the lab, 2026-11-25: said, then "NO RESERVE: none marked.")
                java.util.List<de.droiddrone.pc.launch.ReserveChoice.Reserve> may = reserveList(only == null);
                if (only != null) may.removeIf(r -> !only.contains(r.name().toLowerCase(java.util.Locale.ROOT)));
                if (only == null && nearestAirborne(to, List.of()) != null || callRefusal() == null && soonestOnGround(may, to) < Double.POSITIVE_INFINITY)
                    host.log("CALL RESERVE: no group yet - " + (n > 1 ? "they come" : "it comes") + " to " + host.flownPhone()
                            + "; the group forms round it as the first arrives.");
            }
        }
        if (here == null) calledTo = to;
        // 2026-11-24, the pilot: "If a drone is armed and not piloted it is available as a reserve" - already up, it
        // needs no launch; each press takes whichever would be there first, in the air or on the ground
        List<String> airNoGroup = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Airborne air = here != null || only != null ? null : nearestAirborne(to, airNoGroup);
            double airS = air == null ? Double.POSITIVE_INFINITY
                    : de.droiddrone.common.group.GeoLocal.distance(air.lat(), air.lon(), to[0], to[1])
                    / de.droiddrone.pc.launch.ReserveChoice.Pace.DEFAULT.cruiseMps();
            String why = callRefusal(); // AL-11
            if (reserves == null) {
                reserves = new de.droiddrone.pc.launch.ReserveQueue(new de.droiddrone.pc.launch.ReserveChoice(
                        de.droiddrone.pc.launch.ReserveChoice.Pace.DEFAULT), columnsFree);
                reserves.setArrived(this::arrivedNow); // Q-33
            }
            reserves.setFloor(floorM);
            java.util.List<de.droiddrone.pc.launch.ReserveChoice.Reserve> list = reserveList(only == null);
            if (only != null) list.removeIf(r -> !only.contains(r.name().toLowerCase(java.util.Locale.ROOT)));
            double groundS = why != null ? Double.POSITIVE_INFINITY : soonestOnGround(list, to);
            if (air != null && airS <= groundS) {
                if (callAirborne(air, airNoGroup)) continue;
                startAirborne(airNoGroup); // refused (no layer under the ceiling): the rest would be too
                return;
            }
            if (why != null) {
                startAirborne(airNoGroup);
                // F-208 (2026-11-26): "none marked" while a drone was alone in the air - why that one isn't called, too
                String air0 = i > 0 || here != null || only != null ? null : airborneNotCalled(to, airNoGroup);
                problem(i > 0 ? onlySome(i) : "NO RESERVE: " + why + "." + (air0 == null ? "" : " " + air0 + "."));
                return;
            }
            de.droiddrone.pc.launch.ReserveQueue.Out out = reserves.press(de.droiddrone.pc.MonoClock.ms(), list, to[0], to[1]);
            boolean none = out.events().stream().anyMatch(e -> e.contains("NO RESERVE"));
            if (none && i > 0) { // some called already: say how many, not "none" (2026-11-24, the pilot)
                out.events().removeIf(e -> e.contains("NO RESERVE"));
                handle(out);
                startAirborne(airNoGroup);
                problem(onlySome(i));
                return;
            }
            handle(out);
            if (none || out.events().stream().anyMatch(e -> e.contains("NO LAYER"))) {
                startAirborne(airNoGroup);
                return;
            }
        }
        startAirborne(airNoGroup);
    }

    /** A drone armed with nobody at its sticks, where the name service last had it. */
    record Airborne(String name, double lat, double lon) {}

    /** The soonest a marked reserve on the ground would be there (seconds), +inf: none. */
    private double soonestOnGround(java.util.List<de.droiddrone.pc.launch.ReserveChoice.Reserve> list, double[] to) {
        Set<String> busy = new java.util.HashSet<>();
        if (reserves != null) for (de.droiddrone.pc.launch.ReserveQueue.Call c : reserves.active()) busy.add(c.name);
        return new de.droiddrone.pc.launch.ReserveChoice(de.droiddrone.pc.launch.ReserveChoice.Pace.DEFAULT)
                .pick(list, busy, to[0], to[1]).map(de.droiddrone.pc.launch.ReserveChoice.Arrival::seconds).orElse(Double.POSITIVE_INFINITY);
    }

    /**
     * The nearest drone in the air that may answer CALL RESERVE: armed, no pilot's link, not the one flown here, not in
     * the group or on its way into it, not mid-launch or out on a DISPATCH, battery not low, within the reserves' reach.
     * AUTOLAUNCH's holders and drones held by DISCARD LEAD count.
     */
    private Airborne nearestAirborne(double[] to, List<String> taken) {
        GroupLink l = link;
        String flown = host.flownPhone();
        Airborne best = null;
        double bestD = Double.POSITIVE_INFINITY;
        for (Airborne a : host.airborne()) {
            String d = a.name();
            if (isRover(d)) continue; // B1: an armed rover is no airborne reserve, whoever filed it
            if (d == null || d.equalsIgnoreCase(String.valueOf(flown)) || taken.contains(d)) continue;
            if (outOfReach(d)) continue; // Q-99 (safety): never a real drone while DEMO's wedge flies
            if (l != null && (l.memberState(d) != null || d.equalsIgnoreCase(String.valueOf(l.lead())))) continue;
            if (waitingToJoin(d)) continue; // F-207: a discarded lead joins by itself once its new lead is out
            // F-207 (2026-11-26, the pilot's session): a launch long over is no launch now - its call ended here (in its
            // place once, or the pilot's since) or its phone said IN GROUP. At 12:56 CALL RESERVE x4 said "none marked"
            // while MobileLima, called up at 12:47 and left alone by a DISCARD at 12:54, flew armed by the group: its
            // last launch word had it "launching" for good, so it was never an airborne reserve again
            if (launching(d) && !launchOnly.contains(d) && !launchOver(d)) continue;
            if (host.lowBattery(d) || host.outOfAction(d)) continue;
            FleetStatus st = l == null ? null : l.status(d);
            if (st != null && st.battery != 255 && st.battery < AIR_RESERVE_MIN_BATTERY) continue;
            double dist = de.droiddrone.common.group.GeoLocal.distance(a.lat(), a.lon(), to[0], to[1]);
            if (Double.isNaN(dist) || dist > de.droiddrone.pc.launch.ReserveChoice.MAX_DISTANCE_M) continue;
            if (dist < bestD) {
                bestD = dist;
                best = a;
            }
        }
        return best;
    }

    /** An airborne reserve below this battery (%) is not called: it would soon have to leave again. */
    static final int AIR_RESERVE_MIN_BATTERY = 40;

    /**
     * F-208 (2026-11-26, the pilot's SITL session: CALL RESERVE said "NO RESERVE: none marked." while MobileOscar flew
     * alone, its old call still open): why the drones in the air that nearestAirborne passes over aren't called, in one
     * short line ("MobileOscar in the air: still called"); null: none such. The drone flown here and the group's own
     * drones are left out - they are no one's reserve.
     */
    private String airborneNotCalled(double[] to, List<String> taken) {
        GroupLink l = link;
        String flown = host.flownPhone();
        List<String> out = new ArrayList<>();
        for (Airborne a : host.airborne()) {
            String d = a.name();
            if (isRover(d)) continue; // B1: an armed rover is no airborne reserve, whoever filed it
            if (d == null || d.equalsIgnoreCase(String.valueOf(flown)) || taken.contains(d)) continue;
            if (outOfReach(d)) continue; // Q-99 (safety): never a real drone while DEMO's wedge flies
            if (l != null && (l.memberState(d) != null || d.equalsIgnoreCase(String.valueOf(l.lead())))) continue;
            FleetStatus st = l == null ? null : l.status(d);
            double dist = de.droiddrone.common.group.GeoLocal.distance(a.lat(), a.lon(), to[0], to[1]);
            String why = launching(d) && !launchOnly.contains(d) ? "still called"
                    : host.outOfAction(d) ? "OUT OF ACTION"
                    : host.lowBattery(d) || st != null && st.battery != 255 && st.battery < AIR_RESERVE_MIN_BATTERY ? "battery low"
                    : Double.isNaN(dist) ? "its place not known"
                    : dist > de.droiddrone.pc.launch.ReserveChoice.MAX_DISTANCE_M ? "too far (" + Math.round(dist / 1000) + " km)" : null;
            if (why != null) out.add(d + " in the air: " + why);
        }
        return out.isEmpty() ? null : String.join("; ", out);
    }

    /**
     * An airborne reserve answers: into the group at an approach layer of its own, or (no group yet) to follow the drone
     * flown here. False: not called - no layer under the ceiling (AC-13); it stays as it was.
     */
    private boolean callAirborne(Airborne a, List<String> noGroup) {
        String d = a.name();
        GroupLink l = link;
        if (l != null && l.active()) {
            boolean holding = launchOnly.remove(d); // its own layer over the group, not AUTOLAUNCH's floor
            InetSocketAddress at = host.addressOf(d);
            if (at != null) l.phone(d, at);
            FleetStatus st = l.status(d);
            // AC-5: its own approach layer; AC-13 (2026-11-25 WEDGE): none under the ceiling - not called. Before, it was
            // sent to the group's next layer all the same, over the ceiling. NaN given: the group's next, checked there
            boolean in = !Double.isNaN(columnsFree.approachLayerFor(d, a.lat(), a.lon()))
                    && l.addReserve(d, st == null || st.battery == 255 ? 50 : st.battery, columnsFree.layerOf(d),
                    de.droiddrone.pc.MonoClock.ms()); // GU-9: under the group's lock
            if (!in) {
                columnsFree.releaseLayer(d);
                if (holding) launchOnly.add(d);
                problem("CALL RESERVE: " + d + " not called: " + notTaken(l) + ".");
                return false;
            }
            waiting.remove(d);
            waitingGround.remove(d);
            l.track(List.of(d));
            host.log("CALL RESERVE: " + d + " (in the air) joins the group.");
        } else {
            launchOnly.remove(d);
            waiting.remove(d);
            waitingGround.remove(d);
            noGroup.add(d);
        }
        return true;
    }

    /** Why GroupLink.addReserve didn't take a reserve: no layer under the ceiling (AC-13), or the group ended meanwhile. */
    private static String notTaken(GroupLink l) {
        return l.controller() == null ? "the group ended" : "no layer under the ceiling";
    }

    /** The airborne reserves called with no group yet: the drone flown here leads them (FOLLOW GROUP). */
    private void startAirborne(List<String> drones) {
        if (drones.isEmpty()) return;
        String lead = host.flownPhone();
        if (lead == null) {
            problem("CALL RESERVE: " + String.join(", ", drones) + " in the air, but no drone flown here to lead them.");
            return;
        }
        List<String> followers = new ArrayList<>(drones);
        host.log("CALL RESERVE: " + String.join(", ", followers) + " (in the air) - " + (followers.size() == 1 ? "it follows " : "they follow ") + lead + ".");
        start(lead, followers, why -> {
            if (why != null) problem("CALL RESERVE: " + why);
        });
    }

    /** CALL RESERVE x n with fewer reserves than asked: how many were called. */
    static String onlySome(int called) {
        return "ONLY " + called + (called == 1 ? " RESERVE" : " RESERVES") + " AVAILABLE - " + called + " CALLED.";
    }

    /** AL-5: the last call cancelled while its drone hasn't armed (its phone gets the cancel; a waiting call just goes). */
    void cancelLastCall() {
        if (host.watchOnly() || reserves == null) return;
        de.droiddrone.pc.launch.ReserveQueue.Out out = reserves.cancelLast(de.droiddrone.pc.MonoClock.ms());
        if (out.events().isEmpty()) host.log("CALL RESERVE: nothing to cancel (the last one is up).");
        handle(out);
    }

    /** The orders to their phones (woken at their check-in first, AL-7), the events to the log. */
    private void handle(de.droiddrone.pc.launch.ReserveQueue.Out out) {
        for (String ev : out.events()) {
            // F-209: a call not armed in its launch time is said as LAUNCH FAILED is
            if (ev.contains("NO RESERVE") || ev.contains("NO LAYER") || ev.contains("FAILED") || ev.contains("NO ANSWER")
                    || ev.startsWith(de.droiddrone.pc.launch.ReserveQueue.NOT_LAUNCHED)) problem(ev);
            else host.log(ev);
        }
        for (de.droiddrone.common.launch.LaunchWire.Order o : out.orders()) {
            for (java.util.Map.Entry<String, Marked> e : marked.entrySet()) {
                if (e.getValue().markId() != o.markId) continue;
                if (o.kind == de.droiddrone.common.launch.LaunchWire.KIND_CANCEL && !Integer.valueOf(o.callId).equals(callSent.get(e.getKey()))) {
                    // 2026-11-25 (test day, AG-FLEET): its launch order never went (held for its mark's answer, its rally
                    // point, or until it wakes): its phone has nothing to cancel and never answers - before, the cancel
                    // went again every 2 s for good, and the drone counted as launching (AUTOLAUNCH did nothing)
                    pending.remove(e.getKey());
                    continue;
                }
                pending.put(e.getKey(), o);
                if (o.kind == de.droiddrone.common.launch.LaunchWire.KIND_CANCEL) cancelSince.put(e.getKey(), de.droiddrone.pc.MonoClock.ms());
                // RT-9 / FD-6: its return height before it leaves - Q-7: its barometer calibrated first (the height check's in it)
                if (o.kind != de.droiddrone.common.launch.LaunchWire.KIND_LAUNCH || baroDone(e.getKey(), o, de.droiddrone.pc.MonoClock.ms()))
                    reserveOut(e.getKey(), o);
                host.wake(e.getKey());
                // the pilot's P1 (14:15, OVERWATCH): resting, it is never given up before its order went to it awake
                if (o.kind == de.droiddrone.common.launch.LaunchWire.KIND_LAUNCH && reserves != null && host.resting(e.getKey()))
                    reserves.resting(e.getKey(), o.callId);
                sendOrder(e.getKey());
            }
        }
    }

    // ------------------------------------------------------------------ AC-10: each drone's own rally point

    /** A drone's rally point: where, its block, whether it was read back on the drone, when it was last sent. */
    private static final class Rally {
        final double lat, lon, relAltM, fromLat, fromLon;
        final int block;
        boolean onDrone, said;
        long sentAt, waitFrom;

        Rally(double lat, double lon, double relAltM, int block, double fromLat, double fromLon) {
            this.lat = lat;
            this.lon = lon;
            this.relAltM = relAltM;
            this.block = block;
            this.fromLat = fromLat;
            this.fromLon = fromLon;
        }
    }

    /** A drone this far from where its rally point was given has been moved: it gets a new one. */
    static final double RALLY_MOVED_M = 5;

    private final java.util.Map<String, Rally> rallies = new java.util.LinkedHashMap<>();
    private final java.util.Map<String, Long> rallyUnplaced = new java.util.HashMap<>();
    /**
     * A launch or a route waits this long at most for its rally point to read back (one item: about a second over USB).
     * Then it goes with an alert: its RTL lands it at its home, which is its own column's spot. 2026-11-26 (F-219): counted
     * from its phone's waking (rallyWaitsForWaking) - asleep, it can't upload one.
     */
    static final long RALLY_WAIT_MS = 10_000;

    /** The rally point a drone has (lat, lon), or null; for tests and the map. */
    double[] rallyOf(String drone) {
        Rally r = rallies.get(drone);
        return r == null ? null : new double[]{r.lat, r.lon};
    }

    /** It is on the drone, read back (tests). */
    boolean rallyOnDrone(String drone) {
        Rally r = rallies.get(drone);
        return r != null && r.onDrone;
    }

    /**
     * Gives the drone its rally point at (lat, lon) - or the nearest free spot round it - unless it has one there already
     * (it goes up again only when it changed). Returns it.
     */
    private Rally rallyAt(String drone, double lat, double lon) {
        Rally had = rallies.get(drone);
        java.util.List<double[]> taken = new ArrayList<>();
        for (java.util.Map.Entry<String, Rally> e : rallies.entrySet()) {
            if (!e.getKey().equals(drone)) taken.add(new double[]{e.getValue().lat, e.getValue().lon});
        }
        GroupLink gl = link; // AC-10 across both: the followers' exit-plan rally points are taken too (and they keep clear of these)
        if (gl != null) {
            for (java.util.Map.Entry<String, double[]> e : gl.followerRallies().entrySet()) if (!e.getKey().equals(drone)) taken.add(e.getValue());
        }
        if (had != null && de.droiddrone.pc.launch.RallyPlan.free(had.lat, had.lon, taken)
                && de.droiddrone.common.group.GeoLocal.distance(had.fromLat, had.fromLon, lat, lon) < RALLY_MOVED_M) return had;
        double[] p = de.droiddrone.pc.launch.RallyPlan.place(lat, lon, taken);
        Rally r = new Rally(p[0], p[1], floorM, nextBlock(), lat, lon);
        rallies.put(drone, r);
        return r;
    }

    /** The pilot's own drone before a route's GO (RouteWindow): its rally point at (lat, lon), and whether it changed. */
    double[] rallyForFlown(double lat, double lon) {
        String drone = host.flownPhone();
        if (drone == null || Double.isNaN(lat) || Double.isNaN(lon)) return new double[]{lat, lon};
        if (outOfReach(drone)) return new double[]{lat, lon}; // Q-99 (safety): nothing of DEMO's for a real drone
        Rally r = rallyAt(drone, lat, lon);
        r.onDrone = true; // the route window sends it over the pilot's link and reads it back itself
        return new double[]{r.lat, r.lon};
    }

    /** Ready to leave the ground: its rally point read back - or waited for {@link #RALLY_WAIT_MS} (said once). */
    private boolean rallyReady(String drone, long now) {
        Rally r = rallies.get(drone);
        if (r == null) {
            GroupLink l = link;
            FleetStatus s = l == null ? null : l.status(drone);
            Marked m = marked.get(drone);
            double lat = s != null ? s.lat : m != null ? m.lat() : Double.NaN, lon = s != null ? s.lon : m != null ? m.lon() : Double.NaN;
            if (Double.isNaN(lat)) { // where it stands not known yet: its report comes - waited for as long as for the point
                if (rallyWaitsForWaking(drone)) { // 2026-11-26 (F-219): from its waking, as the point's wait (below)
                    rallyUnplaced.remove(drone);
                    return false;
                }
                long from = rallyUnplaced.computeIfAbsent(drone, k -> now);
                return now - from >= RALLY_WAIT_MS;
            }
            r = rallyAt(drone, lat, lon);
            Long from = rallyUnplaced.remove(drone);
            if (from != null) r.waitFrom = from;
        }
        if (r.onDrone) return true;
        // 2026-11-26 (F-219, the pilot's sessions: every reserve call "rally point not confirmed - it goes" - Lima 12:15:57,
        // November 12:16:01, Mike 12:16:40 and 16:34:29): the wait counts from its waking. Asleep (overwatch, deep sleep)
        // its phone has let its FC's port go and can't upload a point - the wait ran out before it checked in (13, 19, 55
        // and 40 s after the call), and each read the point back within 3 s of it. Its launch order waits for it awake
        // all the same (baroDone)
        if (rallyWaitsForWaking(drone)) {
            r.waitFrom = 0;
            sendRally(drone, r, now); // a listening phone may take it as it wakes
            return false;
        }
        if (r.waitFrom == 0) r.waitFrom = now;
        sendRally(drone, r, now);
        if (now - r.waitFrom < RALLY_WAIT_MS) return false;
        if (!r.said) {
            r.said = true;
            host.alert(drone + ": rally point not confirmed - it goes; its RTL lands it at its home.");
        }
        return true;
    }

    /**
     * 2026-11-26 (F-219): its rally point's wait has not begun - its phone is filed asleep here (until heard awake). Not
     * for a cancel waiting to go (it goes as before: a listening phone hears it, and it uploads nothing).
     */
    private boolean rallyWaitsForWaking(String drone) {
        de.droiddrone.common.launch.LaunchWire.Order o = pending.get(drone);
        return host.asleep(drone) && (o == null || o.kind != de.droiddrone.common.launch.LaunchWire.KIND_CANCEL);
    }

    private void sendRally(String drone, Rally r, long now) {
        GroupLink l = link;
        InetSocketAddress a = host.addressOf(drone);
        if (l == null || a == null || now - r.sentAt < 1000) return;
        l.phone(drone, a);
        for (byte[] part : de.droiddrone.common.MissionBlock.packets(r.block, de.droiddrone.common.MissionUpload.TYPE_RALLY,
                de.droiddrone.pc.launch.RallyPlan.items(r.lat, r.lon, r.relAltM))) {
            l.command(drone, part);
        }
        r.sentAt = now;
    }

    /**
     * Once a second: every marked or dispatched drone gets its rally point as soon as its place is known - long before
     * it is called, so a launch doesn't wait for it - sent until its phone has read it back on the FC.
     */
    private void tickRallies(long now) {
        GroupLink l = link;
        if (l == null) return;
        java.util.Map<String, double[]> solo = new java.util.LinkedHashMap<>(); // AC-10: the group's rally points keep clear of these
        for (java.util.Map.Entry<String, Rally> e : rallies.entrySet()) solo.put(e.getKey(), new double[]{e.getValue().lat, e.getValue().lon});
        l.setSoloRallies(solo);
        java.util.Set<String> drones = new LinkedHashSet<>(marked.keySet());
        drones.addAll(dispatched.keySet());
        for (String d : drones) {
            FleetStatus s = l.status(d);
            Rally r = rallies.get(d);
            if (s != null && s.has(FleetStatus.LANDED) && s.has(FleetStatus.GNSS)) r = rallyAt(d, s.lat, s.lon); // it may have been moved
            if (r == null || r.onDrone) continue;
            if (s != null && s.routeBlock == r.block && s.routeState == de.droiddrone.common.MissionUpload.DONE) {
                r.onDrone = true;
                host.log(d + ": rally point on the drone, read back.");
            } else if (s != null && s.routeBlock == r.block && s.routeState == de.droiddrone.common.MissionUpload.FAILED) {
                // again under a new block (the phone answers the same block's failure again, uploads nothing)
                Rally again = new Rally(r.lat, r.lon, r.relAltM, nextBlock(), r.fromLat, r.fromLon);
                again.waitFrom = r.waitFrom;
                rallies.put(d, again);
                host.log(d + ": rally point upload failed - sent again.");
                sendRally(d, again, now);
            } else {
                sendRally(d, r, now);
            }
        }
    }

    /** Once a second (the window's refresh): calls waiting for their column, orders sent again until answered. */
    void tickReserves() {
        learnRoles(de.droiddrone.pc.MonoClock.ms()); // I-015: after a start, the roles the phones hold
        joinDiscarded(); // DISCARD LEAD's old lead, once the new one is out of the group
        tickReturns(de.droiddrone.pc.MonoClock.ms());
        lookGround(de.droiddrone.pc.MonoClock.ms());
        tickRallies(de.droiddrone.pc.MonoClock.ms());
        tickDispatch(de.droiddrone.pc.MonoClock.ms());
        dropRefusedMarks();
        dropMovedMarks(de.droiddrone.pc.MonoClock.ms());
        tickAutolaunch(de.droiddrone.pc.MonoClock.ms());
        tickLaunchToPoint(de.droiddrone.pc.MonoClock.ms()); // 2026-12-01 (Q-79): a GUIDED POINT's AUTOLAUNCH up: the point
        resendMarks(de.droiddrone.pc.MonoClock.ms());
        tickGuided(de.droiddrone.pc.MonoClock.ms()); // G6: GUIDED POINTs to drones nobody pilots, until taken
        noteSettled();
        tickUnheardLaunches(de.droiddrone.pc.MonoClock.ms()); // 2026-11-26: a launched drone gone quiet, said
        for (java.util.Map.Entry<String, de.droiddrone.common.launch.LaunchWire.Status> e : new ArrayList<>(launches.entrySet())) {
            if (!dispatched.containsKey(e.getKey())) joinReserve(e.getKey(), e.getValue()); // AL-10: a group lost since its last word
        }
        if (reserves == null) {
            for (String d : new ArrayList<>(pending.keySet())) {
                Long at = orderSentAt.get(d);
                if (at == null || de.droiddrone.pc.MonoClock.ms() - at >= 2000) sendOrder(d);
            }
            return;
        }
        endUnarrived(); // Q-33: before the queue's tick says ARRIVED
        handle(reserves.tick(de.droiddrone.pc.MonoClock.ms()));
        // I-013 (2026-11-25, the pilot): a reserve whose phone hasn't armed 20 s after its order - the next one, said on the OSD
        GroupLink.Picture p = picture();
        double[] to = p != null ? new double[]{p.lat(), p.lon()} : calledTo != null ? calledTo : new double[]{Double.NaN, Double.NaN};
        Set<String> alone = new java.util.HashSet<>();
        for (String d : launchOnly) alone.add(d.toLowerCase(java.util.Locale.ROOT));
        for (java.util.Map.Entry<String, Integer> e : autolaunchCalls.entrySet()) { // AG-REVIEW: its call, while it stands
            de.droiddrone.common.launch.LaunchWire.Order o = pending.get(e.getKey());
            Integer call = o != null ? Integer.valueOf(o.callId) : callSent.get(e.getKey());
            if (e.getValue().equals(call)) alone.add(e.getKey().toLowerCase(java.util.Locale.ROOT));
        }
        // F-209: and one not armed in its launch time - NOT LAUNCHED, with why its order was held back here, if it was
        de.droiddrone.pc.launch.ReserveQueue.Out given = reserves.noAnswers(de.droiddrone.pc.MonoClock.ms(), reserveList(true), to[0], to[1], alone,
                this::orderHeldWhy);
        handle(given); // its cancel first: it finds its phone by its mark
        // Q-32 (2026-11-25, the pilot: "Unmark it."): a reserve given up for no answer is SAFE TO AUTOLAUNCH no more - as
        // the FLEET card's REMOVE FROM RESERVE, its card and its phone alike (its phone may not hear it now: nothing
        // waits for it). Before, it stayed marked but was never called again under that mark
        for (String d : given.givenUp()) {
            if (isMarked(d)) unmark(d, "no answer");
            // F-209: a launch order that never went (no mark left to find it by) goes no more - it counted as launching
            de.droiddrone.common.launch.LaunchWire.Order held = pending.get(d);
            if (held != null && held.kind == de.droiddrone.common.launch.LaunchWire.KIND_LAUNCH
                    && !Integer.valueOf(held.callId).equals(callSent.get(d))) pending.remove(d);
        }
        freeHeardDown(de.droiddrone.pc.MonoClock.ms());
        for (String d : new ArrayList<>(pending.keySet())) {
            Long at = orderSentAt.get(d);
            if (at == null || de.droiddrone.pc.MonoClock.ms() - at >= 2000) sendOrder(d);
        }
    }

    /**
     * Q-35 (2026-11-25, the pilot): a reserve given up for no answer holds its launch column and approach layer until it
     * is known not to be flying - here: heard disarmed on the ground since (its phone's CANCELLED and the 3 min are the
     * queue's own). If it climbs meanwhile, the group's traffic and avoidance stand as for any drone.
     */
    private void freeHeardDown(long now) {
        GroupLink l = link;
        if (l == null || reserves == null) return;
        for (String d : reserves.holding().keySet()) {
            FleetStatus s = l.status(d);
            long ago = l.heardAgoMs(d, now);
            if (s == null || ago == Long.MAX_VALUE || s.has(FleetStatus.ARMED)) continue;
            handle(reserves.heardDown(d, now - ago));
        }
    }

    // ------------------------------------------------------------------ AC-3: the base over rising ground

    /** The ground under the group is looked up this often (off Swing's thread and the group's tick). */
    static final long GROUND_EVERY_MS = 5000;
    /** And this far ahead of it along its way, s. */
    static final double GROUND_AHEAD_S = 10;
    private final java.util.concurrent.ExecutorService groundLookup = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "groupGround");
        t.setDaemon(true);
        return t;
    });
    private volatile boolean groundBusy;
    private long groundAt = Long.MIN_VALUE / 2;

    /**
     * AC-3: the highest ground under the group's area - where it is and where it will be in {@link #GROUND_AHEAD_S}
     * - given to the group, whose base follows it (slowly, every layer together). Before, the base was the ground
     * where the group formed for as long as it flew: over rising ground its floor and layers came ever closer to it.
     */
    private void lookGround(long now) {
        GroupLink l = link;
        if (l == null || !l.active()) {
            groundUnknownSaid = false; // F-187: a new group, a new warning
            return;
        }
        if (groundBusy || now - groundAt < GROUND_EVERY_MS) return;
        double[] c = l.centreNow();
        if (c == null) return;
        groundAt = now;
        groundBusy = true;
        de.droiddrone.pc.route.TerrainSource terrain = host.terrain();
        de.droiddrone.pc.air.AirParams d = design();
        int size = l.members().size(); // 2026-11-25 WEDGE: its area grows with its arms (Q-52)
        try {
            groundLookup.execute(() -> {
                try {
                    // 2026-11-26 (lab-0045): the heights not known yet filled from the tiles first - before, only what a
                    // plan had looked up counted, and over ground no plan had seen the base stood still (groupGroundFilled)
                    double here = groupGroundFilled(terrain, d, size, c[0], c[1], Double.NaN);
                    double[] ahead = de.droiddrone.common.group.GeoLocal.offset(c[0], c[1], c[2] * GROUND_AHEAD_S, c[3] * GROUND_AHEAD_S);
                    double there = groupGroundFilled(terrain, d, size, ahead[0], ahead[1], Double.NaN);
                    double g = Double.isNaN(here) ? there : Double.isNaN(there) ? here : Math.max(here, there);
                    if (!Double.isNaN(g)) l.setGround(g);
                    // F-187: any of its area still not known (no tiles there, no height service): said, once
                    boolean known = groundKnown(terrain, d, size, c[0], c[1]) && groundKnown(terrain, d, size, ahead[0], ahead[1]);
                    double base = Double.isNaN(g) ? l.groundAmsl() : g;
                    SwingUtilities.invokeLater(() -> groundLooked(l, known, base));
                } finally {
                    groundBusy = false;
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException e) {
            groundBusy = false; // closed
        }
    }

    /** F-187: the warning's words (the OSD's and the log's), then where the floor counts from. */
    static final String GROUND_UNKNOWN = "GROUND UNDER THE GROUP NOT KNOWN";

    /** F-187: said for this group's episode of ground not known (Swing thread). */
    private boolean groundUnknownSaid;

    /** F-187: every height of the group's area (round lat, lon) known, as a look leaves the store. Off Swing's thread. */
    private static boolean groundKnown(de.droiddrone.pc.route.TerrainSource terrain, de.droiddrone.pc.air.AirParams p, int followers,
                                       double lat, double lon) {
        if (terrain == null) return false;
        for (double[] at : groupArea(p, followers, lat, lon)) if (Double.isNaN(heightOr(terrain, at))) return false;
        return true;
    }

    /**
     * F-187 (2026-11-26, the lab): the ground under the group can't be looked up (no height tiles there, no height
     * service): its base stands on the highest height it knows - or stays where it was - and its floor counts from there,
     * maybe under the real ground. Said once (the log's alert and the OSD) until the ground is known again; then the
     * notice is cleared and the log says so in one line. Before, nobody was told. Swing thread.
     */
    void groundLooked(GroupLink from, boolean known, double baseAmsl) {
        if (closed || from != link) return; // a look for a group that is gone
        if (!known && !groundUnknownSaid) {
            groundUnknownSaid = true;
            problem(GROUND_UNKNOWN + " - FLOOR FROM " + Math.round(baseAmsl) + " M");
        } else if (known && groundUnknownSaid) {
            groundUnknownSaid = false;
            String n = notice;
            if (n != null && n.startsWith(GROUND_UNKNOWN)) {
                notice = null;
                osdAt = Long.MIN_VALUE / 2; // off the OSD at the next refresh
            }
            host.log("GROUND UNDER THE GROUP KNOWN AGAIN");
        }
    }

    // ------------------------------------------------------------------ I-015: roles learned back after a start

    /**
     * I-015 (2026-11-25, the pilot): after a PC restart the fleet's roles are learned back from the phones' own reports -
     * the SAFE TO AUTOLAUNCH marks, AUTOLAUNCH's holds, DISCARD LEAD's waiting drones (in the air, on the ground). Before,
     * the PC forgot them: an old AUTOLAUNCH holder was taken for any armed drone. Each phone keeps the role this PC gave
     * it (FleetCmd.ROLE, given again while its reports say another) and its mark, and says both in every report; a
     * drone's first report in this run, with no role or mark here yet, gives them back. The phones FLEET knows are asked
     * for their reports (again each LEARN_ASK_MS until heard: a sleeper hears it awake).
     */
    private void learnRoles(long now) {
        if (host.watchOnly() || closed) return;
        GroupLink l = link;
        for (String d : host.fleetPhones()) {
            if (l != null && l.heardAgoMs(d, now) != Long.MAX_VALUE) continue; // its reports came in this run
            Long at = learnAskedAt.get(d);
            if (at != null && now - at < LEARN_ASK_MS) continue;
            learnAskedAt.put(d, now);
            askReports(d);
            l = link;
        }
        if (l == null) return;
        java.util.Set<String> drones = new LinkedHashSet<>(host.fleetPhones());
        drones.addAll(known());
        drones.addAll(waiting);
        drones.addAll(waitingGround);
        for (String d : drones) {
            FleetStatus s = l.status(d);
            if (s == null || l.heardAgoMs(d, now) > REPORTING_MS) continue;
            boolean up = s.has(FleetStatus.ARMED) && !s.has(FleetStatus.LANDED);
            if (learned.add(d)) { // its first report in this run: what it holds, taken back
                // Q-32: never a mark this PC took off itself (its phone not heard then: the clear goes again, resendMarks)
                if (s.markId != 0 && !up && !marked.containsKey(d) && !dispatched.containsKey(d) && !pending.containsKey(d)
                        && !clearedHere(d, s.markId)) {
                    marked.put(d, new Marked(s.markId, s.lat, s.lon, now));
                    markAnswered.add(d + "#" + s.markId + "+"); // its phone holds it
                    host.log("SAFE TO AUTOLAUNCH: " + d + " - its phone's mark, taken back.");
                }
                if (roleOf(d) == FleetStatus.ROLE_NONE && takeRole(d, s.role, up, s)) {
                    roleGiven.put(d, s.role);
                    continue;
                }
            }
            int here = roleOf(d);
            roleGiven.put(d, here);
            // 2026-11-25 (test day, AG-REVIEW): an older phone keeps no role - ROLE went to it every 2 s for ever
            if (s.role == here || !s.roleSaid) continue;
            Long at = roleSentAt.get(d);
            InetSocketAddress a = host.addressOf(d);
            if (a == null || at != null && now - at < ROLE_AGAIN_MS) continue;
            l.phone(d, a);
            l.command(d, de.droiddrone.common.FleetCmd.role(here)); // its role as it is here, until its reports say it
            roleSentAt.put(d, now);
        }
    }

    /** The role a drone has here: AUTOLAUNCH's hold, DISCARD LEAD's waiting in the air or on the ground, none. */
    private int roleOf(String d) {
        if (launchOnly.contains(d)) return FleetStatus.ROLE_HOLD;
        if (waiting.contains(d)) return FleetStatus.ROLE_WAITING;
        if (waitingGround.contains(d)) return FleetStatus.ROLE_ON_GROUND;
        return FleetStatus.ROLE_NONE;
    }

    /** A role its phone held, taken back when it still fits (up for a hold or a wait, on the ground marked for one there). */
    private boolean takeRole(String d, int role, boolean up, FleetStatus s) {
        String word;
        if (role == FleetStatus.ROLE_HOLD && up) {
            launchOnly.add(d);
            heldSaid.add(d);
            de.droiddrone.common.launch.LaunchWire.Status st = new de.droiddrone.common.launch.LaunchWire.Status();
            st.state = de.droiddrone.common.launch.LaunchSequence.ON_THE_WAY; // up and holding, as its launch left it
            st.passedFloor = st.armed = st.connected = true;
            st.heightM = s.altAmsl - s.homeAmsl;
            keepLaunch(d, st);
            word = "HOLDING (AUTOLAUNCH)";
        } else if (role == FleetStatus.ROLE_WAITING && up) {
            waiting.add(d);
            word = "WAITING (DISCARD LEAD)";
        } else if (role == FleetStatus.ROLE_ON_GROUND && !up && marked.containsKey(d)) {
            waitingGround.add(d);
            word = "ON GROUND (DISCARD LEAD)";
        } else {
            return false;
        }
        host.log(d + ": " + word + " - its role taken back from its phone.");
        return true;
    }

    /** I-015: the drones whose first report in this run has been looked at. */
    private final java.util.Set<String> learned = new java.util.HashSet<>();
    /** I-015: the role each drone was last given here, and when ROLE last went to it. */
    private final java.util.Map<String, Integer> roleGiven = new java.util.HashMap<>();
    private final java.util.Map<String, Long> roleSentAt = new java.util.HashMap<>();
    /** I-015: the phones FLEET knows, asked for their reports at this PC's start - when. */
    private final java.util.Map<String, Long> learnAskedAt = new java.util.HashMap<>();
    static final long LEARN_ASK_MS = 60_000, ROLE_AGAIN_MS = 2000;

    /**
     * AL-11: a mark its phone refused for want of a 3D fix (its first reports say no GNSS) is dropped here too - for a
     * phone that doesn't answer marks (an older app). F-209 (2026-11-26, the pilot's SITL session: MobileOscar,
     * overwatching, marked at 12:57:17, its phone took it at once; called at 12:57:20 and woken - its first report after
     * waking, before its fix, dropped the mark here at 12:57:22, "has no GPS fix - not marked"; its launch order then
     * never went, and it stayed CALLED on the ground): never once its phone has answered the mark (its answer rules),
     * nor for a drone marked resting or called (its first reports after waking come before its fix).
     */
    private void dropRefusedMarks() {
        GroupLink l = link;
        if (l == null) return;
        long now = de.droiddrone.pc.MonoClock.ms();
        for (java.util.Map.Entry<String, Marked> e : new ArrayList<>(marked.entrySet())) {
            String d = e.getKey();
            FleetStatus s = l.status(d);
            if (s == null || now - e.getValue().at() > MARK_ANSWER_MS || s.has(FleetStatus.GNSS)) continue;
            // a report from before the mark says nothing of its fix now (2026-11-25, review R14: a sleeper's last one,
            // maybe hours old, dropped a mark its phone took - and nothing told the phone)
            if (l.heardAgoMs(d, now) > MARK_ANSWER_MS) continue;
            int id = e.getValue().markId();
            if (markAnswered.contains(d + "#" + id + "+") || markAnswered.contains(d + "#" + id + "-")) continue; // F-209
            if (s.markId == id) continue; // F-209: its report says it holds this mark
            if (markedResting.contains(d) || pending.containsKey(d) || launches.containsKey(d)) continue; // F-209: woken
            marked.remove(d);
            host.alert("SAFE TO AUTOLAUNCH: " + d + " has no GPS fix - not marked.");
        }
    }

    private void sendOrder(String drone) {
        de.droiddrone.common.launch.LaunchWire.Order o = pending.get(drone);
        Long cancelled = cancelSince.get(drone);
        if (o != null && o.kind == de.droiddrone.common.launch.LaunchWire.KIND_CANCEL && cancelled != null
                && de.droiddrone.pc.MonoClock.ms() - cancelled >= CANCEL_FOR_MS) {
            // 2026-11-25 (AG-FLEET, with I-013): a cancel its phone never answers (gone quiet, or it had the call no more)
            // goes no longer - before, for good: the drone counted as launching and GROUP FLIGHT listed it a RESERVE
            pending.remove(drone);
            return;
        }
        GroupLink l = link;
        InetSocketAddress a = host.addressOf(drone);
        if (o == null || l == null || a == null) return;
        if (!rallyReady(drone, de.droiddrone.pc.MonoClock.ms())) return; // AC-10: not off the ground before its rally point is on it
        if (!returns.contains(drone) && !returnPlanning.contains(drone) && (o.kind != de.droiddrone.common.launch.LaunchWire.KIND_LAUNCH
                || dispatched.containsKey(drone) || baroDone(drone, o, de.droiddrone.pc.MonoClock.ms()))) reserveOut(drone, o); // its plan, tried again
        if (!returnReady(drone, de.droiddrone.pc.MonoClock.ms())) return; // RT-9 / FD-6: nor before its return height is
        // a phone that hasn't taken its mark yet (asleep when marked: it gets it once awake) would answer the order MARK
        // GONE - the order waits for the mark's answer; a drone reporting for MARK_WAIT_MS (an older app that never
        // answers) gets it then (2026-11-25, review R5: it went on the first fresh report, before the mark sent again
        // had reached the phone just woken - MARK GONE, and the next reserve called)
        // - a launch order only: a cancel needs no mark (2026-11-25, Q-32: a reserve given up for no answer is unmarked at
        // once, and its cancel must still reach its phone when it is heard again)
        Long since = reportingSince.get(drone);
        // 2026-11-30 F-239: nor while its mark waits for its FC's data (it would answer MARK GONE) - MARK_FC_SETTLE_MS at most
        if (o.kind == de.droiddrone.common.launch.LaunchWire.KIND_LAUNCH && !markTaken(drone)
                && (since == null || de.droiddrone.pc.MonoClock.ms() - since < MARK_WAIT_MS || fcWaiting(drone))) return;
        l.phone(drone, a);
        l.command(drone, de.droiddrone.common.FleetCmd.launch(de.droiddrone.common.launch.LaunchWire.encode(o)));
        orderSentAt.put(drone, de.droiddrone.pc.MonoClock.ms());
        callSent.put(drone, o.callId);
        if (reserves != null && o.kind == de.droiddrone.common.launch.LaunchWire.KIND_LAUNCH)
            reserves.sent(drone, o.callId, de.droiddrone.pc.MonoClock.ms()); // I-013: its 20 s from here at the soonest
    }

    /**
     * F-209 (2026-11-26): why this PC still holds a called drone's launch order back (sendOrder's waits), for its NOT
     * LAUNCHED line; null: its order went (no answer came), or nothing here holds it.
     */
    private String orderHeldWhy(String drone) {
        de.droiddrone.common.launch.LaunchWire.Order o = pending.get(drone);
        if (o == null || o.kind != de.droiddrone.common.launch.LaunchWire.KIND_LAUNCH || Integer.valueOf(o.callId).equals(callSent.get(drone))) return null;
        if (host.addressOf(drone) == null) return "not reachable";
        if (!marked.containsKey(drone)) return "its mark is gone";
        GroupLink l = link;
        long now = de.droiddrone.pc.MonoClock.ms();
        if (host.asleep(drone)) return "still asleep";
        if (l == null || l.heardAgoMs(drone, now) > REPORTING_MS) return null; // not heard: no answer
        long[] baro = baroAt.get(drone);
        if (baro == null || baro[0] != o.callId || baro[3] == 0) return "barometer not calibrated";
        if (!returns.confirmed(drone)) return "return height not confirmed";
        if (fcWaiting(drone)) return "its FC not read yet"; // 2026-11-30 F-239
        if (!markTaken(drone)) return "its mark not answered";
        return null;
    }

    /**
     * Q-7 (2026-11-25, the pilot): a reserve's barometer is calibrated at its launch - on the ground, disarmed, before the
     * height-off check (reserveOut, HEIGHT_OFF_M) and the arming: after hours at rest its height drifts, and the 8 m check
     * refused it. Sent once its phone reports (awake: a sleeper's at its waking); done BARO_SETTLE_MS later, with a report
     * since (its height then). An older phone that doesn't know the command changes nothing: the check runs all the same,
     * and the log says not calibrated.
     */
    private boolean baroDone(String drone, de.droiddrone.common.launch.LaunchWire.Order o, long now) {
        GroupLink l = link;
        if (l == null) return true;
        long[] at = baroAt.get(drone); // {call id, sent, sent again (0: not yet), said (0: not yet)}
        if (at != null && at[0] == o.callId) {
            if (at[2] == 0 && now - at[1] >= BARO_AGAIN_MS && sendBaro(l, drone)) at[2] = now; // once more: a datagram may be lost
            long last = at[2] != 0 ? at[2] : at[1];
            boolean done = now - last >= BARO_SETTLE_MS && l.heardAgoMs(drone, now) <= now - last - BARO_SETTLE_MS;
            // said once its phone has had it - a report since (the lab again, 2026-11-25 13:20: said at the call, its
            // phone in DEEP SLEEP)
            if (done && at[3] == 0) {
                at[3] = 1;
                // 2026-11-25 (test day, AG-TIDY): an older phone app (its reports carry no role, I-015) has no BARO_CAL -
                // before, "calibrated" was said for it all the same
                FleetStatus s = l.status(drone);
                host.log(drone + (s != null && !s.roleSaid ? ": barometer not calibrated (older phone app)."
                        : ": barometer calibrated on the ground for its launch."));
            }
            return done;
        }
        FleetStatus s = l.status(drone);
        // awake: not filed asleep here - a phone that has just taken DEEP SLEEP reports a few seconds more, and asleep it
        // has let go of its FC (the lab again, 2026-11-25 13:20: sent at the call, into its sleep) - and reporting
        if (host.asleep(drone) || s == null || l.heardAgoMs(drone, now) > REPORTING_MS) return false;
        if (s.has(FleetStatus.ARMED) && !s.has(FleetStatus.LANDED)) return true; // up already: no launch from the ground
        if (!sendBaro(l, drone)) return false;
        baroAt.put(drone, new long[]{o.callId, now, 0, 0});
        return false;
    }

    /** BARO_CAL to its phone; false: its address not known. */
    private boolean sendBaro(GroupLink l, String drone) {
        InetSocketAddress a = host.addressOf(drone);
        if (a == null) return false;
        l.phone(drone, a);
        l.command(drone, de.droiddrone.common.FcCommand.simple(de.droiddrone.common.FcCommand.BARO_CAL));
        return true;
    }

    /** Q-7: each reserve's barometer calibration - {call id, sent, sent again, said} (MonoClock ms). */
    private final java.util.Map<String, long[]> baroAt = new java.util.HashMap<>();
    /** Q-7: a barometer calibration (ArduPilot: a second or two) and the report after it, this long. */
    static final long BARO_SETTLE_MS = 3000, BARO_AGAIN_MS = 1000;

    /** When each pending cancel was made (MonoClock ms): sent again until its phone answers, CANCEL_FOR_MS at most. */
    private final java.util.Map<String, Long> cancelSince = new java.util.HashMap<>();
    static final long CANCEL_FOR_MS = 30_000;

    /** The call whose order last went to each drone's phone (a cancel of a call that never went goes nowhere). */
    private final java.util.Map<String, Integer> callSent = new java.util.HashMap<>();

    /** A launch status from a drone's phone (Swing's thread; package-private for the tests since 2026-11-26). */
    void onLaunchStatus(String drone, de.droiddrone.common.launch.LaunchWire.Status s) {
        if (s.callId == 0) { // no call: its phone's answer to a MARK (2026-11-24)
            markAnswer(drone, s);
            return;
        }
        // 2026-11-25 (test day, AG-PHONE, round 2): the phone says its launch's word every second while it runs and 10 s
        // after it ended (LaunchSequence.repeat). A word of an earlier call, or of a mark the drone no longer holds here
        // (marked again since), is old: before, a repeated NOT LAUNCHED dropped the fresh mark and a new call's order
        Integer call = callSent.get(drone);
        Marked held = marked.get(drone);
        if (call != null && call != s.callId || held != null && held.markId() != s.markId) return;
        // 2026-11-25 (test day, AG-REVIEW): its phone has the order waiting only when the word is of that order's call -
        // the cancelled call's CANCELLED, said again for 10 s (F-142), took a new call's order for delivered. And a cancel
        // goes on until its phone is done with the call: CANCELLED, or past where a cancel stops it - the call's own
        // word before it (CALLED ... BEEPING) dropped it, and a reserve given up (I-013) launched all the same
        de.droiddrone.common.launch.LaunchWire.Order waiting = pending.get(drone);
        boolean cancelOwed = waiting != null && waiting.kind == de.droiddrone.common.launch.LaunchWire.KIND_CANCEL
                && s.state >= de.droiddrone.common.launch.LaunchSequence.CALLED && s.state <= de.droiddrone.common.launch.LaunchSequence.BEEPING;
        if (waiting != null && waiting.callId == s.callId && !cancelOwed) pending.remove(drone); // its phone has the order
        de.droiddrone.common.launch.LaunchWire.Status before = launches.get(drone);
        // the phone reports its state again and again: what is said about it, once (2026-11-24: LAUNCH FAILED every 10 s)
        boolean news = before == null || before.state != s.state || before.callId != s.callId;
        keepLaunch(drone, s);
        if (dispatchClimbed(drone, s)) { // a dispatched drone: its route, not the group
            Sent sent = dispatched.get(drone);
            if (sent != null && s.callId != sent.block) return; // an earlier call's word: nothing of this dispatch's
            if (s.state == de.droiddrone.common.launch.LaunchSequence.LAUNCH_FAILED) {
                soloBack(drone);
                // 2026-11-25 (test day, AG-FLEET): its launch is over - failed in its climb, or down and disarmed after it -
                // and so is its DISPATCH. Before, FLEET said LAUNCHING (or its last word at the slot: YOUR TURN) for good,
                // TAKE CONTROL stayed offered, every later DISPATCH counted its layer, and it was never offered again
                dispatched.remove(drone);
                marked.remove(drone); // its phone's mark went when it armed
            }
            boolean down = s.reason == de.droiddrone.common.launch.LaunchSequence.LANDED; // its launch over by landing: no alarm
            if (news && s.state == de.droiddrone.common.launch.LaunchSequence.LAUNCH_FAILED && !down) host.alert("LAUNCH FAILED: " + drone + " - "
                    + de.droiddrone.common.launch.LaunchSequence.reasonWord(s.reason));
            if (s.state == de.droiddrone.common.launch.LaunchSequence.NOT_LAUNCHED) {
                // its phone did not launch it (LOW BATTERY, NO GPS, TIPPED ...): its DISPATCH is over, the pilot told. Before,
                // only a failed launch was said - such a drone stayed LAUNCHING in FLEET for good and nobody was told (the
                // SITL lab, 2026-11-24: two phone apps' LOW BATTERY)
                soloBack(drone);
                dispatched.remove(drone);
                marked.remove(drone); // as a reserve's: marked again by the pilot when it may go
                if (news) host.alert("DISPATCH: " + drone + " NOT LAUNCHED - " + de.droiddrone.common.launch.LaunchSequence.reasonWord(s.reason) + ".");
            }
            return;
        }
        if (reserves == null) return;
        GroupLink.Picture p = picture();
        // AUTOLAUNCH: a launch that fails calls no other drone in its place (the pilot picked this one)
        boolean only = launchOnly.contains(drone);
        // 2026-11-25 (test day, AG-FLEET): with no group yet the next reserve goes where the call went - the drone flown
        // here. Before, it was looked for round 0 N 0 E: NO RESERVE, and nobody came. AUTOLAUNCH asks for no next one at
        // all (before, its empty press left NO RESERVE on the OSD for 5 s, though the pilot called no reserve)
        double[] to = p != null ? new double[]{p.lat(), p.lon()} : calledTo != null ? calledTo : new double[]{Double.NaN, Double.NaN};
        de.droiddrone.pc.launch.ReserveQueue.Out o = reserves.onStatus(de.droiddrone.pc.MonoClock.ms(), drone, s,
                only ? List.of() : reserveList(true), to[0], to[1], !only);
        // the failure is said once, below (2026-11-25, test day, AG-FLEET: the queue's LAUNCH FAILED and the alert after
        // it came together - two alerts, two sounds)
        o.events().removeIf(e -> e.startsWith("LAUNCH FAILED") || e.startsWith("NOT LAUNCHED"));
        boolean next = o.events().stream().anyMatch(e -> e.startsWith("CALLED "));
        handle(o);
        if (s.state == de.droiddrone.common.launch.LaunchSequence.LAUNCH_FAILED || s.state == de.droiddrone.common.launch.LaunchSequence.NOT_LAUNCHED) {
            soloBack(drone);
            marked.remove(drone);
            launchOnly.remove(drone);
            // the pilot's AUTOLAUNCH refused by its phone (low battery, not level, FC NOT READY ...): the alert and the OSD,
            // as a launch that failed (2026-11-25, review R15: only the log had it)
            String why = de.droiddrone.common.launch.LaunchSequence.reasonWord(s.reason);
            // the lab, 2026-11-25: a reserve's NOT LAUNCHED was a plain log line, and 10 s later "LAUNCH FAILED: ...: NOT
            // LAUNCHED" from its launch view - now said once, at once (the view's own alert no more)
            if (news && s.state == de.droiddrone.common.launch.LaunchSequence.NOT_LAUNCHED)
                problem("NOT LAUNCHED: " + drone + (why.isEmpty() ? "" : " - " + why) + (next ? ". The next reserve is called." : "."));
            if (news && s.state == de.droiddrone.common.launch.LaunchSequence.LAUNCH_FAILED && s.reason != de.droiddrone.common.launch.LaunchSequence.LANDED)
                problem("LAUNCH FAILED: " + drone + " - "
                    + de.droiddrone.common.launch.LaunchSequence.reasonWord(s.reason) + (next ? ". The next reserve is called." : "."));
        }
        joinReserve(drone, s);
    }

    /**
     * AC-5 / AL-9 / AL-10: past the floor and on its way, it joins whoever is the lead now - the group's (a new place at
     * the end, up into it from below: the WEDGE; 2026-12-01, Q-76: down outside the wedge, away from the lead, and in low
     * under it - before, down the BACK shaft); with the group lost, a new group round the drone
     * the pilot flies; with neither, it holds in its approach layer and the pilot is told. The group refuses it when no
     * layer is under the ceiling (AC-13): it holds and is asked again. Asked again at each of its reports, so a group lost
     * after it joined (before it reached its place) is handled the same way. A cancel after arming changes nothing (FA10).
     */
    private void joinReserve(String drone, de.droiddrone.common.launch.LaunchWire.Status s) {
        if (s.passedFloor && de.droiddrone.common.launch.LaunchSequence.motorsMayRun(s.state) && pilotsOwn(drone)) {
            // the pilot's now - flown here, or the group's lead (DISCARD LEAD's take-over): no reserve, its call is over
            // (2026-11-25, review R8: before, "R1 holds: no lead to join" about the pilot's own drone, it could be made
            // a follower of its own group, and its call never ended - the OSD kept "+1 RESERVE R1" for good). Past the
            // floor only, as every join: its launch view has ended by then
            callOver(drone);
            return;
        }
        if (launchOnly.contains(drone)) {
            // AUTOLAUNCH: it holds where it climbed to while there is no formation; once one is up it joins it, as a
            // reserve does (2026-11-24, the pilot: "If there becomes one available after it has launched it joins")
            GroupLink gl = link;
            if (gl == null || !gl.active() || !s.passedFloor || launchToPoint.containsKey(drone)) { // 2026-12-01 (Q-79): its point next
                if (s.state == de.droiddrone.common.launch.LaunchSequence.ON_THE_WAY) {
                    // up: no reserve on the ground any more (2026-11-25, review R11: still marked, DISPATCH counted it and
                    // sent it a route and a launch its phone ignored - again for good -, GROUP FLIGHT listed it a reserve)
                    marked.remove(drone);
                    // 2026-11-27 lab-group-buttons (lab-0100): the height it holds at - its own layer (AC-2), not the floor
                    // for all ("holds at 40 m" from drones holding at 50 and 60 m)
                    if (heldSaid.add(drone) && !launchToPoint.containsKey(drone)) // 2026-12-01 (Q-79): its point next, said then
                        host.log("AUTOLAUNCH: " + drone + " holds at " + Math.round(heldAt(drone)) + " m; it joins the next formation.");
                }
                return;
            }
            launchOnly.remove(drone);
            // 2026-11-26 (Q-72's review): "joins the formation" here, then "holds: no layer under the ceiling" (Q-71) - it
            // is asked in; "X joins the group." or the hold line says how that went
            host.log("AUTOLAUNCH: " + drone + " asked into the formation.");
        }
        if (!s.passedFloor || settled.contains(drone) || s.state == de.droiddrone.common.launch.LaunchSequence.IN_GROUP
                || !de.droiddrone.common.launch.LaunchSequence.motorsMayRun(s.state)) return;
        GroupLink l = link;
        if (l == null || forming.contains(drone)) return;
        // the lab, 2026-11-25 (call-reserve scene): a launch word of a drone not flying - an old launch of its phone's, never
        // ended - made a reserve asleep on the ground join the drone flown here, and it "ARRIVED". Its own fresh report
        // must say it flies (armed, not landed): asked again at its next word, and each tick
        if (!flyingNow(drone)) return;
        de.droiddrone.pc.air.GroupController g = l.controller();
        if (g != null && joinedTo.get(drone) == g) return; // in this group already
        // F-179 (2026-11-26, the lab's L10): a member of this group already - put in by START, or by CALL RESERVE's
        // answer in the air with no group yet (start(), not this way) - is no reserve to take in. Its launch's words
        // kept coming, and the first made it one again: "X joins the group." 0.2 s after "FOLLOW GROUP: 3 followers",
        // back to APPROACH, a new place at the wedge's end, for all three. Noted as joined: its call ends once it is in
        // its place (noteSettled), as a joined reserve's does
        de.droiddrone.pc.air.GroupController.State member = l.memberState(drone);
        if (g != null && member != null && member != de.droiddrone.pc.air.GroupController.State.GONE) {
            joined.add(drone);
            joinedTo.put(drone, g);
            holdSaid.remove(drone);
            marked.remove(drone);
            soloBack(drone); // a follower: its exit plan sets its return height (AC-41), as when it joined
            return;
        }
        de.droiddrone.pc.launch.ReserveRules.Decision d = de.droiddrone.pc.launch.ReserveRules.joinWhom(
                g == null ? null : l.lead(), host.flownPhone(), drone);
        switch (d.join()) {
            case GROUP -> {
                FleetStatus st = l.status(drone);
                if (st == null) return;
                // AC-5: the approach layer it was called to; none (NaN): the group's next, refused over the ceiling (AC-13,
                // 2026-11-25 WEDGE: before, it was sent there all the same) - it holds where it is, asked again at its next word
                if (!l.addReserve(drone, st.battery == 255 ? 50 : st.battery, columnsFree.layerOf(drone), de.droiddrone.pc.MonoClock.ms())) { // GU-9: under the group's lock
                    // Q-71 (2026-11-26, the pilot: hold, "make sure to have the log note if this happens"): said once, in
                    // the log and on the OSD, and again when it joins
                    if (noLayerSaid.add(drone)) problem(drone + " holds: " + notTaken(l) + " - joins when one frees.");
                    return;
                }
                if (noLayerSaid.remove(drone)) host.log(drone + " joins: a layer under the ceiling is free.");
                boolean again = joined.contains(drone);
                joined.add(drone);
                joinedTo.put(drone, g);
                holdSaid.remove(drone);
                marked.remove(drone);
                soloBack(drone); // a follower now: its exit plan sets its return height (AC-41)
                host.log(again ? drone + " joins " + d.lead() + "'s group." : drone + " joins the group.");
            }
            case NEW_GROUP -> {
                // one group forming at a time: the next reserve joins it once it is up (2026-11-25, review R6: a second
                // one past the floor while the first's group was forming formed one of its own, which replaced it)
                if (!forming.isEmpty()) return;
                holdSaid.remove(drone);
                marked.remove(drone);
                soloBack(drone); // in a group now: its exit plan sets its return height (AC-41)
                forming.add(drone);
                host.log(drone + ": group lost - joins " + d.lead() + ".");
                start(d.lead(), List.of(drone), why -> {
                    forming.remove(drone);
                    GroupLink k = link;
                    if (why == null && k != null) {
                        joined.add(drone);
                        joinedTo.put(drone, k.controller());
                    }
                });
            }
            case HOLD -> {
                if (holdSaid.add(drone)) host.alert(drone + " holds: no lead to join.");
            }
        }
    }

    /**
     * The pilot's now (flown here, or the group's lead): no reserve any more - its call is over and its column and
     * approach layer free (ReserveQueue.over), once (R8). Q-72 (2026-11-26): also at DISCARD LEAD for a reserve made the
     * lead on its way - at once, not at its next launch word.
     */
    private void callOver(String drone) {
        if (!settled.add(drone)) return;
        launchOnly.remove(drone);
        holdSaid.remove(drone);
        marked.remove(drone);
        if (reserves != null) reserves.over(drone);
    }

    /**
     * F-200 (2026-11-26): the drone's own fleet report, fresh - TRUE: landed or disarmed, FALSE: armed in the air; null:
     * none fresh. For the window's disconnect words when its link never said armed or not.
     */
    Boolean reportsDown(String drone) {
        GroupLink l = link;
        FleetStatus s = l == null || drone == null ? null : l.status(drone);
        if (s == null || l.heardAgoMs(drone, de.droiddrone.pc.MonoClock.ms()) > STALE_REPORT_MS) return null;
        return !s.has(FleetStatus.ARMED) || s.has(FleetStatus.LANDED);
    }

    /** Its fresh fleet report says it flies: armed, not landed. */
    private boolean flyingNow(String drone) {
        GroupLink l = link;
        FleetStatus s = l == null ? null : l.status(drone);
        return s != null && l.heardAgoMs(drone, de.droiddrone.pc.MonoClock.ms()) <= REPORTING_MS && s.has(FleetStatus.ARMED)
                && !s.has(FleetStatus.LANDED);
    }

    /** The drone is the pilot's: flown here, or the group's lead. */
    private boolean pilotsOwn(String drone) {
        if (drone.equalsIgnoreCase(String.valueOf(host.flownPhone()))) return true;
        GroupLink l = link;
        return l != null && l.active() && drone.equalsIgnoreCase(String.valueOf(l.lead()));
    }

    /** AC-4 / AC-5: a reserve's column and its approach layer - one each, never two columns closer than 2 x 10 m. */
    private final class ColumnsFree implements de.droiddrone.pc.launch.LaunchAirspace {
        private final java.util.Map<String, double[]> columns = new java.util.HashMap<>();
        /** Each called reserve's approach layer (AMSL) until it is in the group or gone. */
        private final java.util.Map<String, Double> layers = new java.util.HashMap<>();
        /** The same for reserves called with no group yet: metres over their own take-off points. */
        private final java.util.Map<String, Double> solo = new java.util.HashMap<>();

        /**
         * AC-5 / FA20: an approach layer of its own - the group's next, one spacing higher for each reserve already on
         * its way and not yet joined (before, every call got the same one: the second press was NO LAYER FREE while the
         * first climbed). AC-13: none over the ceiling (NaN: NO LAYER FREE). Metres above its own take-off point.
         */
        public double approachLayerFor(String drone, double lat, double lon) {
            GroupLink l = link;
            if (launchOnly.contains(drone) || l == null || !l.active() || Double.isNaN(l.nextApproachAlt())) {
                // no group yet: over the floor, one layer higher for each reserve already on its way (2026-11-24: x2
                // pressed, the second was NO LAYER FREE - both were given the same height). AUTOLAUNCH: the floor itself
                // 2026-11-27 lab-group-buttons: worked out in soloLayer, so AUTOLAUNCH's words can say the same height
                double h = soloLayer(drone, launchOnly.contains(drone) ? floorM : approachFor(drone));
                if (Double.isNaN(h)) return Double.NaN;
                solo.put(drone, h);
                return h;
            }
            double amsl = l.nextApproachAlt(), step = design().layerM();
            boolean moved = true;
            while (moved) {
                moved = false;
                for (java.util.Map.Entry<String, Double> e : layers.entrySet()) {
                    if (!e.getKey().equals(drone) && Math.abs(e.getValue() - amsl) < step - 0.5) {
                        amsl = e.getValue() + step;
                        moved = true;
                    }
                }
            }
            double ground = l.groundAmsl();
            // AC-13: the group's next layer may be over the ceiling (2026-11-25 WEDGE: nextApproachAlt doesn't check it)
            if (!Double.isNaN(ground) && !de.droiddrone.pc.air.GroupDesign.underCeiling(design(), amsl - ground)) return Double.NaN;
            layers.put(drone, amsl);
            FleetStatus s = l.status(drone);
            return Math.max(floorM, amsl - (s == null ? 0 : s.homeAmsl));
        }

        /**
         * 2026-11-27 lab-group-buttons (lab-0100): the no-group height (m over its take-off point) from start up, one
         * layer step past every other reserve out with no group (AC-2 / AC-5: drones out of a group never share a layer
         * within 500 m - LayerTable - so three AUTOLAUNCHes 25 m apart hold at the floor, a step and two steps over it);
         * NaN: over the ceiling (AC-13). Nothing is reserved: approachLayerFor takes it, AUTOLAUNCH's menu and words
         * say it. Before, those said the floor for all three while the second and third flew 10 and 20 m higher.
         */
        double soloLayer(String drone, double start) {
            double h = start, step = design().layerM();
            boolean moved = true;
            while (moved) {
                moved = false;
                for (java.util.Map.Entry<String, Double> e : solo.entrySet()) {
                    if (!e.getKey().equals(drone) && Math.abs(e.getValue() - h) < step - 0.5) {
                        h = e.getValue() + step;
                        moved = true;
                    }
                }
            }
            return h > de.droiddrone.pc.air.GroupDesign.ceiling(design()) + 1e-6 ? Double.NaN : h;
        }

        /** 2026-11-27 lab-group-buttons: the no-group height this drone was given (m over its take-off point), NaN: none. */
        double soloOf(String drone) {
            Double h = solo.get(drone);
            return h == null ? Double.NaN : h;
        }

        /** The approach layer (AMSL) this reserve was called to, NaN: none. */
        double layerOf(String drone) {
            Double a = layers.get(drone);
            return a == null ? Double.NaN : a;
        }

        public boolean reserveColumn(String drone, double lat, double lon, double radiusM, double topM) {
            for (java.util.Map.Entry<String, double[]> c : columns.entrySet()) {
                if (c.getKey().equals(drone)) continue;
                if (de.droiddrone.common.group.GeoLocal.distance(c.getValue()[0], c.getValue()[1], lat, lon) < 2 * radiusM) return false;
            }
            columns.put(drone, new double[]{lat, lon});
            return true;
        }

        public void releaseColumn(String drone) {
            columns.remove(drone);
        }

        public void releaseLayer(String drone) {
            layers.remove(drone);
            solo.remove(drone);
        }

        /** Its approach raised over the ground on its way: the group's layer (AMSL) and the no-group height alike. */
        void raised(String drone, double amsl, double rel) {
            if (layers.containsKey(drone)) layers.put(drone, amsl);
            if (solo.containsKey(drone)) solo.put(drone, rel);
        }
    }

    private final Host host;
    private final Set<String> chosen = new LinkedHashSet<>();
    private GroupLink link;
    /** close() was called: no new group link after it. */
    private volatile boolean closed;
    private double floorM = 40;

    FleetOps(Host host) {
        this.host = host;
    }

    boolean active() {
        GroupLink l = link;
        return l != null && l.active();
    }

    /**
     * GU-8 at the click, not only when the menu is made: a menu opened on the pilot's PC and clicked after it became a
     * watcher (the link handed to a spectator's, an observation started) marked, dispatched or took control all the same.
     */
    private List<JMenuItem> guarded(List<JMenuItem> items) {
        for (JMenuItem i : items) {
            java.awt.event.ActionListener[] was = i.getActionListeners();
            for (java.awt.event.ActionListener l : was) i.removeActionListener(l);
            i.addActionListener(e -> {
                if (host.watchOnly() || closed) {
                    host.log("Watching only: " + i.getText() + " not done.");
                    return;
                }
                for (java.awt.event.ActionListener l : was) l.actionPerformed(e);
            });
        }
        return items;
    }

    /** 2026-12-01 (Q-85): DISCARD LEAD on the radio with no drone connected - why it isn't done. */
    static final String DISCARD_NO_DRONE = "DISCARD LEAD: no drone connected - not done.";

    /**
     * 2026-12-01 (Q-85, the pilot: "say" - "Read them always: CALL RESERVE works, DISCARD says why not"): the radio's
     * switch with no drone connected (the window's IdleFleetSwitches). Before, nothing read them then: a press did nothing
     * and nothing was said. CALL RESERVE as ever (it joins the group in the air, or says why not); DISCARD LEAD says why not.
     */
    void onSwitchNoDrone(int event) {
        if (host.watchOnly() || closed) return; // GU-8; nothing after close
        if (FleetSwitches.kind(event) == FleetSwitches.DISCARD_LEAD) {
            SwingUtilities.invokeLater(() -> problem(DISCARD_NO_DRONE));
            return;
        }
        onSwitch(event);
    }

    /** The radio's switch: DISCARD LEAD (FL-6) here; CALL RESERVE is the reserves'. Called off the stick thread's back. */
    void onSwitch(int event) {
        if (host.watchOnly() || closed) return; // GU-8; nothing after close
        if (FleetSwitches.kind(event) == FleetSwitches.CALL_RESERVE) {
            int n = FleetSwitches.calls(event); // pressed n times: the n soonest (2026-11-24, the pilot)
            SwingUtilities.invokeLater(() -> callReserves(n));
            return;
        }
        if (event != FleetSwitches.DISCARD_LEAD) return;
        SwingUtilities.invokeLater(() -> {
            GroupLink l = link;
            if (l == null || !l.active()) {
                discardWithoutGroup();
                return;
            }
            long now = de.droiddrone.pc.MonoClock.ms();
            // F-207 (2026-11-26, the pilot's session: NEW LEAD MobileMike, 0.6 s later NEW LEAD MobileNovember): a press
            // while the last take-over is still settling - its link not up with its FC's word yet - does nothing
            if (takeOverSettling(now)) {
                problem("DISCARD LEAD: wait - the new lead is still being taken over.");
                return;
            }
            String groupLead = l.lead(); // the drone discarded: the group's lead, not always the one flown here (R19)
            boolean flownHere = groupLead != null && groupLead.equalsIgnoreCase(String.valueOf(host.flownPhone()));
            // F-207: in flight, armed, with link - its own fresh report says so, or (flown here) the pilot link's FC. Before,
            // only the pilot link's word counted, and a take-over's link knows nothing for its first second (ArduPilot's
            // info, two statuses in a row for ARMED): MobileLima and MobileMike, discarded 1.0 and 0.6 s after they were
            // taken over, were never kept to join. Asked before the hand-over: the link to it ends with it
            // F-205 (2026-11-26, the pilot's session, 12:46:59): only a lead in flight - MobileMike, landed 12 s before and
            // still armed, was made a follower and took off by itself to 45 m, with none of AUTOLAUNCH's checks. One on the
            // ground is left as it is
            boolean wasOnGround = groupLead != null && onTheGround(groupLead);
            boolean wasFlying = groupLead != null && !wasOnGround && (flyingNow(groupLead) || flownHere && host.flownArmed());
            int wasMode = flownHere ? host.flownArduMode() : -1; // Q-40: going home (RTL, LAND) - no follower; -1: its report's
            String next = l.discardLead(now);
            if (next == null && !l.handingOver()) {
                // nobody of the group flies yet, but a reserve is on its way to it (2026-11-25, the pilot: "it should just
                // give control to one of the drones moving instead of giving a warning"): it joins now, as on its
                // approach, and takes over at once (GroupController.discardLead: the one on its way closest to the lead)
                String r = reserveOnItsWay();
                if (r != null) {
                    FleetStatus st = l.status(r);
                    // NaN: the group's next layer, refused over the ceiling (AC-13, 2026-11-25 WEDGE) - never sent there
                    if (l.addReserve(r, st == null || st.battery == 255 ? 50 : st.battery, Double.NaN, now)) {
                        joinedTo.put(r, l.controller());
                        next = l.discardLead(now);
                    } else if (l.leadFromOutside(r, now)) {
                        // Q-72 (2026-11-26, the pilot: "Make that reserve the new lead at once (it never flies the
                        // layer)"): no layer under the ceiling for it - the group's lead at once, never a member (no layer,
                        // no place). Before, "no other drone flying to take over". Its call ends, its column and approach
                        // layer free; the group sets a lead's return height (FleetCmd.lead), as a reserve's that joined
                        next = r;
                        callOver(r);
                        noLayerSaid.remove(r);
                        columnsFree.releaseColumn(r);
                        columnsFree.releaseLayer(r);
                        soloBack(r);
                        String said = "DISCARD LEAD: " + r + " (on its way) is the new lead.";
                        host.log(said);
                        osdNotice(said);
                    } else {
                        host.log("DISCARD LEAD: " + r + " not taken: " + notTaken(l) + ".");
                    }
                }
            }
            if (next == null) {
                problem(l.handingOver() ? "DISCARD LEAD: wait - the new lead is still leaving the group."
                        : "DISCARD LEAD: no other drone flying to take over.");
                return;
            }
            newLeadLeaving = next;
            pilotsModeFor = null; // AG-REVIEW: an earlier new lead's look is over
            newLeadSince = now; // F-114: NEW_LEAD_OUT_MS from here
            progressAt = now; // F-116: its way out watched from here
            flyOutTaken = false;
            bestExitM = Double.MAX_VALUE;
            lastExit = null;
            flyOutAt = 0;
            flyOutSaid = flyOutRefusedSaid = guidedBackSaid = false;
            // 2026-11-24, the pilot: "If a drone is discarded while in flight armed and with link. It joins as a follower
            // of the new lead" - before, it was left holding where it was. Only the group's lead (2026-11-25, review
            // R19: a drone flown here that wasn't the lead was made a follower), and once the new lead is out
            if (groupLead != null && !groupLead.equalsIgnoreCase(next)) {
                if (wasFlying) {
                    // F-207: kept with every other one still waiting - before, one slot: the next DISCARD's lead took it
                    discarded.remove(groupLead);
                    discarded.put(groupLead, new Discarded(next, wasMode, l.controller()));
                    joinDiscarded(); // at once when the new lead needs no way out (it was on its way, in no place)
                } else {
                    host.log(wasOnGround ? onGroundSaid(groupLead) : "DISCARD LEAD: " + groupLead + " not heard - not in the group.");
                }
            }
        });
    }

    /**
     * F-207: a discarded lead waiting to join: the new lead it waits for (out of the group first), its ArduPilot mode when
     * DISCARD LEAD was pressed (Q-40; -1: not known), the group it joins.
     */
    private record Discarded(String to, int mode, de.droiddrone.pc.air.GroupController from) {}

    /**
     * F-207 (2026-11-26, the pilot's session): DISCARD LEAD's old leads waiting to join, in the order discarded - all of
     * them. Before, one slot: a DISCARD before the last one had joined took its place, and that lead was never a follower.
     */
    private final java.util.Map<String, Discarded> discarded = new java.util.LinkedHashMap<>();
    /** A discarded lead joins the group only if heard this recently (its fleet reports come once a second). */
    static final long DISCARDED_HEARD_MS = 5000;

    /**
     * F-205: under this height over its home a drone is on the ground. The phone's LANDED means disarmed (Mavlink.fillStatus):
     * an ArduPilot drone landed by the pilot stays ARMED, and its report says nothing else of it.
     */
    static final double ON_GROUND_M = 3;

    /**
     * F-205 (2026-11-26): on the ground by its fresh fleet report - disarmed (LANDED), or under {@link #ON_GROUND_M} over
     * its home, armed or not. False: in the air, or not known (no fresh report, its home not known).
     */
    private boolean onTheGround(String drone) {
        GroupLink l = link;
        FleetStatus s = l == null ? null : l.status(drone);
        if (s == null || l.heardAgoMs(drone, de.droiddrone.pc.MonoClock.ms()) > REPORTING_MS) return false;
        return s.has(FleetStatus.LANDED) || heightOverHome(s) < ON_GROUND_M; // NaN (home not known): not by its height
    }

    /** F-205: a discarded lead on the ground is left as it is - said in one line. */
    private static String onGroundSaid(String drone) {
        return "DISCARD LEAD: " + drone + " is on the ground - not made a follower.";
    }

    /** F-207: a discarded lead waiting to join (it joins by itself: no reserve for CALL RESERVE). */
    private boolean waitingToJoin(String drone) {
        for (String d : discarded.keySet()) if (d.equalsIgnoreCase(drone)) return true;
        return false;
    }

    /**
     * DISCARD LEAD's old lead joins the new lead's group as a follower once the new lead is out of it (2026-11-25, review
     * R2): until then the group takes the old one's reports for its lead's - none came for it as a member, and the next
     * tick had it LOST ("LINK LOST", the critical alert, on every DISCARD in flight). Asked again at each tick.
     * F-207 (2026-11-26): every one waiting, each once its own new lead is out - at once when the group has moved on.
     * One the pilot flies again, or down, is dropped at once; each drop and each join said in one line.
     */
    private void joinDiscarded() {
        if (discarded.isEmpty()) return;
        GroupLink l = link;
        if (closed) {
            discarded.clear();
            return;
        }
        for (java.util.Map.Entry<String, Discarded> e : new ArrayList<>(discarded.entrySet())) {
            String d = e.getKey();
            Discarded w = e.getValue();
            if (l == null || !l.active() || l.controller() != w.from()) {
                discarded.remove(d); // the group ended (or is another): nothing to join
                host.log("DISCARD LEAD: " + d + " not in the group - the group ended.");
                continue;
            }
            if (pilotsOwn(d)) { // F-207: taken again (PILOT UAV), or the group's lead again: the pilot's, no follower
                discarded.remove(d);
                host.log("DISCARD LEAD: " + d + " flown here - not in the group.");
                continue;
            }
            de.droiddrone.pc.air.GroupController.State in = l.memberState(d);
            if (in != null && in != de.droiddrone.pc.air.GroupController.State.GONE) {
                discarded.remove(d); // in the group already: never added twice (a second time, back to its approach)
                continue;
            }
            FleetStatus st = l.status(d);
            // down meanwhile: disarmed, or (F-205) landed and still armed - its height over home says so
            if (st != null && (!st.has(FleetStatus.ARMED) || st.has(FleetStatus.LANDED) || heightOverHome(st) < ON_GROUND_M)) {
                discarded.remove(d);
                host.log(onGroundSaid(d));
                continue;
            }
            // F-207: its own new lead still on its way out (the group still takes this one's reports for its lead's).
            // Before, the group's hand-over at all: a lead discarded since made the earlier one wait for the later one
            if (l.memberState(w.to()) == de.droiddrone.pc.air.GroupController.State.LEAVING) continue;
            discarded.remove(d);
            // Q-40 (2026-11-25, the pilot: "never"): a lead going home or coming down (RTL, LAND - GPS RESCUE sent it) is
            // never made a follower - the follower's GUIDED targets would take it out of its RTL. Its mode at DISCARD, or
            // its report's
            int going = goingHome(w.mode()) ? w.mode() : st != null && st.mode != 255 && goingHome(st.mode) ? st.mode : -1;
            if (going >= 0) {
                host.log("DISCARD LEAD: " + d + " in " + (going == de.droiddrone.pc.ArduModes.LAND ? "LAND" : "RTL")
                        + " - not in the group, it goes on.");
                continue;
            }
            // F-106 (2026-11-25, the test night's BTR run): a lead discarded because it broke - flown into the BTR, its link
            // gone - was still added as a follower: the group counted it ("2 FOLLOWERS") and LINK LOST sounded for it
            long heard = l.heardAgoMs(d, de.droiddrone.pc.MonoClock.ms());
            if (heard < 0 || heard > DISCARDED_HEARD_MS) {
                host.log("DISCARD LEAD: " + d + " not heard - not in the group.");
                continue;
            }
            InetSocketAddress a = host.addressOf(d);
            if (a != null) l.phone(d, a);
            // NaN: the group's next layer, refused over the ceiling (AC-13, 2026-11-25 WEDGE) - never sent there
            if (!l.addReserve(d, st == null || st.battery == 255 ? 50 : st.battery, Double.NaN, de.droiddrone.pc.MonoClock.ms())) {
                // 2026-12-01 (Q-88, the pilot: "join"): no layer under the ceiling - it holds (in the mode it was left in,
                // E3) and joins when one frees, as Q-71's reserves: the log says so once, and again when it joins; asked
                // again at each tick. The log only: the OSD keeps the new lead's line. Before, never in the group (Q-72's
                // case: a reserve made the lead, "Lead not in the group: no layer under the ceiling.")
                if (l.controller() != null) {
                    discarded.put(d, w);
                    if (noLayerSaid.add(d)) host.log("DISCARD LEAD: " + d + " holds: " + notTaken(l) + " - joins when one frees.");
                    continue;
                }
                host.log("DISCARD LEAD: " + d + " not in the group: " + notTaken(l) + ".");
                continue;
            }
            if (noLayerSaid.remove(d)) host.log(d + " joins: a layer under the ceiling is free."); // 2026-12-01 (Q-88)
            l.track(List.of(d));
            // F-207: the group's lead now - its own new lead's group, led by a later one if the pilot has discarded since
            String lead = l.lead() != null ? l.lead() : w.to();
            host.log("DISCARD LEAD: " + d + " joins " + lead + "'s group as a follower.");
        }
    }

    /**
     * F-207: the last take-over - the drone the sticks went to as the group's new lead (DISCARD LEAD, or the group's own
     * hand-over) - and when (MonoClock ms); null: settled.
     */
    private String takenOver;
    private long takenOverAt;
    /** F-207: a take-over settles at the latest this long after it (the pilot pressed DISCARD 2 - 3 s apart on purpose). */
    static final long TAKE_OVER_SETTLE_MS = 2000;

    /**
     * F-207 (2026-11-26, the pilot's session: DISCARD 1.0 and 0.6 s after the last NEW LEAD): the last take-over is still
     * settling - the drone flown here is not it yet, or its FC's word (its mode, or ARMED) hasn't come - and not
     * {@link #TAKE_OVER_SETTLE_MS} old. DISCARD LEAD waits for it: a press then went through to a lead whose link knew
     * nothing yet, and the lead it discarded was never kept to join.
     */
    private boolean takeOverSettling(long now) {
        String d = takenOver;
        if (d == null) return false;
        boolean up = d.equalsIgnoreCase(String.valueOf(host.flownPhone())) && (host.flownArduMode() >= 0 || host.flownArmed());
        if (up || now - takenOverAt >= TAKE_OVER_SETTLE_MS) {
            takenOver = null;
            return false;
        }
        return true;
    }

    /** Q-40: an ArduPilot Copter mode that takes the drone home or down. */
    static boolean goingHome(int mode) {
        return mode == de.droiddrone.pc.ArduModes.RTL || mode == de.droiddrone.pc.ArduModes.LAND
                || mode == de.droiddrone.pc.ArduModes.SMART_RTL || mode == de.droiddrone.pc.ArduModes.AUTO_RTL;
    }

    /**
     * The reserve on its way to the group (past the floor: climbing, on the way, waiting for or in transit) closest to
     * the drone flown here; null: none. Not a DISPATCH, nor an AUTOLAUNCH that holds where it climbed to.
     */
    private String reserveOnItsWay() {
        GroupLink l = link;
        double[] lead = host.flownPosition();
        String best = null;
        double bestD = Double.MAX_VALUE;
        for (java.util.Map.Entry<String, de.droiddrone.common.launch.LaunchWire.Status> e : launches.entrySet()) {
            String d = e.getKey();
            de.droiddrone.common.launch.LaunchWire.Status s = e.getValue();
            if (dispatched.containsKey(d) || launchOnly.contains(d) || d.equalsIgnoreCase(String.valueOf(host.flownPhone()))) continue;
            // 2026-11-26 (finding 4, stale launch words; F-207's rule, as nearestAirborne's): a launch long over is no
            // launch now - its call ended here (in its place once, or the pilot's since) or its phone said IN GROUP, with no
            // order waiting. Its last word stays (the phone's stays ON THE WAY, nothing there knows the group's places): a
            // reserve that settled in a group the pilot then discarded flew alone "on its way" for good, and the next
            // DISCARD LEAD could take it into the group and hand it the sticks
            if (launchOver(d)) continue;
            boolean onItsWay = s.state == de.droiddrone.common.launch.LaunchSequence.ON_THE_WAY
                    || s.state == de.droiddrone.common.launch.LaunchSequence.WAITING_FOR_TRANSIT
                    || s.state == de.droiddrone.common.launch.LaunchSequence.IN_TRANSIT
                    || s.state == de.droiddrone.common.launch.LaunchSequence.CLIMBING && s.passedFloor;
            if (!onItsWay) continue;
            FleetStatus st = l == null ? null : l.status(d);
            // really flying there: heard lately, armed, in the group (if at all) only on its way (2026-11-25, review R7:
            // the last launch word was enough - the sticks went to a reserve lost in the group, nobody hearing it)
            if (st == null || l.heardAgoMs(d, de.droiddrone.pc.MonoClock.ms()) > ON_ITS_WAY_HEARD_MS || !st.has(FleetStatus.ARMED)
                    || st.has(FleetStatus.LANDED)) continue;
            de.droiddrone.pc.air.GroupController.State in = l.memberState(d);
            if (in != null && in != de.droiddrone.pc.air.GroupController.State.APPROACH
                    && in != de.droiddrone.pc.air.GroupController.State.MOVING) continue;
            double dist = st == null || lead == null ? 1e9 : de.droiddrone.common.group.GeoLocal.distance(st.lat, st.lon, lead[0], lead[1]);
            if (best == null || dist < bestD) {
                best = d;
                bestD = dist;
            }
        }
        return best;
    }

    /** A reserve on its way takes over at DISCARD LEAD only when heard this lately. */
    static final long ON_ITS_WAY_HEARD_MS = 3000;

    /** DISCARD LEAD's new lead on its way out of the group (null: none): flown in POS HOLD once it is out. */
    private String newLeadLeaving;

    boolean newLeadLeaving() {
        return newLeadLeaving != null;
    }

    /**
     * 2026-11-24, the pilot ("when discard is pressed and the pilot gets controll of the new lead. Make it go into auto
     * when it leaves the formation"): the new lead leaves the group in GUIDED, where the sticks do nothing; once it is
     * out it goes to POS HOLD by itself - it holds where it is and flies on the sticks.
     */
    private void newLeadOut() {
        String d = newLeadLeaving;
        GroupLink l = link;
        if (d == null) return;
        if (l == null || !d.equalsIgnoreCase(String.valueOf(host.flownPhone()))) {
            if (l == null || !l.active()) newLeadLeaving = null; // the group ended: nothing to wait for
            return;
        }
        // F-114 (the lab retest): a way out still on its way may take GUIDED back - POS HOLD only after its answer, never
        // before it (a late one would put the drone back in GUIDED, the sticks dead)
        if (flyOutBusy) return;
        // F-118 (2026-11-25, the lab's BTR scene): GPS RESCUE's RTL went out, and 0.15 s later the way out took GUIDED back
        // (the telemetry still showed POS HOLD), then POS HOLD once out: the drone never came home. A mode the pilot asks
        // ends the way out at once: out of the group where it is, nothing more sent - the pilot's mode stands
        if (l.handingOver() && host.pilotAskedMode(newLeadSince)) {
            newLeadLeaving = null;
            l.outWhereItIs(d);
            host.log("NEW LEAD " + d + ": the pilot's mode - out of the group where it is.");
            pilotsModeFor = d; // AG-REVIEW: and looked at once its mode has had time to show
            pilotsModeAt = de.droiddrone.pc.MonoClock.ms();
            return;
        }
        if (l.handingOver()) { // still on its way out
            long now = de.droiddrone.pc.MonoClock.ms();
            if (givenUp(l, d, now)) notOut(l, d); // F-114 / F-116: the pilot flies it out
            else flyOut(l, d, now); // F-114: its phone drops the group's orders in the pilot's session
            return;
        }
        newLeadLeaving = null;
        // 2026-11-25 (test day, AG-REVIEW): out just as the pilot asked a mode (GPS RESCUE flipped in its last moment on
        // the way out): its telemetry still says GUIDED or nothing, and POS HOLD went over the pilot's RTL. As F-118's
        if (host.pilotAskedMode(newLeadSince)) {
            host.log("NEW LEAD " + d + " is out of the group: the pilot's mode - fly it.");
            pilotsModeFor = d;
            pilotsModeAt = de.droiddrone.pc.MonoClock.ms();
            return;
        }
        // F-116: POS HOLD only over GUIDED (or a mode not known) - a mode the pilot's switch or a failsafe chose stands
        int mode = host.flownArduMode();
        if (mode >= 0 && mode != de.droiddrone.pc.ArduModes.GUIDED) host.log("NEW LEAD " + d + " is out of the group - fly it.");
        else if (host.flownMode(de.droiddrone.pc.ArduModes.POSHOLD)) host.log("NEW LEAD " + d + " is out of the group: POS HOLD - fly it.");
    }

    /**
     * 2026-11-25 (test day, AG-REVIEW): the way out ended for the pilot's mode (F-118) sends nothing - but the pilot's ask
     * need not have reached the drone: an RTL flipped while armed wasn't known yet (Q-37, 2026-11-25: GPS RESCUE on
     * since before DISCARD LEAD, the case then, is no ask now). GuidedHandBack had left the new lead to FleetOps (it was
     * leaving), so it stayed in GUIDED in its cell, the sticks dead, nothing said. Still in GUIDED PILOTS_MODE_MS later
     * (its telemetry from after the ask by then), the pilot's mode goes again - the radio's own, as F-118 sends after a
     * take-back.
     */
    private void pilotsModeShown(long now) {
        String d = pilotsModeFor;
        if (d == null || now - pilotsModeAt < PILOTS_MODE_MS) return;
        pilotsModeFor = null;
        if (!d.equalsIgnoreCase(String.valueOf(host.flownPhone())) || host.flownArduMode() != de.droiddrone.pc.ArduModes.GUIDED) return;
        if (host.pilotModeAgain()) host.log("NEW LEAD " + d + ": still in GUIDED - the pilot's mode sent again.");
    }

    /** The new lead out for the pilot's mode, looked at this long after (null: none). */
    static final long PILOTS_MODE_MS = 3000;
    private String pilotsModeFor;
    private long pilotsModeAt;

    /**
     * F-116 (2026-11-25, the lab on real ArduPilot): the new lead, flown out, first went down about 15 m at under 1 m/s
     * (ArduPilot's own descent), then out at 8 m/s - the fixed 30 s came first: the safety net cut a way out that was
     * going fine. Now the PC gives up only when the new lead makes no way out for NO_PROGRESS_MS - no nearer its exit
     * point by PROGRESS_M, and no next point of its exit - or after NEW_LEAD_OUT_MS in all. One refused or stuck sooner
     * than before, so the sticks are the pilot's sooner.
     */
    private boolean givenUp(GroupLink l, String d, long now) {
        if (now - newLeadSince >= NEW_LEAD_OUT_MS) return true;
        // no way out taken yet (its tunnel's first heartbeat, the hand-over's first second): FIRST_WAY_OUT_MS for that
        if (!flyOutTaken) return now - newLeadSince >= FIRST_WAY_OUT_MS;
        double[] to = l.exitTarget(d); // {lat, lon, altAmsl, m/s}
        FleetStatus st = l.status(d);
        if (to != null && st != null && !(st.lat == 0 && st.lon == 0) && l.heardAgoMs(d, now) >= 0 && l.heardAgoMs(d, now) <= 3000) {
            double m = Math.hypot(de.droiddrone.common.group.GeoLocal.distance(st.lat, st.lon, to[0], to[1]), st.altAmsl - to[2]);
            double[] was = lastExit;
            boolean nextPoint = was != null && (de.droiddrone.common.group.GeoLocal.distance(was[0], was[1], to[0], to[1]) > NEXT_POINT_M
                    || Math.abs(was[2] - to[2]) > NEXT_POINT_M);
            if (was == null || nextPoint) bestExitM = m; // a new point: measured from here
            if (m < bestExitM - PROGRESS_M || nextPoint || m <= ARRIVED_M) { // at its point: waiting for the next, not stuck
                bestExitM = m;
                progressAt = now;
            }
            if (was == null || nextPoint) lastExit = to.clone();
        } else {
            progressAt = now; // not seen now (no fresh report, no exit point): not judged - NEW_LEAD_OUT_MS still holds
        }
        return now - progressAt >= NO_PROGRESS_MS;
    }

    /**
     * F-114 (2026-11-25, the SITL lab): the new lead is flown here at once, and its phone drops the group's orders while a
     * pilot session is up - its follower's rules stop (FleetRole, FL-7). If the session came before its way out, it stayed
     * in its cell in GUIDED (the sticks do nothing there): never out, never POS HOLD (24 s in one run, never in 90 s in the
     * next). So while it is leaving, the PC flies it out itself: the point the group's exit has for it now (GroupLink.
     * exitTarget), a GUIDED reposition through the pilot link every FLY_OUT_EVERY_MS. It never changes the mode: out of
     * GUIDED (the pilot's switch, a failsafe) ArduPilot refuses it, so it never fights the pilot or a POS HOLD sent here.
     */
    static final long FLY_OUT_EVERY_MS = 1500;
    /**
     * F-114: not out of the group this long after DISCARD LEAD - the PC stops waiting: POS HOLD, the pilot flies it out.
     * F-116: 90 s in all (was 30); it stops sooner when no way out is made for NO_PROGRESS_MS.
     */
    static final long NEW_LEAD_OUT_MS = 90_000;
    /** F-116: no way out made this long (no PROGRESS_M nearer its exit point, no next point): the PC stops waiting. */
    static final long NO_PROGRESS_MS = 10_000;
    /**
     * F-152: the drone flown here is in the mode the radio's switch stands at. The pilot asked none since DISCARD LEAD
     * (pilotAskedMode), so it came with the sticks. Not known: false.
     */
    private boolean switchsModeNow() {
        int m = host.flownArduMode();
        return m >= 0 && m == host.pilotSwitchMode();
    }

    /** F-116: no way out taken at all this long after DISCARD LEAD (refused, its tunnel silent): the PC stops waiting. */
    static final long FIRST_WAY_OUT_MS = 20_000;
    /** F-116: a way out has been taken since DISCARD LEAD (the no-progress watch counts from then). */
    private volatile boolean flyOutTaken;
    static final double PROGRESS_M = 2, NEXT_POINT_M = 5, ARRIVED_M = 4;
    /** F-116: when the new lead last made way out, its least distance to the exit point, and that point. */
    private long progressAt;
    private double bestExitM;
    private double[] lastExit;
    /** F-114: when DISCARD LEAD named the new lead, when its way out was last sent, one on its way now; said once each. */
    private long newLeadSince, flyOutAt;
    private volatile boolean flyOutBusy;
    private boolean flyOutSaid, flyOutRefusedSaid, guidedBackSaid;

    private void flyOut(GroupLink l, String d, long now) {
        if (flyOutBusy || now - flyOutAt < FLY_OUT_EVERY_MS) return;
        double[] to = l.exitTarget(d); // {lat, lon, altAmsl, m/s} as of the last tick
        if (to == null) return;
        flyOutAt = now;
        flyOutBusy = true;
        long since = newLeadSince;
        Thread t = new Thread(() -> { // ArduPilot's answer comes through the phone: never on Swing's thread
            String why;
            boolean back = false;
            try {
                // F-118: asked again right before the reposition goes, never over a mode the pilot asked meanwhile
                // F-152 (2026-11-25, the pilot's lab test): once a way out was taken, GUIDED is taken back only from the
                // switch's mode (it came with the sticks). Any other is ArduPilot's own - its avoidance stopped it (LOITER)
                // and the take-back sent it on through the conflict 2 s later - and stands
                java.util.function.BooleanSupplier take = () -> !host.pilotAskedMode(since) && host.takeGuidedBack(since)
                        && (!flyOutTaken || switchsModeNow());
                back = take.getAsBoolean();
                why = host.flyOutTo(d, to[0], to[1], to[2], to[3], take);
                // F-118 (the lab): and if the pilot asked a mode while it was on its way, the pilot's mode goes again
                if (why == null && back && host.pilotAskedMode(since) && host.pilotModeAgain())
                    host.log("NEW LEAD " + d + ": the pilot's mode sent again.");
            } catch (RuntimeException e) {
                why = String.valueOf(e.getMessage());
            } finally {
                flyOutBusy = false;
            }
            String w = why;
            boolean tookBack = back && why == null;
            SwingUtilities.invokeLater(() -> {
                if (tookBack && d.equals(newLeadLeaving) && !guidedBackSaid) {
                    guidedBackSaid = true;
                    // 2026-11-25 (test day, AG-TIDY): no "the mode switch's mode came with the sticks" - since Q-4 a take-over
                    // in the air keeps its mode; the way out takes GUIDED back from a follower's hold (LOITER) as well
                    host.log("NEW LEAD " + d + ": GUIDED again to leave the group.");
                }
                flyOutAnswer(d, w);
            });
        }, "newLeadFlyOut");
        t.setDaemon(true);
        t.start();
    }

    private void flyOutAnswer(String d, String why) {
        if (!d.equals(newLeadLeaving)) return; // out (or given up) meanwhile
        if (why == null) {
            if (!flyOutTaken) progressAt = de.droiddrone.pc.MonoClock.ms(); // F-116: watched from its first way out
            flyOutTaken = true;
            if (!flyOutSaid) host.log("NEW LEAD " + d + ": flown out of the group from here.");
            flyOutSaid = true;
        } else if (!flyOutRefusedSaid) {
            flyOutRefusedSaid = true; // tried again all the same, until it is out or the safety net
            host.log("NEW LEAD " + d + ": not flown out from here (" + why + ").");
        }
    }

    /**
     * F-114's safety net: not out in NEW_LEAD_OUT_MS - POS HOLD now (the sticks fly it), the alert and the OSD tell the
     * pilot to fly it out, and the group takes it as out where it is: its lead, kept clear of as any lead.
     */
    private void notOut(GroupLink l, String d) {
        newLeadLeaving = null;
        l.outWhereItIs(d);
        // F-116: POS HOLD only over GUIDED (or a mode not known): never over a mode the pilot or a failsafe chose
        int mode = host.flownArduMode();
        if (mode < 0 || mode == de.droiddrone.pc.ArduModes.GUIDED) host.flownMode(de.droiddrone.pc.ArduModes.POSHOLD);
        problem("NEW LEAD " + d + ": FLY IT OUT OF THE GROUP");
    }

    /** Above the floor by this much: DISCARD LEAD's hold without a group. */
    static final double WAIT_ABOVE_FLOOR_M = 5;
    /** F-197: DISCARD LEAD while the drone flown here isn't identified yet. */
    static final String DISCARD_NOT_KNOWN = "DISCARD LEAD: the drone isn't known yet - press again.";
    /** Drones DISCARD LEAD left holding above the floor, waiting for the next drone the pilot flies to lead them. */
    private final java.util.Set<String> waiting = new java.util.LinkedHashSet<>();
    private boolean waitingStarting;

    /**
     * DISCARD LEAD with no follower group (2026-11-24, the pilot: "If discard is pressed and there is no follower group
     * and the drone is armed make the drone fly above the minimum height and be ready to join a group once the pilot
     * starts flying another drone"): the drone this PC flies climbs to the floor and a little over it where it is
     * (DO_REPOSITION, GUIDED) and holds; the next ArduPilot drone the pilot flies leads it as a FOLLOW GROUP
     * ({@link #startWaitingGroup}). On the ground, or nothing flown here: said why.
     */
    void discardWithoutGroup() {
        String flown = host.flownPhone();
        if (flown == null) {
            // F-197 (2026-11-26, the pilot's SITL session): pressed right after PILOT UAV, its flight controller not
            // identified yet - "no ArduPilot drone flown here" while one was
            problem(host.flownNotKnownYet() ? DISCARD_NOT_KNOWN : "DISCARD LEAD: no follower group, and no ArduPilot drone flown here.");
            return;
        }
        if (!host.flownArmed()) {
            // on the ground (2026-11-24, the pilot: "i am not able to discard while disarmed"): it becomes a reserve -
            // SAFE TO AUTOLAUNCH on the pilot's word, as any mark - and is called up once the next drone flown here is armed
            if (!isMarked(flown)) mark(flown);
            if (!isMarked(flown)) return; // refused (said why), or the pilot said no
            waitingGround.add(flown);
            flownAway.remove(flown.toLowerCase(java.util.Locale.ROOT));
            host.log("DISCARD LEAD: " + flown + " waits on the ground as a reserve; arm the next drone you fly and it comes up to it.");
            return;
        }
        double h = floorM + WAIT_ABOVE_FLOOR_M;
        Thread t = new Thread(() -> { // ArduPilot's answer comes through the phone: never on Swing's thread
            String why = host.holdAbove(h);
            SwingUtilities.invokeLater(() -> {
                if (why != null) {
                    problem("DISCARD LEAD: " + flown + " can't hold - " + why);
                    return;
                }
                waiting.add(flown);
                flownAway.remove(flown.toLowerCase(java.util.Locale.ROOT));
                host.log("DISCARD LEAD: " + flown + " climbs to " + Math.round(h) + " m and holds; the next drone you fly leads it.");
            });
        }, "discardHold");
        t.setDaemon(true);
        t.start();
    }

    /**
     * GUIDED POINT for a drone nobody pilots (2026-11-24, the pilot: "selected or flying"): its phone gets the commander's
     * point (FleetCmd CLEAR - the phone sends it in GUIDED, switching to GUIDED first) heightM over its home. Not a
     * follower (the group places it), never on a watching PC. Returns why not, or null: sent - "goes there" or "didn't
     * take it" is said once its reports tell ({@link #tickGuided}).
     */
    String guidedFor(String drone, double lat, double lon, double heightM) {
        if (host.watchOnly() || closed) return "watching only";
        GroupLink l = link;
        if (l != null && l.memberState(drone) != null) return drone + " flies in the group";
        FleetStatus s = l == null ? null : l.status(drone);
        if (s == null || s.homeAmsl == 0 || !s.has(FleetStatus.ARMED)) return drone + " isn't reported flying (no fresh report with its home)";
        // G6 (review 2026-11-25): asked again here - the height question is modal, and a pilot may have taken it meanwhile
        if (!guidable(drone)) return drone + (s.has(FleetStatus.PILOTED) ? " is piloted now" : " can't take one now");
        InetSocketAddress a = host.addressOf(drone);
        if (a == null) return drone + " isn't reachable";
        l.phone(drone, a);
        double amsl = s.homeAmsl + heightM;
        l.command(drone, de.droiddrone.common.FleetCmd.clear(lat, lon, amsl));
        long now = de.droiddrone.pc.MonoClock.ms();
        guidedOut.put(drone, new GuidedOut(lat, lon, amsl, heightM, now));
        return null;
    }

    /** 2026-12-01 (Q-79): GUIDED POINT HERE on the ground - its point once its AUTOLAUNCH is up: drone, {lat, lon, heightM, since}. */
    private final java.util.Map<String, double[]> launchToPoint = new java.util.LinkedHashMap<>();

    /**
     * 2026-12-01 (Q-79, the pilot: "make it autolaunch if able then move to the guided point, if not marked as safe to
     * autolaunch tell the user that"): GUIDED POINT HERE for the drone flown here while it is on the ground. Before, the
     * point went to the disarmed drone and nothing happened until someone flew it. Now, marked SAFE TO AUTOLAUNCH, it is
     * AUTOLAUNCHed (straight up over itself, every check of its phone's) and goes to the point once it holds up there
     * (guidedFor). The window ends its link first: its phone takes no launch while a pilot flies it.
     * @return null: launching; else why not, in a few words
     */
    String launchToPoint(String phone, double lat, double lon, double heightM) {
        if (host.watchOnly() || closed) return "watching only";
        if (!isMarked(phone)) return phone + GuidedPoint.NOT_MARKED;
        if (launching(phone) || launchToPoint.containsKey(phone)) return phone + " is launching already";
        launchToPoint.put(phone, new double[]{lat, lon, heightM, de.droiddrone.pc.MonoClock.ms()});
        autolaunch(phone);
        return null;
    }

    /** Q-79: once a second - a GUIDED POINT's AUTOLAUNCH up and holding: the point goes; not launched, or not up in time: said. */
    private void tickLaunchToPoint(long now) {
        for (java.util.Map.Entry<String, double[]> e : new ArrayList<>(launchToPoint.entrySet())) {
            String d = e.getKey();
            double[] p = e.getValue();
            de.droiddrone.common.launch.LaunchWire.Status s = launches.get(d);
            boolean up = s != null && s.state == de.droiddrone.common.launch.LaunchSequence.ON_THE_WAY && guidable(d);
            boolean on = launching(d) || autolaunchWaiting.containsKey(d);
            GuidedPoint.LaunchStep step = GuidedPoint.launchStep(on, up, now - (long) p[3]);
            if (step == GuidedPoint.LaunchStep.WAIT) continue;
            launchToPoint.remove(d);
            if (step == GuidedPoint.LaunchStep.SEND) {
                callOver(d); // its own now: no reserve, never asked into a formation
                String why = guidedFor(d, p[0], p[1], p[2]);
                if (why != null) problem("GUIDED POINT: " + why + ".");
                else host.log("GUIDED POINT: " + d + " up - to the point at " + Math.round(p[2]) + " m ...");
            } else {
                problem("GUIDED POINT: " + d + (step == GuidedPoint.LaunchStep.NOT_LAUNCHED ? " not launched" : " not up in time") + " - no point sent.");
            }
        }
    }

    /** Q-79: a GUIDED POINT waits for this drone's AUTOLAUNCH (tests). */
    boolean launchingToPoint(String phone) {
        return launchToPoint.containsKey(phone);
    }

    /**
     * G6 (review 2026-11-25): a GUIDED POINT sent to a drone nobody pilots went once and was called taken - its phone
     * drops the point without a word (piloted, no GNSS, another PC its commander). Now it is sent again every
     * {@link #GUIDED_RESEND_MS} until the drone's report says GUIDED, for {@link #GUIDED_TRY_MS} at most.
     */
    private static final class GuidedOut {
        final double lat, lon, amsl, heightM;
        final long firstAt;
        long lastAt;

        GuidedOut(double lat, double lon, double amsl, double heightM, long at) {
            this.lat = lat;
            this.lon = lon;
            this.amsl = amsl;
            this.heightM = heightM;
            this.firstAt = at;
            this.lastAt = at;
        }
    }

    static final long GUIDED_RESEND_MS = 1000, GUIDED_TRY_MS = 5000;
    private final java.util.Map<String, GuidedOut> guidedOut = new java.util.HashMap<>();

    /** G6: once a second (tickReserves) - each guided point again until a report since says GUIDED; else the pilot is told. */
    void tickGuided(long now) {
        GroupLink l = link;
        for (java.util.Iterator<java.util.Map.Entry<String, GuidedOut>> i = guidedOut.entrySet().iterator(); i.hasNext(); ) {
            java.util.Map.Entry<String, GuidedOut> e = i.next();
            String d = e.getKey();
            GuidedOut g = e.getValue();
            FleetStatus s = l == null ? null : l.status(d);
            // a report heard since the point went (both MonoClock) that says GUIDED
            if (s != null && s.mode == de.droiddrone.pc.ArduModes.GUIDED && l.heardAgoMs(d, now) <= now - g.firstAt) {
                i.remove();
                host.log("GUIDED POINT: " + d + " goes there at " + Math.round(g.heightM) + " m (GUIDED).");
                continue;
            }
            if (l == null || now - g.firstAt >= GUIDED_TRY_MS || !guidable(d)) {
                i.remove();
                problem("GUIDED POINT: " + d + " didn't take it."); // the log and the OSD
                continue;
            }
            if (now - g.lastAt < GUIDED_RESEND_MS) continue;
            g.lastAt = now;
            l.command(d, de.droiddrone.common.FleetCmd.clear(g.lat, g.lon, g.amsl));
        }
    }

    /**
     * 2026-12-01 (Q-80): a drone in the air on its own - not flown here, no pilot's link (its report says so), its fresh
     * report armed and not landed: OUT OF ACTION asks first and sends it home (sendHome).
     */
    boolean inTheAirOnItsOwn(String drone) {
        if (drone == null || drone.equalsIgnoreCase(String.valueOf(host.flownPhone())) || !flyingNow(drone)) return false;
        GroupLink l = link;
        FleetStatus s = l == null ? null : l.status(drone);
        return s != null && !s.has(FleetStatus.PILOTED);
    }

    /**
     * 2026-12-01 (Q-80, the pilot: "Ask first, then send it home (RTL) and mark it, as for the drone you fly"): OUT OF
     * ACTION on a drone in the air on its own. The group lets it go (a follower's phone takes GUIDED back over an RTL while
     * the group orders it), this PC's own plans for it end (its call, a guided point, DISCARD LEAD's wait), its phone is
     * told it is in no group (DISBAND: a reserve's or a holder's launch stands aside, Q-63), and RTL goes as a fleet
     * command - its phone passes its commander's FcCommand to the FC - again once a second, until a report shows RTL or
     * SendHome.WAIT_MS (FleetSendHome). Then then.run() on Swing's thread.
     * @return false: not sent - watching only, or not reachable from here (the caller marks it as before)
     */
    boolean sendHome(String drone, Runnable then) {
        InetSocketAddress a = host.addressOf(drone);
        if (a == null || host.watchOnly() || closed) return false;
        GroupLink l;
        try {
            l = ensureLink();
        } catch (java.io.IOException e) {
            return false;
        }
        l.phone(drone, a);
        if (l.letGo(drone)) host.log("OUT OF ACTION: " + drone + " leaves the group.");
        waiting.remove(drone);
        launchToPoint.remove(drone);
        guidedOut.remove(drone);
        if (launches.containsKey(drone)) callOver(drone);
        l.command(drone, de.droiddrone.common.FleetCmd.disband());
        long sentAt = de.droiddrone.pc.MonoClock.ms();
        FleetSendHome.start(() -> l.command(drone, de.droiddrone.common.FcCommand.mode(de.droiddrone.pc.ArduModes.RTL)), () -> {
            FleetStatus s = l.status(drone);
            long now = de.droiddrone.pc.MonoClock.ms();
            return s != null && s.mode == de.droiddrone.pc.ArduModes.RTL && l.heardAgoMs(drone, now) <= now - sentAt; // a report since
        }, host::log, drone, then);
        return true;
    }

    /** Q-6: the drone's home height above sea level as its fleet report says it; NaN: no report, or not known (0). */
    double homeAmslOf(String drone) {
        GroupLink l = link;
        FleetStatus s = l == null || drone == null ? null : l.status(drone);
        return s == null || s.homeAmsl == 0 ? Double.NaN : s.homeAmsl;
    }

    /** How long ago this drone's last fleet report came (ms); MAX_VALUE: never. */
    long heardAgoMs(String drone) {
        GroupLink l = link;
        return l == null || drone == null ? Long.MAX_VALUE : l.heardAgoMs(drone, de.droiddrone.pc.MonoClock.ms());
    }

    /** G3 (review 2026-11-25): a report of this drone came lately - it is awake (a sleeping phone sends none). */
    boolean reportingNow(String drone) {
        GroupLink l = link;
        return l != null && drone != null && l.heardAgoMs(drone, de.droiddrone.pc.MonoClock.ms()) <= REPORTING_MS;
    }

    /** A drone flying on its own that this PC may send a GUIDED POINT: armed, reported, no pilot, in no group. */
    boolean guidable(String drone) {
        GroupLink l = link;
        FleetStatus s = l == null ? null : l.status(drone);
        return !host.watchOnly() && s != null && s.has(FleetStatus.ARMED) && !s.has(FleetStatus.PILOTED) && s.homeAmsl != 0
                && l.memberState(drone) == null && l.heardAgoMs(drone, de.droiddrone.pc.MonoClock.ms()) < 30_000;
    }

    /** The drones waiting for a lead (DISCARD LEAD without a group). */
    java.util.Set<String> waiting() {
        return java.util.Collections.unmodifiableSet(waiting);
    }

    /** DISCARD LEAD on the ground: marked reserves called up once the next drone flown here is armed. */
    private final java.util.Set<String> waitingGround = new java.util.LinkedHashSet<>();

    java.util.Set<String> waitingOnGround() {
        return java.util.Collections.unmodifiableSet(waitingGround);
    }

    /**
     * The drones DISCARD LEAD left waiting (lower case) the pilot has flown another drone since: flown again, they wait no
     * more (2026-11-25, review R4: before, the OSD's next refresh found the drone still flown here - the pilot had not
     * left it yet - took that for "flown again itself" and forgot it within 250 ms).
     */
    private final Set<String> flownAway = new java.util.HashSet<>();

    /** True when this waiting drone is flown here again after another one; notes it when another one is flown now. */
    private boolean flownAgain(String waiter, String flown) {
        if (flown == null) return false;
        String w = waiter.toLowerCase(java.util.Locale.ROOT);
        if (!waiter.equalsIgnoreCase(flown)) {
            flownAway.add(w);
            return false;
        }
        return flownAway.contains(w);
    }

    /** The pilot flies another drone, armed: the reserves DISCARD LEAD left on the ground come up to it. */
    private void callWaitingGround() {
        if (waitingGround.isEmpty()) return;
        String flown = host.flownPhone();
        waitingGround.removeIf(d -> !isMarked(d) || flownAgain(d, flown)); // cleared, or flown again itself
        if (waitingGround.isEmpty() || flown == null || !host.flownArmed()) return;
        for (String d : waitingGround) if (d.equalsIgnoreCase(flown)) return; // still the drone flown at the discard
        java.util.Set<String> these = new java.util.HashSet<>();
        for (String d : waitingGround) these.add(d.toLowerCase(java.util.Locale.ROOT));
        int n = waitingGround.size();
        host.log("CALL RESERVE: " + String.join(", ", waitingGround) + " (waiting since DISCARD LEAD) to " + flown + ".");
        waitingGround.clear();
        callReserves(n, these);
    }

    /** Asked with the OSD's refresh: the pilot flies another drone now - it leads the waiting ones (FOLLOW GROUP). */
    private void startWaitingGroup() {
        if (waiting.isEmpty() || waitingStarting || active()) return;
        String flown = host.flownPhone();
        if (flown == null) return;
        waiting.removeIf(d -> flownAgain(d, flown)); // flown again itself: it waits no more
        if (waiting.isEmpty()) return;
        for (String d : waiting) if (d.equalsIgnoreCase(flown)) return; // still the drone flown at the discard: nobody to lead it
        List<String> followers = new ArrayList<>(waiting);
        waitingStarting = true;
        host.log("FOLLOW GROUP: " + flown + " leads " + String.join(", ", followers) + " (waiting since DISCARD LEAD).");
        start(flown, followers, why -> {
            waitingStarting = false;
            if (why == null) waiting.removeAll(followers);
            else problem("FOLLOW GROUP not started: " + why);
        });
    }

    /** The right-click menu's fleet items for a drone. */
    List<JMenuItem> items(String phone) {
        List<JMenuItem> out = new ArrayList<>();
        if (host.watchOnly()) return out; // GU-8: a spectator or observation PC shows the fleet, commands none of it
        if (isRover(phone)) return out; // B2 (review 2026-12-02): no AUTOLAUNCH, reserve or group items on a rover
        takeControlItems(phone, out); // FD-4
        viewItems(phone, out); // C3
        // AL-1: SAFE TO AUTOLAUNCH on any drone but the one flown (2026-11-24, the pilot's words for it)
        if (!phone.equalsIgnoreCase(String.valueOf(host.flownPhone()))) {
            JMenuItem m = new JMenuItem(isMarked(phone) ? UNMARK_ITEM : MARK_ITEM);
            // 2026-11-30 (suspected issues 5 and 6): why it can't be autolaunched - LOST, not ArduPilot, no fix. REMOVE FROM
            // RESERVE is never greyed; AUTOLAUNCH is, marked or not (it skipped the fix for every marked drone)
            String noLaunch = launchGreyed(phone);
            String noGps = isMarked(phone) ? null : noLaunch;
            if (noGps != null) { // AL-11: greyed out, with the reason
                m.setText(m.getText() + " (" + noGps + ")");
                m.setEnabled(false);
            }
            m.addActionListener(e -> {
                if (isMarked(phone)) unmark(phone);
                else mark(phone);
            });
            out.add(m);
            // AUTOLAUNCH (2026-11-24, the pilot): up to the floor over itself and hold there - marked or not
            if (!launching(phone)) {
                // 2026-11-27 lab-group-buttons (lab-0100): with no formation up, the height it will take - a layer over
                // each other one out with no group (AC-2); before, "(40 M)" on a drone sent to 50 m. A formation up: the
                // floor, as before (it goes into the formation)
                JMenuItem up = new JMenuItem(AUTOLAUNCH_ITEM + " (" + Math.round(active() ? floorM : autolaunchHeight(phone)) + " M)");
                if (noLaunch != null) {
                    up.setText(up.getText() + " (" + noLaunch + ")");
                    up.setEnabled(false);
                }
                up.addActionListener(e -> autolaunch(phone));
                out.add(up);
            }
        } else if (active()) { // AL-5 / AL-11: CALL RESERVE on the lead's menu too (the radio switch is the main way)
            String why = callRefusalNow(); // D14: as the call itself decides
            JMenuItem c = new JMenuItem(why == null ? "CALL RESERVE" : "CALL RESERVE (" + why + ")");
            c.setEnabled(why == null);
            c.addActionListener(e -> callReserve());
            out.add(c);
            if (reserves != null && reserves.canCancel()) { // AL-5: the last call, until its drone arms
                JMenuItem x = new JMenuItem("CALL RESERVE: cancel the last");
                x.addActionListener(e -> cancelLastCall());
                out.add(x);
            }
        }
        return guarded(out);
    }

    /**
     * GROUP FLIGHT's actions as menu items (2026-11-24, the pilot: "Remove group inside from when right clikcing a drone on
     * the map" - they live in FLEET's GROUP FLIGHT tab now): FOLLOW GROUP add / leave out / start and GROUP DESIGN...
     * before a group, the floor and END while one flies. The tour's show and the tests press these as the pilot presses
     * GROUP FLIGHT's buttons; the right-click ({@link #items}) has none of them.
     */
    List<JMenuItem> groupItems(String phone) {
        List<JMenuItem> out = new ArrayList<>();
        if (host.watchOnly()) return out; // GU-8
        String lead = host.flownPhone();
        if (!active()) {
            if (lead != null && !phone.equalsIgnoreCase(lead)) {
                boolean in = chosen.contains(phone);
                JMenuItem add = new JMenuItem((in ? "FOLLOW GROUP: leave out " : "FOLLOW GROUP: add ") + phone);
                add.addActionListener(e -> {
                    if (in) chosen.remove(phone);
                    else chosen.add(phone);
                });
                out.add(add);
            }
            if (lead != null && !chosen.isEmpty()) {
                JMenuItem start = new JMenuItem("FOLLOW GROUP: start (" + chosen.size() + " follow " + lead + ")");
                start.addActionListener(e -> start(lead));
                out.add(start);
            }
            if (lead != null && !phone.equalsIgnoreCase(lead)) { // FL-9: the group's shape and sizes, before it is started
                JMenuItem d = new JMenuItem("GROUP DESIGN...");
                d.addActionListener(e -> openDesign());
                out.add(d);
            }
        } else {
            JMenuItem up = new JMenuItem("Floor +5 m (now " + Math.round(floorM) + " m)");
            up.addActionListener(e -> floor(floorM + FLOOR_STEP_M));
            JMenuItem down = new JMenuItem("Floor -5 m");
            down.addActionListener(e -> floor(floorM - FLOOR_STEP_M));
            JMenuItem end = new JMenuItem("FOLLOW GROUP: end (all hold)");
            end.addActionListener(e -> end());
            out.add(up);
            out.add(down);
            out.add(end);
        }
        return guarded(out);
    }

    /** The right-click's items and GROUP FLIGHT's, one list (the tour's show, the tests). */
    List<JMenuItem> allItems(String phone) {
        List<JMenuItem> out = new ArrayList<>(items(phone));
        if (!isRover(phone)) out.addAll(groupItems(phone)); // B2: FOLLOW GROUP never on a rover
        return out;
    }

    /** Rover work (B1, B2): a rover's name - no fleet orders, never a drone in the air. */
    static boolean isRover(String name) {
        return name != null && de.droiddrone.pc.Names.kindOf(name) == de.droiddrone.pc.Names.Kind.ROVER;
    }

    // ------------------------------------------------------------------ GROUP FLIGHT (2026-11-24, the pilot)

    /**
     * One drone on GROUP FLIGHT's list. role: LEAD, FOLLOWER, RESERVE (called, on its way), WAITING (DISCARD LEAD, holding
     * in the air), ON GROUND (DISCARD LEAD, a reserve on the ground); heightM over its home (NaN: not known); state: its
     * word (IN GROUP, CATCHING UP ...; null: none); heardAgoMs: -1 never.
     */
    record GroupRow(String name, String role, double heightM, String state, long heardAgoMs) {
    }

    /**
     * What GROUP FLIGHT shows now (Swing thread): a group flying (active) and its lead - or, with none, the next one's
     * lead (the drone flown here; null: none) - the drones in it and on their way to one, the ones chosen to follow, the
     * floor, the drones marked SAFE TO AUTOLAUNCH, why CALL RESERVE can't be pressed now (null: it can), whether the last
     * call can be cancelled. watchOnly: shown, nothing pressed.
     */
    record GroupView(boolean active, String lead, List<GroupRow> rows, List<String> chosen, double floorM, List<String> reserves,
                     String callRefusal, boolean canCancelCall, boolean watchOnly) {
    }

    GroupView groupView() {
        long now = de.droiddrone.pc.MonoClock.ms();
        GroupLink l = link;
        boolean act = active();
        String lead = act && l.lead() != null ? l.lead() : host.flownPhone();
        List<GroupRow> rows = new ArrayList<>();
        Set<String> listed = new java.util.HashSet<>();
        if (act) {
            if (l.lead() != null) addRow(rows, listed, l, l.lead(), "LEAD", now);
            for (String m : new ArrayList<>(l.members())) addRow(rows, listed, l, m, "FOLLOWER", now);
        }
        for (String d : new ArrayList<>(pending.keySet())) {
            // D15 (review 2026-11-25): a dispatched drone's launch order waits here too - it is on a DISPATCH, no reserve
            de.droiddrone.common.launch.LaunchWire.Order o = pending.get(d);
            boolean cancel = o != null && o.kind == de.droiddrone.common.launch.LaunchWire.KIND_CANCEL; // called off: no reserve
            if (!dispatched.containsKey(d) && !cancel) addRow(rows, listed, l, d, "RESERVE", now);
        }
        for (java.util.Map.Entry<String, de.droiddrone.common.launch.LaunchWire.Status> e : new ArrayList<>(launches.entrySet())) {
            if (dispatched.containsKey(e.getKey()) || settled.contains(e.getKey()) || !onItsWay(e.getValue())) continue;
            addRow(rows, listed, l, e.getKey(), "RESERVE", now);
        }
        for (String d : new ArrayList<>(waiting)) addRow(rows, listed, l, d, "WAITING", now);
        for (String d : new ArrayList<>(waitingGround)) addRow(rows, listed, l, d, "ON GROUND", now);
        List<String> marks = new ArrayList<>();
        for (String d : marked.keySet()) if (!dispatched.containsKey(d)) marks.add(d);
        return new GroupView(act, lead, rows, new ArrayList<>(chosen), floorM, marks, callRefusalNow(),
                reserves != null && reserves.canCancel(), host.watchOnly());
    }

    private static boolean onItsWay(de.droiddrone.common.launch.LaunchWire.Status s) {
        int st = s.state;
        return st != de.droiddrone.common.launch.LaunchSequence.IDLE && st != de.droiddrone.common.launch.LaunchSequence.IN_GROUP
                && st != de.droiddrone.common.launch.LaunchSequence.NOT_LAUNCHED && st != de.droiddrone.common.launch.LaunchSequence.LAUNCH_FAILED
                && st != de.droiddrone.common.launch.LaunchSequence.CANCELLED && s.reason != de.droiddrone.common.launch.LaunchSequence.LANDED;
    }

    private void addRow(List<GroupRow> rows, Set<String> listed, GroupLink l, String name, String role, long now) {
        if (name == null || !listed.add(name.toLowerCase(java.util.Locale.ROOT))) return;
        FleetStatus st = l == null ? null : l.status(name);
        double h = Double.NaN;
        if (st != null && Double.isFinite(st.altAmsl)) {
            if (st.homeAmsl != 0 && Double.isFinite(st.homeAmsl)) h = st.altAmsl - st.homeAmsl; // over its own home
            else if (l != null && Double.isFinite(l.groundAmsl())) h = st.altAmsl - l.groundAmsl(); // over the group's ground
        }
        long heard = l == null ? -1 : l.heardAgoMs(name, now);
        rows.add(new GroupRow(name, role, h, stateOf(name), heard == Long.MAX_VALUE ? -1 : heard));
    }

    /** GROUP FLIGHT's ADD / LEAVE OUT: the drone follows the next group's lead, or not. Never the drone flown here. */
    void choose(String phone, boolean in) {
        if (host.watchOnly() || closed || phone == null || active()) return;
        if (phone.equalsIgnoreCase(String.valueOf(host.flownPhone()))) return;
        if (in) chosen.add(phone);
        else chosen.removeIf(c -> c.equalsIgnoreCase(phone));
    }

    boolean isChosen(String phone) {
        for (String c : chosen) if (c.equalsIgnoreCase(phone)) return true;
        return false;
    }

    /** GROUP FLIGHT's START: the chosen drones follow the drone flown here (FL-1). Says why not. */
    void startGroup() {
        if (host.watchOnly() || closed || active()) return;
        String lead = host.flownPhone();
        if (lead == null) {
            host.alert("FOLLOW GROUP: fly an ArduPilot drone to lead first.");
            return;
        }
        chosen.removeIf(c -> c.equalsIgnoreCase(lead)); // flown now itself: it leads
        if (chosen.isEmpty()) {
            host.alert("FOLLOW GROUP: add a drone first.");
            return;
        }
        start(lead);
    }

    /** GROUP FLIGHT's END: FOLLOW GROUP ends, all hold. */
    void endGroup() {
        if (host.watchOnly() || closed) return;
        end();
    }

    /** GROUP FLIGHT's floor - / +: one step (FL-14). */
    void floorStep(double deltaM) {
        if (!floorControls()) return;
        floor(floorM + deltaM);
    }

    /** GROUP FLIGHT's CALL RESERVE: one, the soonest. */
    void callOne() {
        if (host.watchOnly() || closed) return;
        callReserves(1);
    }

    /** GROUP FLIGHT's CANCEL LAST: the last call, while its drone hasn't armed (AL-5). */
    void cancelCall() {
        if (host.watchOnly() || closed) return;
        cancelLastCall();
    }

    double floorM() {
        return floorM;
    }

    /** FL-9: the next group's settings (the PRD's until the pilot changes them in GROUP DESIGN). */
    private de.droiddrone.pc.air.AirParams design = de.droiddrone.pc.air.AirParams.defaults();

    de.droiddrone.pc.air.AirParams design() {
        return design.withFloor(floorM);
    }

    /** FL-9: GROUP DESIGN - the settings the next FOLLOW GROUP is formed with; only ones that fit come back. */
    void openDesign() {
        if (host.watchOnly() || active()) return;
        applyDesign(host.design(design()));
    }

    /**
     * GROUP DESIGN's settings for the next group (2026-11-24: set inside GROUP FLIGHT, no dialog). Only before a group,
     * never on a watching PC; null: unchanged.
     */
    void applyDesign(de.droiddrone.pc.air.AirParams p) {
        if (p == null || host.watchOnly() || active()) return;
        design = p;
        floorM = Math.max(FLOOR_MIN_M, p.floorM());
        // 2026-11-25 WEDGE: the wedge's steps (Q-56, Q-58), short
        host.log("GROUP DESIGN: wedge, steps " + Math.round(p.cellM()) + " m side, " + Math.round(p.backM()) + " m back, "
                + Math.round(p.layerM()) + " m up; keep-out " + Math.round(p.keepOutM()) + " m, leash " + Math.round(p.leashM())
                + " m; floor " + Math.round(floorM) + " m, ceiling " + Math.round(de.droiddrone.pc.air.GroupDesign.ceiling(p)) + " m.");
    }

    /** FL-14: the map label's floor - / + are this PC's to press: a group flown from here, never on a watching PC. */
    boolean floorControls() {
        return !host.watchOnly() && active();
    }

    /** FL-14: the label's figure clicked - the floor as a typed value. */
    void floorTyped() {
        if (!floorControls()) return;
        String s = host.ask("Floor, m above the ground (" + Math.round(FLOOR_MIN_M) + " or more):", Long.toString(Math.round(floorM)));
        if (s == null || s.isBlank()) return;
        try {
            floor(Double.parseDouble(s.trim().replace(',', '.')));
        } catch (NumberFormatException e) {
            host.log("Floor: not a number - " + s.trim());
        }
    }

    /** FL-14: one floor for the group, never under 10 m; above 120 m a warning about the airspace limit. */
    void floor(double m) {
        GroupLink l = link;
        if (l == null || host.watchOnly() || Double.isNaN(m)) return;
        floorM = Math.max(FLOOR_MIN_M, m);
        l.setFloor(floorM);
        host.log("Group floor " + Math.round(floorM) + " m above the ground.");
        if (floorM > FLOOR_WARN_M) host.alert("Floor over 120 m: check the airspace's height limit.");
        // 2026-11-25 WEDGE (Q-60): the default ceiling is 160 m now, over the 120 m warning - both are said, the
        // ceiling no longer hidden behind it
        if (l.active()) { // AC-13: the group's top over GROUP DESIGN's ceiling - said, not only found at the next call
            de.droiddrone.pc.air.AirParams d = design();
            double top = de.droiddrone.pc.air.GroupDesign.topM(d, l.members().size(), 0), ceiling = de.droiddrone.pc.air.GroupDesign.ceiling(d);
            if (top > ceiling) host.alert("Floor " + Math.round(floorM) + " m: group top " + Math.round(top) + " m, over the ceiling ("
                    + Math.round(ceiling) + " m). No reserve can join."); // 2026-11-25 WEDGE: its top rank, not a layer
        }
    }

    private void start(String lead) {
        start(lead, new ArrayList<>(chosen), why -> {
            if (why == null) chosen.clear();
        });
    }

    /** FOLLOW GROUP round this lead; started gets why it failed (null: formed), on Swing's thread. */
    private void start(String lead, List<String> followers, java.util.function.Consumer<String> started) {
        // F-179 (2026-11-26): the followers are forming this group until it is up (or not): no launch word of theirs
        // takes them in meanwhile (joinReserve). A loopback test: an AUTOLAUNCH holder CALL RESERVE took into a new group
        // said "group lost - joins Lead" while that group was asked where its drones are, and formed a second one
        forming.addAll(followers);
        java.util.function.Consumer<String> done = why -> {
            forming.removeAll(followers);
            started.accept(why);
        };
        // FL-9 / AC-13: the designer's settings - and no group whose top layer would be over the ceiling
        String layers = de.droiddrone.pc.air.GroupDesign.layerProblem(design(), followers.size(), 0);
        if (layers != null) {
            host.alert("NO LAYER FREE: " + layers);
            done.accept(layers);
            return;
        }
        try {
            ensureLink();
        } catch (java.io.IOException e) {
            host.alert("FOLLOW GROUP: " + e.getMessage());
            done.accept(e.getMessage()); // else a reserve forming a group round the lead now (AL-10) waited for good
            return;
        }
        link.setParams(design());
        List<String> all = new ArrayList<>(followers);
        all.add(lead);
        for (String d : all) {
            InetSocketAddress a = host.addressOf(d);
            if (a == null) {
                host.alert("FOLLOW GROUP: " + d + " isn't reachable (no address).");
                done.accept(d + " isn't reachable");
                return;
            }
            link.phone(d, a);
        }
        link.track(all);
        host.log("FOLLOW GROUP: asking " + all.size() + " drones where they are ...");
        GroupLink l = link;
        de.droiddrone.pc.route.TerrainSource terrain = host.terrain();
        de.droiddrone.pc.air.AirParams shape = design();
        Thread t = new Thread(() -> {
            long until = de.droiddrone.pc.MonoClock.ms() + 4000;
            while (de.droiddrone.pc.MonoClock.ms() < until && all.stream().anyMatch(d -> l.status(d) == null)) {
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    return;
                }
            }
            FleetStatus ls = l.status(lead);
            String why = ls == null ? "the lead hasn't reported (phone app pc.65 or newer)." : l.form(lead, followers, groupGround(terrain, shape, l, followers, ls.homeAmsl));
            SwingUtilities.invokeLater(() -> {
                if (why != null) host.alert("FOLLOW GROUP not started: " + why);
                done.accept(why);
            });
        }, "followGroupStart");
        t.setDaemon(true);
        t.start();
    }

    /**
     * AC-2 / E2: the ground the group's layers stand on - the highest known ground under its area (its edge and
     * keep-out round where the followers are), sampled every 20 m; the lead's home ground only where none is known.
     * Before, it was always the lead's home ground: a group formed over a hill higher than where the lead took off
     * had its floor (and every layer) that much too low over the hill.
     */
    private double groupGround(de.droiddrone.pc.route.TerrainSource terrain, de.droiddrone.pc.air.AirParams p, GroupLink l,
                               List<String> followers, double leadHomeAmsl) {
        double lat = 0, lon = 0;
        int n = 0;
        for (String f : followers) {
            FleetStatus s = l.status(f);
            if (s == null) continue;
            lat += s.lat;
            lon += s.lon;
            n++;
        }
        if (terrain == null || n == 0) return leadHomeAmsl;
        // 2026-11-26: its gaps filled first, as every look after it (groupGroundFilled)
        return groupGroundFilled(terrain, p, followers.size(), lat / n, lon / n, leadHomeAmsl);
    }

    /** A group whose size isn't known: as one of 20 followers (2026-11-25 WEDGE, Q-60: the size the ceiling is set for). */
    static final int GROUND_FOLLOWERS = 20;

    static double groupGround(de.droiddrone.pc.route.TerrainSource terrain, de.droiddrone.pc.air.AirParams p, double lat, double lon,
                              double fallbackAmsl) {
        return groupGround(terrain, p, GROUND_FOLLOWERS, lat, lon, fallbackAmsl);
    }

    /**
     * 2026-11-25 WEDGE: how far the group's area reaches from its centre - the wedge's farthest hull corner, whichever
     * way it points (it turns toward the lead, Q-45), and the keep-out round it. Was the cube's square edge: a long
     * wedge's back ranks were outside it.
     */
    static double groupReachM(de.droiddrone.pc.air.AirParams p, int followers) {
        double r = 0;
        for (de.droiddrone.pc.air.V2 v : new de.droiddrone.pc.air.Wedge(p).hull(Math.max(1, followers))) r = Math.max(r, v.length());
        return r + p.keepOutM();
    }

    static double groupGround(de.droiddrone.pc.route.TerrainSource terrain, de.droiddrone.pc.air.AirParams p, int followers, double lat,
                              double lon, double fallbackAmsl) {
        double best = Double.NaN;
        for (double[] at : groupArea(p, followers, lat, lon)) {
            double h = heightOr(terrain, at);
            if (!Double.isNaN(h) && (Double.isNaN(best) || h > best)) best = h;
        }
        return Double.isNaN(best) ? fallbackAmsl : best;
    }

    /** Where {@link #groupGround} looks: every 20 m within {@link #groupReachM} of (lat, lon) - a circle: the wedge turns. */
    static List<double[]> groupArea(de.droiddrone.pc.air.AirParams p, int followers, double lat, double lon) {
        double half = groupReachM(p, followers);
        List<double[]> out = new ArrayList<>();
        for (double e = -half; e <= half + 1e-9; e += 20) {
            for (double n = -half; n <= half + 1e-9; n += 20) {
                if (Math.hypot(e, n) > half + 1e-9) continue;
                out.add(de.droiddrone.common.group.GeoLocal.offset(lat, lon, e, n));
            }
        }
        return out;
    }

    /**
     * {@link #groupGround} with its gaps filled first - from the height tiles, then the height service, as a reserve's
     * way is (pathGround). Off Swing's thread. 2026-11-26 (lab-0045, lab-wedge-turns): the store only knows the heights
     * a plan once looked up - a DISPATCH, a route, a reserve's way. Under a group that flew on past them nothing was
     * known: the base stayed where the last known heights had put it. 640 m on over rising ground the wedge stood on
     * 252.7 m with 259 m under it: the point 43 m over the ground, the floor 33 m (50 and 40 wanted, Q-51).
     */
    double groupGroundFilled(de.droiddrone.pc.route.TerrainSource terrain, de.droiddrone.pc.air.AirParams p, int followers, double lat,
                             double lon, double fallbackAmsl) {
        if (terrain == null) return fallbackAmsl;
        List<double[]> missing = new ArrayList<>();
        for (double[] at : groupArea(p, followers, lat, lon)) if (Double.isNaN(heightOr(terrain, at))) missing.add(at);
        if (!missing.isEmpty()) fillTerrain(terrain, missing);
        return groupGround(terrain, p, followers, lat, lon, fallbackAmsl);
    }

    /** The group for the map (G4), or null: none. */
    GroupLink.Picture picture() {
        GroupLink l = link;
        return l == null ? null : l.picture();
    }

    void end() {
        GroupLink l = link;
        noteSettled(); // in their places: they hold with the rest; reserves still on their way join the lead now (AL-10)
        if (l != null) l.disband();
    }

    /**
     * 2026-11-26 (Q-99 flyable demo): these drones are gone for good - DEMO's wedge drones at its RESTART and END. A group
     * they lead or fly in ends (all hold), and nothing of them stays here: their marks, calls, launches, dispatches, the
     * choices for the next group, their roles and reports. The pilot's own drones' are untouched. Swing's thread.
     */
    void forgetDrones(java.util.Collection<String> drones) {
        Set<String> gone = new java.util.HashSet<>();
        for (String d : drones) if (d != null) gone.add(d.toLowerCase(java.util.Locale.ROOT));
        if (gone.isEmpty()) return;
        // a key naming one of them: its name, or its name with what follows a '#' (the mark answers' "name#id+")
        java.util.function.Predicate<Object> of = k -> {
            if (!(k instanceof String s)) return false;
            String l = s.toLowerCase(java.util.Locale.ROOT);
            int hash = l.indexOf('#');
            return gone.contains(hash < 0 ? l : l.substring(0, hash));
        };
        GroupLink l = link;
        if (l != null && l.active() && (of.test(l.lead()) || l.members().stream().anyMatch(of))) end();
        if (reserves != null) for (String d : drones) reserves.over(d);
        for (java.util.Map<?, ?> m : List.<java.util.Map<?, ?>>of(dispatched, marked, joinedTo, orderSentAt, pending, markRefused,
                autolaunchCalls, autolaunchWaiting, clearedMarks, markSentAt, reportingSince, rallies, rallyUnplaced, roleGiven,
                roleSentAt, learnAskedAt, baroAt, cancelSince, callSent, discarded, guidedOut, drains, launches, nearLeadAt,
                launchAt, columnsFree.columns, columnsFree.layers, columnsFree.solo, fcHeld)) m.keySet().removeIf(of); // fcHeld: F-239
        for (Set<String> s : List.of(planning, joined, forming, holdSaid, noLayerSaid, settled, markedResting, saidMarked,
                scenarioRefusals, scenarioMarks, launchOnly, heldSaid, markAnswered, unheardLaunches, learned, chosen, waiting,
                waitingGround, flownAway, returnPlanning)) s.removeIf(of);
        if (of.test(takenOver)) takenOver = null;
        if (of.test(newLeadLeaving)) newLeadLeaving = null;
        if (of.test(pilotsModeFor)) pilotsModeFor = null;
        if (l != null) for (String d : drones) l.forget(d);
    }

    void close() {
        closed = true;
        groundLookup.shutdownNow();
        launchViews.close();
        GroupLink l = link;
        link = null;
        if (l != null) {
            l.disband();
            l.close();
        }
    }

    // ------------------------------------------------------------------ GU-5 / FD-2 / FD-5 / FL-10: what the OSD and FLEET say

    /** The route speed the trip home is counted at (ArduPilot's WPNAV_SPEED as setup writes it), and a margin. */
    static final double CRUISE_MS = 10, HOME_MARGIN_S = 30, HOME_FACTOR = 1.25;
    /** AC-8: TRAFFIC within twice the protection radius sideways and twice the layer spacing in height. */
    static final double TRAFFIC_H_M = 20, TRAFFIC_V_M = 20;
    /** The battery's fall is measured over at least this long before a time left is said. */
    static final long DRAIN_WINDOW_MS = 30_000;

    /** A drone's battery % over time, for its rate of fall (FD-2, FD-5). */
    static final class Drain {
        private final java.util.ArrayDeque<double[]> samples = new java.util.ArrayDeque<>();

        void add(long now, double percent) {
            if (Double.isNaN(percent)) return;
            double[] lastS = samples.peekLast();
            if (lastS != null && now - lastS[0] < 2000) return;
            samples.addLast(new double[]{now, percent});
            while (samples.size() > 2 && now - samples.peekFirst()[0] > 5 * 60_000) samples.pollFirst();
        }

        /** % a second it falls, NaN while not measured long enough (or rising: charging, a new pack). */
        double ratePerS() {
            double[] a = samples.peekFirst(), b = samples.peekLast();
            if (a == null || b == a || b[0] - a[0] < DRAIN_WINDOW_MS) return Double.NaN;
            double r = (a[1] - b[1]) / ((b[0] - a[0]) / 1000.0);
            return r > 0 ? r : Double.NaN;
        }
    }

    private final java.util.Map<String, Drain> drains = new java.util.HashMap<>();
    private final Drain leadDrain = new Drain();
    private final java.util.Map<String, de.droiddrone.common.launch.LaunchWire.Status> launches = new java.util.HashMap<>();
    private final de.droiddrone.pc.launch.MiniViews miniViews = new de.droiddrone.pc.launch.MiniViews();
    private final LaunchViews launchViews = new LaunchViews();
    private boolean leadHadFix;
    private long flownTrackedAt = Long.MIN_VALUE / 2;

    /** FD-5: "LEFT m:ss" to 3 % at the measured fall; null not known. */
    static String timeLeft(double percent, double ratePerS) {
        if (Double.isNaN(percent) || Double.isNaN(ratePerS) || ratePerS <= 0) return null;
        long s = Math.max(0, Math.round((percent - 3) / ratePerS));
        return "LEFT " + s / 60 + ":" + String.format(java.util.Locale.ROOT, "%02d", s % 60);
    }

    /** FD-5: the trip home at cruise speed needs the rest (with a quarter and 30 s to spare). */
    static boolean homeNow(double percent, double ratePerS, double homeDistanceM) {
        if (Double.isNaN(percent) || Double.isNaN(ratePerS) || ratePerS <= 0 || homeDistanceM < 0) return false;
        double left = (percent - 3) / ratePerS, home = homeDistanceM / CRUISE_MS;
        return left <= home * HOME_FACTOR + HOME_MARGIN_S;
    }

    /** FD-2: the battery when home again, at the measured fall; NaN not known. */
    static double batteryAfterHome(double percent, double ratePerS, double homeDistanceM) {
        if (Double.isNaN(percent) || Double.isNaN(ratePerS) || homeDistanceM < 0) return Double.NaN;
        return percent - ratePerS * homeDistanceM / CRUISE_MS;
    }

    /**
     * FD-2 / FL-10: a drone's state for FLEET and the map - its launch while one runs, the group's word for a follower,
     * TRANSIT / YOUR TURN / RETURNING / HOLDING for a dispatched drone, RESERVE for a marked one; with the battery left
     * after the trip home where it is known. Null: nothing of the fleet's.
     */
    /**
     * A drone's height above its home from its fleet report, m (2026-11-24: FLEET's rows); NaN without a fresh report
     * (10 s) or while its home's height isn't known (the phone sends 0 for that).
     */
    double heightOf(String drone) {
        GroupLink l = link;
        FleetStatus s = l == null ? null : l.status(drone);
        if (s == null || s.homeAmsl == 0 || l.heardAgoMs(drone, de.droiddrone.pc.MonoClock.ms()) > 10_000) return Double.NaN;
        return s.altAmsl - s.homeAmsl;
    }

    /**
     * The map's and FLEET's TAKEOFF sign (2026-11-24, the pilot: an autolaunched drone "does not change symbol before it
     * has finished the launch"): called or autolaunched and not up yet - waiting for its first report, its call not yet
     * answered, or its phone between CALLED and the top of its climb. Read only.
     */
    boolean takingOff(String drone) {
        if (drone == null) return false;
        // 2026-11-30 F-237: not once its launch is over here (launchOver: in its place once - settled - or the pilot's),
        // as stateOf's launchWordWins asks. Its phone's last word stays CLIMBING when the group took it in its climb: a
        // reserve held in the air after END - ALL HOLD wore the TAKEOFF sign for minutes, in FLEET and on the map
        if (launchOver(drone)) return false;
        // only once its phone says it is in its launch (2026-11-24, the pilot: an overwatching reserve showed TAKEOFF at
        // the call, still asleep until its check-in) - an awake phone answers within a second
        de.droiddrone.common.launch.LaunchWire.Status s = launches.get(drone);
        return s != null && s.state >= de.droiddrone.common.launch.LaunchSequence.CALLED
                && s.state <= de.droiddrone.common.launch.LaunchSequence.CLIMBING;
    }

    String stateOf(String drone) {
        String word = null;
        de.droiddrone.common.launch.LaunchWire.Status ls = launches.get(drone);
        // the height is FLEET's HEIGHT column's (2026-11-24, the pilot: "HOLDING AT 40 M should just be HOLDING")
        // 2026-11-26 (lab-btr): launched and gone quiet - not on its way as far as anyone can tell, but maybe flying
        if (drone != null && unheardLaunches.contains(drone.toLowerCase(java.util.Locale.ROOT))) return NOT_HEARD;
        if (ls != null && launchOnly.contains(drone) && ls.state == de.droiddrone.common.launch.LaunchSequence.ON_THE_WAY)
            return "HOLDING"; // AUTOLAUNCH: up and holding, in no group
        GroupLink l = link;
        FleetStatus st = l == null ? null : l.status(drone);
        // 2026-11-24 (the pilot: "a drone in a group following has the state NOT LAUNCHED"): a member of the group has
        // the group's word - an old launch's end (NOT LAUNCHED from an earlier call) never stands over it - and a
        // finished launch says nothing of a drone flown here now
        boolean member = l != null && l.memberState(drone) != null;
        boolean flownHere = drone.equalsIgnoreCase(String.valueOf(host.flownPhone()));
        Long statusAt = launchAt.get(drone);
        long ago = statusAt == null ? Long.MAX_VALUE : de.droiddrone.pc.MonoClock.ms() - statusAt;
        if (launchWordWins(ls, member, dispatched.containsKey(drone), settled.contains(drone), flownHere, ago)) {
            word = de.droiddrone.common.launch.LaunchSequence.stateWord(ls.state);
        } else if (member) {
            word = switch (l.memberState(drone)) {
                case IN_CELL -> st != null && st.phase == de.droiddrone.common.group.FollowerBrain.HOLD ? "HOLDING" : "IN GROUP";
                case MOVING -> "CATCHING UP";
                case APPROACH -> "ON THE WAY";
                case LEAVING -> "LEAVING";
                case LANDING -> "LANDING";
                case LOST -> "LOST";
                case GNSS_LOST -> "GNSS LOST";
                case GONE -> "GONE";
            };
        } else if (dispatched.containsKey(drone)) {
            Sent s = dispatched.get(drone);
            if (!s.started) word = s.launched ? "LAUNCHING" : s.uploaded ? "READY" : "ROUTE ...";
            else if (st == null) word = "TRANSIT";
            else if (st.mode == de.droiddrone.pc.ArduModes.AUTO) {
                // B5: the route ends in a LOITER_UNLIM - ArduPilot holds there in AUTO, not LOITER. Before, FLEET said
                // TRANSIT for good at the slot: YOUR TURN never came on real ArduPilot
                boolean there = de.droiddrone.common.group.GeoLocal.distance(st.lat, st.lon, s.leg.slotLat(), s.leg.slotLon()) < SLOT_REACHED_M
                        && Math.hypot(st.velE, st.velN) < 1;
                word = there ? "YOUR TURN" : "TRANSIT";
            }
            else if (de.droiddrone.pc.ArduModes.isReturnOrLand(st.mode)) word = "RETURNING";
            else if (st.mode == de.droiddrone.pc.ArduModes.LOITER) word = "YOUR TURN";
            else word = "HOLDING";
        } else if (marked.containsKey(drone)) {
            word = "RESERVE";
        }
        if (word == null) return null;
        Drain d = drains.get(drone);
        Marked home = marked.get(drone);
        double[] start = home != null ? new double[]{home.lat(), home.lon()} : dispatched.containsKey(drone)
                ? new double[]{dispatched.get(drone).homeLat, dispatched.get(drone).homeLon} : null;
        if (st != null && d != null && start != null && st.battery != 255) {
            double dist = de.droiddrone.common.group.GeoLocal.distance(st.lat, st.lon, start[0], start[1]);
            double after = batteryAfterHome(st.battery, d.ratePerS(), dist);
            if (!Double.isNaN(after)) word += "  " + st.battery + "% > " + Math.max(0, Math.round(after)) + "% HOME";
        }
        return word;
    }

    /**
     * GU-5: the OSD's fleet figures now, for the drone this PC flies (lead: its telemetry). The launch views' alerts go to
     * the alert line once their 10 s are up (AL-21). Called by the window's refresh.
     */
    /**
     * GU-9: worked out at most this often, on the Swing thread in the window's refresh - 4 a second is what the eye
     * needs. The OSD asks for its data at the picture's rate (the recorder too): it gets the last figures, no work.
     */
    static final long OSD_EVERY_MS = 250;
    private volatile OsdFleet osdCached = OsdFleet.NONE;
    private long osdAt = Long.MIN_VALUE / 2;

    /** How long a CALL RESERVE / DISCARD LEAD problem stays on the OSD. */
    static final long NOTICE_MS = 5000;
    private volatile String notice;
    private volatile long noticeAt;

    /**
     * CALL RESERVE or DISCARD LEAD couldn't do what was asked (2026-11-24, the pilot: "if there is an issue with call
     * reserve or discard that a error message pops up in the osd"): the log's alert and its sound, and the reason on
     * the OSD's fleet warning line for NOTICE_MS.
     */
    void problem(String text) {
        host.alert(text);
        osdNotice(text);
    }

    /**
     * D12 (review 2026-11-25): the arm and safety line (RcSession.osdWhy: ARM HELD, ARM KEPT ON; RcSession.modeKeptWhy:
     * MODE KEPT; GuidedHandBack: STUCK IN GUIDED), set by the window's refresh while it holds - a slot of its own. Before,
     * one notice line for it and the fleet's: written every 33 ms, it overwrote CALL RESERVE's reason at once.
     */
    void safetyNotice(String text) {
        String t = text.toUpperCase(java.util.Locale.ROOT);
        if (!t.equals(safety)) osdAt = Long.MIN_VALUE / 2; // a new line: into the OSD at the next refresh
        safety = t;
        safetyAt = de.droiddrone.pc.MonoClock.ms();
    }

    /** The safety line shows this long after the window last said it (it says it at every refresh while it holds). */
    static final long SAFETY_MS = 1000;
    private volatile String safety;
    private volatile long safetyAt;

    /** A line on the OSD's notice for its few seconds, not in the log (the caller says it there, once). */
    void osdNotice(String text) {
        notice = text.toUpperCase(java.util.Locale.ROOT);
        noticeAt = de.droiddrone.pc.MonoClock.ms();
        osdAt = Long.MIN_VALUE / 2; // into the OSD at the next refresh
    }

    /** The figures as last worked out: what the paint reads (no work, no lock, any thread). */
    OsdFleet osd() {
        return osdCached;
    }

    /** The window's refresh (Swing thread): the figures again, at most every {@link #OSD_EVERY_MS}. */
    void refreshOsd(de.droiddrone.pc.FcTelemetry lead, long now) {
        if (now - osdAt < OSD_EVERY_MS) return;
        osdAt = now;
        newLeadOut(); // DISCARD LEAD's new lead: POS HOLD once out of the group
        pilotsModeShown(now); // AG-REVIEW: or, out for the pilot's mode, never left in GUIDED
        startWaitingGroup(); // DISCARD LEAD's waiting drones: led by the next drone the pilot flies
        callWaitingGround(); // and the ones it left on the ground: called up once that drone is armed
        osdCached = osdNow(lead, now);
    }

    private OsdFleet osdNow(de.droiddrone.pc.FcTelemetry lead, long now) {
        GroupLink l = link;
        if (l != null) {
            for (String d : new ArrayList<>(dispatched.keySet())) feedDrain(l, d, now);
            for (String d : l.members()) feedDrain(l, d, now);
        }
        String reservesLine = reserves == null ? null : reserves.osdLine(now);
        if (reservesLine != null && reservesLine.isEmpty()) reservesLine = null;
        List<OsdFleet.Mini> minis = List.of();
        if (reserves != null) {
            minis = launchViews.update(miniViews.views(now, reserves.all(), floorM), host::addressOf, host.key());
            // its failure was said when it came (onLaunchStatus): the view's end says it no more (the lab, 2026-11-25: twice)
            miniViews.takeAlerts();
        }
        GroupLink.Picture p = picture();
        if (l != null && p != null) { // AC-41: where the lead's RTL comes down - its own rally point, else ArduPilot's home
            Rally own = host.flownPhone() == null ? null : rallies.get(host.flownPhone());
            de.droiddrone.pc.FcTelemetry.Home home = lead == null ? null : lead.getHome();
            if (own != null && own.onDrone) l.setLeadHome(own.lat, own.lon);
            else if (home != null) l.setLeadHome(home.latDeg(), home.lonDeg());
        }
        de.droiddrone.pc.FcTelemetry.Gps gps = lead == null ? null : lead.getGps();
        double edge = Double.NaN; // 2026-11-25 WEDGE: from the wedge's hull, as the group measures it (was the cube's square)
        if (p != null && gps != null && gps.positionOk()) edge = p.outsideM(gps.latDeg(), gps.lonDeg());
        de.droiddrone.pc.FcTelemetry.Status status = lead == null ? null : lead.getStatus();
        String gnss = null;
        if (status != null && status.isArduPilot()) {
            boolean fix = gps != null && gps.fix() >= 2;
            if (fix) leadHadFix = true;
            gnss = fix ? "GNSS" : leadHadFix ? "GNSS LOST" : "NO FIX";
        }
        // FD-5 for the flown drone: its battery's fall, its way home
        de.droiddrone.pc.FcTelemetry.Battery b = lead == null ? null : lead.getBattery();
        double pct = b == null || !b.cellCountKnown() ? Double.NaN : de.droiddrone.common.CellVolts.percent(b.cellVolts());
        leadDrain.add(now, pct);
        double rate = leadDrain.ratePerS();
        int homeM = gps == null ? -1 : gps.distanceHomeM();
        String left = timeLeft(pct, rate);
        boolean alarm = homeNow(pct, rate, homeM);
        String homeText = alarm ? "HOME NOW" + (left == null ? "" : "  " + left) : left;
        String flown = host.flownPhone();
        // AC-8: the flown drone's own report (its height above sea level) while other fleet drones are about
        if (l != null && flown != null && !known().isEmpty() && now - flownTrackedAt > 10_000) {
            flownTrackedAt = now;
            InetSocketAddress a = host.addressOf(flown);
            if (a != null) {
                l.phone(flown, a);
                l.track(List.of(flown));
            }
        }
        FleetStatus leadSt = l == null || flown == null ? null : l.status(flown);
        boolean leadDown = active() && leadSt != null && !leadSt.has(FleetStatus.ARMED);
        String shown = notice != null && now - noticeAt < NOTICE_MS ? notice : null;
        String safe = safety != null && now - safetyAt < SAFETY_MS ? safety : null; // D12: its own line
        // 2026-11-24, the pilot: TRAFFIC on the OSD while it lasts, the group's drones that land, the formation over the
        // compass, an arrow to it
        String traffic = traffic(l, known(), flown, leadSt, now);
        // F-206 (2026-11-26): the group says TRAFFIC once an episode now - shown while it gives way, and as long after
        if (l != null && l.givingWay()) givesWayAt = now;
        if (traffic == null) traffic = groupTraffic(p, edge, now);
        double[] way = p == null || flown == null || gps == null || !gps.positionOk() ? null
                : wayTo(gps.latDeg(), gps.lonDeg(), p.lat(), p.lon());
        return new OsdFleet(reservesLine, p == null ? null : "GROUP " + p.followers(), edge, p == null ? Double.NaN : p.floorM(), gnss,
                traffic, homeText, alarm, leadDown, minis, shown, landingLines(l, flown, now), formation(l, p, now),
                way == null ? Double.NaN : way[0], way == null ? Double.NaN : way[1], safe);
    }

    // ------------------------------------------------------------------ 2026-11-24: the OSD's group warnings and status

    /** The last TRAFFIC the group gave way for (MonoClock ms, 0 none), and the drones it saw near the lead, with when. */
    private long givesWayAt;
    private final java.util.Map<String, Long> nearLeadAt = new java.util.LinkedHashMap<>();
    /** A TRAFFIC event stays on the OSD this long after the group last said it (it says it once as it starts). */
    static final long TRAFFIC_SHOWN_MS = 6000;

    /**
     * The group's events, for the OSD (Swing thread): TRAFFIC: <drone> <n> m ... (the group gives way; F-206, 2026-11-26:
     * before, a bare TRAFFIC) and TRAFFIC <drone> (near the lead).
     */
    void osdEvent(String text, long now) {
        if (text == null) return;
        if (text.equals("TRAFFIC") || text.startsWith("TRAFFIC:")) givesWayAt = now;
        else if (text.startsWith("TRAFFIC ")) nearLeadAt.put(text.substring("TRAFFIC ".length()).trim(), now);
    }

    /**
     * TRAFFIC from the group itself: the lead too close to it (inside its keep-out zone, or the group giving way to it
     * moments ago), else a drone it saw near the lead lately; null none.
     */
    String groupTraffic(GroupLink.Picture p, double edgeM, long now) {
        double keepOut = p == null ? Double.NaN : p.keepOutM();
        boolean inside = !Double.isNaN(edgeM) && !Double.isNaN(keepOut) && edgeM < keepOut;
        if (inside || givesWayAt != 0 && now - givesWayAt < TRAFFIC_SHOWN_MS) {
            return "TRAFFIC - GROUP " + (Double.isNaN(edgeM) ? "" : Math.max(0, Math.round(edgeM)) + " M ") + "- GIVES WAY";
        }
        nearLeadAt.values().removeIf(at -> now - at >= TRAFFIC_SHOWN_MS);
        if (nearLeadAt.isEmpty()) return null;
        return "TRAFFIC " + String.join(" ", nearLeadAt.keySet()).toUpperCase(java.util.Locale.ROOT);
    }

    /** {bearing degrees true, distance m} from one place to another. */
    static double[] wayTo(double fromLat, double fromLon, double toLat, double toLon) {
        double e = de.droiddrone.common.group.GeoLocal.east(fromLat, fromLon, toLat, toLon);
        double n = de.droiddrone.common.group.GeoLocal.north(fromLat, fromLon, toLat, toLon);
        return new double[]{(Math.toDegrees(Math.atan2(e, n)) + 360) % 360, Math.hypot(e, n)};
    }

    /** Under this a landing or homing drone's battery is the reason given: LOW BATTERY. */
    static final int LOW_BATTERY_PERCENT = 30;

    /**
     * The group's drones (not the one flown here) landing or going home, one line each while it lasts: "MOBILEMIKE
     * LANDING - LOW BATTERY 18 %". From the group (LANDING; LEAVING with a low battery) and the drone's own report (its
     * follower phase, its ArduPilot mode LAND / RTL). Landed: no longer.
     */
    List<String> landingLines(GroupLink l, String flown, long now) {
        if (l == null) return List.of();
        List<String> out = new ArrayList<>();
        for (String d : l.members()) {
            if (d.equalsIgnoreCase(String.valueOf(flown))) continue;
            de.droiddrone.pc.air.GroupController.State state = l.memberState(d);
            FleetStatus st = l.status(d);
            boolean fresh = st != null && l.heardAgoMs(d, now) < 10_000;
            if (fresh && st.has(FleetStatus.LANDED)) continue;
            int batt = fresh && st.battery != 255 ? st.battery : -1;
            String word = null;
            if (state == de.droiddrone.pc.air.GroupController.State.LANDING
                    || fresh && (st.phase == de.droiddrone.common.group.FollowerBrain.LANDING || st.mode == de.droiddrone.pc.ArduModes.LAND)) {
                word = "LANDING";
            } else if (fresh && (st.phase == de.droiddrone.common.group.FollowerBrain.EXIT_HOME || st.mode == de.droiddrone.pc.ArduModes.RTL)
                    || state == de.droiddrone.pc.air.GroupController.State.LEAVING && batt >= 0 && batt <= LOW_BATTERY_PERCENT) {
                word = "GOING HOME";
            }
            if (word == null) continue;
            String why = batt < 0 ? "" : batt <= LOW_BATTERY_PERCENT ? " - LOW BATTERY " + batt + " %" : " - BATT " + batt + " %";
            out.add(d.toUpperCase(java.util.Locale.ROOT) + " " + word + why);
        }
        return out;
    }

    /**
     * The formation over the compass: how many are in their places, of how many; its height (the median of its drones'
     * heights above their homes); and every drone called or joining and not in place yet, with its word. Null with no
     * group and no call.
     */
    OsdFleet.Formation formation(GroupLink l, GroupLink.Picture p, long now) {
        List<String> coming = new ArrayList<>();
        java.util.Set<String> listed = new java.util.HashSet<>();
        if (reserves != null) {
            for (de.droiddrone.pc.launch.ReserveQueue.Call c : reserves.all()) {
                if (c.phase() == de.droiddrone.pc.launch.ReserveQueue.Phase.DONE) continue;
                if (l != null && l.memberState(c.name) == de.droiddrone.pc.air.GroupController.State.IN_CELL) continue;
                // AUTOLAUNCH with no formation: up at the floor, holding (it joins once there is one)
                String w = p == null && holdingAlone(c.name, c.status()) ? "HOLDING" // no heights in the words (2026-11-24)
                        : comingWord(c.status(), p != null);
                if (w == null) continue;
                coming.add(c.name.toUpperCase(java.util.Locale.ROOT) + " " + w);
                listed.add(c.name);
            }
        }
        int in = 0, members = 0;
        List<Double> heights = new ArrayList<>();
        if (l != null && p != null) {
            for (String d : l.members()) {
                members++;
                de.droiddrone.pc.air.GroupController.State state = l.memberState(d);
                if (state == de.droiddrone.pc.air.GroupController.State.IN_CELL) {
                    in++;
                    FleetStatus st = l.status(d);
                    double h = st == null ? Double.NaN : heightOverHome(st);
                    if (l.heardAgoMs(d, now) < 10_000 && !Double.isNaN(h)) heights.add(h);
                } else if (state == de.droiddrone.pc.air.GroupController.State.APPROACH && !listed.contains(d)) {
                    coming.add(d.toUpperCase(java.util.Locale.ROOT) + " TO FORMATION");
                }
            }
        }
        if (p == null && coming.isEmpty()) return null;
        double height = Double.NaN;
        if (!heights.isEmpty()) {
            java.util.Collections.sort(heights);
            int n = heights.size();
            height = n % 2 == 1 ? heights.get(n / 2) : (heights.get(n / 2 - 1) + heights.get(n / 2)) / 2;
        }
        return new OsdFleet.Formation(in, members, height, coming);
    }

    /**
     * A drone's height over its home from its report; NaN: not known. D13 (review 2026-11-25): the phone sends home 0
     * while it isn't known - the formation's height was then the drone's height above sea level ("FORMATION 3/4 360 M").
     */
    static double heightOverHome(FleetStatus st) {
        return Double.isFinite(st.altAmsl) && st.homeAmsl != 0 && Double.isFinite(st.homeAmsl) ? st.altAmsl - st.homeAmsl : Double.NaN;
    }

    /**
     * Whether a drone's launch status gives its state word (stateOf): a launch on its way, or one that ended a moment ago
     * (NOT LAUNCHED ...) for a drone on the ground. Never over a group member's word (2026-11-24: a follower read NOT
     * LAUNCHED from an earlier failed call), a DISPATCH's, a settled reserve's, a landing's, nor a finished launch over
     * the drone flown here.
     */
    static boolean launchWordWins(de.droiddrone.common.launch.LaunchWire.Status ls, boolean member, boolean dispatched,
                                  boolean settled, boolean flownHere, long statusAgoMs) {
        if (ls == null || member || dispatched || settled) return false;
        if (ls.state == de.droiddrone.common.launch.LaunchSequence.IDLE || ls.state == de.droiddrone.common.launch.LaunchSequence.IN_GROUP) return false;
        if (ls.reason == de.droiddrone.common.launch.LaunchSequence.LANDED) return false;
        boolean finished = ls.state == de.droiddrone.common.launch.LaunchSequence.NOT_LAUNCHED
                || ls.state == de.droiddrone.common.launch.LaunchSequence.LAUNCH_FAILED
                || ls.state == de.droiddrone.common.launch.LaunchSequence.CANCELLED;
        // a finished launch's word for a minute: then the reserve is a reserve again (FLEET's modes, its RESERVE word)
        return !(finished && (flownHere || statusAgoMs > FINISHED_WORD_MS));
    }

    /** How long NOT LAUNCHED / LAUNCH FAILED / CANCELLED stays a drone's word. */
    static final long FINISHED_WORD_MS = 60_000;

    /** An AUTOLAUNCH drone (launchOnly) up at its height and holding there, in no formation (the OSD's word for it). */
    boolean holdingAlone(String drone, de.droiddrone.common.launch.LaunchWire.Status s) {
        return s != null && s.state == de.droiddrone.common.launch.LaunchSequence.ON_THE_WAY && launchOnly.contains(drone);
    }

    /**
     * A called drone's word on the OSD from its phone's last report (null: none yet - CALLED); null when it is no longer
     * on its way (in the group, failed - its launch view says so -, cancelled).
     */
    static String comingWord(de.droiddrone.common.launch.LaunchWire.Status s, boolean group) {
        if (s == null) return "CALLED";
        return switch (s.state) {
            case de.droiddrone.common.launch.LaunchSequence.CALLED -> "CALLED";
            case de.droiddrone.common.launch.LaunchSequence.WAKING -> "WAKING";
            case de.droiddrone.common.launch.LaunchSequence.CHECKING -> "CHECKING";
            case de.droiddrone.common.launch.LaunchSequence.BEEPING -> "BEEPING";
            case de.droiddrone.common.launch.LaunchSequence.ARMING -> "ARMING";
            // the state's word only - its height is the HEIGHT column's (2026-11-24, the pilot)
            case de.droiddrone.common.launch.LaunchSequence.CLIMBING -> "CLIMBING";
            case de.droiddrone.common.launch.LaunchSequence.ON_THE_WAY -> group ? "TO FORMATION" : "UP";
            case de.droiddrone.common.launch.LaunchSequence.WAITING_FOR_TRANSIT -> "WAITING TO JOIN";
            case de.droiddrone.common.launch.LaunchSequence.IN_TRANSIT -> "JOINING";
            default -> null;
        };
    }

    private void feedDrain(GroupLink l, String d, long now) {
        FleetStatus st = l.status(d);
        if (st != null && st.battery != 255) drains.computeIfAbsent(d, k -> new Drain()).add(now, st.battery);
    }

    /**
     * AC-8: the nearest other drone within 20 m sideways and 20 m in height of the flown one: "TRAFFIC 14 M NE  -3 M".
     * A cut-off follower counts where its exit plan has it now (GroupLink.unheardNow); any other drone only while its
     * reports are fresh ({@link GroupLink#TRAFFIC_STALE_MS}) - before, a drone gone quiet stayed on the OSD as TRAFFIC
     * where it was last heard, for good. Nothing while the flown drone's own report is that old.
     */
    static String traffic(GroupLink l, java.util.Collection<String> drones, String flown, FleetStatus me, long now) {
        if (l == null || me == null || flown == null || l.heardAgoMs(flown, now) > GroupLink.TRAFFIC_STALE_MS) return null;
        String best = null;
        double bestH = Double.MAX_VALUE;
        java.util.Map<String, double[]> unheard = l.unheardNow();
        java.util.Set<String> all = new java.util.LinkedHashSet<>(drones);
        all.addAll(unheard.keySet());
        for (String d : all) {
            if (d.equals(flown)) continue;
            double lat, lon, alt;
            double[] u = unheard.get(d);
            if (u != null) {
                lat = u[0];
                lon = u[1];
                alt = u[2];
            } else {
                FleetStatus o = l.status(d);
                if (o == null || o.has(FleetStatus.LANDED) || l.heardAgoMs(d, now) > GroupLink.TRAFFIC_STALE_MS) continue;
                lat = o.lat;
                lon = o.lon;
                alt = o.altAmsl;
            }
            double h = de.droiddrone.common.group.GeoLocal.distance(me.lat, me.lon, lat, lon), v = alt - me.altAmsl;
            if (h > TRAFFIC_H_M || Math.abs(v) > TRAFFIC_V_M || h >= bestH) continue;
            bestH = h;
            String dir = compass(de.droiddrone.common.group.GeoLocal.bearing(me.lat, me.lon, lat, lon));
            best = "TRAFFIC " + Math.round(h) + " M " + dir + "  " + (v >= 0 ? "+" : "") + Math.round(v) + " M";
        }
        return best;
    }

    /** AC-14: the drones this PC's fleet tracks that are in the air now (not landed), with their height. */
    List<de.droiddrone.pc.flights.ClosestApproach.Other> airborne() {
        GroupLink l = link;
        List<de.droiddrone.pc.flights.ClosestApproach.Other> out = new ArrayList<>();
        if (l == null) return out;
        for (String d : known()) {
            if (isRover(d)) continue; // B3: a rover is nothing to come close to in the air
            FleetStatus s = l.status(d);
            if (s == null || s.has(FleetStatus.LANDED) || !s.has(FleetStatus.GNSS)) continue;
            out.add(new de.droiddrone.pc.flights.ClosestApproach.Other(d, s.lat, s.lon, s.altAmsl));
        }
        return out;
    }

    /** A drone's height above sea level from its own fleet report; NaN: not tracked. */
    double altAmslOf(String drone) {
        GroupLink l = link;
        FleetStatus s = l == null || drone == null ? null : l.status(drone);
        return s == null ? Double.NaN : s.altAmsl;
    }

    static String compass(double bearingDeg) {
        String[] w = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};
        return w[(int) Math.round(((bearingDeg % 360) + 360) % 360 / 45.0) % 8];
    }

    /** Every drone this PC has told something of the fleet: marked, dispatched, in the group, launching. */
    private java.util.Set<String> known() {
        java.util.Set<String> s = new java.util.LinkedHashSet<>(marked.keySet());
        s.addAll(dispatched.keySet());
        s.addAll(launches.keySet());
        s.addAll(joined);
        GroupLink l = link;
        if (l != null) s.addAll(l.members());
        return s;
    }

    /** The launch's status, kept for FLEET's state (FD-2) as well as the queue's. */
    private void keepLaunch(String drone, de.droiddrone.common.launch.LaunchWire.Status s) {
        launches.put(drone, s);
        launchAt.put(drone, de.droiddrone.pc.MonoClock.ms());
    }

    /** When each drone's last launch status came (MonoClock ms). */
    private final java.util.Map<String, Long> launchAt = new java.util.HashMap<>();

    /** The drone's last launch status from its phone (Swing's thread; the tests' look at a launch); null: none. */
    de.droiddrone.common.launch.LaunchWire.Status launchStatus(String drone) {
        return launches.get(drone);
    }

    // ------------------------------------------------------------------ FD-9: the dispatch preview

    /** FD-9's assumptions: the pilot flies each drone this long at its slot; a full battery lasts this long. */
    static final double PILOTED_S = 5 * 60, ENDURANCE_S = 23 * 60, CLIMB_MS = 2.5;

    /** One drone's times as the preview counts them. */
    record Preview(String name, double transitS, double waitS, double pilotedS, double returnS, boolean runsLow) {}

    /**
     * Each leg's transit (climb and route), the wait for the pilot (the drones before it in turn, each PILOTED_S after
     * it arrives), PILOTED_S flown, the way back at cruise speed; runs low when it all comes over 90 % of a battery.
     */
    static List<Preview> preview(List<de.droiddrone.pc.route.Dispatch.Leg> legs, java.util.function.Function<String, double[]> startOf) {
        List<Preview> out = new ArrayList<>();
        double pilotFreeAt = 0;
        for (de.droiddrone.pc.route.Dispatch.Leg leg : legs) {
            double[] s = startOf.apply(leg.name());
            double dist = s == null ? 0 : de.droiddrone.common.group.GeoLocal.distance(s[0], s[1], leg.slotLat(), leg.slotLon());
            double transit = leg.launchAfterS() + leg.climbToM() / CLIMB_MS + dist / CRUISE_MS;
            double wait = Math.max(0, pilotFreeAt - transit);
            pilotFreeAt = Math.max(pilotFreeAt, transit) + PILOTED_S;
            double back = dist / CRUISE_MS;
            out.add(new Preview(leg.name(), transit, wait, PILOTED_S, back, transit + wait + PILOTED_S + back > ENDURANCE_S * 0.9));
        }
        return out;
    }

    /** The preview as the dialog shows it. */
    static String previewText(List<Preview> ps) {
        StringBuilder sb = new StringBuilder("DISPATCH - each drone's times (min:s)\n\n");
        sb.append(String.format(java.util.Locale.ROOT, "%-14s %7s %7s %7s %7s%n", "DRONE", "TRANSIT", "WAIT", "FLOWN", "BACK"));
        for (Preview p : ps) {
            sb.append(String.format(java.util.Locale.ROOT, "%-14s %7s %7s %7s %7s%s%n", p.name(), ms(p.transitS()), ms(p.waitS()),
                    ms(p.pilotedS()), ms(p.returnS()), p.runsLow() ? "  RUNS LOW" : ""));
        }
        sb.append("\nYour turn with each: ").append(Math.round(PILOTED_S / 60)).append(" min assumed. Send?");
        return sb.toString();
    }

    private static String ms(double s) {
        long t = Math.round(s);
        return t / 60 + ":" + String.format(java.util.Locale.ROOT, "%02d", t % 60);
    }

    // ------------------------------------------------------------------ C3: a drone's picture on demand

    /** C3's menu item and window: a drone's camera, small, in a window of its own. */
    static final String SMALL_VIEW = "SMALL CAMERA VIEW: ";

    /** C3: SMALL CAMERA VIEW of a drone this PC commands - its camera, small, in a window of its own. */
    private void viewItems(String phone, List<JMenuItem> out) {
        if (phone.equalsIgnoreCase(String.valueOf(host.flownPhone()))) return;
        if (!dispatched.containsKey(phone) && !(link != null && link.memberState(phone) != null)
                && !marked.containsKey(phone)) return;
        JMenuItem view = new JMenuItem(SMALL_VIEW + phone); // 2026-11-24, the pilot: say it is the small screen view
        view.addActionListener(e -> host.view(phone));
        out.add(view);
    }

    /** GU-6: critical alerts get the banner and the sound; the rest is a FLEET / log line. */
    static boolean critical(String event) {
        String e = event.toUpperCase(java.util.Locale.ROOT);
        return e.contains("LINK LOST") || e.contains("GNSS LOST") || e.contains("TRAFFIC") || e.contains("LEAD DOWN")
                || e.contains("LEAD TAKEN OVER") || e.contains("LAUNCH FAILED") || e.contains("HOME NOW")
                // 2026-11-30 (Q-97, the pilot: "say so when the group forms"): return heights over the ceiling - a short
                // alert (its banner and sound; the log has it too), once per form or join (GroupController)
                || e.startsWith(de.droiddrone.pc.air.GroupController.RETURN_HEIGHTS.trim());
    }

    // ------------------------------------------------------------------ RT-9 / FD-6: return heights of drones out alone

    /** Every drone out on its own: its RTL_ALT over the terrain, a layer apart where ways home cross, read back. */
    private final de.droiddrone.pc.air.ReturnHeights returns = new de.droiddrone.pc.air.ReturnHeights();
    /** Reserves whose RT-9 height is being worked out (terrain looked up): held until it is. */
    private final Set<String> returnPlanning = new java.util.HashSet<>();

    /** Its RTL height is planned and on the drone, read back: it may leave the ground. Said once when it waits long. */
    private boolean returnReady(String drone, long now) {
        if (returns.confirmed(drone)) return true;
        if (returns.overdue(drone, now)) host.alert(drone + ": return height not confirmed - stays on the ground.");
        return false;
    }

    /** The planned height (m above home) of a drone out alone; NaN: none (tests, the map). */
    double returnHeightOf(String drone) {
        return returns.heightM(drone);
    }

    boolean returnOnDrone(String drone) {
        return returns.confirmed(drone);
    }

    /** A drone goes out alone (or its plan changed): every drone's height again, the changed ones to their drones. */
    private void soloOut(String drone, double farLat, double farLon, double homeAmsl, double minM) {
        Rally r = rallies.get(drone);
        applyReturns(returns.put(drone, farLat, farLon, r == null ? Double.NaN : r.lat, r == null ? Double.NaN : r.lon,
                homeAmsl, minM, design));
    }

    private void soloBack(String drone) {
        returnPlanning.remove(drone);
        applyReturns(returns.remove(drone, design));
    }

    private void applyReturns(java.util.Map<String, Double> changed) {
        if (changed.isEmpty()) return;
        StringBuilder sb = new StringBuilder("Return heights:");
        for (java.util.Map.Entry<String, Double> e : changed.entrySet()) sb.append(' ').append(e.getKey()).append(' ')
                .append(Math.round(e.getValue())).append(" m");
        host.log(sb.toString());
        long now = de.droiddrone.pc.MonoClock.ms();
        for (String d : changed.keySet()) sendReturn(d, now);
    }

    private void sendReturn(String drone, long now) {
        GroupLink l = link;
        InetSocketAddress a = host.addressOf(drone);
        if (l == null || a == null || !returns.due(drone, now)) return;
        l.phone(drone, a);
        l.command(drone, de.droiddrone.common.FleetCmd.ret(returns.heightM(drone)));
    }

    /** Once a second: reports read (confirmed, or back on the ground), RETURN again where it isn't on the drone yet. */
    private void tickReturns(long now) {
        GroupLink l = link;
        for (String d : returns.drones()) {
            FleetStatus s = l == null ? null : l.status(d);
            if (s != null) {
                int r = returns.report(d, s.rtlAltDm, s.has(FleetStatus.ARMED), s.has(FleetStatus.LANDED));
                if (r > 0) host.log(d + ": return height " + Math.round(returns.heightM(d)) + " m on the drone, read back.");
                if (r < 0) {
                    soloBack(d);
                    continue;
                }
            }
            sendReturn(d, now);
            if (pending.containsKey(d) || dispatched.containsKey(d)) returnReady(d, now); // the alert, when it waits long
        }
    }

    /**
     * RT-9 for a called reserve: from its spot straight to the group at its approach height; the height over the ground
     * on the way home is worked out off Swing's thread (terrain looked up once when missing). Until then it is held.
     */
    private void reserveOut(String drone, de.droiddrone.common.launch.LaunchWire.Order o) {
        if (returns.contains(drone) || !returnPlanning.add(drone)) return;
        GroupLink l = link;
        FleetStatus s = l == null ? null : l.status(drone);
        GroupLink.Picture p = picture();
        // no group yet: towards where it was called - the drone flown here (2026-11-24: before, it waited for a group
        // that only forms when it arrives - its order was never sent, and every later call was NO LAYER FREE)
        // AUTOLAUNCH (2026-11-24): straight up over itself, its way home from there
        boolean alone = launchOnly.contains(drone);
        double[] where = alone ? new double[]{s == null ? 0 : s.lat, s == null ? 0 : s.lon}
                : p != null ? new double[]{p.lat(), p.lon()} : calledTo;
        if (s == null || where == null) {
            returnPlanning.remove(drone);
            return; // asked again at the next try to send its order
        }
        rallyAt(drone, s.lat, s.lon);
        Rally r = rallies.get(drone);
        double[] from = {s.lat, s.lon}, to = where;
        double homeAmsl = s.homeAmsl, height = Math.max(o.approachHeightM, floorM);
        // the drone's own height above sea level where it stands: its estimate now while landed, else its home's (0:
        // not known yet - the phone sends 0 for that)
        double standsAmsl = s.has(FleetStatus.LANDED) && s.altAmsl != 0 ? s.altAmsl : s.homeAmsl != 0 ? s.homeAmsl : Double.NaN;
        double rLat = r == null ? s.lat : r.lat, rLon = r == null ? s.lon : r.lon;
        de.droiddrone.pc.route.TerrainSource terrain = host.terrain();
        Thread t = new Thread(() -> {
            String why = null;
            double min = Double.NaN;
            for (int attempt = 0; attempt < FILL_ROUNDS && Double.isNaN(min); attempt++) {
                try {
                    de.droiddrone.pc.route.Route route = new de.droiddrone.pc.route.Route(drone);
                    route.setHeightM(height);
                    route.add(to[0], to[1]);
                    de.droiddrone.pc.route.RoutePlanner.Plan plan = de.droiddrone.pc.route.RoutePlanner.plan(route, from, true, terrain,
                            de.droiddrone.pc.route.RoutePlanner.Limits.ARDUCOPTER_DEFAULT);
                    min = de.droiddrone.pc.route.RoutePlanner.rtlAltCm(plan, terrain, from[0], from[1], rLat, rLon, height) / 100.0;
                } catch (de.droiddrone.pc.route.RoutePlanner.MissingTerrain m) {
                    if (attempt == FILL_ROUNDS - 1 || !fillTerrain(terrain, m.nodes())) {
                        why = "terrain not known";
                        break;
                    }
                } catch (RuntimeException e) {
                    why = e.getMessage();
                    break;
                }
            }
            double got = min;
            String no = why;
            // its ground on the map, and the highest ground on its way to where it goes (the route's terrain is filled)
            double[] ground = Double.isNaN(got) ? new double[]{Double.NaN, Double.NaN, 0} : pathGround(terrain, from, to);
            SwingUtilities.invokeLater(() -> {
                if (!returnPlanning.remove(drone) || closed) return;
                if (Double.isNaN(got)) {
                    host.alert(drone + ": no return height (" + no + ") - stays on the ground.");
                    return;
                }
                // 2026-11-24 (the pilot chose it): a drone whose height reference is off the map is not launched - its
                // layers would not be the others' (barometer / GPS height not agreeing, PRD AC-2)
                double off = standsAmsl - ground[0];
                if (!Double.isNaN(off) && Math.abs(off) > HEIGHT_OFF_M) {
                    heightOff(drone, off);
                    return;
                }
                // ground not known on part of its way: its approach can't be checked against it (2026-11-25, review R3:
                // left out silently). Q-5 (2026-11-25, the pilot): it launches, the ground not known taken as a fixed
                // UNKNOWN_GROUND_EXTRA_M over the highest known on its way (its own spot's when none is) - before, only said
                double top = ground[1];
                if (!alone && ground[2] > 0) {
                    double known = !Double.isNaN(ground[1]) ? ground[1] : !Double.isNaN(ground[0]) ? ground[0] : homeAmsl;
                    top = known + UNKNOWN_GROUND_EXTRA_M;
                    problem(drone + ": GROUND NOT KNOWN ON ITS WAY - " + Math.round(UNKNOWN_GROUND_EXTRA_M) + " M HIGHER");
                }
                // AUTOLAUNCH goes straight up over itself to the floor: no way to cross (2026-11-25, review R9: the map's
                // ground a metre over its home "raised" it a whole layer)
                if (!alone && !Double.isNaN(top) && !Double.isNaN(homeAmsl) && homeAmsl != 0) raiseApproach(drone, o, homeAmsl, top);
                soloOut(drone, to[0], to[1], homeAmsl, got);
            });
        }, "returnPlan");
        t.setDaemon(true);
        t.start();
    }

    /** A drone's height above sea level this far from the map's ground where it stands: its height reference is off. */
    static final double HEIGHT_OFF_M = 8;
    /** Q-5: ground not known on a reserve's way is taken as this much over the highest known on it. */
    static final double UNKNOWN_GROUND_EXTRA_M = 30;

    /**
     * {ground where it starts, the highest ground on the straight way to the end, how many samples are not known} (AMSL,
     * NaN: not known) - sampled every PATH_STEP_M, gaps filled from the height tiles first. Off the Swing thread.
     */
    private double[] pathGround(de.droiddrone.pc.route.TerrainSource terrain, double[] from, double[] to) {
        double dist = de.droiddrone.common.group.GeoLocal.distance(from[0], from[1], to[0], to[1]);
        int n = Math.max(1, (int) Math.ceil(dist / PATH_STEP_M));
        List<double[]> points = new ArrayList<>();
        for (int i = 0; i <= n; i++) {
            double f = i / (double) n;
            points.add(new double[]{from[0] + (to[0] - from[0]) * f, from[1] + (to[1] - from[1]) * f});
        }
        List<double[]> missing = new ArrayList<>();
        for (double[] q : points) if (Double.isNaN(heightOr(terrain, q))) missing.add(q);
        if (!missing.isEmpty()) fillTerrain(terrain, missing);
        double start = heightOr(terrain, points.get(0)), top = Double.NaN;
        int unknown = 0;
        for (double[] q : points) {
            double h = heightOr(terrain, q);
            if (Double.isNaN(h)) unknown++;
            else if (Double.isNaN(top) || h > top) top = h;
        }
        return new double[]{start, top, unknown};
    }

    static final double PATH_STEP_M = 25;

    private static double heightOr(de.droiddrone.pc.route.TerrainSource terrain, double[] q) {
        try {
            return terrain == null ? Double.NaN : terrain.heightM(q[0], q[1]);
        } catch (RuntimeException e) {
            return Double.NaN;
        }
    }

    /** Its height reference is off the map by off metres: not launched, the mark off, the pilot told on the OSD. */
    private void heightOff(String drone, double off) {
        pending.remove(drone);
        // the mark off first: its order never went (held for this plan), so its call's cancel goes nowhere (2026-11-25,
        // review R17: still marked, the cancel was taken for an order - a second plan, the drone woken for it, and that
        // plan's NOT LAUNCHED and unmark a second time)
        unmark(drone, "height " + Math.round(Math.abs(off)) + " m off the map");
        if (reserves != null) handle(reserves.cancel(drone, de.droiddrone.pc.MonoClock.ms()));
        launchOnly.remove(drone);
        problem("NOT LAUNCHED: " + drone + " - its height is " + Math.round(Math.abs(off)) + " m " + (off > 0 ? "over" : "under")
                + " the map's ground (barometer / GPS). Restart its FC on the ground.");
    }

    /**
     * 2026-11-24 (the pilot: "if a drone launched from a mountain 60 meters above the area that the group is in ... the
     * drone will fly into the woods"): the group's layers stand on the ground under the GROUP's area; a reserve on its
     * way there was never checked against the ground it crosses, and one from higher ground was sent down to the
     * group's approach layer over its own hill. Its approach goes at least the floor over the highest ground on its way
     * (a layer step at a time, apart from the others on their way); its order and the group's picture of it both.
     */
    private void raiseApproach(String drone, de.droiddrone.common.launch.LaunchWire.Order o, double homeAmsl, double topAmsl) {
        double needRel = topAmsl + floorM - homeAmsl;
        if (o.approachHeightM >= needRel - 0.5) return;
        double step = design().layerM(), rel = o.approachHeightM;
        while (rel < needRel - 0.5) rel += step;
        boolean moved = true;
        while (moved) { // never a layer another reserve on its way holds (AC-5)
            moved = false;
            for (java.util.Map.Entry<String, Double> e : columnsFree.layers.entrySet()) {
                if (!e.getKey().equals(drone) && Math.abs(e.getValue() - (homeAmsl + rel)) < step - 0.5) {
                    rel += step;
                    moved = true;
                }
            }
        }
        host.log(drone + ": approach raised from " + Math.round(o.approachHeightM) + " to " + Math.round(rel)
                + " m over its home - ground on its way up to " + Math.round(topAmsl) + " m.");
        o.approachHeightM = rel;
        columnsFree.raised(drone, homeAmsl + rel, rel);
    }

    /**
     * RT-9 / FD-6 for the pilot's own drone before a route's GO (RouteWindow): its lowest height (minM, the route's own
     * RT-9), the far end of the route, its home's height above sea level. Planned with the others out alone; returns its
     * height (m above home), which the route window sets through the tunnel and reads back ({@link #flownReturnOnDrone}).
     */
    double returnForFlown(double minM, double farLat, double farLon, double homeAmsl) {
        String drone = host.flownPhone();
        if (drone == null || host.watchOnly()) return minM;
        if (outOfReach(drone)) return minM; // Q-99 (safety): its own route's height, no layer of DEMO's made-up group
        soloOut(drone, farLat, farLon, homeAmsl, minM);
        double h = returns.heightM(drone);
        return Double.isNaN(h) ? minM : h;
    }

    /** The route window read RTL_ALT back on the pilot's own drone (dm). */
    void flownReturnOnDrone(int dm) {
        String drone = host.flownPhone();
        if (drone != null) returns.confirm(drone, dm);
    }
}
