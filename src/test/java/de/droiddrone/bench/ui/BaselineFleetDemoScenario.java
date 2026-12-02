package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.fleet.VirtualDrone;
import de.droiddrone.pc.gui.BaselineFleetAccess;
import de.droiddrone.pc.gui.DemoBenchAccess;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.AbstractButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Window;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static de.droiddrone.bench.ui.BaselineFleetKit.*;

/**
 * 2026-11-30 baseline (AREA B, the fleet: DEMO mode and the tour): DEMO's own buttons in the real window - what the
 * DemoScenario (the wedge flown with the keys, RESTART, End demo) leaves out. Proves: DEMO's strip in FLEET (DEMO, SET UP
 * SCENARIO, CONTROLS) and its badge; SET UP SCENARIO walks its button through SETTING UP... and a READY IN n S countdown
 * to START SCENARIO, and puts out the four (three OVERWATCH, one ASLEEP in FLEET); START SCENARIO turns it to SCENARIO
 * AGAIN and the BTR brings an alert card, whose CONNECT flies the drone that saw it (a Betaflight one: GROUP FLIGHT's
 * CALL RESERVE greyed saying it can't lead a group, and C's refusal in the log and on the OSD's notice line); DEMO CONTROLS opens its own window
 * with every demo drone VIRTUAL in its list, and its buttons on one of the six (STANDBY, WAKE, DEEP SLEEP, CHECK NOW, NET
 * LOSS: the phone's own buttons - its readout and log box; FLEET follows its STANDBY at once and its WAKE within its
 * once-a-minute ask) and on a wedge drone (LOW / FULL BATTERY, LINK CUT / BACK, GNSS LOST / BACK, WIND / NO WIND: its
 * readout, the log and FLEET's HEARD); SETUP > TOUR is refused while DEMO runs; END on the wedge's card ends DEMO (strip, badge,
 * rows and the controls window gone); the tour then starts. Each step photographed; a step that fails is said and the
 * next one tried. Under 10 min.
 * {@code $env:BENCH_MODE='quiet'; .\gradlew.bat benchUi --tests "de.droiddrone.bench.ui.BaselineFleetDemoScenario"}.
 */
@Tag("ui")
class BaselineFleetDemoScenario {
    static final String CONTROLS = "DRAUPNE Link - demo controls";

    @Test
    void demoStripScenarioControlsEndAndTheTour() throws Exception {
        AppRig.scenario("baseline-fleet-demo").setting("advanced", "true").setting("developerMenu", "true").run(rig -> {
            Ui ui = rig.ui;
            List<String> wedge = startDemo(rig);
            Window map = ui.window(MAP);
            List<String> own = edt(() -> DemoBenchAccess.sixAndFour(rig.main())).stream().map(VirtualDrone::name).toList();
            rig.film.remark("DEMO's own drones: " + own + "; the wedge's: " + wedge);
            List<String> four = new ArrayList<>();

            step(rig, "1 DEMO's strip in FLEET and its badge", () -> {
                JComponent strip = edt(() -> BaselineFleetAccess.demoStrip(map));
                rig.check(strip != null && edt(strip::isShowing), "DEMO's strip is at the top of FLEET");
                if (strip == null) return;
                AbstractButton setUp = BaselineFleetOverwatchScenario.inside(ui, strip, "SET UP SCENARIO");
                rig.check(edt(setUp::isEnabled), "SET UP SCENARIO is live");
                rig.check(BaselineFleetOverwatchScenario.inside(ui, strip, "CONTROLS") != null, "CONTROLS is beside it");
                boolean badge = ui.all("DEMO").stream().anyMatch(c -> edt(() -> SwingUtilities.getWindowAncestor(c)) == rig.main());
                rig.check(badge, "the main window wears DEMO's badge");
                rig.check(within(60_000, () -> edt(() -> BaselineFleetAccess.cards(map)).size() >= own.size() + wedge.size()),
                        "FLEET lists DEMO's own and the wedge's: " + edt(() -> BaselineFleetAccess.cards(map)).size());
                for (String n : own) rig.film.remark("Row: " + say(map, n));
                ui.front(map);
                ui.shot("1 DEMO up: its strip in FLEET");
            });

            step(rig, "2 SET UP SCENARIO: SETTING UP..., READY IN n S, START SCENARIO; the four out", () -> {
                JComponent strip = edt(() -> BaselineFleetAccess.demoStrip(map));
                AbstractButton b = BaselineFleetOverwatchScenario.inside(ui, strip, "SET UP SCENARIO");
                List<String> before = edt(() -> BaselineFleetAccess.cards(map)).stream().map(BaselineFleetAccess.Card::name).toList();
                ui.click(b);
                Set<String> words = new LinkedHashSet<>();
                List<Boolean> enabledWhileWaiting = new ArrayList<>();
                long end = System.currentTimeMillis() + 120_000;
                while (System.currentTimeMillis() < end) {
                    String t = edt(b::getText);
                    words.add(t);
                    if (t.startsWith("SETTING UP") || t.startsWith("READY IN")) enabledWhileWaiting.add(edt(b::isEnabled));
                    if ("START SCENARIO".equals(t)) break;
                    Ui.pause(200);
                }
                rig.film.remark("The scenario button said: " + words);
                rig.check(words.stream().anyMatch(w -> w.startsWith("SETTING UP")), "it says SETTING UP... first");
                List<Integer> counts = words.stream().filter(w -> w.matches("READY IN \\d+ S")).map(w -> Integer.parseInt(w.replaceAll("\\D", ""))).toList();
                rig.check(counts.size() >= 2 && counts.get(0) > counts.get(counts.size() - 1), "then counts down READY IN n S: " + counts);
                rig.check(!enabledWhileWaiting.isEmpty() && enabledWhileWaiting.stream().noneMatch(e -> e), "greyed while it waits");
                rig.check("START SCENARIO".equals(edt(b::getText)) && edt(b::isEnabled), "then START SCENARIO, live");
                rig.check(rig.loggedWithin("scenario set up: three drones overwatching, one asleep", 3000), "the log says the four are out");
                within(30_000, () -> edt(() -> BaselineFleetAccess.cards(map)).size() >= before.size() + 4);
                for (BaselineFleetAccess.Card k : edt(() -> BaselineFleetAccess.cards(map))) if (!before.contains(k.name())) four.add(k.name());
                rig.check(four.size() == 4, "four new rows in FLEET: " + four);
                rig.check(within(30_000, () -> four.stream().filter(n -> "OVERWATCH".equals(card(map, n).badge())).count() == 3
                        && four.stream().filter(n -> "ASLEEP".equals(card(map, n).badge())).count() == 1),
                        "three OVERWATCH, one ASLEEP: " + four.stream().map(n -> say(map, n)).toList());
                ui.front(map);
                ui.shot("2 the scenario ready: the four out");
            });

            String[] alerted = new String[1];
            step(rig, "3 START SCENARIO: SCENARIO AGAIN, and the alert comes", () -> {
                JComponent strip = edt(() -> BaselineFleetAccess.demoStrip(map));
                AbstractButton b = BaselineFleetOverwatchScenario.inside(ui, strip, "START SCENARIO");
                ui.click(b);
                rig.check(within(3000, () -> "SCENARIO AGAIN".equals(edt(b::getText))), "the button says SCENARIO AGAIN");
                rig.check(rig.loggedWithin("scenario started", 3000), "the log says the scenario started");
                rig.check(within(180_000, () -> alertOn(map, four) != null), "an alert card comes for one of the four");
                alerted[0] = alertOn(map, four);
                if (alerted[0] == null) return;
                BaselineFleetAccess.AlertCardShown c = edt(() -> BaselineFleetAccess.alertCards(map)).stream().filter(x -> x.drone().equalsIgnoreCase(alerted[0])).findFirst().orElseThrow();
                rig.film.remark("The alert: " + c.say());
                rig.check(c.title().endsWith(alerted[0]), "its title names the drone: " + c.title());
                rig.check(edt(() -> BaselineFleetAccess.alertPulsing(map)), "the map's alert pulses");
                ui.front(map);
                ui.shot("3 the alert: " + c.title());
            });

            step(rig, "4 CONNECT on the alert flies the drone that saw it", () -> {
                String x = alerted[0];
                if (x == null) throw new AssertionError("no alert from step 3");
                ui.front(map);
                ui.click(edt(() -> BaselineFleetAccess.alertButton(map, x, "CONNECT")));
                rig.check(within(60_000, () -> new Pilot(rig).linkUp()), "the link is up");
                rig.check(x.equalsIgnoreCase(edt(() -> DemoBenchAccess.flown(rig.main()))), "to " + x + ": " + edt(() -> DemoBenchAccess.flown(rig.main())));
                ui.front(rig.main());
                ui.shot("4 flown from the alert");
                // CALL RESERVE with no group and a Betaflight drone flown: greyed in GROUP FLIGHT saying why; C says it
                Ui.pause(3000); // its flight controller known
                JComponent tab = edt(() -> BaselineFleetAccess.groupTab(map));
                if (!edt(() -> BaselineFleetAccess.groupOpen(map))) BaselineFleetKit.press(ui, tab);
                within(3000, () -> edt(() -> BaselineFleetAccess.groupShown(map)) == 1f);
                javax.swing.JButton call = edt(() -> BaselineFleetAccess.groupButton(map, "CALL RESERVE"));
                String tip = call == null ? null : edt(call::getToolTipText);
                rig.check(call != null && !edt(call::isEnabled) && tip != null && tip.contains("not ArduPilot"),
                        "GROUP FLIGHT's CALL RESERVE greyed: no group, and " + x + " can't lead one - " + tip);
                ui.front(map);
                ui.hold(map, java.awt.event.KeyEvent.VK_C, 120);
                rig.check(within(5000, () -> rig.log().stream().anyMatch(l -> l.contains("CALL RESERVE: no group, and") && l.contains("not ArduPilot"))),
                        "C (CALL RESERVE) says why nothing comes: " + LabWedgeScenario.logLines(rig, "CALL RESERVE"));
                String notice = edt(() -> BaselineFleetAccess.osd(rig.main()))[3];
                rig.check(notice != null && notice.startsWith("CALL RESERVE"), "and the OSD's notice line says it: " + notice);
                ui.front(rig.main());
                ui.shot("4 C with a Betaflight drone flown: the OSD says why");
                ui.front(map);
                if (edt(() -> BaselineFleetAccess.groupOpen(map))) BaselineFleetKit.press(ui, edt(() -> BaselineFleetAccess.groupTab(map)));
                ui.front(rig.main());
                Pilot.endLink(ui);
                ui.waitForControl("PILOT UAV", 30_000);
            });

            Window[] controls = new Window[1];
            String[] sixWoken = new String[1];
            long[] sixWokenAt = new long[1];
            step(rig, "5 DEMO CONTROLS: its window, every demo drone VIRTUAL; one of the six's buttons", () -> {
                JComponent strip = edt(() -> BaselineFleetAccess.demoStrip(map));
                ui.front(map);
                ui.click(BaselineFleetOverwatchScenario.inside(ui, strip, "CONTROLS"));
                ui.until("the demo controls' window", 8000, () -> ui.window(CONTROLS) != null);
                Window w = ui.window(CONTROLS);
                controls[0] = w;
                @SuppressWarnings("unchecked")
                JComboBox<String> list = (JComboBox<String>) ui.all(JComboBox.class).stream().filter(c -> edt(() -> SwingUtilities.getWindowAncestor(c)) == w).findFirst().orElseThrow();
                List<String> labels = edt(() -> {
                    List<String> o = new ArrayList<>();
                    for (int i = 0; i < list.getItemCount(); i++) o.add(list.getItemAt(i));
                    return o;
                });
                rig.film.remark("DEMO CONTROLS' list: " + labels);
                rig.check(!labels.isEmpty() && labels.stream().allMatch(l -> l.endsWith("VIRTUAL")), "every drone in it says VIRTUAL");
                rig.check(wedge.stream().allMatch(n -> labels.stream().anyMatch(l -> l.startsWith(n + " "))), "the wedge's drones are in it");
                String six = edt(() -> DemoBenchAccess.sixAndFour(rig.main())).stream().limit(6)
                        .filter(d -> d.mode() == VirtualDrone.NORMAL && !d.isConnected()).map(VirtualDrone::name).findFirst().orElse(null);
                rig.check(six != null, "one of the six is awake and free");
                if (six == null) return;
                String label = labels.stream().filter(l -> l.startsWith(six + " ")).findFirst().orElseThrow();
                ui.choose(list, label);
                rig.check(within(3000, () -> readout(w).get(0).startsWith("DISARMED")), "its readout: " + readout(w));
                ui.shot("5 DEMO CONTROLS on " + six);
                pressIn(ui, w, "STANDBY");
                rig.check(within(5000, () -> readout(w).get(2).contains("STANDBY")), "STANDBY: its power line says so: " + readout(w));
                rig.check(within(30_000, () -> "STANDBY".equals(card(map, six).badge())), "and FLEET: " + say(map, six));
                // these are the phone's own buttons: a phone never linked to this PC tells it nothing of its sleep (its
                // check-in hello goes to the PC it last had), and this PC asks a resting phone its mode once a minute -
                // FLEET's row is looked at again at the end of step 6 (run 18:19: STANDBY -> WAKE read STANDBY for 30 s+)
                pressIn(ui, w, "WAKE");
                rig.check(within(5000, () -> readout(w).get(2).contains("NORMAL")), "WAKE: NORMAL again: " + readout(w));
                sixWoken[0] = six;
                pressIn(ui, w, "DEEP SLEEP");
                rig.check(within(8000, () -> readout(w).get(2).contains("DEEP SLEEP") && readout(w).get(2).contains("asleep")),
                        "DEEP SLEEP: its power line says it sleeps (after its 1 s): " + readout(w).get(2));
                pressIn(ui, w, "CHECK NOW");
                rig.check(within(5000, () -> readout(w).get(2).contains("check window")), "CHECK NOW: its check window opens: " + readout(w).get(2));
                rig.check(within(3000, () -> readout(w).get(3).contains("sleep check")), "and its log box says so: " + readout(w).get(3));
                pressIn(ui, w, "WAKE");
                rig.check(within(5000, () -> readout(w).get(2).contains("NORMAL")), "WAKE from the sleep: NORMAL: " + readout(w).get(2));
                sixWokenAt[0] = System.currentTimeMillis();
                pressIn(ui, w, "NET LOSS");
                rig.check(within(3000, () -> readout(w).get(3).contains("NET LOSS for 6 s")), "NET LOSS: said in its log box: " + readout(w).get(3));
                rig.film.remark("FLEET's row of it now: " + say(map, six));
                ui.front(w);
                ui.shot("5 after the six's buttons");
            });

            step(rig, "6 DEMO CONTROLS on a wedge drone: battery, link, GNSS, wind", () -> {
                Window w = controls[0];
                if (w == null) throw new AssertionError("no controls window from step 5");
                String d = wedge.get(wedge.size() / 2);
                @SuppressWarnings("unchecked")
                JComboBox<String> list = (JComboBox<String>) ui.all(JComboBox.class).stream().filter(c -> edt(() -> SwingUtilities.getWindowAncestor(c)) == w).findFirst().orElseThrow();
                String label = edt(() -> {
                    for (int i = 0; i < list.getItemCount(); i++) if (list.getItemAt(i).startsWith(d + " ")) return list.getItemAt(i);
                    return null;
                });
                ui.choose(list, label);
                rig.check(within(3000, () -> ui.sees("ARDUPILOT DRONE IN THE WEDGE")), "its own buttons: ARDUPILOT DRONE IN THE WEDGE");
                rig.check(within(3000, () -> readout(w).get(0).startsWith("DISARMED")), "its readout: " + readout(w));
                pressIn(ui, w, "LOW BATTERY");
                rig.check(within(3000, () -> readout(w).get(2).contains("LOW")), "LOW BATTERY: its power line says LOW: " + readout(w).get(2));
                rig.check(rig.loggedWithin(d + ": LOW BATTERY (demo)", 3000), "the log says it");
                Ui.pause(3000);
                rig.film.remark("FLEET with its battery low: " + say(map, d));
                pressIn(ui, w, "FULL BATTERY");
                rig.check(within(3000, () -> !readout(w).get(2).contains("LOW")), "FULL BATTERY: LOW gone: " + readout(w).get(2));
                pressIn(ui, w, "LINK CUT");
                rig.check(within(3000, () -> readout(w).get(1).contains("CUT")), "LINK CUT: its link line says CUT: " + readout(w).get(1));
                rig.check(within(20_000, () -> card(map, d).heardAgoMs() > 5000), "FLEET stops hearing it: " + say(map, d));
                ui.shot("6 " + d + "'s link cut");
                pressIn(ui, w, "LINK BACK");
                rig.check(within(3000, () -> !readout(w).get(1).contains("CUT")), "LINK BACK: " + readout(w).get(1));
                rig.check(within(20_000, () -> card(map, d).heardAgoMs() < 5000), "FLEET hears it again: " + say(map, d));
                pressIn(ui, w, "GNSS LOST");
                rig.check(within(3000, () -> readout(w).get(1).contains("NO GNSS")), "GNSS LOST: NO GNSS: " + readout(w).get(1));
                Ui.pause(3000);
                rig.film.remark("Its right-click without a fix: " + edt(() -> BaselineFleetAccess.items(rig.main(), d)));
                pressIn(ui, w, "GNSS BACK");
                rig.check(within(3000, () -> !readout(w).get(1).contains("NO GNSS")), "GNSS BACK: " + readout(w).get(1));
                pressIn(ui, w, "WIND");
                rig.check(within(3000, () -> readout(w).get(2).contains("WIND")), "WIND: " + readout(w).get(2));
                pressIn(ui, w, "NO WIND");
                rig.check(within(3000, () -> !readout(w).get(2).contains("WIND")), "NO WIND: " + readout(w).get(2));
                ui.front(w);
                ui.shot("6 after the wedge drone's buttons");
                String six = sixWoken[0];
                if (six != null) { // the six's drone woken by its own button in step 5: FLEET follows within its once-a-minute ask
                    boolean active = within(150_000, () -> "ACTIVE".equals(card(map, six).badge()) && card(map, six).heardAgoMs() < 15_000);
                    rig.film.remark(String.format(java.util.Locale.ROOT, "FLEET's row of %s %.0f s after its own WAKE: %s", six,
                            (System.currentTimeMillis() - sixWokenAt[0]) / 1000.0, say(map, six)));
                    rig.check(active, "FLEET reads the six's drone ACTIVE and heard again after its own WAKE (within 2.5 min): " + say(map, six));
                }
            });

            step(rig, "7 SETUP > TOUR is refused while DEMO runs", () -> {
                ui.front(rig.main());
                ui.click(LabSceneKit.openRow(rig, "SETUP", "TOUR"));
                rig.check(within(5000, () -> ui.sees("End the demo first")), "it says: End the demo first (SETUP > End demo).");
                ui.shot("7 the tour refused in DEMO");
                if (ui.has("OK")) ui.click("OK");
                rig.check(edt(() -> DemoBenchAccess.running(rig.main())), "DEMO runs on");
            });

            step(rig, "8 END on the wedge's card ends DEMO", () -> {
                Component card = edt(() -> DemoBenchAccess.wedgeCard(rig.main()));
                rig.check(card != null && edt(card::isShowing), "the wedge's card is on the map");
                if (card == null) return;
                ui.front(map);
                ui.click(BaselineFleetOverwatchScenario.inside(ui, card, "END"));
                rig.check(within(30_000, () -> !edt(() -> DemoBenchAccess.running(rig.main()))), "DEMO ends");
                rig.check(within(5000, () -> edt(() -> BaselineFleetAccess.demoStrip(map)) == null), "its strip leaves FLEET");
                rig.check(within(5000, () -> ui.window(CONTROLS) == null), "the controls' window closes by itself");
                rig.check(within(5000, () -> ui.all("DEMO").stream().noneMatch(c -> edt(() -> SwingUtilities.getWindowAncestor(c)) == rig.main())), "the badge is gone");
                rig.check(within(30_000, () -> edt(() -> BaselineFleetAccess.cards(map)).isEmpty()), "no demo drone is left in FLEET: "
                        + edt(() -> BaselineFleetAccess.cards(map)).stream().map(BaselineFleetAccess.Card::name).toList());
                ui.front(map);
                ui.shot("8 DEMO ended from its card");
            });

            step(rig, "9 the tour starts once DEMO has ended", () -> {
                ui.front(rig.main());
                ui.click(LabSceneKit.openRow(rig, "SETUP", "TOUR"));
                rig.check(!within(2000, () -> ui.sees("End the demo first")), "no refusal now");
                rig.check(within(10_000, () -> !tourNotes(ui).isEmpty()), "the tour's first note shows");
                ui.shot("9 the tour started");
                for (Component c : ui.components()) {
                    if (c.getClass().getSimpleName().equals("CloseButton") && inside(c, "TourNotice")) {
                        ui.click(c);
                        break;
                    }
                }
                Ui.pause(1500);
                for (String yes : List.of("END TOUR", "End tour", "Yes", "OK")) {
                    if (ui.has(yes)) {
                        ui.click(yes);
                        break;
                    }
                }
                rig.check(within(8000, () -> tourNotes(ui).isEmpty()), "the tour left by its X: no note any more");
                ui.shot("9 the tour left");
            });
        });
    }

    /** The demo controls' readout: its three lines, then its log box. */
    static List<String> readout(Window controls) {
        return edt(() -> DemoBenchAccess.controlsReadout(controls));
    }

    static void pressIn(Ui ui, Window w, String words) {
        ui.click(in(ui, w, words));
    }

    /** One of these drones with an alert card up; null: none. */
    static String alertOn(Window map, List<String> drones) {
        for (BaselineFleetAccess.AlertCardShown c : edt(() -> BaselineFleetAccess.alertCards(map))) {
            if ("CARD".equals(c.shown()) && drones.stream().anyMatch(d -> d.equalsIgnoreCase(c.drone()))) return c.drone();
        }
        return null;
    }

    static List<Component> tourNotes(Ui ui) {
        List<Component> out = new ArrayList<>();
        for (Component c : ui.components()) if (c.getClass().getSimpleName().equals("TourNotice")) out.add(c);
        return out;
    }

    private static boolean inside(Component c, String simpleName) {
        for (Component p = c; p != null; p = p.getParent()) if (p.getClass().getSimpleName().equals(simpleName)) return true;
        return false;
    }
}
