package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.fleet.VirtualDrone;
import de.droiddrone.pc.gui.DemoBenchAccess;
import de.droiddrone.pc.gui.SceneBenchAccess;
import de.droiddrone.pc.gui.WedgeBenchAccess;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * 2026-11-26 Q-99 demo: DEMO mode as the pilot will show it - it has to work the first time - with its real buttons and
 * keys, no radio plugged in. Each step photographed and checked; a step that fails is said and the next one tried.
 * <p>
 * 2026-11-27 Q-99 demo, shared world (the pilot: "make all the drones be in a shared world so they all can call reserves",
 * "Remove the already spawned wedge ... let other drones be called to demonstrate the wedge", "keep all drones around the
 * airport"): SETUP > Demo mode brings DEMO's six, the virtual pilot PC and the wedge's ArduPilot drones up round the
 * launch point, the ArduPilot ones on the ground in a row, each marked SAFE TO AUTOLAUNCH, nothing flying, no group. One
 * is taken off with PILOT UAV and the map window's keys (X ARM, R up, W out); C pressed three times launches the three
 * nearest, the first forms the wedge round the drone flown, the next join it; W flies it on and the wedge follows; L
 * (DISCARD LEAD) hands the sticks to the point; then one of DEMO's six (Betaflight) is flown and its C calls one more
 * into the wedge (the product forms no group round a Betaflight drone - one flying already takes the call); RESTART on the
 * wedge's card puts every ArduPilot drone back on the ground, marked; SETUP > End demo - and Demo mode once more.
 * <p>
 * The radio: the bench pilot's calibration is in the settings (AppRig's PILOT start), so CONNECT has a mapping; the
 * bench's radio is unplugged before DEMO starts, so the keys stand in for the sticks (WedgeDemo.keySticks).
 */
@Tag("ui")
class DemoScenario {
    static final String MAP = "DRAUPNE Link map";

    /** What the steps hand on to each other. */
    private static final class Scene {
        Window main, map;
        DemoBenchAccess.Wedge start;
        List<String> six = List.of();
        String lead, newLead, betaflight;
        List<String> called = new ArrayList<>();
        volatile boolean sampling = true, paused;
        final Map<String, Double> maxStep = new LinkedHashMap<>(), maxSignStep = new LinkedHashMap<>(), maxRawStep = new LinkedHashMap<>();
        volatile int frozenWhileMoving, framesCompared;
        /** 2026-12-03 (S2): the longest time between two looks of the sampler at the wedge's drones (its steps are per look). */
        volatile long maxLookGapMs;
    }

    @Test
    void demoModeWithItsRealButtonsFromStartToEnd() throws Exception {
        AppRig.scenario("demo").setting("advanced", "true").setting("developerMenu", "true").run(rig -> {
            Ui ui = rig.ui;
            Scene s = new Scene();
            s.main = rig.main();
            rig.radio.plugged(false);
            Ui.pause(1500);
            ui.shot("0 started: nothing connected, the radio unplugged");
            rig.film.remark("No radio: the bench's radio is unplugged. The bench pilot's calibration is in the settings (AppRig's PILOT"
                    + " start): CONNECT has its mapping, the keys stand in for the sticks.");
            Thread sampler = sampler(rig, s);
            try {
                step(rig, "1 SETUP > Demo mode: one world, all on the ground", () -> start(rig, s, "1"));
                step(rig, "2 take one off with the keys (X ARM, R up)", () -> takeOff(rig, s));
                step(rig, "3 C three times: the wedge forms round it", () -> callThree(rig, s));
                step(rig, "4 fly: the wedge follows", () -> follow(rig, s));
                step(rig, "5 DISCARD LEAD", () -> discardLead(rig, s));
                step(rig, "6 one of the six flown: its C calls into the wedge", () -> fromTheSix(rig, s));
                step(rig, "7 RESTART on the card: all back on the ground", () -> restart(rig, s));
                step(rig, "8 SETUP > End demo, and Demo mode again", () -> end(rig, s));
            } finally {
                s.sampling = false;
                sampler.join(3000);
            }
            List<String> jumps = new ArrayList<>();
            s.maxStep.forEach((n, m) -> jumps.add(String.format(Locale.ROOT, "%s %.1f", n, m)));
            List<String> signJumps = new ArrayList<>();
            s.maxSignStep.forEach((n, m) -> signJumps.add(String.format(Locale.ROOT, "%s %.1f", n, m)));
            rig.film.remark("The drones' biggest step in 0.5 s (m), as they fly: " + jumps);
            rig.film.remark("Their signs' biggest step on the map in 0.5 s (m): " + signJumps);
            rig.film.remark("Video pictures compared while the flown drone moved: " + s.framesCompared + ", the same picture: " + s.frozenWhileMoving);
            rig.film.remark("The sampler's longest time between two looks at the drones (meant 500 ms): " + s.maxLookGapMs + " ms.");
            List<String> raw = new ArrayList<>();
            s.maxRawStep.forEach((n, m) -> raw.add(String.format(Locale.ROOT, "%s %.1f", n, m)));
            rig.film.remark("Their biggest step between two looks, not per 0.5 s (m): " + raw);
            rig.check(s.maxStep.values().stream().allMatch(m -> m < 12), "no wedge drone jumped (over 12 m in 0.5 s): " + jumps);
            // 2026-11-27 B9 (demo-2357: 48-69 m, the signs went by the 5 s name scan): each sign goes with its drone's
            // group reports - twice a second, so a step of two of the drone's own at most
            rig.check(s.maxSignStep.values().stream().allMatch(m -> m < 25), "no wedge drone's sign jumped on the map (over 25 m in 0.5 s): " + signJumps);
            rig.check(s.framesCompared == 0 || s.frozenWhileMoving * 4 <= s.framesCompared, "the video picture moves while the flown drone moves");
            rig.check(rig.log().stream().noneMatch(l -> l.contains("no drone flown here")),
                    "never \"no drone flown here\" while a DEMO drone was flown: " + LabWedgeScenario.logLines(rig, "no drone flown here"));
        });
    }

    /** A step: its failure is said (with a picture) and the scene goes on to the next. */
    private interface Body {
        void run() throws Exception;
    }

    private static void step(AppRig rig, String name, Body body) {
        rig.film.remark("STEP " + name);
        try {
            body.run();
        } catch (Throwable t) {
            String text = t instanceof AssertionError ? String.valueOf(t.getMessage()) : t.toString();
            rig.check(false, "step " + name + " stopped: " + (text.length() > 600 ? text.substring(0, 600) + " ..." : text));
            rig.dump("step-" + name.substring(0, 1));
        }
    }

    /** Waits until it is so (looked at every 250 ms, errors taken as not yet); false when it wasn't in time. */
    private static boolean within(long ms, BooleanSupplier ok) {
        long end = System.currentTimeMillis() + ms;
        while (true) {
            boolean is;
            try {
                is = ok.getAsBoolean();
            } catch (RuntimeException e) {
                is = false;
            }
            if (is) return true;
            if (System.currentTimeMillis() > end) return false;
            Ui.pause(250);
        }
    }

    private static <T> T edt(java.util.concurrent.Callable<T> c) {
        return Ui.edt(c);
    }

    private static DemoBenchAccess.Wedge wedge(Scene s) {
        return edt(() -> DemoBenchAccess.wedge(s.main));
    }

    private static DemoBenchAccess.Drone drone(Scene s, String n) {
        return DemoBenchAccess.drone(s.main, n);
    }

    private static String flown(Scene s) {
        return edt(() -> DemoBenchAccess.flown(s.main));
    }

    private static double mean(Scene s, List<String> names, boolean height) {
        double sum = 0;
        int k = 0;
        for (String n : names) {
            DemoBenchAccess.Drone d = drone(s, n);
            if (d == null) continue;
            sum += height ? d.heightM() : d.n();
            k++;
        }
        return k == 0 ? Double.NaN : sum / k;
    }

    private static String where(Scene s, List<String> names) {
        List<String> out = new ArrayList<>();
        for (String n : names) {
            DemoBenchAccess.Drone d = drone(s, n);
            out.add(d == null ? n + " (gone)" : d.say());
        }
        return String.join("; ", out);
    }

    // ------------------------------------------------------------------ 1. SETUP > Demo mode

    private static void start(AppRig rig, Scene s, String stepNo) {
        Ui ui = rig.ui;
        long t0 = System.currentTimeMillis();
        ui.click(LabSceneKit.openRow(rig, "DEVELOPER", "DEMO MODE"));
        boolean badge = within(5000, () -> edt(() -> DemoBenchAccess.running(s.main)) && badgeShowing(ui, s.main));
        ui.shot(stepNo + " Demo mode pressed");
        rig.check(badge, "DEMO's badge shows in the main window");
        // 2026-11-27 B13e (demo-2357: the map's first second at a 200 km scale): it opens at the group's zoom
        Window mw = ui.window(MAP);
        double zoom = mw == null ? Double.NaN : edt(() -> DemoBenchAccess.mapZoom(mw));
        rig.check(zoom >= 15, String.format(Locale.ROOT, "the map opens at the group's zoom, not a country's (zoom %.1f)", zoom));
        rig.check(within(30_000, () -> wedge(s) != null), "the wedge's drones are up");
        DemoBenchAccess.Wedge w = wedge(s);
        if (w == null) throw new AssertionError("no wedge");
        s.start = w;
        s.six = edt(() -> DemoBenchAccess.sixAndFour(s.main).stream().map(VirtualDrone::name).toList());
        rig.film.remark("The wedge's drones, west to east along the row: " + w.all()
                + ". DEMO's own fleet (its six and the drone the virtual pilot PC flies): " + s.six);
        rig.check(s.six.size() == 7, "DEMO's six and the virtual pilot PC's drone are up: " + s.six);
        rig.check(w.all().size() == 10, "ten wedge drones: " + w.all());
        Set<String> names = new HashSet<>();
        for (String n : s.six) names.add(n.toLowerCase(Locale.ROOT));
        for (String n : w.all()) names.add(n.toLowerCase(Locale.ROOT));
        // 2026-11-27 (the pilot's window, 08:12:18: the pilot PC's drone came up nameless after a quick End demo and Demo mode)
        rig.check(names.size() == 17 && s.six.stream().noneMatch(String::isEmpty), "every DEMO drone has a name of its own: " + s.six + " " + w.all());
        s.map = ui.window(MAP);
        rig.check(s.map != null, "the map window opened by itself");
        if (s.map == null) s.map = LabMoreScenario.mapWindow(ui);
        // FLEET slides out by itself for DEMO's strip: pressed only when it isn't out (a press on an open one folds it)
        within(3000, () -> edt(() -> DemoBenchAccess.fleetOpen(s.map)));
        if (!edt(() -> DemoBenchAccess.fleetOpen(s.map))) FleetScenario.openFleet(ui);
        rig.check(edt(() -> DemoBenchAccess.fleetOpen(s.map)), "FLEET is out in the map window");
        List<String> all = new ArrayList<>(w.all());
        all.addAll(s.six);
        boolean listed = within(60_000, () -> missingInPhoneList(s, all).isEmpty());
        long listedMs = System.currentTimeMillis() - t0;
        boolean inFleet = within(60_000, () -> missingInFleet(s, all, w.all()).isEmpty());
        long fleetMs = System.currentTimeMillis() - t0;
        boolean ready = within(60_000, () -> "READY".equals(wedge(s).stage()));
        long readyMs = System.currentTimeMillis() - t0;
        rig.check(listed, "the PHONE list has the ten and the six, each VIRTUAL; missing: " + missingInPhoneList(s, all));
        rig.check(inFleet, "FLEET has the ten (ARDU, VIRTUAL) and the six; missing or wrong: " + missingInFleet(s, all, w.all()));
        rig.check(ready, "the wedge's start picture is ready: " + wedge(s).stage() + " \"" + wedge(s).line() + "\"");
        rig.film.remark(String.format(Locale.ROOT, "After Demo mode: all in the PHONE list %.1f s, in FLEET %.1f s, all marked %.1f s.",
                listedMs / 1000.0, fleetMs / 1000.0, readyMs / 1000.0));
        // the start picture: every ArduPilot drone on the ground, disarmed, marked SAFE TO AUTOLAUNCH; no group, no link
        List<String> notReady = w.all().stream().filter(n -> {
            DemoBenchAccess.Drone d = drone(s, n);
            return d == null || d.armed() || d.heightM() > 0.5 || !edt(() -> DemoBenchAccess.marked(s.main, n));
        }).toList();
        rig.check(notReady.isEmpty(), "all on the ground, disarmed, marked SAFE TO AUTOLAUNCH: wrong " + notReady + " - " + where(s, w.all()));
        rig.check(edt(() -> WedgeBenchAccess.shown(s.main)) == null, "no wedge formed by itself");
        rig.check(!edt(() -> DemoBenchAccess.linked(s.main)), "nothing connected by itself");
        String line = wedge(s).line();
        rig.film.remark("The wedge's card: \"" + line + "\"");
        rig.check(line.equals("10 on the ground, marked. PILOT UAV on one."), "the card says what to do: \"" + line + "\"");
        // one world: round the launch point, on one ground
        double[] launch = DemoBenchAccess.launch();
        List<String> far = new ArrayList<>();
        for (String n : w.all()) {
            DemoBenchAccess.Drone d = drone(s, n);
            double m = d == null ? Double.NaN : de.droiddrone.common.group.GeoLocal.distance(launch[0], launch[1], d.lat(), d.lon());
            if (!(m < 400)) far.add(String.format(Locale.ROOT, "%s %.0f m", n, m));
        }
        List<VirtualDrone> own = edt(() -> DemoBenchAccess.sixAndFour(s.main));
        List<String> sixFar = new ArrayList<>(), ground = new ArrayList<>();
        for (VirtualDrone d : own) {
            double[] p = d.position();
            double m = de.droiddrone.common.group.GeoLocal.distance(launch[0], launch[1], p[0], p[1]);
            if (!(m < 1200)) sixFar.add(String.format(Locale.ROOT, "%s %.0f m", d.name(), m));
            if (d.groundAmsl() != de.droiddrone.pc.fleet.WedgeDrones.GROUND) ground.add(d.name() + " " + d.groundAmsl());
        }
        Component mv = edt(() -> DemoBenchAccess.map(s.map));
        double[] centre = edt(() -> DemoBenchAccess.mapCentre(s.map));
        double off = de.droiddrone.common.group.GeoLocal.distance(w.place()[0], w.place()[1], centre[0], centre[1]);
        rig.film.remark(String.format(Locale.ROOT, "The row's middle %.0f m from the launch point; the map's centre %.0f m from the row.",
                de.droiddrone.common.group.GeoLocal.distance(launch[0], launch[1], w.place()[0], w.place()[1]), off));
        rig.check(far.isEmpty(), "the ArduPilot drones stand by the launch point (within 400 m): " + far);
        rig.check(sixFar.isEmpty(), "DEMO's own drones round it (within 1.2 km): " + sixFar);
        rig.check(ground.isEmpty(), "DEMO's own drones on the wedge's ground (" + de.droiddrone.pc.fleet.WedgeDrones.GROUND + " m): " + ground);
        rig.check(mv != null && off < 300, String.format(Locale.ROOT, "the map opens on them (%.0f m off the row)", off));
        ui.front(s.map);
        ui.shot(stepNo + " DEMO up: one world round the launch point, the wedge's drones on the ground, marked");
        rig.film.remark("FLEET: " + edt(() -> DemoBenchAccess.fleetRows(s.map)).stream().map(DemoBenchAccess.Row::say).toList());
    }

    /**
     * A DEMO drone flown here is not a real drone in the air (MainWindow.countsAsFlying): this PC's "possibly flying" flag
     * stays off - it slows every download and asks before closing. Said with whether an ArduPilot SITL runs on this PC.
     */
    private static void notFlyingForReal(AppRig rig) {
        String why = de.droiddrone.pc.PossiblyFlying.reasonNow();
        boolean sitl;
        try { // as the window's own look (SitlLabSwitch.running)
            sitl = ProcessHandle.allProcesses().anyMatch(h -> h.info().command().map(c -> c.endsWith("ArduCopter.elf")).orElse(false));
        } catch (SecurityException e) {
            sitl = false;
        }
        rig.check(why == null, "a DEMO drone flown here doesn't count as a drone in the air (" + (why == null ? "nothing held" : "\"" + why + "\"")
                + "; an ArduCopter SITL on this PC: " + (sitl ? "yes" : "no") + ")");
    }

    private static boolean badgeShowing(Ui ui, Window main) {
        for (Component c : ui.all("DEMO")) if (edt(() -> SwingUtilities.getWindowAncestor(c)) == main) return true;
        return false;
    }

    private static List<String> missingInPhoneList(Scene s, List<String> names) {
        List<String> items = edt(() -> DemoBenchAccess.phoneList(s.main));
        List<String> out = new ArrayList<>();
        for (String n : names) {
            boolean ok = items.stream().anyMatch(i -> i.trim().split("\\s+")[0].equalsIgnoreCase(n) && i.contains("VIRTUAL"));
            if (!ok) out.add(n);
        }
        return out;
    }

    private static List<String> missingInFleet(Scene s, List<String> names, List<String> ardu) {
        List<DemoBenchAccess.Row> rows = edt(() -> DemoBenchAccess.fleetRows(s.map));
        List<String> out = new ArrayList<>();
        for (String n : names) {
            DemoBenchAccess.Row r = rows.stream().filter(x -> x.name().equalsIgnoreCase(n)).findFirst().orElse(null);
            if (r == null) out.add(n);
            else if (!r.virtual()) out.add(n + " not VIRTUAL");
            else if (ardu.contains(n) && !"ARDU".equals(r.fc())) out.add(n + " not ARDU (" + r.fc() + ")");
        }
        return out;
    }

    // ------------------------------------------------------------------ 2. take one off with the keys

    private static void takeOff(AppRig rig, Scene s) {
        Ui ui = rig.ui;
        Pilot pilot = new Pilot(rig);
        DemoBenchAccess.Wedge w = wedge(s);
        s.lead = w.all().get(0); // the row's west end
        LabFleetScenario.choosePhone(ui, rig, s.lead);
        pilot.connect(); // PILOT UAV
        rig.check(s.lead.equalsIgnoreCase(flown(s)) && edt(() -> DemoBenchAccess.linked(s.main)), "the window flies " + s.lead + ": " + flown(s));
        rig.check(within(10_000, () -> rig.logged("RC output enabled")), "the keys' sticks go live on the ground (throttle down, ARM off): "
                + LabWedgeScenario.logLines(rig, "RC output"));
        boolean card = within(5000, () -> wedge(s).line().startsWith("Fly " + DemoBenchAccess.shownName(s.lead) + ". C calls one."));
        rig.check(card, "the card says it flies, by FLEET's name: \"" + wedge(s).line() + "\"");
        ui.front(s.map);
        Component target = ui.keyTargetIn(s.map);
        rig.check(!(target instanceof javax.swing.text.JTextComponent t && edt(t::isEditable)),
                "the map window's keys don't go into a text field (W would be typed, not flown)");
        ui.hold(s.map, KeyEvent.VK_X, 120); // X: ARM
        boolean armed = within(8000, () -> drone(s, s.lead).armed());
        rig.check(armed, "X armed it (the throttle down): " + drone(s, s.lead).say() + " - " + LabWedgeScenario.logLines(rig, "ARM"));
        rig.check(within(5000, () -> !edt(() -> DemoBenchAccess.marked(s.main, s.lead))), s.lead + "'s mark off: armed by the pilot");
        ui.hold(s.map, KeyEvent.VK_R, 4000);
        DemoBenchAccess.Drone up = drone(s, s.lead);
        rig.check(up.heightM() > 12, String.format(Locale.ROOT, "R took it up: %.1f m", up.heightM()));
        ui.hold(s.map, KeyEvent.VK_W, 5000);
        Ui.pause(4000); // it brakes
        DemoBenchAccess.Drone out = drone(s, s.lead);
        rig.film.remark("Flown out: " + out.say());
        rig.check(out.n() - up.n() > 20, String.format(Locale.ROOT, "W flew it out north, clear of the row: %.1f m", out.n() - up.n()));
        rig.check(within(30_000, () -> rig.logged("Video: H.264")), "its picture comes (Video: H.264)");
        double[] lit = videoLight(s);
        rig.check(lit[0] > 0.25, String.format(Locale.ROOT, "the video picture is not black (%.0f %% lit)", lit[0] * 100));
        notFlyingForReal(rig);
        ui.front(s.main);
        ui.shot("2 " + s.lead + " taken off: the link, the OSD, its picture");
        List<String> osd = ui.texts().stream().filter(t -> t.contains("RC OUTPUT") || t.contains("FC:")).toList();
        rig.film.remark("The controller card: " + osd);
        rig.check(osd.stream().anyMatch(t -> t.contains("RC OUTPUT: LIVE")), "the keys' sticks are sent (RC OUTPUT: LIVE): " + osd);
        ui.front(s.map);
        ui.shot("2 the map: " + s.lead + " up over the row");
    }

    // ------------------------------------------------------------------ 3. C three times: the wedge forms

    private static void callThree(AppRig rig, Scene s) {
        Ui ui = rig.ui;
        DemoBenchAccess.Wedge w = wedge(s);
        ui.front(s.map);
        long tapAt = System.currentTimeMillis();
        for (int i = 0; i < 3; i++) {
            ui.hold(s.map, KeyEvent.VK_C, 120); // a tap
            Ui.pause(1500);
        }
        ui.shot("3 C tapped three times: CALL RESERVE");
        rig.film.remark("CALL RESERVE's lines: " + LabWedgeScenario.logLines(rig, "CALL RESERVE"));
        rig.check(rig.log().stream().anyMatch(l -> l.contains("CALL RESERVE: no group yet") && l.contains(s.lead)),
                "the first call with no group comes to " + s.lead + ": " + LabWedgeScenario.logLines(rig, "CALL RESERVE"));
        boolean three = within(30_000, () -> launched(s, w).size() == 3);
        s.called = launched(s, w);
        rig.check(three, "three reserves launched: " + where(s, w.all()));
        rig.check(!s.called.contains(s.lead), "never the drone flown here: " + s.called);
        boolean formed = within(120_000, () -> {
            WedgeBenchAccess.Shown g = edt(() -> WedgeBenchAccess.shown(s.main));
            return g != null && s.lead.equalsIgnoreCase(g.lead());
        });
        rig.check(formed, "the wedge forms round " + s.lead + ": " + edt(() -> {
            WedgeBenchAccess.Shown g = WedgeBenchAccess.shown(s.main);
            return g == null ? "none" : g.says();
        }));
        ui.shot("3 the first reserve up: the wedge round " + s.lead);
        long by = System.currentTimeMillis() + 300_000;
        boolean in = false;
        int shots = 0;
        while (System.currentTimeMillis() < by) {
            if (s.called.stream().allMatch(r -> inGroup(s, r))) {
                in = true;
                break;
            }
            Ui.pause(1000);
            if (++shots % 25 == 0) ui.shot("3 on their way: " + s.called.stream().map(r -> r + " " + edt(() -> DemoBenchAccess.fleetState(s.main, r))).toList());
        }
        long inS = (System.currentTimeMillis() - tapAt) / 1000;
        rig.check(in, "all three in their places in the wedge (IN GROUP): " + s.called.stream().map(r -> r + " " + edt(() -> DemoBenchAccess.fleetState(s.main, r))).toList());
        boolean said = within(90_000, () -> s.called.stream().allMatch(r -> rig.logged("RESERVE ARRIVED " + r)));
        rig.check(said, "RESERVE ARRIVED is said for each: " + LabWedgeScenario.logLines(rig, "RESERVE ARRIVED"));
        rig.film.remark("C x3 to all three IN GROUP: " + inS + " s.");
        ui.shot("3 the wedge built by three calls");
        rig.film.remark("The wedge now: " + where(s, w.all()));
    }

    /** The wedge drones its phone launched for a call (not the pilot's), in the row's order. */
    private static List<String> launched(Scene s, DemoBenchAccess.Wedge w) {
        return w.all().stream().filter(n -> {
            DemoBenchAccess.Drone d = drone(s, n);
            return d != null && d.launched();
        }).toList();
    }

    private static boolean inGroup(Scene s, String r) {
        String st = edt(() -> DemoBenchAccess.fleetState(s.main, r));
        return edt(() -> DemoBenchAccess.follower(s.main, r)) && st != null && st.startsWith("IN GROUP");
    }

    // ------------------------------------------------------------------ 4. fly: the wedge follows

    private static void follow(AppRig rig, Scene s) {
        Ui ui = rig.ui;
        ui.front(s.map);
        DemoBenchAccess.Drone a = drone(s, s.lead);
        double fN = mean(s, s.called, false);
        ui.hold(s.map, KeyEvent.VK_W, 6000);
        DemoBenchAccess.Drone b = drone(s, s.lead);
        rig.check(b.n() - a.n() > 20, String.format(Locale.ROOT, "W flew the lead on: %.1f m north", b.n() - a.n()));
        ui.shot("4 W held 6 s: the lead out ahead");
        boolean follow = within(60_000, () -> mean(s, s.called, false) - fN > 15);
        rig.film.remark(String.format(Locale.ROOT, "The followers' mean north moved %.1f m.", mean(s, s.called, false) - fN));
        rig.check(follow, "past the leash the wedge follows its lead (15 m north or more)");
        ui.shot("4 the wedge followed the lead");
    }

    // ------------------------------------------------------------------ 5. DISCARD LEAD

    private static void discardLead(AppRig rig, Scene s) {
        Ui ui = rig.ui;
        String old = flown(s);
        rig.film.remark("Before DISCARD LEAD: flown " + old + "; the group " + edt(() -> {
            WedgeBenchAccess.Shown g = WedgeBenchAccess.shown(s.main);
            return g == null ? "none" : g.says();
        }));
        ui.front(s.map);
        ui.hold(s.map, KeyEvent.VK_L, 120);
        ui.shot("5 L tapped: DISCARD LEAD");
        boolean taken = within(15_000, () -> {
            String f = flown(s);
            DemoBenchAccess.Drone d = f == null ? null : drone(s, f);
            return f != null && !f.equalsIgnoreCase(old) && d != null && d.inSession();
        });
        s.newLead = flown(s);
        rig.check(taken, "the sticks go to a new lead: " + s.newLead);
        if (!taken) return;
        rig.check(s.called.contains(s.newLead), "the new lead came from the wedge: " + s.newLead);
        boolean video = within(15_000, () -> drone(s, s.newLead).streaming() && !drone(s, old).streaming());
        rig.check(video, "the video goes with the sticks: " + drone(s, s.newLead).say() + " / " + drone(s, old).say());
        boolean out = within(60_000, () -> rig.log().stream().anyMatch(l -> l.contains(s.newLead) && l.contains("out of the group")));
        rig.check(out, s.newLead + " is out of the group, flown by the pilot: " + LabWedgeScenario.logLines(rig, s.newLead));
        boolean joined = within(90_000, () -> edt(() -> DemoBenchAccess.follower(s.main, old)));
        rig.check(joined, "the old lead " + old + " joins as a follower: " + LabWedgeScenario.logLines(rig, "DISCARD LEAD"));
        ui.shot("5 the new lead out of the group, the old one a follower");
        DemoBenchAccess.Drone a = drone(s, s.newLead);
        ui.hold(s.map, KeyEvent.VK_W, 4000);
        DemoBenchAccess.Drone b = drone(s, s.newLead);
        rig.check(Math.hypot(b.e() - a.e(), b.n() - a.n()) > 10, String.format(Locale.ROOT, "the keys fly the new lead: %.1f m",
                Math.hypot(b.e() - a.e(), b.n() - a.n())));
        ui.shot("5 the new lead flown with W");
        rig.film.remark("DISCARD LEAD's lines: " + LabWedgeScenario.logLines(rig, "DISCARD LEAD"));
    }

    // ------------------------------------------------------------------ 6. one of the six: its C calls into the wedge

    /**
     * 2026-11-27 Q-99 demo, shared world: one of DEMO's six (Betaflight) flown here. The product forms no group round a
     * Betaflight drone (only an ArduPilot one leads: the group follows its lead's fleet reports) - with the wedge flying,
     * its CALL RESERVE sends the nearest reserve into the wedge.
     */
    private static void fromTheSix(AppRig rig, Scene s) {
        Ui ui = rig.ui;
        Pilot pilot = new Pilot(rig);
        DemoBenchAccess.Wedge w = wedge(s);
        List<VirtualDrone> own = edt(() -> DemoBenchAccess.sixAndFour(s.main));
        VirtualDrone b = own.stream().limit(6).filter(d -> d.mode() == VirtualDrone.NORMAL).findFirst().orElse(null);
        rig.check(b != null, "one of the six is awake (idle): " + own.stream().map(d -> d.name() + " " + d.readout().power()).toList());
        if (b == null) return;
        s.betaflight = b.name();
        // the new lead left holding (UNATTENDED), as a pilot leaves it: STANDBY MODE, and the question for an armed drone
        // answered as the pilot would - its wedge flies on round it
        ui.front(s.main);
        ui.waitForControl("STANDBY MODE", 5_000);
        ui.click("STANDBY MODE");
        if (within(3000, () -> ui.has("Keep flying"))) {
            ui.shot("6 STANDBY MODE on the armed lead: asked first");
            ui.click("Standby mode");
        }
        ui.waitForControl("PILOT UAV", 20_000);
        rig.check(within(5000, () -> !edt(() -> DemoBenchAccess.linked(s.main))), "the link to " + s.newLead + " ended");
        DemoBenchAccess.Drone held = drone(s, s.newLead);
        rig.film.remark("Left holding: " + (held == null ? "gone" : held.say()));
        LabFleetScenario.choosePhone(ui, rig, s.betaflight);
        pilot.connect();
        rig.check(s.betaflight.equalsIgnoreCase(flown(s)), "the window flies " + s.betaflight + " (Betaflight): " + flown(s));
        rig.check(within(20_000, () -> rig.logged("Position: drone GPS")), "its GPS place on the PC");
        List<String> before = launched(s, w);
        ui.front(s.map);
        ui.hold(s.map, KeyEvent.VK_C, 120);
        ui.shot("6 " + s.betaflight + " flown: C tapped");
        boolean one = within(30_000, () -> launched(s, w).size() == before.size() + 1);
        List<String> now = launched(s, w);
        String r = now.stream().filter(n -> !before.contains(n)).findFirst().orElse(null);
        rig.check(one && r != null, "one more reserve launched for the call from " + s.betaflight + ": " + where(s, w.all()));
        if (r == null) return;
        rig.film.remark("CALL RESERVE's lines: " + LabWedgeScenario.logLines(rig, "CALL RESERVE"));
        long by = System.currentTimeMillis() + 300_000;
        boolean in = false;
        int shots = 0;
        while (System.currentTimeMillis() < by && !(in = inGroup(s, r))) {
            Ui.pause(1000);
            if (++shots % 30 == 0) ui.shot("6 " + r + " on its way: " + edt(() -> DemoBenchAccess.fleetState(s.main, r)));
        }
        rig.check(in, r + " joins the wedge (IN GROUP): " + edt(() -> DemoBenchAccess.fleetState(s.main, r)));
        WedgeBenchAccess.Shown g = edt(() -> WedgeBenchAccess.shown(s.main));
        rig.check(g != null && g.followers() == 4, "four follow now: " + (g == null ? "no group" : g.says()));
        ui.shot("6 the call from " + s.betaflight + ": " + r + " in the wedge");
        ui.front(s.main);
        ui.shot("6 the main window, flying " + s.betaflight);
    }

    /** {the share of the video's pixels lit (over 40 of 255), their mean} - painted by the window. */
    private static double[] videoLight(Scene s) {
        Component v = edt(() -> DemoBenchAccess.video(s.main));
        if (v == null || v.getWidth() <= 0) return new double[]{0, 0};
        BufferedImage img = Ui.paint(v);
        long lit = 0, n = 0, sum = 0;
        for (int y = 0; y < img.getHeight(); y += 4) {
            for (int x = 0; x < img.getWidth(); x += 4) {
                int rgb = img.getRGB(x, y);
                int l = (((rgb >> 16) & 255) * 3 + ((rgb >> 8) & 255) * 6 + (rgb & 255)) / 10;
                sum += l;
                if (l > 40) lit++;
                n++;
            }
        }
        return n == 0 ? new double[]{0, 0} : new double[]{lit / (double) n, sum / (double) n};
    }

    /** The video picture, coarse: 48 x 27 luminances. */
    private static int[] videoSignature(Scene s) {
        Component v = edt(() -> DemoBenchAccess.video(s.main));
        if (v == null || v.getWidth() <= 0) return null;
        BufferedImage img = Ui.paint(v);
        int[] out = new int[48 * 27];
        for (int j = 0; j < 27; j++) {
            for (int i = 0; i < 48; i++) {
                int rgb = img.getRGB(i * (img.getWidth() - 1) / 47, j * (img.getHeight() - 1) / 26);
                out[j * 48 + i] = (((rgb >> 16) & 255) * 3 + ((rgb >> 8) & 255) * 6 + (rgb & 255)) / 10;
            }
        }
        return out;
    }

    /**
     * Twice a second while the scene runs: every wedge drone's biggest step (a jump), its sign's on the map, and - once a
     * second while the flown drone moves - whether the video picture changed (a frozen picture).
     */
    private static Thread sampler(AppRig rig, Scene s) {
        Thread t = new Thread(() -> {
            Map<String, double[]> last = new LinkedHashMap<>(), lastSign = new LinkedHashMap<>();
            int[] lastFrame = null;
            double[] lastFlown = null;
            String lastFlownName = null;
            long tick = 0, lookedAt = 0, signLookedAt = 0;
            while (s.sampling) {
                Ui.pause(500);
                tick++;
                if (s.paused || s.start == null) {
                    lookedAt = 0;
                    signLookedAt = 0;
                    last.clear();
                    lastSign.clear();
                    lastFrame = null;
                    lastFlown = null;
                    continue;
                }
                try {
                    DemoBenchAccess.Wedge w = wedge(s);
                    if (w == null) {
                        last.clear();
                        lookedAt = 0;
                        lastSign.clear();
                        signLookedAt = 0;
                        continue;
                    }
                    // 2026-12-03 (S2, runs 1203-0703-ui / 1203-0717-ui): the steps are per 0.5 s of real time between two
                    // looks - a look comes 500 ms plus the window's answers after the last one (its EDT calls, the video's
                    // paint), and with DEMO's rovers up that was about twice as long: the same flight measured 12 - 14 m
                    // "in 0.5 s" (the wedge's copters step a fixed 50 ms in their own thread: they cannot jump)
                    long at = System.currentTimeMillis();
                    long gapMs = lookedAt == 0 ? 500 : Math.max(500, at - lookedAt);
                    if (lookedAt != 0 && !last.isEmpty()) s.maxLookGapMs = Math.max(s.maxLookGapMs, at - lookedAt);
                    lookedAt = at;
                    for (String n : w.all()) {
                        DemoBenchAccess.Drone d = drone(s, n);
                        if (d == null) continue;
                        double[] was = last.put(n, new double[]{d.e(), d.n(), d.heightM()});
                        if (was != null) {
                            double step = Math.sqrt(Math.pow(d.e() - was[0], 2) + Math.pow(d.n() - was[1], 2) + Math.pow(d.heightM() - was[2], 2));
                            s.maxRawStep.merge(n, step, Math::max);
                            s.maxStep.merge(n, step * 500 / gapMs, Math::max);
                        }
                    }
                    Window map = s.map;
                    Component mv = map == null ? null : edt(() -> DemoBenchAccess.map(map));
                    if (mv != null) {
                        Map<String, double[]> signs = edt(() -> SceneBenchAccess.signs(mv));
                        long signAt = System.currentTimeMillis();
                        long signGapMs = signLookedAt == 0 ? 500 : Math.max(500, signAt - signLookedAt);
                        signLookedAt = signAt;
                        for (Map.Entry<String, double[]> e : signs.entrySet()) {
                            if (!w.all().contains(e.getKey())) continue;
                            double[] was = lastSign.put(e.getKey(), e.getValue());
                            if (was != null) {
                                double step = de.droiddrone.common.group.GeoLocal.distance(was[0], was[1], e.getValue()[0], e.getValue()[1]);
                                s.maxSignStep.merge(e.getKey(), step * 500 / signGapMs, Math::max);
                            }
                        }
                        // 2026-11-27 B9: a step between two looks that both show the sign - the drone flown here has none
                        // (its live place instead): its sign back after DISCARD LEAD is no jump from where it was before
                        lastSign.keySet().retainAll(signs.keySet());
                    }
                    if (tick % 2 == 0) {
                        String f = flown(s);
                        DemoBenchAccess.Drone d = f == null ? null : drone(s, f);
                        int[] frame = videoSignature(s);
                        if (f == null || !f.equals(lastFlownName)) lastFlown = null; // another drone's picture now
                        lastFlownName = f;
                        if (d != null && frame != null && lastFrame != null && lastFlown != null
                                && Math.hypot(d.e() - lastFlown[0], d.n() - lastFlown[1]) > 3) {
                            long diff = 0;
                            for (int i = 0; i < frame.length; i++) diff += Math.abs(frame[i] - lastFrame[i]);
                            s.framesCompared++;
                            if (diff < frame.length) s.frozenWhileMoving++; // under 1 of 255 a point on average
                        }
                        lastFrame = frame;
                        lastFlown = d == null ? null : new double[]{d.e(), d.n()};
                    }
                } catch (RuntimeException ignored) {
                    // a look at a moment the window changes: the next one
                }
            }
        }, "demoSceneSampler");
        t.setDaemon(true);
        t.start();
        return t;
    }

    // ------------------------------------------------------------------ 7. RESTART

    private static void restart(AppRig rig, Scene s) {
        Ui ui = rig.ui;
        s.paused = true; // the drones go back to their spots: no jump to count
        ui.front(s.map);
        ui.click(LabFleetScenario.inWindow(ui, s.map, "RESTART"));
        Ui.pause(1000);
        ui.shot("7 RESTART pressed");
        boolean ready = within(90_000, () -> {
            DemoBenchAccess.Wedge w = wedge(s);
            return w != null && "READY".equals(w.stage());
        });
        DemoBenchAccess.Wedge w = wedge(s);
        s.paused = false;
        rig.check(ready, "after RESTART the start picture is ready again: " + (w == null ? "no wedge" : w.stage() + " \"" + w.line() + "\""));
        if (w == null) return;
        List<String> wrong = w.all().stream().filter(n -> {
            DemoBenchAccess.Drone d = drone(s, n);
            return d == null || d.armed() || d.heightM() > 0.5 || Math.hypot(d.e() - d.spot()[0], d.n() - d.spot()[1]) > 1
                    || !edt(() -> DemoBenchAccess.marked(s.main, n));
        }).toList();
        rig.check(wrong.isEmpty(), "all back on the ground at their spots, marked: wrong " + wrong + " - " + where(s, w.all()));
        rig.check(edt(() -> WedgeBenchAccess.shown(s.main)) == null, "the wedge is gone");
        rig.check(s.betaflight == null || s.betaflight.equalsIgnoreCase(flown(s)) && edt(() -> DemoBenchAccess.linked(s.main)),
                "the link to " + s.betaflight + " stays: " + flown(s));
        rig.check(w.line().equals("10 on the ground, marked. PILOT UAV on one."), "the card says what to do: \"" + w.line() + "\"");
        ui.shot("7 the start picture again: all on the ground");
    }

    // ------------------------------------------------------------------ 8. End demo, and again

    private static void end(AppRig rig, Scene s) {
        Ui ui = rig.ui;
        s.paused = true;
        List<String> ten = s.start == null ? List.of() : s.start.all();
        List<String> all = new ArrayList<>(ten);
        all.addAll(s.six);
        Component card = edt(() -> DemoBenchAccess.wedgeCard(s.main));
        ui.click(LabSceneKit.openRow(rig, "DEVELOPER", "END DEMO"));
        boolean gone = within(30_000, () -> leftOver(s, all, card).isEmpty());
        ui.shot("8 End demo");
        rig.check(gone, "End demo leaves no demo drone, name, row, mark or card: " + leftOver(s, all, card));
        rig.check(!edt(() -> DemoBenchAccess.running(s.main)), "DEMO has ended");
        rig.check(!badgeShowing(ui, s.main), "DEMO's badge is gone");
        rig.check(!rig.ui.sees("DEMO - WEDGE"), "the wedge's card is gone");
        ui.front(s.map);
        ui.shot("8 the map after End demo");
        // the files DEMO's drones left: an overwatch clip (step 6's walker) is still being closed at End demo
        boolean clipsGone = within(45_000, () -> clipsLeft(rig, all).isEmpty());
        rig.check(clipsGone, "End demo leaves no clip of a demo drone in the user's Documents: " + clipsLeft(rig, all));
        List<String> lines = LabWedgeScenario.logLines(rig, "couldn't delete");
        lines.addAll(LabWedgeScenario.logLines(rig, "not deleted"));
        rig.check(lines.isEmpty(), "End demo says no file it couldn't delete: " + lines);
        // 2026-11-27 B13d (demo-2357: "Tour: its drones and flights removed" in DEMO): said as DEMO's
        List<String> removed = LabWedgeScenario.logLines(rig, "its drones and flights removed");
        rig.check(rig.loggedWithin("Demo: its drones and flights removed", 5000) && removed.stream().noneMatch(l -> l.contains("Tour:")),
                "End demo's clean-up line says Demo, not Tour: " + removed);

        // a second start
        s.start = null;
        start(rig, s, "8b");
        boolean ready = within(90_000, () -> {
            DemoBenchAccess.Wedge w = wedge(s);
            return w != null && "READY".equals(w.stage());
        });
        rig.check(ready, "a second Demo mode is ready to fly: " + (wedge(s) == null ? "no wedge" : wedge(s).stage() + " \"" + wedge(s).line() + "\""));
        Ui.pause(2000);
        notFlyingForReal(rig);
        ui.shot("8b the second Demo mode ready");
        List<String> again = new ArrayList<>(s.start == null ? List.of() : s.start.all());
        again.addAll(s.six);
        Component card2 = edt(() -> DemoBenchAccess.wedgeCard(s.main));
        ui.click(LabSceneKit.openRow(rig, "DEVELOPER", "END DEMO"));
        boolean gone2 = within(30_000, () -> leftOver(s, again, card2).isEmpty());
        rig.check(gone2, "the second End demo leaves nothing either: " + leftOver(s, again, card2));
        ui.shot("8b the second End demo");
    }

    /** What is left of these demo drones: in the PHONE list, FLEET, the name map, the map's signs, the group; the card. */
    private static List<String> leftOver(Scene s, List<String> names, Component card) {
        List<String> out = new ArrayList<>();
        List<String> list = edt(() -> DemoBenchAccess.phoneList(s.main));
        List<DemoBenchAccess.Row> rows = edt(() -> DemoBenchAccess.fleetRows(s.map));
        Component mv = edt(() -> DemoBenchAccess.map(s.map));
        Map<String, double[]> signs = mv == null ? Map.of() : edt(() -> SceneBenchAccess.signs(mv));
        for (String n : names) {
            if (list.stream().anyMatch(i -> i.trim().split("\\s+")[0].equalsIgnoreCase(n))) out.add(n + " in the PHONE list");
            if (rows.stream().anyMatch(r -> r.name().equalsIgnoreCase(n))) out.add(n + " in FLEET");
            String e = edt(() -> DemoBenchAccess.nameEntry(s.main, n));
            if (e != null) out.add(n + " in the name map (" + e + ")");
            if (signs.keySet().stream().anyMatch(k -> k.equalsIgnoreCase(n))) out.add(n + " on the map");
            if (edt(() -> DemoBenchAccess.follower(s.main, n) || DemoBenchAccess.marked(s.main, n))) out.add(n + " in the group or marked");
        }
        if (edt(() -> WedgeBenchAccess.shown(s.main)) != null) out.add("the group on the map");
        if (card != null && edt(card::isShowing)) out.add("the wedge's card");
        if (edt(() -> DemoBenchAccess.linked(s.main))) out.add("a link (to " + flown(s) + ")");
        return out;
    }

    /** The demo drones' files left in the user's Overwatch folder (their clips), by drone. */
    private static List<String> clipsLeft(AppRig rig, List<String> names) {
        List<String> out = new ArrayList<>();
        // 2026-11-30 (baseline area B): Sandbox.documents() already ends in "DRAUPNE Link" (ClipIndex: Documents\DRAUPNE
        // Link\Overwatch) - one "DRAUPNE Link" too many looked in a folder nothing writes, so this check could never fail
        java.nio.file.Path root = rig.sandbox.documents().resolve("Overwatch");
        for (String n : names) {
            java.nio.file.Path dir = root.resolve(n);
            if (!java.nio.file.Files.isDirectory(dir)) continue;
            try (java.util.stream.Stream<java.nio.file.Path> files = java.nio.file.Files.list(dir)) {
                files.forEach(f -> out.add(n + "/" + f.getFileName()));
            } catch (java.io.IOException ignored) {
                // gone meanwhile
            }
        }
        return out;
    }
}
