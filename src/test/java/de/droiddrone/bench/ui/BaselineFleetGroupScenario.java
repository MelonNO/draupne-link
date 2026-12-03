package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.gui.BaselineFleetAccess;
import de.droiddrone.pc.gui.DemoBenchAccess;
import de.droiddrone.pc.gui.WedgeBenchAccess;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JMenuItem;
import java.awt.Component;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static de.droiddrone.bench.ui.BaselineFleetKit.*;

/**
 * 2026-11-30 baseline (AREA B, the fleet: the ArduPilot group, reserves, TRAFFIC): GROUP FLIGHT and the reserves' words
 * in the real window, with DEMO's virtual ArduPilot drones (the window's own FleetOps flies them; the SITL lab's
 * LabGroupScenario checks the same buttons in real ArduPilot - this scene checks what the window shows of them). Proves:
 * DEMO's wedge drones in FLEET as ARDU, VIRTUAL, marked (RESERVE, the launch badge); a marked drone's right-click (REMOVE
 * FROM RESERVE, AUTOLAUNCH with its height, SMALL CAMERA VIEW, Mark OUT OF ACTION) and its mark taken off and put back;
 * GROUP FLIGHT slides out (frames between, settled) with NO GROUP, the reserves listed, START and CALL RESERVE greyed with
 * their reasons while nothing is flown; a wedge drone flown: NEXT LEAD, ADD, CALL RESERVE live; CALL RESERVE launches the
 * nearest (FLEET's TAKEOFF sign and state words on its way, IN GROUP, the follower sign) and the group forms: LEAD -
 * 1 FOLLOWER, IN THE GROUP, FLOOR 40 M, -5 / +5 / END - ALL HOLD, the wedge's side view; FLEET's STANDBY on the follower
 * shakes NOT NOW (IN GROUP) and it flies on; a second call with CANCEL LAST
 * cancelled before it arms; FLOOR +5 / -5 move the label, the group's floor and the follower; GROUP DESIGN shown fixed
 * while a group flies; END - ALL HOLD ends the group, the follower holds; TRAFFIC on the OSD with the lead flown close to
 * it; ADD / LEAVE OUT change START's words; START forms the group again. Each step photographed; a step that fails is
 * said and the next one tried. Under 10 min.
 * {@code $env:BENCH_MODE='quiet'; .\gradlew.bat benchUi --tests "de.droiddrone.bench.ui.BaselineFleetGroupScenario"}.
 */
@Tag("ui")
class BaselineFleetGroupScenario {
    @Test
    void groupFlightReservesFloorEndTrafficStart() throws Exception {
        AppRig.scenario("baseline-fleet-group").setting("advanced", "true").setting("developerMenu", "true").run(rig -> {
            Ui ui = rig.ui;
            List<String> wedge = startDemo(rig);
            Window map = ui.window(MAP);
            String lead = wedge.get(0);
            String[] r1 = new String[1];
            rig.film.remark("DEMO's wedge drones: " + wedge);

            step(rig, "1 the wedge's drones in FLEET: ARDU, VIRTUAL, marked SAFE TO AUTOLAUNCH", () -> {
                List<String> wrong = new ArrayList<>();
                for (String n : wedge) {
                    BaselineFleetAccess.Card k = card(map, n);
                    if (k == null || !"ARDU".equals(k.fc()) || !k.virtual() || !k.reserve() || !"RESERVE".equals(k.state())) wrong.add(k == null ? n + " (no row)" : k.say());
                }
                rig.check(wrong.isEmpty(), "each is ARDU, VIRTUAL, marked, its state RESERVE: wrong " + wrong);
                rig.film.remark("One of them: " + say(map, lead));
                ui.front(map);
                ui.shot("1 FLEET with DEMO's wedge drones, each marked");
            });

            step(rig, "2 a marked drone's right-click; its mark off and on again", () -> {
                String d = wedge.get(wedge.size() - 1);
                List<String> items = rowMenu(ui, map, d);
                rig.film.remark("The right-click of " + d + ": " + items);
                rig.check(items.contains("REMOVE FROM RESERVE"), "REMOVE FROM RESERVE (it is marked)");
                rig.check(items.stream().anyMatch(i -> i.matches("AUTOLAUNCH \\(\\d+ M\\)")), "AUTOLAUNCH with the height it would take");
                rig.check(items.contains("SMALL CAMERA VIEW: " + d), "SMALL CAMERA VIEW of it");
                rig.check(items.contains("Mark OUT OF ACTION: " + d), "Mark OUT OF ACTION");
                ui.shot("2 the right-click of a marked drone");
                ui.click(menuItem(ui, "REMOVE FROM RESERVE"));
                rig.check(within(10_000, () -> !card(map, d).reserve() && card(map, d).state() == null), "its mark is off: " + say(map, d));
                String[] line = edt(() -> BaselineFleetAccess.wedgeCard(rig.main()));
                rig.check(line != null && line[0].startsWith((wedge.size() - 1) + " on the ground, marked"), "the wedge's card counts one less: " + (line == null ? "-" : line[0]));
                ui.shot("2 " + d + " no longer a reserve");
                List<String> again = rowMenu(ui, map, d);
                JMenuItem mark = menuItem(ui, "SAFE TO AUTOLAUNCH, ADD TO RESERVE");
                rig.check(mark != null, "the unmarked drone's right-click offers SAFE TO AUTOLAUNCH, ADD TO RESERVE: " + again);
                if (mark != null) ui.click(mark);
                rig.check(within(20_000, () -> card(map, d).reserve() && "RESERVE".equals(card(map, d).state())), "marked again: " + say(map, d));
                rig.check(rig.loggedWithin("SAFE TO AUTOLAUNCH: " + d, 5000), "the log says it was marked");
            });

            step(rig, "3 GROUP FLIGHT slides out: NO GROUP, the reserves, START and CALL RESERVE greyed", () -> {
                JComponent tab = edt(() -> BaselineFleetAccess.groupTab(map));
                LabGroupKit.frontOf(ui, tab, null);
                List<Float> out = sampled(() -> edt(() -> BaselineFleetAccess.groupShown(map)), () -> ui.click(tab), 600);
                rig.check(between(out, 0.02f, 0.98f) >= 2, "GROUP FLIGHT slides out with frames between (" + between(out, 0.02f, 0.98f) + ")");
                rig.check(edt(() -> BaselineFleetAccess.groupShown(map)) == 1f && !edt(() -> BaselineFleetAccess.groupSliding(map)), "and settles out");
                List<String> texts = edt(() -> BaselineFleetAccess.groupTexts(map));
                rig.film.remark("GROUP FLIGHT: " + texts);
                rig.check(texts.get(0).equals("NO GROUP"), "it says NO GROUP: " + texts.get(0));
                rig.check(texts.contains("Fly an ArduPilot drone to lead."), "and how to have one: Fly an ArduPilot drone to lead.");
                rig.check(texts.contains("RESERVES") && texts.stream().anyMatch(t -> t.contains(DemoBenchAccess.shownName(lead))), "RESERVES lists the marked drones");
                JButton start = edt(() -> BaselineFleetAccess.groupButton(map, "START"));
                JButton call = edt(() -> BaselineFleetAccess.groupButton(map, "CALL RESERVE"));
                JButton cancel = edt(() -> BaselineFleetAccess.groupButton(map, "CANCEL LAST"));
                rig.check(start != null && "START".equals(edt(start::getText)) && !edt(start::isEnabled), "START greyed: " + (start == null ? "-" : edt(start::getToolTipText)));
                rig.check(call != null && !edt(call::isEnabled) && String.valueOf((Object) edt(call::getToolTipText)).contains("no drone flown here"),
                        "CALL RESERVE greyed, saying why: " + (call == null ? "-" : edt(call::getToolTipText)));
                rig.check(cancel != null && !edt(cancel::isEnabled), "CANCEL LAST greyed (nothing called)");
                ui.shot("3 GROUP FLIGHT, nothing flown");
            });

            step(rig, "4 a wedge drone flown: NEXT LEAD, ADD, CALL RESERVE live", () -> {
                takeOffWithKeys(rig, map, lead, 4000);
                ui.front(map);
                String shown = DemoBenchAccess.shownName(lead);
                rig.check(within(10_000, () -> edt(() -> BaselineFleetAccess.groupTexts(map)).get(0).equals("NO GROUP - NEXT LEAD " + shown)),
                        "GROUP FLIGHT: NO GROUP - NEXT LEAD " + shown + ": " + edt(() -> BaselineFleetAccess.groupTexts(map)).get(0));
                rig.check(edt(() -> BaselineFleetAccess.groupTexts(map)).contains("FOLLOWERS"), "the FOLLOWERS to ADD are listed");
                // 2026-12-03 (S2, run 1203-0414-ui): Q-105 (the pilot, 1 Dec: "Offer only drones awake and in the air") - the
                // others stand on the ground, marked: no ADD yet, and it says why (ADD with one in the air: step 11)
                JButton add = edt(() -> BaselineFleetAccess.groupButton(map, "ADD"));
                rig.check(add == null && edt(() -> BaselineFleetAccess.groupTexts(map)).contains("No other drones in the air."),
                        "no ADD while no other drone is in the air (Q-105), and it says so: " + edt(() -> BaselineFleetAccess.groupTexts(map)));
                JButton start = edt(() -> BaselineFleetAccess.groupButton(map, "START"));
                rig.check(start != null && edt(start::getText).equalsIgnoreCase("START: 0 FOLLOW " + shown) && !edt(start::isEnabled),
                        "START says it would lead with none added, greyed: " + (start == null ? "-" : edt(start::getText)));
                rig.check(within(10_000, () -> edt(() -> BaselineFleetAccess.groupButton(map, "CALL RESERVE")).isEnabled()), "CALL RESERVE is live");
                rig.check(within(10_000, () -> !card(map, lead).reserve()), "the flown drone's mark is off (armed by the pilot): " + say(map, lead));
                ui.shot("4 " + lead + " flown: GROUP FLIGHT ready");
            });

            step(rig, "5 CALL RESERVE: the nearest launches, its way shown in FLEET, the group forms", () -> {
                long t0 = System.currentTimeMillis();
                press(ui, edt(() -> BaselineFleetAccess.groupButton(map, "CALL RESERVE")));
                rig.check(rig.loggedWithin("CALL RESERVE: no group yet", 5000), "the log: CALL RESERVE: no group yet - it comes to " + lead);
                rig.check(within(30_000, () -> launched(rig, wedge).size() == 1), "one reserve launched: " + launched(rig, wedge));
                List<String> l = launched(rig, wedge);
                if (l.isEmpty()) return;
                r1[0] = l.get(0);
                String r = r1[0];
                Set<String> states = new LinkedHashSet<>(), signs = new LinkedHashSet<>();
                boolean in = false;
                int shots = 0;
                while (System.currentTimeMillis() - t0 < 200_000) {
                    BaselineFleetAccess.Card k = card(map, r);
                    if (k != null) {
                        if (k.state() != null) states.add(k.state().replaceAll("\\s+\\d+%.*", ""));
                        signs.add(k.sign());
                        if (k.state() != null && k.state().startsWith("IN GROUP") && k.follower()) {
                            in = true;
                            break;
                        }
                    }
                    if (++shots % 40 == 0) ui.shot("5 " + r + " on its way: " + (k == null ? "-" : k.state()));
                    Ui.pause(300);
                }
                rig.film.remark(r + "'s state words on its way: " + states + "; its signs: " + signs);
                rig.check(in, r + " is IN GROUP, a follower: " + say(map, r));
                rig.check(signs.contains("AP_TAKEOFF"), "FLEET showed the TAKEOFF sign while it launched: " + signs);
                rig.check(signs.contains("FOLLOWER"), "and the follower sign once in the group: " + signs);
                rig.check(states.size() >= 2, "its state words changed on the way: " + states);
                String shownLead = DemoBenchAccess.shownName(lead);
                rig.check(within(10_000, () -> edt(() -> BaselineFleetAccess.groupTexts(map)).get(0).equals("LEAD " + shownLead + " - 1 FOLLOWER")),
                        "GROUP FLIGHT: LEAD " + shownLead + " - 1 FOLLOWER: " + edt(() -> BaselineFleetAccess.groupTexts(map)).get(0));
                List<String> texts = edt(() -> BaselineFleetAccess.groupTexts(map));
                rig.film.remark("GROUP FLIGHT: " + texts);
                rig.check(texts.contains("IN THE GROUP"), "IN THE GROUP is listed");
                String[] leadRow = edt(() -> BaselineFleetAccess.groupRow(map, lead)), rRow = edt(() -> BaselineFleetAccess.groupRow(map, r));
                rig.check(leadRow != null && "LEAD".equals(leadRow[0]), "the lead's row says LEAD: " + (leadRow == null ? "-" : String.join(" ", leadRow)));
                rig.check(rRow != null && "FOLLOWER".equals(rRow[0]), r + "'s row says FOLLOWER: " + (rRow == null ? "-" : String.join(" ", rRow)));
                javax.swing.JLabel floor = edt(() -> BaselineFleetAccess.groupLabel(map, "FLOOR "));
                rig.check(floor != null && edt(floor::getText).matches("FLOOR \\d+ M"), "the floor is shown: " + (floor == null ? "-" : edt(floor::getText)));
                for (String b : List.of("-5", "+5", "END - ALL HOLD")) {
                    JButton x = edt(() -> BaselineFleetAccess.groupButton(map, b));
                    rig.check(x != null && edt(x::isEnabled), b + " is there and live");
                }
                rig.check(within(10_000, () -> edt(() -> BaselineFleetAccess.sideViewShowing(rig.main()))), "the wedge's side view shows under the map");
                rig.check(within(60_000, () -> rig.logged("RESERVE ARRIVED " + r)), "RESERVE ARRIVED " + r + " is said");
                String[] card = edt(() -> BaselineFleetAccess.wedgeCard(rig.main()));
                rig.film.remark("The wedge's card: " + (card == null ? "-" : card[0] + " / " + card[1]));
                rig.check(card != null && card[0].startsWith("Fly " + shownLead + ". C calls one. "), "the wedge's card says what to do next: " + (card == null ? "-" : card[0]));
                ui.front(map);
                ui.shot("5 the group: " + lead + " leads, " + r + " follows");
                // a drone out flying in the group takes no power mode: FLEET's STANDBY on it shakes, NOT NOW, its state why
                pick(ui, map, r);
                javax.swing.JButton standby = edt(() -> BaselineFleetAccess.stripButton(map, "standby"));
                LabGroupKit.frontOf(ui, standby, null);
                String said = shakeAndNotice(rig, standby, "NOT NOW");
                rig.check(said != null && said.contains("IN GROUP"), "the notice says why: " + said);
                ui.shot("5 STANDBY on a follower: NOT NOW");
                rig.check(within(5000, () -> wedgeDrone(rig, r).armed()), r + " flies on in the group");
            });

            step(rig, "6 another CALL RESERVE, cancelled by CANCEL LAST before it arms", () -> {
                List<String> before = launched(rig, wedge);
                press(ui, edt(() -> BaselineFleetAccess.groupButton(map, "CALL RESERVE")));
                boolean live = within(3000, () -> edt(() -> BaselineFleetAccess.groupButton(map, "CANCEL LAST")).isEnabled());
                rig.check(live, "CANCEL LAST is live right after the call");
                ui.shot("6 a second call: CANCEL LAST live");
                if (!live) return;
                press(ui, edt(() -> BaselineFleetAccess.groupButton(map, "CANCEL LAST")));
                rig.check(within(15_000, () -> rig.log().stream().anyMatch(x -> x.contains("CANCELLED ") || x.contains("nothing to cancel"))),
                        "the log says it was cancelled: " + LabWedgeScenario.logLines(rig, "CANCEL"));
                Ui.pause(15_000);
                List<String> after = launched(rig, wedge);
                List<String> armedNew = new ArrayList<>();
                for (String n : wedge) {
                    if (n.equals(lead) || before.contains(n)) continue;
                    DemoBenchAccess.Drone d = wedgeDrone(rig, n);
                    if (d != null && (d.armed() || d.heightM() > 1)) armedNew.add(d.say());
                }
                rig.film.remark("Launched before " + before + ", after " + after);
                rig.check(armedNew.isEmpty(), "no second reserve is up: " + armedNew);
                rig.check(edt(() -> BaselineFleetAccess.groupTexts(map)).get(0).endsWith("- 1 FOLLOWER"), "the group still has one follower: "
                        + edt(() -> BaselineFleetAccess.groupTexts(map)).get(0));
                rig.check(!edt(() -> BaselineFleetAccess.groupButton(map, "CANCEL LAST")).isEnabled(), "CANCEL LAST greyed again");
                ui.shot("6 the second call cancelled");
            });

            step(rig, "7 FLOOR +5 and -5", () -> {
                String r = r1[0];
                if (r == null) throw new AssertionError("no follower from step 5");
                double f0 = edt(() -> BaselineFleetAccess.floorM(rig.main()));
                double h0 = wedgeDrone(rig, r).heightM();
                press(ui, edt(() -> BaselineFleetAccess.groupButton(map, "+5")));
                String want = "FLOOR " + Math.round(f0 + 5) + " M";
                rig.check(within(3000, () -> want.equals(edt(() -> BaselineFleetAccess.groupLabel(map, "FLOOR ")).getText())), "the label says " + want);
                rig.check(Math.abs(edt(() -> BaselineFleetAccess.floorM(rig.main())) - (f0 + 5)) < 0.5, "the group's floor is " + (f0 + 5) + " m");
                boolean rose = within(40_000, () -> wedgeDrone(rig, r).heightM() > h0 + 3);
                rig.check(rose, String.format(Locale.ROOT, "%s climbs with it: %.1f -> %.1f m", r, h0, wedgeDrone(rig, r).heightM()));
                ui.shot("7 the floor 5 m higher");
                press(ui, edt(() -> BaselineFleetAccess.groupButton(map, "-5")));
                String back = "FLOOR " + Math.round(f0) + " M";
                rig.check(within(3000, () -> back.equals(edt(() -> BaselineFleetAccess.groupLabel(map, "FLOOR ")).getText())), "-5: the label says " + back + " again");
                rig.check(Math.abs(edt(() -> BaselineFleetAccess.floorM(rig.main())) - f0) < 0.5, "the floor back at " + f0 + " m");
                ui.shot("7 the floor back");
            });

            step(rig, "8 GROUP DESIGN shown fixed while the group flies", () -> {
                JButton show = edt(() -> BaselineFleetAccess.groupButton(map, "GROUP DESIGN: SHOW"));
                rig.check(show != null, "GROUP DESIGN: SHOW is offered");
                if (show == null) return;
                press(ui, show);
                rig.check(within(3000, () -> Boolean.FALSE.equals(edt(() -> BaselineFleetAccess.designEditable(map)))), "its settings show, greyed (fixed while it flies)");
                ui.shot("8 GROUP DESIGN, fixed");
                press(ui, edt(() -> BaselineFleetAccess.groupButton(map, "GROUP DESIGN: HIDE")));
                rig.check(within(3000, () -> edt(() -> BaselineFleetAccess.designEditable(map)) == null), "HIDE folds them away");
            });

            step(rig, "9 END - ALL HOLD: the group ends, the follower holds", () -> {
                String r = r1[0];
                if (r == null) throw new AssertionError("no follower from step 5");
                press(ui, edt(() -> BaselineFleetAccess.groupButton(map, "END - ALL HOLD")));
                rig.check(within(15_000, () -> edt(() -> WedgeBenchAccess.shown(rig.main())) == null), "the group is gone from the map");
                String shown = DemoBenchAccess.shownName(lead);
                rig.check(within(5000, () -> edt(() -> BaselineFleetAccess.groupTexts(map)).get(0).equals("NO GROUP - NEXT LEAD " + shown)),
                        "GROUP FLIGHT: NO GROUP - NEXT LEAD " + shown + ": " + edt(() -> BaselineFleetAccess.groupTexts(map)).get(0));
                double h0 = wedgeDrone(rig, r).heightM();
                Ui.pause(6000);
                DemoBenchAccess.Drone d = wedgeDrone(rig, r);
                rig.check(d.armed() && Math.abs(d.heightM() - h0) < 4, String.format(Locale.ROOT, "%s holds in the air: armed, %.1f -> %.1f m", r, h0, d.heightM()));
                rig.check(!edt(() -> BaselineFleetAccess.sideViewShowing(rig.main())), "the side view empties with the group (no picture, no dots)");
                // F (2026-11-30 baseline, BaselineFleetGroupScenario.aFollowerHeldAfterEndShowsNoTakeoffSign): its sign here
                rig.film.remark("FLEET after END: " + say(map, r) + " - " + edt(() -> BaselineFleetAccess.takeoffState(rig.main(), r)) + ", its mode "
                        + wedgeDrone(rig, r).fcMode());
                ui.front(map);
                ui.shot("9 the group ended: all hold");
            });

            step(rig, "10 TRAFFIC on the OSD: the lead flown close to the holding drone", () -> {
                String r = r1[0];
                if (r == null) throw new AssertionError("no follower from step 5");
                ui.front(map);
                ui.autoShot(false);
                // which way W and E fly it here (the drone's heading): one tap each, measured
                double[] fwd = tap(rig, map, lead, KeyEvent.VK_W), right = tap(rig, map, lead, KeyEvent.VK_E); // E rolls right (D and A yaw: WedgeDemo.keySticks)
                rig.film.remark(String.format(Locale.ROOT, "A 0.7 s tap flies it: W %.1f m east %.1f m north, E %.1f m east %.1f m north", fwd[0], fwd[1], right[0], right[1]));
                String traffic = null;
                boolean close = false;
                for (int i = 0; i < 20; i++) {
                    DemoBenchAccess.Drone l = wedgeDrone(rig, lead), t = wedgeDrone(rig, r);
                    double de = t.e() - l.e(), dn = t.n() - l.n(), dv = t.heightM() - l.heightM();
                    if (Math.hypot(dn, de) < 16 && Math.abs(dv) < 14) close = true;
                    traffic = edt(() -> BaselineFleetAccess.osd(rig.main()))[2];
                    if (traffic != null) break;
                    if (close) {
                        within(3000, () -> edt(() -> BaselineFleetAccess.osd(rig.main()))[2] != null);
                        traffic = edt(() -> BaselineFleetAccess.osd(rig.main()))[2];
                        break;
                    }
                    if (Math.abs(dv) > 8) {
                        ui.hold(map, dv > 0 ? KeyEvent.VK_R : KeyEvent.VK_F, 900);
                    } else { // the way to it in taps of W and E (negative: S and Q)
                        double det = fwd[0] * right[1] - fwd[1] * right[0];
                        if (Math.abs(det) < 0.05) { // fin-ui 2026-12-01: D (yaw) moved it nowhere - no way to steer by these taps
                            rig.film.remark("W and E taps don't span the ground here: the approach is given up.");
                            break;
                        }
                        double a = (de * right[1] - dn * right[0]) / det, b = (fwd[0] * dn - fwd[1] * de) / det;
                        if (Math.abs(a) >= Math.abs(b)) ui.hold(map, a > 0 ? KeyEvent.VK_W : KeyEvent.VK_S, (long) Math.max(300, Math.min(3000, Math.abs(a) * 700 * 0.7)));
                        else ui.hold(map, b > 0 ? KeyEvent.VK_E : KeyEvent.VK_Q, (long) Math.max(300, Math.min(3000, Math.abs(b) * 700 * 0.7)));
                    }
                    Ui.pause(1800);
                }
                ui.autoShot(true);
                DemoBenchAccess.Drone l = wedgeDrone(rig, lead), t = wedgeDrone(rig, r);
                rig.film.remark(String.format(Locale.ROOT, "The lead %.1f m from %s sideways, %.1f m in height; the OSD's TRAFFIC: %s",
                        Math.hypot(t.n() - l.n(), t.e() - l.e()), r, t.heightM() - l.heightM(), traffic));
                ui.front(rig.main());
                ui.shot("10 the lead close to " + r + ": " + traffic);
                if (!close && traffic == null) {
                    rig.film.remark("The keys didn't bring the lead within 16 m and 14 m of it: TRAFFIC not checked here.");
                    return;
                }
                rig.check(traffic != null && traffic.startsWith("TRAFFIC"), "the OSD says TRAFFIC with its distance, way and height: " + traffic);
                ui.front(map);
                ui.hold(map, KeyEvent.VK_R, 3000); // up and away again
            });

            step(rig, "11 ADD and LEAVE OUT change START's words; START forms the group again", () -> {
                String r = r1[0];
                if (r == null) throw new AssertionError("no follower from step 5");
                String shown = DemoBenchAccess.shownName(lead);
                JButton add = edt(() -> BaselineFleetAccess.candidateButton(map, r));
                rig.check(add != null && "ADD".equals(edt(add::getText)), r + " is offered to ADD: " + edt(() -> BaselineFleetAccess.groupTexts(map)));
                if (add == null) return;
                press(ui, add);
                rig.check(within(3000, () -> "LEAVE OUT".equals(edt(() -> BaselineFleetAccess.candidateButton(map, r)).getText())), "its button says LEAVE OUT now");
                rig.check(within(3000, () -> {
                    JButton s = BaselineFleetAccess.groupButton(map, "START");
                    return s.getText().equalsIgnoreCase("START: 1 FOLLOW " + shown) && s.isEnabled();
                }), "START: 1 FOLLOW " + shown + ", live: " + edt(() -> BaselineFleetAccess.groupButton(map, "START").getText()));
                ui.shot("11 " + r + " added");
                press(ui, edt(() -> BaselineFleetAccess.candidateButton(map, r)));
                rig.check(within(3000, () -> {
                    JButton s = BaselineFleetAccess.groupButton(map, "START");
                    return s.getText().equalsIgnoreCase("START: 0 FOLLOW " + shown) && !s.isEnabled();
                }), "LEAVE OUT: START: 0, greyed again");
                press(ui, edt(() -> BaselineFleetAccess.candidateButton(map, r)));
                within(3000, () -> BaselineFleetAccess.groupButton(map, "START").isEnabled());
                press(ui, edt(() -> BaselineFleetAccess.groupButton(map, "START")));
                rig.check(within(90_000, () -> edt(() -> BaselineFleetAccess.groupTexts(map)).get(0).equals("LEAD " + shown + " - 1 FOLLOWER")),
                        "the group forms again: " + edt(() -> BaselineFleetAccess.groupTexts(map)).get(0));
                rig.check(within(90_000, () -> card(map, r).follower()), r + " follows: " + say(map, r));
                ui.front(map);
                ui.shot("11 the group again by START");
            });
        });
    }

    /**
     * 2026-11-30 baseline, FINDING (run baselineB-1819, BaselineFleetGroupScenario step 9): a reserve called up, in its
     * place in the group for minutes, then held by END - ALL HOLD shows FLEET's TAKEOFF sign (the map's too) while it
     * holds in the air - the sign is for "called or autolaunched and not up yet" (FleetOps.takingOff). Its phone's last
     * launch status says CLIMBING (DEMO's virtual ArduPilot phone never says ON THE WAY once the group has it), and
     * takingOff looks at that alone: settled (FleetOps.noteSettled) is not asked, as stateOf's launchWordWins asks it.
     * Fails until the held drone's sign is no TAKEOFF. Under 6 min.
     * {@code $env:BENCH_MODE='quiet'; .\gradlew.bat benchFindings --tests "de.droiddrone.bench.ui.BaselineFleetGroupScenario"}.
     */
    @Test
    @Tag("finding")
    void aFollowerHeldAfterEndShowsNoTakeoffSign() throws Exception {
        AppRig.scenario("baseline-fleet-finding-takeoff-sign").setting("advanced", "true").setting("developerMenu", "true").run(rig -> {
            Ui ui = rig.ui;
            List<String> wedge = startDemo(rig);
            Window map = ui.window(MAP);
            String lead = wedge.get(0);
            takeOffWithKeys(rig, map, lead, 4000);
            JComponent tab = edt(() -> BaselineFleetAccess.groupTab(map));
            press(ui, tab);
            ui.until("GROUP FLIGHT out", 3000, () -> BaselineFleetAccess.groupOpen(map));
            ui.until("CALL RESERVE live", 10_000, () -> BaselineFleetAccess.groupButton(map, "CALL RESERVE").isEnabled());
            press(ui, edt(() -> BaselineFleetAccess.groupButton(map, "CALL RESERVE")));
            new de.droiddrone.bench.Pilot(rig).until("a reserve launched", 30_000, () -> launched(rig, wedge).size() == 1);
            String r = launched(rig, wedge).get(0);
            new de.droiddrone.bench.Pilot(rig).until(r + " IN GROUP", 200_000, () -> {
                BaselineFleetAccess.Card k = card(map, r);
                return k != null && k.follower() && k.state() != null && k.state().startsWith("IN GROUP");
            });
            Ui.pause(3000);
            rig.film.remark("In the group: " + say(map, r) + " - " + edt(() -> BaselineFleetAccess.takeoffState(rig.main(), r)));
            rig.check(!"AP_TAKEOFF".equals(card(map, r).sign()), "in the group it wears the follower's sign, not TAKEOFF: " + card(map, r).sign());
            press(ui, edt(() -> BaselineFleetAccess.groupButton(map, "END - ALL HOLD")));
            ui.until("the group ended", 15_000, () -> WedgeBenchAccess.shown(rig.main()) == null);
            Ui.pause(6000);
            BaselineFleetAccess.Card k = card(map, r);
            DemoBenchAccess.Drone d = wedgeDrone(rig, r);
            String why = edt(() -> BaselineFleetAccess.takeoffState(rig.main(), r));
            rig.film.remark("Held after END - ALL HOLD: " + k.say() + " - " + why + "; " + d.say());
            ui.front(map);
            ui.shot("held in the air after END - ALL HOLD: " + r + "'s FLEET sign " + k.sign());
            rig.film.extra("row-" + r, Ui.paint(row(map, r)));
            rig.check(d.armed() && d.heightM() > 20, String.format(Locale.ROOT, "%s holds in the air (%.0f m, armed)", r, d.heightM()));
            rig.check(!"AP_TAKEOFF".equals(k.sign()), "held in the air after END - ALL HOLD, its launch long over, FLEET's sign of it is not TAKEOFF: "
                    + k.sign() + " (" + why + ")");
        });
    }

    /** The wedge drones their phone launched for a call (not the pilot's), in the row's order. */
    static List<String> launched(AppRig rig, List<String> wedge) {
        List<String> out = new ArrayList<>();
        for (String n : wedge) {
            DemoBenchAccess.Drone d = wedgeDrone(rig, n);
            if (d != null && d.launched()) out.add(n);
        }
        return out;
    }
}
