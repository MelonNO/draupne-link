package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Ui;
import de.droiddrone.common.ArduLinkLossRule;
import de.droiddrone.pc.ArduModes;
import de.droiddrone.pc.RcSession;
import de.droiddrone.pc.gui.BenchAccess;
import de.droiddrone.pc.map.Coordinates;
import de.droiddrone.pc.map.FlightTrack;
import de.droiddrone.pc.sitl.LabForBench;
import de.droiddrone.testing.Waits;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dialog;
import java.awt.Window;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * L9 (2026-11-26, SITL flights pressing the buttons; Q-73, the pilot: "the door"): LOST DRONE, its two answers and FIND
 * DRONE, pressed through the sealed app's own controls on a real ArduPilot drone run by the real phone app (the lab's
 * emulator), its link cut where the phone's 4G would go (LabForBench.cut / restore: both ways silent, nothing closed).
 * What the app copies goes through its clipboard door (Outside.copy) to the bench's record (BenchDoors.copied), not
 * to this PC's clipboard - before Q-73 "End link - lost" and FIND DRONE's copies wrote the real one, and no scene
 * pressed them (LabLinkScenario left LOST DRONE out).
 * <p>
 * How the app has it (MainWindow.refreshLostDrone, lostDrone): LOST DRONE comes up on the LINK card once the link has
 * been down (not ready, stalled or the flight controller lost) for 5 s on end (LostDroneShow.SHOW_AFTER_MS), within
 * 10 min of the drone's last armed report and with a track to show; it stays until the link has been good 10 s
 * (HIDE_AFTER_MS). Its press asks first when the flight controller last said armed ("Lost drone while armed?",
 * Keep trying the default). An ArduPilot drone that still answers is sent home first (Q-3); after a cut of 5 s its
 * status is older than RcSession.FC_ARMED_FRESH_MS (2 s), so this one is not: End ends the link at once, marks it OUT
 * OF ACTION (its phone's DEEP SLEEP queued), opens FIND DRONE on its last position and copies that position's MGRS.
 * Needs the emulator and SITL; under 10 min.
 * {@code gradlew benchLab --tests "*LabLostScenario.keepTryingEndLinkFindDrone*"}, BENCH_MODE quiet.
 */
@Tag("lab")
class LabLostScenario {
    private LabForBench lab;
    /** P2: the pilot's hands and the eyes on ArduPilot, shared with the other lab scenes. */
    private final LabFlying fly = LabFlying.of(() -> lab);

    /**
     * L9's presses (the inventory's ids, flight-controls.tsv; FIND DRONE's copy and map buttons also each by its own
     * words: an id is made by either of its two).
     */
    static final List<String> PRESSES = List.of("fleet.open", "link.phone", "link.pilot-uav", "radio.prearm", "radio.arm",
            "link.lost @air", "link.lost.keep-trying @air", "radio.mode-middle @air", "radio.mode-up @air", "link.lost.end @air",
            "find.copy @air", "FindDroneDialog\tCOPY POSITION", "FindDroneDialog\tCOPY MGRS", "find.web-maps", "FindDroneDialog\tGOOGLE MAPS",
            "FindDroneDialog\tOPENSTREETMAP", "find.tracks-folder", "find.close", "map.find-drone");

    /** How far (m) what End copied may be from where ArduPilot was as the link went: MGRS to the metre, a hover's drift. */
    static final double COPIED_WITHIN_M = 5;
    /** How far apart (m) two copies of the one place may be: MGRS to the metre against six decimals. */
    static final double SAME_PLACE_M = 2;
    /** A cut's LOST DRONE offered within this (ms): the first cut's answered and its link back well before the phone's 20 s home. */
    static final long OFFERED_WITHIN_MS = 12_000;
    /** FIND DRONE's "Seen" (to the second) this many seconds before the cut at most, or one after (the last report in flight). */
    static final int SEEN_BEFORE_S = 5, SEEN_AFTER_S = 1;

    private AppRig.Plan withLab(String name) {
        // F-101: DISCARD LEAD and CALL RESERVE on the radio, as the pilot's TX16S has them
        return AppRig.scenario(name).programs("ArduCopter.elf").writable(LabForBench.writes()).fleetButtonsOnRadio()
                .before(user -> {
                    LabFleetScenario.realHeights(user.dataDir().resolve("tiles"));
                    lab = LabForBench.start(1, 0, user.root().resolve("lab"));
                });
    }

    /**
     * L9: one phone, flown by hand (PILOT UAV, PREARM, ARM, up 25 m in POS HOLD). What it proves:
     * <ol>
     * <li>Keep trying keeps the link. Cut: the phone brakes it into LOITER within a heartbeat of its 1 s (AP-5) and
     * ArduPilot holds it there, armed, where it braked; LOST DRONE comes up no sooner than 5 s after the cut and says in
     * the log that it ends the link. Pressed: "Lost drone while armed?" - not "sent home first" (nothing answers) - and
     * Keep trying: the link is not ended. Given back after 12 s: LINK READY, "Link back after", LOITER kept until the
     * mode switch moves, the sticks the pilot's again (STABILIZE, POS HOLD obeyed); LOST DRONE goes once the link has
     * been good 10 s.</li>
     * <li>End link - lost ends the link and nothing else. Cut again, LOST DRONE, End link - lost: the log says confirmed
     * while armed, the link ended, OUT OF ACTION - LOST DRONE, not sent home; the LINK card offers PILOT UAV, the map
     * says OUT OF ACTION. What it copied - once, through the door - is the MGRS FIND DRONE shows, within 5 m of where
     * ArduPilot was as the link went, and FIND DRONE's "Seen" is the moment of the cut. The drone flies on by its phone's
     * rule as with no End: home by Smart RTL 20 s after the cut. Then the link given back and the mode switch moved:
     * nothing of the PC's reaches it - its Smart RTL kept, the app takes no link again - and it lands home; from the cut
     * to the landing ArduPilot was only in its phone's modes (LOITER, Smart RTL, LAND), and the log says its phone took
     * no mode and no link was made while it flew. ArduPilot's own reasons for a mode change are not read: LabForBench
     * can't (ArduPilot sends none over MAVLink, its flight log has them) - the modes seen stand for them. End's log line
     * "Disconnected. Its phone holds it: LOITER ..." is said in the film beside what the drone did.</li>
     * <li>FIND DRONE gives that place. LOST DRONE's FIND DRONE: COPY POSITION is the position it shows, the same place
     * as End copied; COPY MGRS is End's very text; GOOGLE MAPS and OPENSTREETMAP go to the browse door with that
     * position; TRACKS FOLDER opens this user's Tracks. The map window's FIND DRONE copies the same place.</li>
     * </ol>
     * Ends with the census: every press of {@link #PRESSES} made.
     */
    @Test
    void keepTryingEndLinkFindDrone() throws Exception {
        List<AutoCloseable> watches = new ArrayList<>(); // the watches on ArduPilot, ended however the scene ends
        try {
            withLab("lab-lost-drone").run(rig -> {
                long began = System.currentTimeMillis();
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                LabLinkScenario.atRest(rig);
                FleetScenario.openFleet(ui);
                ui.until("the lab phone in FLEET", 120_000, () -> LabMoreScenario.fleetRows(ui).size() >= 1);
                String name = LabFleetScenario.nameOfRow(ui, LabMoreScenario.fleetRows(ui).get(0));
                pilot.until("ArduPilot's position", 120_000, () -> lab.position(0) != null);
                double[] home = lab.home(0);
                LabFleetScenario.choosePhone(ui, rig, name);
                pilot.connect();
                int d = fly.armByHand(rig, pilot);
                fly.climb(rig, pilot, d, 25);
                rig.film.remark(name + " in the air: " + LabSceneKit.says(lab, d) + ".");
                rig.check(!lostOffered(rig), "no LOST DRONE while the link is good");
                ui.shot(name + " in the air, POS HOLD");
                long showsAfter = BenchAccess.lostDroneShowsAfterMs(), hidesAfter = BenchAccess.lostDroneHidesAfterMs();

                // ------------------------------------------------------------------ 1. cut: LOST DRONE, Keep trying
                long cut1 = System.currentTimeMillis();
                lab.cut(d);
                LabFlying.untilSaying(rig, pilot, "LOITER: its phone's brake (AP-5)", 10_000, () -> lab.mode(d) == LabForBench.LOITER,
                        () -> LabSceneKit.says(lab, d));
                long braked = System.currentTimeMillis() - cut1;
                rig.check(braked <= LabLinkScenario.BRAKE_SEEN_MS, String.format(Locale.ROOT, "braked into LOITER %.1f s after the cut", braked / 1000.0));
                LabSceneKit.Held held1 = new LabSceneKit.Held(lab, d);
                watches.add(held1);
                ui.until("LOST DRONE on the LINK card", OFFERED_WITHIN_MS, () -> lostOffered(rig));
                long offered = System.currentTimeMillis() - cut1;
                rig.check(offered >= showsAfter - 500, String.format(Locale.ROOT, "LOST DRONE offered %.1f s after the cut: once the link"
                        + " has been down %d s (LostDroneShow), not at the first silence", offered / 1000.0, showsAfter / 1000));
                rig.check(rig.logged("Link lost while armed. LOST DRONE ends the link"), "the log says the link was lost while armed and"
                        + " that LOST DRONE ends it: " + LabMoreScenario.logLines(rig, "LOST DRONE ends"));
                ui.shot("the link cut: LOST DRONE offered, " + name + " in LOITER");
                Window q1 = pressLost(rig);
                String asked1 = LabMoreScenario.saysIn(ui, q1);
                rig.film.remark("The question: " + asked1);
                rig.check(asked1.contains("armed when the link was lost") && !asked1.contains("sent home (RTL) first"),
                        "it asks as for a drone armed at the loss, and does not send home what doesn't answer: " + asked1);
                ui.shot("LOST DRONE asks first: armed when the link was lost");
                ui.click(LabFleetScenario.inWindow(ui, q1, "Keep trying"));
                rig.waitForLog("LOST DRONE: not ended - still trying.", 5000);
                rig.check(!rig.logged("LOST DRONE: link to "), "Keep trying: the link is not ended");
                pauseUntil(cut1 + LabLinkScenario.SHORT_CUT_MS);
                held1.close();
                rig.film.remark("Through the first cut: " + held1.says() + ".");
                rig.check(held1.onlyIn(LabForBench.LOITER) && held1.armedThroughout() && held1.rangeM() < 3 && held1.driftM() < 5,
                        "flown on by its phone's rule: in LOITER, armed, where it braked, until the link came back - " + held1.says());

                // the link back: kept - the pilot's again
                int backs = LabMoreScenario.logLines(rig, "Link back after").size();
                lab.restore(d);
                ui.until("LINK READY in the header again", 20_000, pilot::linkUp);
                long backAt = System.currentTimeMillis();
                moreLines(rig, pilot, "Link back after", backs, 15_000);
                rig.film.remark("The window: \"" + lastLine(rig, "Link back after") + "\" ArduPilot: " + LabSceneKit.says(lab, d) + ".");
                ui.shot("Keep trying: the link back, LINK READY");
                rig.check(lab.armed(d) && lab.mode(d) == LabForBench.LOITER, "back, it stays in its phone's LOITER until the mode switch"
                        + " moves (AP-5): " + LabSceneKit.says(lab, d));
                rig.check(!rig.logged("Link given up"), "the sticks were never given up");
                modeSwitchBack(rig, pilot, d);
                boolean gone = false;
                for (long end = backAt + hidesAfter + 10_000; System.currentTimeMillis() < end && !gone; ) {
                    gone = !lostOffered(rig);
                    if (!gone) Ui.pause(250);
                }
                long goneAfter = System.currentTimeMillis() - backAt;
                rig.check(gone && goneAfter >= hidesAfter - 1500, String.format(Locale.ROOT, "LOST DRONE gone %.1f s after the link came back"
                        + " (it stays until the link has been good %d s): %s", goneAfter / 1000.0, hidesAfter / 1000, gone ? "gone" : "STILL THERE"));

                // ------------------------------------------------------------------ 2. cut again: LOST DRONE, End link - lost
                Ui.pause(2000);
                double[] atCut = lab.position(d);
                long cut2 = System.currentTimeMillis();
                lab.cut(d);
                FirstTime wentHome = new FirstTime(() -> ArduModes.isReturnOrLand(lab.mode(d)));
                watches.add(wentHome);
                LabFlying.untilSaying(rig, pilot, "LOITER again: its phone's brake", 10_000, () -> lab.mode(d) == LabForBench.LOITER,
                        () -> LabSceneKit.says(lab, d));
                LabSceneKit.Held flown = new LabSceneKit.Held(lab, d); // from the brake to the landing
                watches.add(flown);
                ui.until("LOST DRONE on the LINK card again", OFFERED_WITHIN_MS, () -> lostOffered(rig));
                Window q2 = pressLost(rig);
                rig.film.remark("The question: " + LabMoreScenario.saysIn(ui, q2));
                int copies = rig.doors.copied().size();
                ui.click(LabFleetScenario.inWindow(ui, q2, "End link - lost"));
                pilot.until("LOST DRONE's end in the log (its last position copied, or none)", 10_000,
                        () -> rig.logged("LOST DRONE: last position ") || rig.logged("LOST DRONE: no position yet."));
                double[] atEnd = lab.position(d);
                List<String> log = rig.log();
                int from = lineOf(log, "LOST DRONE: last position ") + 1; // the lines after End's own
                String copiedLine = lastLine(rig, "LOST DRONE: last position ");
                Matcher m = Pattern.compile("LOST DRONE: last position (.+) copied\\.").matcher(copiedLine);
                String mgrs = m.find() ? m.group(1) : null;
                List<String> copied = rig.doors.copied();
                copied = copied.subList(Math.min(copies, copied.size()), copied.size());
                rig.film.remark("End link - lost. The log: " + LabMoreScenario.logLines(rig, "LOST DRONE") + ". Through the door: " + copied
                        + ". ArduPilot: " + LabSceneKit.says(lab, d) + ".");
                rig.check(mgrs != null && copied.equals(List.of(mgrs)), "End copied its last position once, through the door (not this PC's"
                        + " clipboard), what the log says: " + copied + " / " + copiedLine);
                double[] got = mgrs == null ? null : Coordinates.parse(mgrs);
                double off = apart(got, atCut);
                rig.check(off < COPIED_WITHIN_M, String.format(Locale.ROOT, "what End copied is where ArduPilot was as the link went: %.1f m"
                        + " off (%.1f m from where it holds now)", off, apart(got, atEnd)));
                rig.check(rig.logged("LOST DRONE while armed: confirmed."), "the log: confirmed while armed");
                rig.check(rig.logged("LOST DRONE: link to " + name + " ended."), "the log: the link to " + name + " ended");
                rig.check(rig.logged(name + ": OUT OF ACTION - LOST DRONE."), "the log: OUT OF ACTION - LOST DRONE");
                rig.check(LabMoreScenario.logLines(rig, "sent home (RTL)").isEmpty(), "not sent home first: its link doesn't answer (its"
                        + " status older than " + RcSession.FC_ARMED_FRESH_MS / 1000 + " s) - " + LabMoreScenario.logLines(rig, "sent home"));
                ui.waitForControl("PILOT UAV", 10_000);
                rig.check(!pilot.linkUp() && !lostOffered(rig), "the LINK card: the link ended - PILOT UAV, no LINK READY, no LOST DRONE");
                Window mapWindow = LabMoreScenario.mapWindow(ui);
                Component map = LabMoreScenario.bigMap(ui, mapWindow);
                boolean marked = false;
                for (long end = System.currentTimeMillis() + 30_000; !marked && System.currentTimeMillis() < end; ) {
                    marked = LabPowerScenario.mapLine(map, name).contains("OUT OF ACTION");
                    if (!marked) Ui.pause(500);
                }
                rig.check(marked, "the map says OUT OF ACTION: " + LabPowerScenario.mapLine(map, name));

                // ------------------------------------------------------------------ 3. FIND DRONE (the link still cut)
                ui.until("FIND DRONE for " + name, 5000, () -> ui.window("Find drone - ") != null);
                Window find = ui.window("Find drone - ");
                String says = figures(find);
                rig.film.remark("FIND DRONE: " + says.replace("\n", " | "));
                ui.shot("End link - lost: FIND DRONE on its last position");
                rig.check(mgrs != null && mgrs.equals(line(says, "MGRS")), "FIND DRONE shows the MGRS End copied: " + line(says, "MGRS"));
                LocalTime seen = seenAt(says);
                long seenOff = seen == null ? Long.MIN_VALUE : secondsOff(seen, cut2);
                rig.check(seen != null && seenOff >= -SEEN_BEFORE_S && seenOff <= SEEN_AFTER_S, "its Seen is the moment the link went: " + seen
                        + ", " + (seen == null ? "-" : seenOff + " s from the cut"));
                String position = copyFrom(rig, find, "COPY POSITION");
                double[] pos = decimal(position);
                rig.check(position != null && position.equals(line(says, "Last position")), "COPY POSITION gives the position it shows: "
                        + position + " / " + line(says, "Last position"));
                rig.check(apart(pos, got) < SAME_PLACE_M, String.format(Locale.ROOT, "the same place as End copied: %.1f m apart", apart(pos, got)));
                String mgrs2 = copyFrom(rig, find, "COPY MGRS");
                rig.check(mgrs != null && mgrs.equals(mgrs2), "COPY MGRS gives End's very text: " + mgrs2);
                if (pos != null) {
                    String google = browseFrom(rig, find, "GOOGLE MAPS");
                    rig.check(FlightTrack.googleMapsUrl(pos[0], pos[1]).equals(google), "GOOGLE MAPS goes to the browse door with that position: " + google);
                    String osm = browseFrom(rig, find, "OPENSTREETMAP");
                    rig.check(FlightTrack.openStreetMapUrl(pos[0], pos[1]).equals(osm), "OPENSTREETMAP goes to the browse door with it: " + osm);
                }
                int opened = rig.doors.asked("open").size();
                ui.front(find);
                ui.click(LabFleetScenario.inWindow(ui, find, "TRACKS FOLDER"));
                Waits.until(() -> rig.doors.asked("open").size() > opened, 3000);
                List<String> opens = rig.doors.asked("open");
                Path folder = opens.size() > opened ? Path.of(opens.get(opens.size() - 1)).toAbsolutePath().normalize() : null;
                rig.check(folder != null && folder.endsWith(Path.of("Documents", "DRAUPNE Link", "Tracks"))
                        && folder.startsWith(rig.sandbox.home().toAbsolutePath().normalize()), "TRACKS FOLDER opens this user's Tracks: " + folder);
                ui.click(LabFleetScenario.inWindow(ui, find, "CLOSE"));
                ui.until("LOST DRONE's FIND DRONE closed", 5000, () -> ui.window("Find drone - ") == null);
                // the map window's FIND DRONE: the same place
                ui.front(mapWindow);
                ui.click(LabFleetScenario.inWindow(ui, mapWindow, "FIND DRONE"));
                ui.until("the map's FIND DRONE", 5000, () -> LabSceneKit.dialog(ui, "Find drone") != null);
                Window find2 = LabSceneKit.dialog(ui, "Find drone");
                rig.film.remark("The map's FIND DRONE: " + figures(find2).replace("\n", " | "));
                ui.shot("the map's FIND DRONE");
                String position2 = copyFrom(rig, find2, "COPY POSITION");
                rig.check(apart(decimal(position2), pos) < SAME_PLACE_M, "the map's FIND DRONE copies the same place: " + position2
                        + (position2 != null && position2.equals(position) ? " (the same text)" : " / " + position));
                String mgrs3 = copyFrom(rig, find2, "COPY MGRS");
                double[] at3 = mgrs3 == null ? null : Coordinates.parse(mgrs3);
                rig.check(apart(at3, got) < SAME_PLACE_M, "and the same MGRS: " + mgrs3 + (mgrs3 != null && mgrs3.equals(mgrs) ? " (the same text)" : " / " + mgrs));
                ui.click(LabFleetScenario.inWindow(ui, find2, "CLOSE"));

                // ------------------------------------------------------------------ 2 (on). its phone's rule: home at 20 s, as with no End
                LabFlying.untilSaying(rig, pilot, "home by its phone's rule 20 s after the cut (AP-5), as with no End",
                        Math.max(5000, cut2 + ArduLinkLossRule.HOME_AFTER_MS + 20_000 - System.currentTimeMillis()), () -> wentHome.at() > 0,
                        () -> LabSceneKit.says(lab, d));
                wentHome.close();
                long homeAfter = wentHome.at() - cut2;
                int how = lab.mode(d);
                rig.film.remark(String.format(Locale.ROOT, "Home %.1f s after the cut: %s.", homeAfter / 1000.0, LabSceneKit.says(lab, d)));
                rig.check(how == ArduModes.SMART_RTL, "a drone on its own goes home by Smart RTL (AP-5): " + LabLinkScenario.modeName(how));
                rig.check(homeAfter >= ArduLinkLossRule.HOME_AFTER_MS - 500 && homeAfter <= ArduLinkLossRule.HOME_AFTER_MS + 3000,
                        String.format(Locale.ROOT, "home %.1f s after the cut: the phone's %d s (HOME_AFTER_MS), one heartbeat", homeAfter / 1000.0,
                                ArduLinkLossRule.HOME_AFTER_MS / 1000));
                if (rig.logged("Disconnected. Its phone holds it")) {
                    rig.film.remark("PROBABLE FINDING: End's log says \"" + lastLine(rig, "Disconnected. Its phone holds it") + "\" - with the"
                            + " link lost the Disconnect never reached the phone, which went home by its link-loss rule (" + LabLinkScenario.modeName(how) + ").");
                }
                ui.shot("End link - lost: its phone's Smart RTL, 20 s after the cut");

                // the link given back, the mode switch moved: nothing of the PC's reaches it
                int backs2 = LabMoreScenario.logLines(rig, "Link back after").size();
                lab.restore(d);
                Ui.pause(3000);
                rig.radio.aux(2, 0);
                Ui.pause(4000);
                int middle = lab.mode(d);
                rig.radio.aux(2, 1);
                Ui.pause(4000);
                int up = lab.mode(d);
                rig.film.remark("The link given back, the mode switch to the middle: " + LabLinkScenario.modeName(middle) + "; up again: "
                        + LabLinkScenario.modeName(up) + ". " + LabSceneKit.says(lab, d) + ".");
                rig.check(middle != LabForBench.STABILIZE && up != LabForBench.POSHOLD && (!lab.armed(d) || ArduModes.isReturnOrLand(up)),
                        "the mode switch no longer reaches it: its phone's home kept - " + LabSceneKit.says(lab, d));
                rig.check(LabMoreScenario.logLines(rig, "Link back after").size() == backs2 && !pilot.linkUp() && ui.has("PILOT UAV"),
                        "the link given back, the app takes it no more (no reconnecting after End): " + lastLine(rig, "Link back after"));
                ui.shot("the link given back after End: nothing reaches the drone");

                // home: its Smart RTL lands it
                LabFlying.untilSaying(rig, pilot, name + " home, landed, disarmed (its Smart RTL lands it)", 300_000, () -> !lab.armed(d),
                        () -> LabSceneKit.says(lab, d));
                String landed = LocalDateTime.now().format(STAMP);
                double[] q = lab.position(d);
                flown.close();
                rig.film.remark("From the second cut to the landing: " + flown.says() + ".");
                rig.check(flown.onlyIn(LabForBench.LOITER, ArduModes.SMART_RTL, LabForBench.LAND), "only in its phone's modes from the cut"
                        + " to the landing (none of the PC's: GUIDED, RTL, POS HOLD, STABILIZE): " + flown.says());
                rig.check(q != null && q[3] < 2, "disarmed on the ground (landed, not stopped in the air): " + LabSceneKit.says(lab, d));
                double offHome = q == null ? Double.NaN : LabFleetScenario.dist(q[0], q[1], home[0], home[1]);
                rig.check(offHome < 20, String.format(Locale.ROOT, "landed where it took off: %.1f m off", offHome));
                List<String> asked = new ArrayList<>();
                for (String l : LabSceneKit.commandsSince(rig, from)) if (l.length() < 23 || l.substring(0, 23).compareTo(landed) < 0) asked.add(l);
                rig.check(from > 0 && asked.isEmpty(), "while it flew after End its phone took no mode and no link was made (the log; End's own"
                        + " DEEP SLEEP stays queued for it): " + asked);
                LabLinkScenario.atRest(rig);
                ui.shot(name + " home, OUT OF ACTION");

                rig.film.remark(String.format(Locale.ROOT, "The scene took %.1f min.", (System.currentTimeMillis() - began) / 60_000.0));
                List<String> missing = rig.census.missing(PRESSES);
                rig.check(missing.isEmpty(), "every press of the scene made: missing " + missing);
            });
        } finally {
            for (AutoCloseable w : watches) w.close();
            if (lab != null) lab.close();
        }
    }

    // ------------------------------------------------------------------ the pilot's hands

    /** LOST DRONE on the LINK card; its question (asked first: the drone was armed as the link went). */
    private static Window pressLost(AppRig rig) {
        Ui ui = rig.ui;
        ui.front(rig.main());
        ui.click(LabFleetScenario.inWindow(ui, rig.main(), "LOST DRONE"));
        ui.until("LOST DRONE asks first", 10_000, () -> ui.window("Lost drone") != null);
        Window q = ui.window("Lost drone");
        String title = Ui.edt(() -> q instanceof Dialog dl ? dl.getTitle() : "");
        rig.check("Lost drone while armed?".equals(title), "it asks as for a drone armed when the link went: \"" + title + "\"");
        return q;
    }

    /**
     * F-215 (2026-11-26): the mode switch flicked - to the middle a moment and up again - and POS HOLD by command; never the
     * middle's STABILIZE on the way, which this waited for before (MobileLima's flick went through ACRO into the ground).
     * LabFlying.flickToPosHold.
     */
    private void modeSwitchBack(AppRig rig, Pilot pilot, int d) {
        LabFlying.flickToPosHold(rig, lab, pilot, d, () -> LabSceneKit.says(lab, d));
        rig.film.remark("The mode switch flicked: POS HOLD, never the middle's STABILIZE on the way: " + LabSceneKit.says(lab, d) + ".");
    }

    /** A FIND DRONE copy button pressed; what the bench's door was given (null: nothing within 3 s). */
    private static String copyFrom(AppRig rig, Window find, String button) throws InterruptedException {
        int before = rig.doors.copied().size();
        rig.ui.front(find);
        rig.ui.click(LabFleetScenario.inWindow(rig.ui, find, button));
        Waits.until(() -> rig.doors.copied().size() > before, 3000);
        List<String> c = rig.doors.copied();
        return c.size() > before ? c.get(c.size() - 1) : null;
    }

    /** A FIND DRONE map button pressed; the address the browse door was given (null: none within 3 s). */
    private static String browseFrom(AppRig rig, Window find, String button) throws InterruptedException {
        int before = rig.doors.asked("browse").size();
        rig.ui.front(find);
        rig.ui.click(LabFleetScenario.inWindow(rig.ui, find, button));
        Waits.until(() -> rig.doors.asked("browse").size() > before, 3000);
        List<String> b = rig.doors.asked("browse");
        return b.size() > before ? b.get(b.size() - 1) : null;
    }

    // ------------------------------------------------------------------ the app's words

    /** A log line's own time, as its first 23 characters have it. */
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

    /** LOST DRONE shows on the LINK card (the main window's). */
    private static boolean lostOffered(AppRig rig) {
        for (Component c : rig.ui.all("LOST DRONE")) if (Ui.edt(() -> SwingUtilities.getWindowAncestor(c)) == rig.main()) return true;
        return false;
    }

    /** What a FIND DRONE window says: its figures (Last position, MGRS, Seen ...), a line each. */
    private static String figures(Window w) {
        return Ui.edt(() -> {
            StringBuilder s = new StringBuilder();
            areas(w, s);
            return s.toString().strip();
        });
    }

    private static void areas(Component c, StringBuilder into) {
        if (c instanceof JTextArea a) into.append(a.getText()).append('\n');
        if (c instanceof Container k) for (Component x : k.getComponents()) areas(x, into);
    }

    /** The rest of FIND DRONE's line that begins with these words ("Last position", "MGRS"), trimmed; null: no such line. */
    private static String line(String figures, String start) {
        for (String l : figures.split("\n")) if (l.startsWith(start + " ")) return l.substring(start.length()).trim();
        return null;
    }

    private static final Pattern SEEN = Pattern.compile("(?:\\d{4}-\\d{2}-\\d{2} )?(\\d{2}:\\d{2}:\\d{2})");

    /** FIND DRONE's "Seen" time of day; null: none. */
    private static LocalTime seenAt(String figures) {
        String s = line(figures, "Seen");
        Matcher m = s == null ? null : SEEN.matcher(s);
        return m != null && m.lookingAt() ? LocalTime.parse(m.group(1)) : null;
    }

    /** Seconds from the wall clock's moment at (ms) to a time of day, the shorter way round midnight. */
    private static long secondsOff(LocalTime t, long at) {
        long d = t.toSecondOfDay() - LocalDateTime.ofInstant(Instant.ofEpochMilli(at), ZoneId.systemDefault()).toLocalTime().toSecondOfDay();
        if (d > 43_200) d -= 86_400;
        if (d < -43_200) d += 86_400;
        return d;
    }

    /** "59.913900, 10.752200" (COPY POSITION's text) as {lat, lon}; null when it isn't one. */
    private static double[] decimal(String text) {
        if (text == null) return null;
        String[] p = text.split(",");
        try {
            return p.length == 2 ? new double[]{Double.parseDouble(p[0].trim()), Double.parseDouble(p[1].trim())} : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Metres (flat) between two {lat, lon, ...}; NaN when either is missing. */
    private static double apart(double[] a, double[] b) {
        return a == null || b == null ? Double.NaN : LabFleetScenario.dist(a[0], a[1], b[0], b[1]);
    }

    /** The last log line with these words ("-": none). */
    private static String lastLine(AppRig rig, String part) {
        List<String> l = LabMoreScenario.logLines(rig, part);
        return l.isEmpty() ? "-" : l.get(l.size() - 1);
    }

    /** Where in the log the last line with these words is (-1: none). */
    private static int lineOf(List<String> log, String part) {
        for (int i = log.size() - 1; i >= 0; i--) if (log.get(i).contains(part)) return i;
        return -1;
    }

    /** Waits for one line more with these words than there were (before: their count then); the log read every 300 ms. */
    private static void moreLines(AppRig rig, Pilot pilot, String part, int before, long ms) {
        long[] lookedAt = {0};
        boolean[] seen = {false};
        pilot.until("the log line \"" + part + "\"", ms, () -> {
            long now = System.currentTimeMillis();
            if (now - lookedAt[0] >= 300) {
                lookedAt[0] = now;
                seen[0] = LabMoreScenario.logLines(rig, part).size() > before;
            }
            return seen[0];
        });
    }

    /** Waits until the wall clock reaches at (ms). */
    private static void pauseUntil(long at) {
        for (long left = at - System.currentTimeMillis(); left > 0; left = at - System.currentTimeMillis()) Ui.pause(Math.min(500, left));
    }

    /** The first moment something holds, looked at every 100 ms on a thread of its own while the scene presses elsewhere. */
    private static final class FirstTime implements AutoCloseable {
        private volatile long at = -1;
        private volatile boolean on = true;

        FirstTime(BooleanSupplier what) {
            Thread t = new Thread(() -> {
                while (on && at < 0) {
                    try {
                        if (what.getAsBoolean()) at = System.currentTimeMillis();
                    } catch (RuntimeException e) {
                        on = false; // the lab closing under the watch: the scene has ended
                    }
                    Ui.pause(100);
                }
            }, "labLostFirst");
            t.setDaemon(true);
            t.start();
        }

        /** When it first held (wall clock ms); -1: not yet. */
        long at() {
            return at;
        }

        @Override
        public void close() {
            on = false;
        }
    }
}
