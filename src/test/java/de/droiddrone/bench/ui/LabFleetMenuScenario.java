package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Ui;
import de.droiddrone.common.group.GeoLocal;
import de.droiddrone.pc.FleetSwitches;
import de.droiddrone.pc.gui.BenchAccess;
import de.droiddrone.pc.gui.SceneBenchAccess;
import de.droiddrone.pc.sitl.LabForBench;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.awt.Component;
import java.awt.Dialog;
import java.awt.Point;
import java.awt.Window;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/**
 * FLEET's right-click menus with drones in the air, in the SITL lab (2026-11-26, SITL flights pressing the buttons: L13
 * of the plan): AUTOLAUNCH greyed without a GPS fix, SMALL CAMERA VIEW, Mark and Clear OUT OF ACTION on a drone in the
 * air that this PC doesn't fly, Mark OUT OF ACTION's "Keep flying" on the one it flies, and the map's "Connect to X and
 * fly" - pressed as the pilot presses them, each step checked in ArduPilot (armed, mode, place) and in the app's own
 * words. Needs the emulator and SITL. {@code $env:BENCH_MODE='quiet'; .\gradlew.bat benchLab --tests "*LabFleetMenuScenario.rowMenusInTheAir"}.
 */
@Tag("lab")
class LabFleetMenuScenario {
    private LabForBench lab;
    /** P2 (2026-11-25): the pilot's hands and the eyes on ArduPilot, shared with the other lab scenes. */
    private final LabFlying fly = LabFlying.of(() -> lab);
    private final LabGroupKit.Eyes eyes = new LabGroupKit.Eyes() {
        public double[] position(int i) {
            return lab.position(i);
        }

        public boolean armed(int i) {
            return lab.armed(i);
        }

        public int mode(int i) {
            return lab.mode(i);
        }
    };
    /** The GPS parameter this scene turned off (SIM_GPS_DISABLE or SIM_GPS1_ENABLE) and on which drone; null: none off now. */
    private String gpsOff;
    private int gpsOffOn = -1;

    private AppRig.Plan withLab(String name, int phones) {
        // F-101: DISCARD LEAD and CALL RESERVE on the radio, as the pilot's TX16S has them
        return AppRig.scenario(name).programs("ArduCopter.elf").writable(LabForBench.writes()).fleetButtonsOnRadio()
                .before(user -> {
                    LabFleetScenario.realHeights(user.dataDir().resolve("tiles"));
                    lab = LabForBench.start(phones, 0, user.root().resolve("lab"));
                });
    }

    static final String MARK = LabMoreScenario.MARK;

    /** L13's presses (flight-controls.tsv ids; "@air": made with a drone in the air). */
    static final List<String> PRESSES = List.of("fleet.mark", "link.pilot-uav", "radio.prearm", "radio.arm", "radio.call-reserve @air",
            "fleet.small-camera-view @air", "fleet.out-of-action @air", "fleet.clear-out-of-action @air", "fleet.out-of-action.keep",
            "fleet.connect-and-fly @air", "group.end @air", "link.standby @air", "link.standby.confirm");

    /**
     * L13 (2026-11-26): FLEET's row menus with drones in the air. The second phone's ArduPilot loses its GPS (SIM_GPS_DISABLE
     * through the lab's MAVLink port): ArduPilot's fix goes (in ACRO it would still arm), and its FLEET right-click has
     * AUTOLAUNCH and SAFE TO AUTOLAUNCH greyed "(no GPS fix)"; its GPS back, both offered again. Marked SAFE TO AUTOLAUNCH, the pilot flies the
     * first phone up and calls it (the radio's CALL RESERVE): it comes up and forms the group round the lead. In the air,
     * not flown here, from its FLEET row: SMALL CAMERA VIEW - its window shows its camera LIVE, it keeps its place; Mark
     * OUT OF ACTION - no question (this PC has no link to it), the log says so, and it flies on in its place (armed, its
     * mode, within 3 m and 2 m, 20 s; its phone takes no DEEP SLEEP in the air; the app doesn't count it as down); Clear
     * OUT OF ACTION - cleared, still in its place. Mark OUT OF ACTION on the drone flown here: asked first, Keep flying -
     * neither marked nor sent home, its link and mode as they were. The map's "Connect to X and fly" on the follower while
     * the lead is flown: "STANDBY MODE first", nothing changes. END - ALL HOLD; STANDBY MODE on the lead (asked first,
     * Standby mode); the ARM switch off and "Connect to X and fly": linked to it in the air, still armed (the arm latch),
     * taken over with its mode kept. Two phones (the lab's posts: the reserve flies ~270 m to the lead).
     */
    @Test
    void rowMenusInTheAir() throws Exception {
        try {
            withLab("lab-fleet-menus", 2).run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                rig.radio.sticksAtRest();
                rig.radio.aux(1, -1).aux(2, 1).aux(3, -1).aux(4, -1); // ARM off, mode switch up (POSHOLD), PREARM off, RESCUE off
                FleetScenario.openFleet(ui);
                ui.until("both lab phones in FLEET", 150_000, () -> LabMoreScenario.fleetRows(ui).size() >= 2);
                List<String> rowNames = new ArrayList<>();
                for (Component row : LabMoreScenario.fleetRows(ui)) rowNames.add(LabFleetScenario.nameOfRow(ui, row));
                String a = phoneName(rig, pilot, rowNames, 0), b = phoneName(rig, pilot, rowNames, 1);
                int ia = 0, ib = 1;
                Map<String, Integer> index = new LinkedHashMap<>();
                index.put(a, ia);
                index.put(b, ib);
                Supplier<LabGroupKit.Look> now = () -> LabGroupKit.look(rig.main(), index, eyes);
                pilot.until("ArduPilot's positions", 120_000, () -> lab.position(ia) != null && lab.position(ib) != null);
                Window mapWindow = LabMoreScenario.mapWindow(ui);
                rig.film.remark("The pilot flies " + a + " (drone 1); " + b + " (drone 2) is the one whose menus are pressed.");

                // 1. AUTOLAUNCH greyed without a GPS fix: b's ArduPilot loses its GPS, and gets it back
                List<String> menu = rowMenuUntil(rig, ui, mapWindow, b, 150_000,
                        m -> LabGroupKit.offered(m, MARK) != null && LabGroupKit.offered(m, "AUTOLAUNCH (") != null);
                rig.check(LabGroupKit.offered(menu, "AUTOLAUNCH (") != null, b + " with its fix: AUTOLAUNCH offered: " + menu);
                pilot.until(b + "'s ArduPilot ready to arm (its pre-arm checks)", 120_000, () -> lab.preArmOk(ib));
                gpsOff(rig, ib);
                // 2026-11-26 (lab-0200: "Timed out after 60000 ms waiting for MobileBravo's ArduPilot not ready to arm without
                // its GPS"): Copter checks the GPS before arming only in a mode that needs a position (or with a fence) -
                // b, flown by nobody, stands in ACRO (SITL's own radio: channel 6 at 1000, FLTMODE1), and arms there
                // without a GPS. What goes is its fix: ArduPilot's own GPS_RAW_INT
                pilot.until(b + "'s ArduPilot without a GPS fix (its GPS_RAW_INT)", 60_000, () -> {
                    int fix = lab.gpsFix(ib);
                    return fix >= 0 && fix < 3;
                });
                rig.film.remark(b + "'s ArduPilot without its GPS: fix " + lab.gpsFix(ib) + ", mode " + LabLinkScenario.modeName(lab.mode(ib))
                        + ", its pre-arm checks " + (lab.preArmOk(ib) ? "pass (no position needed in this mode)" : "fail") + ".");
                menu = rowMenuUntil(rig, ui, mapWindow, b, 120_000, m -> LabGroupKit.greyed(m, "AUTOLAUNCH (") != null);
                String upNo = LabGroupKit.greyed(menu, "AUTOLAUNCH ("), markNo = LabGroupKit.greyed(menu, MARK + " (");
                rig.check(upNo != null && upNo.endsWith("(no GPS fix)"), "AUTOLAUNCH greyed without a GPS fix, saying so: " + upNo);
                rig.check(markNo != null && markNo.endsWith("(no GPS fix)"), "SAFE TO AUTOLAUNCH greyed without a GPS fix, saying so: " + markNo);
                rig.check(!lab.armed(ib), b + " on the ground, disarmed");
                ui.shot(b + " without GPS: AUTOLAUNCH greyed");
                gpsOn(rig);
                pilot.until(b + "'s ArduPilot ready to arm again (its GPS back: a 3D fix)", 180_000, () -> lab.gpsFix(ib) >= 3 && lab.preArmOk(ib));
                menu = rowMenuUntil(rig, ui, mapWindow, b, 120_000,
                        m -> LabGroupKit.offered(m, MARK) != null && LabGroupKit.offered(m, "AUTOLAUNCH (") != null);
                rig.check(LabGroupKit.offered(menu, "AUTOLAUNCH (") != null && LabGroupKit.offered(menu, MARK) != null,
                        "its GPS back: AUTOLAUNCH and SAFE TO AUTOLAUNCH offered again: " + menu);

                // 2. b marked SAFE TO AUTOLAUNCH (its phone takes it); a flown up; CALL RESERVE - b forms the group round a
                LabMoreScenario.markSafe(rig, ui, b, true);
                LabFleetScenario.choosePhone(ui, rig, a);
                pilot.connect();
                int armed = fly.armByHand(rig, pilot);
                rig.check(armed == ia, "the drone armed by hand is " + a + ": lab drone " + armed);
                fly.climb(rig, pilot, ia, 20, a);
                rig.radio.press(FleetSwitches.DEFAULT_CALL_RESERVE_AUX, 1);
                rig.waitForLog("CALLED " + b, 15_000);
                pilot.until(b + " armed in ArduPilot (its launch)", 150_000, () -> lab.armed(ib));
                LabGroupKit.Look g = LabGroupKit.settle(rig, pilot, b + " in its place round " + a, 360_000, List.of(b), now);
                rig.film.remark("The group: " + LabGroupKit.says(g));
                ui.shot(b + " follows " + a);

                // 3. SMALL CAMERA VIEW of b, in the air: its camera live; b keeps its place. 2026-11-26 (lab-0735: "3.2 m
                // in height at most"): b sank 3 m during the view's 20 s - FLEET 70 M before, 67 M after, and 67 M (0.0 m in
                // the next three 20 s watches) from then on; the PC flies the lead, so its sticks never reach b. settle
                // had stood the group still sideways only: the group's ground (AC-3: the ground ahead of a moving group
                // counts, looked up every 5 s, followed at 1 m/s) and IN_CELL's 1.5 m in height still moved its place
                // when the view opened. The look the view is held to is taken once b stands in height too, and its
                // place's height is followed as the group's ground moves (checkInPlace)
                g = LabGroupKit.standsInHeight(rig, pilot, b + " in its place round " + a, 90_000, List.of(b), now);
                rig.film.remark("Before the SMALL CAMERA VIEW: " + LabGroupKit.says(g));
                List<String> bMenu = LabGroupKit.rowMenu(ui, LabMoreScenario.rowOf(ui, b));
                rig.film.remark(b + "'s right-click in the air (a follower, not flown here): " + bMenu);
                LabGroupKit.openRowMenu(ui, mapWindow, b);
                ui.click(LabGroupKit.menuItem(ui, "SMALL CAMERA VIEW: " + b));
                ui.until("the SMALL CAMERA VIEW of " + b, 10_000, () -> ui.window("SMALL CAMERA VIEW: " + b) != null);
                String shows = null;
                long end = System.currentTimeMillis() + 30_000;
                while (System.currentTimeMillis() < end && !"LIVE".equals(shows)) {
                    shows = Ui.edt(() -> SceneBenchAccess.smallViewShows(b));
                    if (!"LIVE".equals(shows)) Ui.pause(500);
                }
                rig.check("LIVE".equals(shows), "SMALL CAMERA VIEW shows " + b + "'s camera live: " + shows);
                ui.shot("SMALL CAMERA VIEW: " + b);
                checkInPlace(rig, now, g, b, ANY_MODE, "with its SMALL CAMERA VIEW open");
                ui.closeWindow(ui.window("SMALL CAMERA VIEW: " + b));
                ui.until("the SMALL CAMERA VIEW closed", 5000, () -> ui.window("SMALL CAMERA VIEW: " + b) == null);

                // 4. Mark OUT OF ACTION on b - in the air, not flown here: no question; it flies on in its place. Then Clear
                LabGroupKit.Look before = now.get();
                int modeBefore = lab.mode(ib);
                int queued0 = LabMoreScenario.logLines(rig, b + ": DEEP SLEEP queued").size();
                LabGroupKit.openRowMenu(ui, mapWindow, b);
                ui.click(LabGroupKit.menuItem(ui, "Mark OUT OF ACTION: " + b));
                Ui.pause(1500);
                Window asked = ui.window("OUT OF ACTION while armed");
                if (asked != null) { // not expected: no link here to end - said, and answered as the pilot means it (marked)
                    rig.film.remark("Asked: " + LabMoreScenario.saysIn(ui, asked));
                    ui.click(LabFleetScenario.inWindow(ui, asked, "Mark " + b + " OUT OF ACTION"));
                }
                rig.waitForLog(b + ": OUT OF ACTION - marked by the pilot.", 10_000);
                List<String> marked = LabMoreScenario.logLines(rig, b + ": OUT OF ACTION");
                rig.film.remark("Marked: " + marked + " " + LabMoreScenario.logLines(rig, b + ": DEEP SLEEP queued") + (asked == null ? " - no question." : ""));
                rig.check(marked.stream().noneMatch(l -> l.contains("Not flying any more")), "the app doesn't count " + b + ", in the air, as down: " + marked);
                checkInPlace(rig, now, before, b, modeBefore, "marked OUT OF ACTION in the air");
                rig.check(!rig.logged(b + " took DEEP SLEEP"), b + "'s phone took no DEEP SLEEP in the air (queued: "
                        + (LabMoreScenario.logLines(rig, b + ": DEEP SLEEP queued").size() - queued0) + ")");
                ui.shot(b + " OUT OF ACTION, flying on");
                List<String> oMenu = LabGroupKit.rowMenu(ui, LabMoreScenario.rowOf(ui, b));
                rig.check(oMenu.contains("Clear OUT OF ACTION: " + b), b + "'s right-click offers Clear OUT OF ACTION: " + oMenu);
                LabGroupKit.openRowMenu(ui, mapWindow, b);
                ui.click(LabGroupKit.menuItem(ui, "Clear OUT OF ACTION: " + b));
                rig.waitForLog(b + ": OUT OF ACTION cleared - cleared.", 10_000);
                checkInPlace(rig, now, before, b, modeBefore, "OUT OF ACTION cleared");

                // 5. Mark OUT OF ACTION on a, the drone flown here, armed: asked first - Keep flying, nothing changes
                int aMode = lab.mode(ia);
                LabGroupKit.openRowMenu(ui, mapWindow, a);
                ui.click(LabGroupKit.menuItem(ui, "Mark OUT OF ACTION: " + a));
                ui.until("asked first (" + a + " is armed)", 5000, () -> ui.window("OUT OF ACTION while armed") != null);
                Window question = ui.window("OUT OF ACTION while armed");
                rig.film.remark("The question: " + LabMoreScenario.saysIn(ui, question));
                ui.shot("Mark OUT OF ACTION on the drone flown: asked first");
                ui.click(LabFleetScenario.inWindow(ui, question, "Keep flying"));
                ui.until("the question answered", 5000, () -> ui.window("OUT OF ACTION while armed") == null);
                Ui.pause(3000);
                rig.check(!rig.logged(a + ": OUT OF ACTION") && !rig.logged("OUT OF ACTION: " + a), "Keep flying: " + a + " neither marked nor sent home: "
                        + LabMoreScenario.logLines(rig, "OUT OF ACTION: " + a));
                rig.check(lab.armed(ia) && lab.mode(ia) == aMode && pilot.linkUp(), "Keep flying: " + a + " flown on as it was - armed, mode "
                        + lab.mode(ia) + " (" + aMode + " before), LINK READY");

                // 6. "Connect to b and fly" from the map while a is flown: STANDBY MODE first - nothing changes. The question
                // answered, the map window clicked first (2026-11-26: its owner may be in front now)
                ui.front(mapWindow);
                LabMoreScenario.foldFleet(ui, mapWindow);
                Component map = LabMoreScenario.bigMap(ui, mapWindow);
                rightClickSign(ui, mapWindow, map, b);
                List<String> signMenu = LabGroupKit.menuRows(ui);
                rig.film.remark(b + "'s sign on the map, right-clicked: " + signMenu);
                String connect = LabGroupKit.offered(signMenu, "Connect to ");
                rig.check(connect != null && connect.equalsIgnoreCase("Connect to " + b + " and fly"), "the map offers \"Connect to " + b + " and fly\": " + signMenu);
                if (connect == null) throw new AssertionError("No \"Connect to\" on " + b + "'s sign: " + signMenu);
                ui.click(LabGroupKit.menuItem(ui, connect));
                ui.until("the answer (connected already)", 5000, () -> dialog(ui, "Connected") != null);
                Window told = dialog(ui, "Connected");
                String said = LabMoreScenario.saysIn(ui, told);
                rig.check(said.toLowerCase(Locale.ROOT).contains(("first, then PILOT UAV on " + b).toLowerCase(Locale.ROOT)),
                        "Connect to " + b + " and fly while " + a + " is flown: what to do first: " + said);
                ui.click(LabFleetScenario.inWindow(ui, told, "OK"));
                Ui.pause(2000);
                rig.check(pilot.linkUp() && lab.armed(ia) && LabMoreScenario.logLines(rig, "From the map: connecting to").isEmpty(),
                        "still flying " + a + " (LINK READY, armed), nothing else connected");
                checkInPlace(rig, now, before, b, modeBefore, "Connect to it refused");

                // 7. END - ALL HOLD; a left in the air (STANDBY MODE); the ARM switch off, "Connect to b and fly": b taken over.
                // 2026-11-26 (lab-0735: "Can't click "FLEET": the window "DRAUPNE Link dev" is in front of it"): the main
                // window came in front with its "Connected" dialog's OK - the map window clicked first, as a pilot does
                ui.front(mapWindow);
                FleetScenario.openFleet(ui);
                LabMoreScenario.openGroupFlight(ui, mapWindow);
                ui.click(LabFleetScenario.inWindow(ui, mapWindow, "END - ALL HOLD"));
                rig.waitForLog("Group ended: the followers hold where they are.", 10_000);
                LabGroupKit.checkHeld(rig, pilot, rig.main(), index, eyes, List.of(b), "END - ALL HOLD");
                LabGroupScenario.standbyInTheAir(rig, ui);
                rig.radio.sticks(0, 0, 0, 0);
                rig.radio.aux(1, -1); // ARM off: the arm latch keeps a drone in the air armed
                ui.front(mapWindow);
                LabMoreScenario.foldFleet(ui, mapWindow);
                rightClickSign(ui, mapWindow, map, b);
                ui.click(LabGroupKit.menuItem(ui, connect));
                rig.waitForLog("From the map: connecting to ", 10_000);
                List<String> from = LabMoreScenario.logLines(rig, "From the map: connecting to ");
                rig.check(from.get(from.size() - 1).toLowerCase(Locale.ROOT).contains(("connecting to " + b).toLowerCase(Locale.ROOT)),
                        "the window connects to " + b + " from the map: " + from.get(from.size() - 1));
                pilot.connecting(30_000);
                ui.until("LINK READY in the header", 30_000, pilot::linkUp);
                boolean[] down = {false};
                LabGroupScenario.watchFor(() -> down[0] |= !lab.armed(ib), 10_000);
                rig.check(!down[0], "\"Connect to " + b + " and fly\", " + b + " in the air, the ARM switch off: still armed (the arm latch)");
                rig.check(rig.logged(de.droiddrone.pc.RcSession.MODE_KEPT_LOG), "the window: taken over in the air");
                rig.check(lab.armed(ia), a + ", left in STANDBY MODE, holds on in the air: mode " + lab.mode(ia));
                ui.shot(b + " taken over from the map");

                List<String> missing = rig.census.missing(PRESSES);
                rig.check(missing.isEmpty(), "every press of the scene made (census): missing " + missing);
            });
        } finally {
            if (lab != null && gpsOff != null) {
                try { // the drone's eeprom as it was: the next scene's drone has its GPS
                    lab.setParam(gpsOffOn, gpsOff, gpsOff.equals("SIM_GPS_DISABLE") ? 0 : 1);
                } catch (Exception ignored) {
                    // the lab is gone
                }
            }
            if (lab != null) lab.close();
        }
    }

    /** The name of the lab's phone k (127.0.0.100 + k), in the app's own spelling. */
    private static String phoneName(AppRig rig, Pilot pilot, List<String> rowNames, int k) {
        String ip = "127.0.0." + (LabGroupKit.FIRST_HOST + k);
        pilot.until("the name of the lab's phone " + (k + 1), 60_000, () -> Ui.edt(() -> BenchAccess.nameAt(rig.main(), ip)) != null);
        return LabGroupKit.spelled(rowNames, Ui.edt(() -> BenchAccess.nameAt(rig.main(), ip)));
    }

    /** The drone's FLEET right-click, looked at every 3 s until it shows what is asked (or the time is up): its last rows. */
    private static List<String> rowMenuUntil(AppRig rig, Ui ui, Window mapWindow, String drone, long ms, java.util.function.Predicate<List<String>> ok) {
        ui.front(mapWindow);
        long by = System.currentTimeMillis() + ms;
        List<String> menu = LabGroupKit.rowMenu(ui, LabMoreScenario.rowOf(ui, drone));
        while (!ok.test(menu) && System.currentTimeMillis() < by) {
            Ui.pause(3000);
            menu = LabGroupKit.rowMenu(ui, LabMoreScenario.rowOf(ui, drone));
        }
        rig.film.remark(drone + "'s right-click: " + menu);
        return menu;
    }

    /**
     * Drone i's GPS off through the lab's MAVLink port: SIM_GPS_DISABLE 1, or - a newer SITL, which has no such parameter
     * and doesn't answer it - SIM_GPS1_ENABLE 0 (SitlReturnTest's two). What it holds now checked; put back by
     * {@link #gpsOn}, or at the scene's end (the drone's eeprom keeps it).
     */
    private void gpsOff(AppRig rig, int i) throws Exception {
        String name = "SIM_GPS_DISABLE";
        float want = 1, v;
        try {
            v = lab.setParam(i, name, want);
        } catch (Exception e) { // no answer: no such parameter
            name = "SIM_GPS1_ENABLE";
            want = 0;
            v = lab.setParam(i, name, want);
        }
        gpsOff = name;
        gpsOffOn = i;
        rig.check(Math.abs(v - want) < 0.01, "drone " + (i + 1) + "'s GPS off: " + name + " " + Math.round(want) + " taken (" + v + ")");
    }

    /** The GPS {@link #gpsOff} turned off back on. */
    private void gpsOn(AppRig rig) throws Exception {
        float want = gpsOff.equals("SIM_GPS_DISABLE") ? 0 : 1;
        float v = lab.setParam(gpsOffOn, gpsOff, want);
        rig.check(Math.abs(v - want) < 0.01, "drone " + (gpsOffOn + 1) + "'s GPS back: " + gpsOff + " " + Math.round(want) + " taken (" + v + ")");
        gpsOff = null;
        gpsOffOn = -1;
    }

    /** checkInPlace's mode for "any mode". */
    static final int ANY_MODE = -1;

    /**
     * The follower in its place as at that look (within 3 m sideways and 2 m in height), armed, its mode as then
     * (ANY_MODE: not looked at), still IN_CELL - watched 20 s. 2026-11-26 (lab-0735): its height against its place's -
     * the group's ground moved since that look (AC-3) moves the place with it, by the app's design; how far is said.
     * The 2 m (HELD_UP_M) stands: ArduPilot holds a follower to 0.0 m over 20 s in SITL (this scene's three other watches
     * in lab-0735), within 0.3 m of its wedge place in the WEDGE scenes of the same run.
     */
    private void checkInPlace(AppRig rig, Supplier<LabGroupKit.Look> now, LabGroupKit.Look then, String drone, int mode, String when) {
        double[] p = then.of(drone);
        double side = 0, up = 0, raw = 0, ground = 0;
        boolean down = false, moded = false, out = false;
        long end = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < end) {
            LabGroupKit.Look l = now.get();
            double[] q = l.of(drone);
            if (q != null && p != null) {
                double moved = l.groundMovedSince(then);
                side = Math.max(side, GeoLocal.distance(p[0], p[1], q[0], q[1]));
                up = Math.max(up, Math.abs(q[2] - p[2] - moved));
                raw = Math.max(raw, Math.abs(q[2] - p[2]));
                if (Math.abs(moved) > Math.abs(ground)) ground = moved;
                down |= q[7] <= 0;
                moded |= mode != ANY_MODE && (int) q[8] != mode;
            }
            out |= !"IN_CELL".equals(l.states().get(drone));
            Ui.pause(500);
        }
        rig.check(!down && !moded && !out && side <= LabGroupKit.HELD_SIDE_M && up <= LabGroupKit.HELD_UP_M, String.format(Locale.ROOT,
                "%s, %s: flies on in its place - armed, %s, in its place all along, %.1f m sideways and %.1f m in height at most (20 s)%s",
                drone, when, mode == ANY_MODE ? "any mode" : "mode " + mode + " kept", side, up,
                ground == 0 ? "" : String.format(Locale.ROOT, " - its place moved %+.1f m with the group's ground (AC-3), %.1f m in height without it", ground, raw)));
    }

    /** Another sign closer than this (px) to the one right-clicked: the map takes the first within 14 px (MapView.netDroneAt). */
    static final int SIGNS_APART_PX = 32;

    /**
     * The drone's sign on the map (where the map draws it) right-clicked, the menu up - zoomed in round it first while
     * another drone's sign is that close (the lead's beside its follower).
     */
    private static void rightClickSign(Ui ui, Window mapWindow, Component map, String drone) {
        ui.front(mapWindow);
        for (int i = 0; i < 4 && nearestOtherPx(map, drone) < SIGNS_APART_PX; i++) {
            Point p = signSpot(map, drone);
            ui.wheel(map, p.x, p.y, -1); // a notch in, round the sign
            Ui.pause(1200); // the zoom slides
        }
        double[] at = Ui.edt(() -> SceneBenchAccess.signOf(map, drone));
        if (at == null) throw new AssertionError("No sign of " + drone + " on the map");
        Point p = LabMoreScenario.spot(ui, map, at[0], at[1]);
        ui.rightClickAt(map, p.x, p.y);
        ui.until("the sign's right-click menu", 5000, () -> LabMoreScenario.menuShowing(ui));
    }

    /** Where the map draws the drone's sign (px in the map). */
    private static Point signSpot(Component map, String drone) {
        return Ui.edt(() -> {
            double[] at = SceneBenchAccess.signOf(map, drone);
            if (at == null) throw new AssertionError("No sign of " + drone + " on the map");
            return BenchAccess.onMap(map, at[0], at[1]);
        });
    }

    /** px from the drone's sign to the nearest other drone's on the map; MAX_VALUE: none. */
    private static double nearestOtherPx(Component map, String drone) {
        return Ui.edt(() -> {
            Map<String, double[]> all = SceneBenchAccess.signs(map);
            double[] mine = SceneBenchAccess.signOf(map, drone);
            if (mine == null) return Double.MAX_VALUE;
            Point p = BenchAccess.onMap(map, mine[0], mine[1]);
            double best = Double.MAX_VALUE;
            for (Map.Entry<String, double[]> e : all.entrySet()) {
                if (e.getKey().equalsIgnoreCase(drone)) continue;
                Point q = BenchAccess.onMap(map, e.getValue()[0], e.getValue()[1]);
                if (p != null && q != null) best = Math.min(best, p.distance(q));
            }
            return best;
        });
    }

    /** The showing dialog with exactly this title; null: none. */
    private static Window dialog(Ui ui, String title) {
        for (Window w : ui.windows()) if (w instanceof Dialog d && title.equals(d.getTitle())) return w;
        return null;
    }
}
