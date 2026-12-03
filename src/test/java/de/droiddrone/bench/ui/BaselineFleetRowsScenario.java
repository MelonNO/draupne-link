package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.fleet.VirtualDrone;
import de.droiddrone.pc.gui.BaselineFleetAccess;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JComboBox;
import java.awt.Color;
import java.awt.Component;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static de.droiddrone.bench.ui.BaselineFleetKit.*;

/**
 * 2026-11-30 baseline (AREA B, the fleet; the pilot: "do the buttons do what's expected, do the animations trigger
 * correctly, does the drone status display correctly", "include all relevant scenarios"): FLEET MANAGEMENT in the map
 * window with the virtual fleet's made-up phones - after the merge of main's 1.0.73 with the fleet work, its everyday
 * behaviour still as it was. Proves: FLEET slides out and in (frames between, then settled) and its tab lights; a row
 * per phone with its badge, sign colour, VIRTUAL, heard and the head's count; a click picks a row (its bar lit, the map's
 * pick pulses and stops, the PHONE list follows); PILOTED connects, pressed again it shakes and says ALREADY PILOTED (the
 * notice goes by itself); STANDBY from FLEET on the drone flown here; CHECK EVERY 1M then DEEP SLEEP taken, the ring
 * running down to the check-in; DEEP SLEEP again shakes; OVERWATCH queued for a sleeping phone (yellow frame, yellow
 * arrow on its row), dropped by a second press, queued again and taken at its check-in; CHECK EVERY CONSTANT taken at the
 * next check-in (the ring full with a dot: listening); PILOTED on the listening phone connects at once. Second scene: a
 * drone lost armed reads LOST in FLEET, Mark OUT OF ACTION and Clear OUT OF ACTION from its row (badge, colour, EVERY
 * 30M greyed). Each step photographed; a step that fails is said and the next one tried. Under 10 min each.
 * {@code $env:BENCH_MODE='quiet'; .\gradlew.bat benchUi --tests "de.droiddrone.bench.ui.BaselineFleetRowsScenario"}.
 */
@Tag("ui")
class BaselineFleetRowsScenario {
    /** The ring's middle on a row (FleetManagementPanel.NEXT_CX) and the queued arrow's left (QUEUED_X). */
    static final int NEXT_CX = 357, QUEUED_X = 86;

    @Test
    void rowsModesAndCheckIns() throws Exception {
        AppRig.scenario("baseline-fleet-rows").drones(3).run(rig -> {
            Ui ui = rig.ui;
            Pilot pilot = new Pilot(rig);
            List<String> names = rig.fleet.drones().stream().map(VirtualDrone::name).toList();
            String a = names.get(0), b = names.get(1), c = names.get(2);
            rig.film.remark("The virtual fleet's three: " + names);
            Window[] mapBox = new Window[1];

            step(rig, "1 FLEET slides out and in; a row per phone", () -> {
                ui.front(rig.main());
                if (ui.has("POP OUT MAP")) ui.click("POP OUT MAP");
                ui.until("the map window", 10_000, () -> ui.window(MAP) != null);
                Window map = ui.window(MAP);
                mapBox[0] = map;
                Component tab = edt(() -> BaselineFleetAccess.fleetTab(map));
                if (edt(() -> BaselineFleetAccess.open(map))) { // out already (a setting kept): in first, its slide watched
                    List<Float> in = sampled(() -> edt(() -> BaselineFleetAccess.shown(map)), () -> ui.click(tab), 600);
                    rig.check(between(in, 0.02f, 0.98f) >= 2, "FLEET slides in with frames between (" + in.size() + " looks, " + between(in, 0.02f, 0.98f) + " between)");
                }
                ui.until("FLEET in", 3000, () -> BaselineFleetAccess.shown(map) == 0f);
                Color tabIn = edge((javax.swing.JComponent) tab);
                ui.shot("1 FLEET in: only its tab at the right edge");
                List<Float> out = sampled(() -> edt(() -> BaselineFleetAccess.shown(map)), () -> ui.click(tab), 600);
                rig.film.remark("FLEET's slide out, its frames: " + out.stream().distinct().map(v -> String.format(Locale.ROOT, "%.2f", v)).toList());
                rig.check(between(out, 0.02f, 0.98f) >= 2, "FLEET slides out with frames between in and out (" + between(out, 0.02f, 0.98f) + " frames)");
                rig.check(edt(() -> BaselineFleetAccess.shown(map)) == 1f && !edt(() -> BaselineFleetAccess.sliding(map)), "and settles fully out, its slide stopped");
                Color tabOut = edge((javax.swing.JComponent) tab);
                // its 1 px frame is drawn smoothed on the edge: half a pixel's colour there - red against grey, not the exact red
                int redOut = tabOut.getRed() - (tabOut.getGreen() + tabOut.getBlue()) / 2, redIn = tabIn.getRed() - (tabIn.getGreen() + tabIn.getBlue()) / 2;
                rig.check(redOut > 40 && redIn < 15, "the FLEET tab's frame is lit red while out (" + hex(tabOut) + "), grey while in (" + hex(tabIn) + ")");
                rig.check(within(10_000, () -> edt(() -> BaselineFleetAccess.cards(map)).size() == 3), "three rows, one per phone: " + edt(() -> BaselineFleetAccess.cards(map)).size());
                rig.check(edt(() -> BaselineFleetAccess.phonesSaid(map)) == 3, "the head says 3 PHONES: " + edt(() -> BaselineFleetAccess.phonesSaid(map)));
                rig.check(within(10_000, () -> edt(() -> BaselineFleetAccess.cards(map)).stream().allMatch(k -> k.heardAgoMs() >= 0 && k.heardAgoMs() < 10_000)),
                        "every row was heard within 10 s (HEARD)");
                for (String n : names) {
                    BaselineFleetAccess.Card k = card(map, n);
                    rig.film.remark("Row: " + say(map, n));
                    rig.check(k != null && "ACTIVE".equals(k.badge()) && "ACTIVE".equals(k.kind()), n + " is ACTIVE (awake, not connected): " + (k == null ? "no row" : k.badgeText()));
                    rig.check(k != null && k.virtual(), n + " carries the VIRTUAL badge (a made-up drone, never taken for a real one)");
                    rig.check(k != null && k.phonePercent() >= 0, n + "'s phone battery is shown (BATT): " + (k == null ? "-" : k.phonePercent() + " %"));
                }
                String sel = edt(() -> BaselineFleetAccess.selected(map));
                for (String n : names) {
                    Color bar = bar(row(map, n));
                    boolean picked = n.equals(sel);
                    Color want = picked ? BaselineFleetAccess.theme("ACCENT") : BaselineFleetAccess.kindColor("ACTIVE");
                    rig.check(near(bar, want, 40), n + "'s row bar is " + (picked ? "the accent (picked)" : "ACTIVE's colour") + ": " + hex(bar) + " (want " + hex(want) + ")");
                }
                ui.shot("1 FLEET out: three ACTIVE rows, VIRTUAL, heard");
            });
            Window map = mapBox[0] != null ? mapBox[0] : openFleet(rig);

            step(rig, "2 a row clicked: picked, lit, the map's rings pulse and stop, the PHONE list follows", () -> {
                pick(ui, map, b);
                rig.check(b.equals(edt(() -> BaselineFleetAccess.selected(map))), "the click picked " + b + ": " + edt(() -> BaselineFleetAccess.selected(map)));
                rig.check(near(bar(row(map, b)), BaselineFleetAccess.theme("ACCENT"), 40), b + "'s bar is lit (the accent)");
                rig.check(near(bar(row(map, a)), BaselineFleetAccess.kindColor("ACTIVE"), 40), a + "'s bar is its sign's colour again");
                rig.check(b.equalsIgnoreCase(edt(() -> BaselineFleetAccess.highlighted(map))), "the map stands out " + b + ": " + edt(() -> BaselineFleetAccess.highlighted(map)));
                boolean pulsing = edt(() -> BaselineFleetAccess.highlightPulsing(map));
                ui.shot("2 " + b + " picked: its rings pulse on the map");
                rig.check(pulsing, "the map's rings pulse out from it at the pick");
                rig.check(within(5000, () -> !edt(() -> BaselineFleetAccess.highlightPulsing(map))), "and stop by themselves (2.4 s), one ring left");
                @SuppressWarnings("rawtypes")
                JComboBox phones = ui.all(JComboBox.class).stream().filter(k -> edt(() -> javax.swing.SwingUtilities.getWindowAncestor(k)) == rig.main())
                        .findFirst().orElse(null);
                String chosen = phones == null ? "-" : String.valueOf(edt(phones::getSelectedItem)).trim();
                rig.check(chosen.startsWith(b), "the main window's PHONE list follows the pick: " + chosen);
                for (String w : List.of("fly", "standby", "watch", "sleep")) {
                    JButton btn = edt(() -> BaselineFleetAccess.stripButton(map, w));
                    Color e = edge(btn);
                    rig.check(nearest(e, BaselineFleetAccess.theme("ACCENT"), BaselineFleetAccess.theme("WARN"), BaselineFleetAccess.theme("LINE")) == 0,
                            Ui.textOf(btn) + " is red for an idle drone (neither its mode nor queued): frame " + hex(e));
                }
            });

            step(rig, "3 PILOTED connects; pressed again it shakes: ALREADY PILOTED", () -> {
                pick(ui, map, a);
                JButton fly = edt(() -> BaselineFleetAccess.stripButton(map, "fly"));
                LabGroupKit.frontOf(ui, fly, null);
                ui.click(fly);
                ui.until("LINK READY after PILOTED", 30_000, pilot::linkUp);
                rig.check(within(10_000, () -> "CONNECTED".equals(card(map, a).badge())), a + " reads CONNECTED in FLEET: " + say(map, a));
                Ui.pause(1500);
                rig.check(nearest(edge(fly), BaselineFleetAccess.theme("ACCENT"), BaselineFleetAccess.theme("LINE")) == 1
                                && BaselineFleetAccess.theme("MUTED").equals(edt(fly::getForeground)),
                        "PILOTED is grey now (the mode it is in): frame " + hex(edge(fly)) + ", words " + BaselineFleetAccess.nameOf(edt(fly::getForeground)));
                ui.shot("3 " + a + " flown from FLEET's PILOTED");
                LabGroupKit.frontOf(ui, fly, null);
                shakeAndNotice(rig, fly, "ALREADY PILOTED");
                ui.shot("3 PILOTED again: it shakes, ALREADY PILOTED under it");
                rig.check(noticeGone(ui, "ALREADY PILOTED", 8000), "the notice goes by itself (its 4 s and its fade)");
            });

            step(rig, "4 STANDBY from FLEET on the drone flown here", () -> {
                Ui.pause(3000); // its flight controller's word in: disarmed
                JButton standby = edt(() -> BaselineFleetAccess.stripButton(map, "standby"));
                LabGroupKit.frontOf(ui, standby, null);
                ui.click(standby);
                if (within(2500, () -> ui.has("Keep flying"))) {
                    ui.shot("4 STANDBY asked first");
                    rig.film.remark("STANDBY from FLEET asked first, answered: " + answerNot(ui, "Keep flying"));
                }
                rig.check(within(30_000, () -> ui.has("PILOT UAV")), "the link ends (PILOT UAV back on the LINK card)");
                rig.check(within(30_000, () -> "STANDBY".equals(card(map, a).badge())), a + " reads STANDBY in FLEET: " + say(map, a));
                JButton sb = edt(() -> BaselineFleetAccess.stripButton(map, "standby"));
                rig.check(within(3000, () -> nearest(edge(sb), BaselineFleetAccess.theme("ACCENT"), BaselineFleetAccess.theme("LINE")) == 1),
                        "STANDBY is grey now (its mode): frame " + hex(edge(sb)));
                ui.front(map);
                ui.shot("4 " + a + " in STANDBY");
            });

            step(rig, "5 CHECK EVERY 1M, DEEP SLEEP taken; the ring runs down to the check-in", () -> {
                pick(ui, map, b);
                JComboBox<String> every = edt(() -> BaselineFleetAccess.every(map));
                LabGroupKit.frontOf(ui, every, null);
                ui.choose(every, "EVERY 1M");
                rig.check("EVERY 1M".equals(edt(every::getSelectedItem)), "CHECK EVERY says EVERY 1M: " + edt(every::getSelectedItem));
                JButton sleep = edt(() -> BaselineFleetAccess.stripButton(map, "sleep"));
                LabGroupKit.frontOf(ui, sleep, null);
                ui.click(sleep);
                List<String> seen = new ArrayList<>();
                rig.check(within(30_000, () -> rig.drone(b).asleep()), b + "'s phone takes DEEP SLEEP (its own word)");
                rig.film.remark("FLEET as the phone sleeps: " + say(map, b) + " (F-236, fixed 2026-12-01: read at once - aModeFromFleetIsConfirmedWhenThePhoneTakesIt)");
                ui.front(map);
                ui.shot("5 " + b + "'s phone asleep: FLEET " + card(map, b).badgeText());
                rig.check(within(100_000, () -> {
                    BaselineFleetAccess.Card k = card(map, b);
                    if (k != null && k.queued() != null && !seen.contains("QUEUED " + k.queued())) seen.add("QUEUED " + k.queued());
                    return k != null && "ASLEEP".equals(k.badge());
                }), b + " takes DEEP SLEEP: ASLEEP in FLEET - " + say(map, b));
                rig.film.remark("On its way: " + seen + " (an awake phone takes a mode at once; the yellow queued arrow is checked on a sleeping one below)");
                BaselineFleetAccess.Card k = card(map, b);
                rig.check(k.intervalMin() == 1, "it checks in every minute (its interval " + k.intervalMin() + ")");
                rig.check(nearest(edge(sleep), BaselineFleetAccess.theme("ACCENT"), BaselineFleetAccess.theme("LINE")) == 1, "DEEP SLEEP is grey (its mode)");
                // the ring: wait for a fresh minute, look, then 20 s later the same spot on the ring is empty
                rig.check(within(80_000, () -> {
                    BaselineFleetAccess.Card x = card(map, b);
                    return x != null && x.nextCheckMs() > 40_000 && x.nextCheckMs() < 58_000;
                }), "a fresh minute to its next check-in: " + say(map, b));
                BaselineFleetAccess.Card k1 = card(map, b);
                Component r = row(map, b);
                int h = edt(r::getHeight), cy = h / 2, radius = Math.max(8, Math.min(11, h / 2 - 2));
                double fill1 = k1.nextCheckMs() / 60_000.0;
                double theta = Math.toRadians(360 * (fill1 - 0.12)); // clockwise from 12 o'clock, inside the lit part
                int x = (int) Math.round(NEXT_CX + radius * Math.sin(theta)), y = (int) Math.round(cy - radius * Math.cos(theta));
                Color asleep = BaselineFleetAccess.kindColor("ASLEEP"), line = BaselineFleetAccess.theme("LINE");
                Color before = pixel(r, x, y);
                String countdown1 = BaselineFleetAccess.countdown(k1.nextCheckMs());
                ui.shot("5 " + b + " asleep: the ring " + countdown1 + " to its check-in");
                Ui.pause(20_000);
                BaselineFleetAccess.Card k2 = card(map, b);
                Color after = pixel(r, x, y);
                String countdown2 = BaselineFleetAccess.countdown(k2.nextCheckMs());
                rig.film.remark(String.format(Locale.ROOT, "The ring at %d deg: %s at %s, %s at %s", Math.round(Math.toDegrees(theta)), hex(before), countdown1, hex(after), countdown2));
                rig.check(nearest(before, asleep, line) == 0, "the ring is lit in ASLEEP's colour where time is left: " + hex(before));
                rig.check(nearest(after, asleep, line) == 1, "20 s later that part of the ring has run out (grey): " + hex(after));
                rig.check(k2.nextCheckMs() < k1.nextCheckMs() - 15_000 && !countdown1.equals(countdown2), "the countdown in the ring went down: " + countdown1 + " -> " + countdown2);
                ui.shot("5 the ring 20 s on: " + countdown2);
            });

            step(rig, "6 DEEP SLEEP again: it shakes, ALREADY DEEP SLEEP", () -> {
                JButton sleep = edt(() -> BaselineFleetAccess.stripButton(map, "sleep"));
                LabGroupKit.frontOf(ui, sleep, null);
                shakeAndNotice(rig, sleep, "ALREADY DEEP SLEEP");
                ui.shot("6 DEEP SLEEP on a sleeping phone: not possible");
                rig.check(noticeGone(ui, "ALREADY DEEP SLEEP", 8000), "the notice goes by itself");
            });

            step(rig, "7 OVERWATCH queued for the sleeping phone, dropped, queued again, taken at its check-in", () -> {
                within(70_000, () -> card(map, b).nextCheckMs() > 20_000); // not in the last seconds before a check-in
                JButton watch = edt(() -> BaselineFleetAccess.stripButton(map, "watch"));
                LabGroupKit.frontOf(ui, watch, null);
                ui.click(watch);
                rig.check(within(3000, () -> "OVERWATCH".equals(card(map, b).queued())), "OVERWATCH is queued for its next check-in: " + say(map, b));
                Component r = row(map, b);
                int cy = edt(r::getHeight) / 2;
                Color warn = BaselineFleetAccess.theme("WARN");
                rig.check(within(3000, () -> nearest(edge(watch), BaselineFleetAccess.theme("ACCENT"), warn, BaselineFleetAccess.theme("LINE")) == 1),
                        "OVERWATCH's frame turns yellow (queued): " + hex(edge(watch)));
                int arrow = count(r, warn, 50, QUEUED_X, cy - 6, 9, 13);
                rig.check(arrow >= 10, "the row shows the yellow arrow to the queued sign (" + arrow + " yellow pixels)");
                ui.shot("7 OVERWATCH queued: yellow frame, yellow arrow on " + b + "'s row");
                ui.click(watch);
                rig.check(within(3000, () -> card(map, b).queued() == null), "pressed again: dropped - " + say(map, b));
                rig.check(within(3000, () -> nearest(edge(watch), BaselineFleetAccess.theme("ACCENT"), warn) == 0), "its frame red again");
                rig.check(within(3000, () -> count(row(map, b), warn, 50, QUEUED_X, cy - 6, 9, 13) < 3), "and the yellow arrow gone from the row");
                ui.shot("7 dropped: nothing queued");
                ui.click(watch);
                rig.check(within(3000, () -> "OVERWATCH".equals(card(map, b).queued())), "queued again");
                rig.check(within(150_000, () -> "OVERWATCH".equals(card(map, b).badge()) && card(map, b).queued() == null),
                        "at its check-in it takes OVERWATCH: " + say(map, b));
                rig.check(within(3000, () -> nearest(edge(watch), BaselineFleetAccess.theme("ACCENT"), BaselineFleetAccess.theme("LINE")) == 1), "OVERWATCH grey now (its mode)");
                // fin-ui 2026-12-01: never flown here, it has no camera view for the map (FleetController.poseFor: the
                // last connection's) - the watching view is checked in BaselineFleetOverwatchScenario on a drone flown first
                rig.film.remark("The map's overwatch marks (" + b + " never flown here: no view of its camera known): "
                        + edt(() -> BaselineFleetAccess.overwatchMarks(map)));
                ui.front(map);
                ui.shot("7 " + b + " in OVERWATCH");
            });

            step(rig, "8 CHECK EVERY CONSTANT: taken at the next check-in, the ring full with a dot", () -> {
                JComboBox<String> every = edt(() -> BaselineFleetAccess.every(map));
                LabGroupKit.frontOf(ui, every, null);
                ui.choose(every, "CONSTANT");
                rig.check("CONSTANT".equals(edt(every::getSelectedItem)), "CHECK EVERY says CONSTANT");
                rig.check(within(150_000, () -> card(map, b).listening()), "at its next check-in it listens all the time: " + say(map, b));
                Component r = row(map, b);
                int cy = edt(r::getHeight) / 2;
                Color dot = pixel(r, NEXT_CX, cy);
                rig.check(near(dot, BaselineFleetAccess.kindColor("OVERWATCH"), 60), "the ring has its dot in OVERWATCH's colour (listening): " + hex(dot));
                ui.shot("8 " + b + " listening: the ring full, a dot in it");
            });

            step(rig, "9 PILOTED on the listening phone connects at once", () -> {
                long t0 = System.currentTimeMillis();
                JButton fly = edt(() -> BaselineFleetAccess.stripButton(map, "fly"));
                LabGroupKit.frontOf(ui, fly, null);
                ui.click(fly);
                boolean up = within(30_000, pilot::linkUp);
                rig.film.remark(String.format(Locale.ROOT, "PILOTED to LINK READY: %.1f s", (System.currentTimeMillis() - t0) / 1000.0));
                rig.check(up, "the link is up");
                rig.check(within(10_000, () -> "CONNECTED".equals(card(map, b).badge())), b + " reads CONNECTED: " + say(map, b));
                rig.check(rig.drone(b).mode() == VirtualDrone.NORMAL, b + "'s phone is awake: mode " + rig.drone(b).mode());
                ui.shot("9 " + b + " flown");
                ui.front(rig.main());
                Pilot.endLink(ui);
                ui.waitForControl("PILOT UAV", 30_000);
            });

            step(rig, "10 every row's bar in its sign's colour", () -> {
                pick(ui, map, c);
                Ui.pause(2500);
                List<String> wrong = new ArrayList<>();
                for (String n : names) {
                    if (n.equals(c)) continue;
                    BaselineFleetAccess.Card k = card(map, n);
                    Color bar = bar(row(map, n)), want = BaselineFleetAccess.kindColor(k.kind());
                    rig.film.remark("Row " + n + ": " + k.badgeText() + " bar " + hex(bar) + ", its colour " + hex(want));
                    if (!near(bar, want, 40)) wrong.add(n + " " + k.kind() + " " + hex(bar));
                }
                rig.check(wrong.isEmpty(), "each row's bar is its sign's colour: wrong " + wrong);
                ui.shot("10 the rows as they are");
            });
        });
    }

    /**
     * 2026-11-30 baseline, FINDING (run baselineB-1819: BaselineFleetOverwatchScenario step 1, BaselineFleetRowsScenario
     * step 5): a mode pressed in FLEET for an awake phone this PC has no link to is taken by the phone at once (it sleeps a
     * second later; an OVERWATCH one even alerted) - and FLEET still reads it UNKNOWN ("WAS IDLE NOW"), the mode queued
     * (yellow arrow, QUEUED: X n AGO), no watching view on the map, until the phone's first check-in: one CHECK EVERY
     * later (5 min unless chosen). FleetManager takes a mode as done only from the phone's status (its name reply or its
     * sleep hello) - an awake phone that has just gone to sleep answers neither until that check-in (the phone app's
     * Udp.onFleetMode sends no word of its own either). A mode queued for a sleeping phone the same: taken at its next
     * check-in, read in FLEET at the one after (run 1819: OVERWATCH to the phone 18:33:42, "took" 18:34:44). Fails until FLEET
     * reads the mode within 15 s of the phone taking it. Under 2 min.
     * {@code $env:BENCH_MODE='quiet'; .\gradlew.bat benchFindings --tests "de.droiddrone.bench.ui.BaselineFleetRowsScenario"}.
     */
    @Test
    @Tag("finding")
    void aModeFromFleetIsConfirmedWhenThePhoneTakesIt() throws Exception {
        AppRig.scenario("baseline-fleet-finding-confirmed").drones(2).run(rig -> {
            Ui ui = rig.ui;
            String b = rig.fleet.drones().get(1).name();
            VirtualDrone drone = rig.drone(b);
            Window map = openFleet(rig);
            pick(ui, map, b);
            JButton sleep = edt(() -> BaselineFleetAccess.stripButton(map, "sleep"));
            LabGroupKit.frontOf(ui, sleep, null);
            ui.click(sleep);
            rig.check(within(30_000, drone::asleep), b + "'s phone takes DEEP SLEEP and sleeps (its own word: " + drone.readout().power() + ")");
            long asleepAt = System.currentTimeMillis();
            boolean confirmed = within(15_000, () -> "ASLEEP".equals(card(map, b).badge()) && card(map, b).queued() == null);
            BaselineFleetAccess.Card k = card(map, b);
            rig.film.remark(String.format(Locale.ROOT, "%.0f s after the phone fell asleep FLEET reads: %s", (System.currentTimeMillis() - asleepAt) / 1000.0, k.say()));
            ui.front(map);
            ui.shot("the phone asleep, FLEET: " + k.badgeText() + (k.queued() == null ? "" : ", QUEUED " + k.queued()));
            rig.film.extra("row-" + b, Ui.paint(row(map, b)));
            rig.check(confirmed, "FLEET reads ASLEEP, nothing queued, within 15 s of the phone taking DEEP SLEEP (not UNKNOWN with it queued until its"
                    + " first check-in): " + k.say());
        });
    }

    /**
     * 2026-11-30 baseline: a drone lost while armed reads LOST in FLEET (its bar LOST's colour), and its row's right-click
     * marks it OUT OF ACTION (badge, colour, CHECK EVERY 30M greyed, no queued arrow) and clears it again.
     */
    @Test
    void aDroneLostArmedThenMarkedAndClearedOutOfAction() throws Exception {
        AppRig.scenario("baseline-fleet-lost").drones(2).run(rig -> {
            Ui ui = rig.ui;
            Pilot pilot = new Pilot(rig);
            String a = String.valueOf(edt(() -> ui.all(JComboBox.class).get(0).getSelectedItem())).trim().split("\\s+")[0];
            String other = rig.fleet.drones().stream().map(VirtualDrone::name).filter(n -> !n.equals(a)).findFirst().orElseThrow();
            VirtualDrone drone = rig.drone(a);
            Window map = openFleet(rig);

            step(rig, "1 flown, armed, up - then never heard again: LOST", () -> {
                ui.front(rig.main());
                pilot.connect();
                pilot.waitForVideo();
                ui.until("RC OUTPUT: LIVE", 10_000, () -> de.droiddrone.pc.gui.StickState.live(rig.main())); // round 10: the card that said it is gone
                pilot.arm(drone);
                pilot.throttle(0.15);
                pilot.until("the drone to climb", 15_000, () -> drone.readout().altM() > 2);
                pilot.throttle(-0.2);
                Ui.pause(2000);
                drone.link().silence(System.currentTimeMillis(), 30 * 60_000L); // not heard again in this scene
                pick(ui, map, other);
                ui.until("the PC to count the link lost", 20_000, () -> !ui.has("LINK READY"));
                Ui.pause(3000);
                rig.film.remark("FLEET while this PC's link to it is open but silent: " + say(map, a));
                ui.front(map);
                ui.shot("1 the link silent: " + say(map, a));
                // the pilot ends the link (STANDBY MODE; the drone was armed: asked first, answered Standby mode)
                ui.front(rig.main());
                ui.click("STANDBY MODE");
                if (within(3000, () -> ui.has("Keep flying"))) {
                    ui.shot("1 STANDBY MODE on a lost armed drone: asked first");
                    ui.click("Standby mode");
                }
                ui.waitForControl("PILOT UAV", 30_000);
                rig.check(within(60_000, () -> "LOST".equals(card(map, a).badge())), a + " reads LOST in FLEET (armed when last heard, not heard since): " + say(map, a));
                Color bar = bar(row(map, a));
                rig.check(near(bar, BaselineFleetAccess.kindColor("LOST"), 40), "its bar is LOST's colour: " + hex(bar));
                ui.front(map);
                ui.shot("1 " + a + " LOST in FLEET");
            });

            step(rig, "2 Mark OUT OF ACTION from its row", () -> {
                List<String> items = rowMenu(ui, map, a);
                rig.film.remark("Its row's right-click: " + items);
                javax.swing.JMenuItem mark = menuItem(ui, "Mark OUT OF ACTION");
                rig.check(mark != null, "the row offers Mark OUT OF ACTION: " + items);
                if (mark == null) return;
                ui.click(mark);
                rig.check(within(10_000, () -> "OUT OF ACTION".equals(card(map, a).badge())), a + " reads OUT OF ACTION: " + say(map, a));
                pick(ui, map, other);
                Color bar = bar(row(map, a));
                rig.check(near(bar, BaselineFleetAccess.kindColor("OUT_OF_ACTION"), 40), "its bar is OUT OF ACTION's colour: " + hex(bar));
                rig.check(card(map, a).queued() == null, "no queued arrow on it (its DEEP SLEEP waits unseen): " + say(map, a));
                pick(ui, map, a);
                JComboBox<String> every = edt(() -> BaselineFleetAccess.every(map));
                rig.check(within(3000, () -> "EVERY 30M".equals(edt(every::getSelectedItem)) && !edt(every::isEnabled)),
                        "CHECK EVERY says EVERY 30M, greyed: " + edt(every::getSelectedItem) + (edt(every::isEnabled) ? " (enabled)" : " (greyed)"));
                ui.front(map);
                ui.shot("2 " + a + " OUT OF ACTION");
            });

            step(rig, "3 Clear OUT OF ACTION from its row", () -> {
                List<String> items = rowMenu(ui, map, a);
                javax.swing.JMenuItem clear = menuItem(ui, "Clear OUT OF ACTION");
                rig.check(clear != null, "the marked row offers Clear OUT OF ACTION: " + items);
                if (clear == null) return;
                ui.click(clear);
                rig.check(within(10_000, () -> !"OUT OF ACTION".equals(card(map, a).badge())), "the mark is off: " + say(map, a));
                JComboBox<String> every = edt(() -> BaselineFleetAccess.every(map));
                rig.check(within(3000, () -> edt(every::isEnabled) && !"EVERY 30M".equals(edt(every::getSelectedItem))),
                        "CHECK EVERY is the pilot's again: " + edt(every::getSelectedItem));
                ui.front(map);
                ui.shot("3 the mark cleared: " + say(map, a));
            });
        });
    }
}
