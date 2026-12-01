package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.fleet.VirtualDrone;
import de.droiddrone.pc.gui.BaselineFleetAccess;
import de.droiddrone.pc.gui.BenchAccess;
import de.droiddrone.pc.gui.DemoBenchAccess;
import de.droiddrone.pc.gui.SceneBenchAccess;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JComboBox;
import java.awt.Color;
import java.awt.Component;
import java.awt.Point;
import java.awt.Window;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import static de.droiddrone.bench.ui.BaselineFleetKit.*;

/**
 * 2026-11-30 baseline (AREA B, the fleet: power modes, overwatch and movement detection): OVERWATCH and its alert in the
 * map window with the virtual fleet's made-up phones - their camera is a made-up scene, and someone walking into it is
 * what the real detector sees (VirtualDrone.someoneNow: the world, not a button). Proves: OVERWATCH from FLEET on the
 * drone flown here ends the link, is taken, and the map draws the watching view (the camera's cone from that connection;
 * 2026-12-01: a drone never flown here has no view to draw); motion brings the alert card (its title, red frame, live picture, the map's alert
 * mark and pulse, FLEET's event count and lit CLIPS); the card's minimize and back; NO CLIPS shakes on a drone with none;
 * MOTION ENDED stops the pulse; FLEET's CLIPS opens the clip list for the drone (a clip, PLAY plays it in its window with
 * the map's replay mark, FOLDER asks Explorer for the folder, X closes the list); 1.5 min after the end the card is a
 * badge (yellow frame) whose CLIPS opens the list again, REMOVE takes the clip off the list and leaves its files, and its X
 * hides it; a new motion's card DISMISSed goes and the drone overwatches on; a new motion's CONNECT wakes the drone and
 * flies it. Second scene: the map's hover of a sleeping drone shows its camera picture with its age and asks for no
 * video; of an awake one its live picture. Each step photographed; a step that fails is said and the next one tried.
 * Under 10 min each. {@code $env:BENCH_MODE='quiet'; .\gradlew.bat benchUi --tests "de.droiddrone.bench.ui.BaselineFleetOverwatchScenario"}.
 */
@Tag("ui")
class BaselineFleetOverwatchScenario {
    @Test
    void overwatchAlertCardClipsDismissConnect() throws Exception {
        AppRig.scenario("baseline-fleet-overwatch").drones(2).run(rig -> {
            Ui ui = rig.ui;
            Pilot pilot = new Pilot(rig);
            String a = String.valueOf(edt(() -> ui.all(JComboBox.class).get(0).getSelectedItem())).trim().split("\\s+")[0];
            String b = rig.fleet.drones().stream().map(VirtualDrone::name).filter(n -> !n.equals(a)).findFirst().orElseThrow();
            VirtualDrone drone = rig.drone(a);
            Window map = openFleet(rig);

            step(rig, "1 OVERWATCH from FLEET on the drone flown here: the link ends, taken, the map draws its watching view", () -> {
                // fin-ui 2026-12-01: the map's watching view is the camera's view from the drone's last connection
                // (FleetController.poseFor) - a drone never flown here has none to draw. So it is flown first: PILOT UAV,
                // its picture, its heading - then FLEET's OVERWATCH on it, which acts as the LINK card's (MainWindow.fleetRequest)
                ui.front(rig.main());
                @SuppressWarnings("rawtypes")
                JComboBox linkEvery = LabSceneKit.linkEvery(rig);
                ui.choose(linkEvery, "1 min"); // the LINK card's CHECK EVERY: the one the flown drone's OVERWATCH goes with
                pilot.connect();
                pilot.waitForVideo();
                Ui.pause(3000);
                pick(ui, map, a);
                JButton watch = edt(() -> BaselineFleetAccess.stripButton(map, "watch"));
                LabGroupKit.frontOf(ui, watch, null);
                press(ui, watch);
                rig.check(within(45_000, () -> drone.mode() == VirtualDrone.OVERWATCH && drone.asleep()), a + "'s phone takes OVERWATCH (its own word)");
                rig.check(within(30_000, () -> ui.has("PILOT UAV")), "the link ends (PILOT UAV back on the LINK card)");
                rig.check(within(60_000, () -> "OVERWATCH".equals(card(map, a).badge()) && card(map, a).queued() == null),
                        "FLEET reads OVERWATCH, nothing queued: " + say(map, a));
                rig.check(within(15_000, () -> edt(() -> BaselineFleetAccess.overwatchMarks(map)).stream()
                                .anyMatch(m -> m.startsWith(a) && m.contains("WATCHING") && m.contains("CONE"))),
                        "the map draws its watching view (the camera's cone): " + edt(() -> BaselineFleetAccess.overwatchMarks(map)));
                rig.check(!edt(() -> BaselineFleetAccess.overwatchShowing(map)), "no alert column yet");
                ui.front(map);
                ui.shot("1 " + a + " in OVERWATCH, its view on the map");
            });

            step(rig, "2 someone walks into its picture: the alert card", () -> {
                drone.someoneNow();
                rig.check(within(60_000, () -> alert(map, a) != null && "CARD".equals(alert(map, a).shown())), "an alert card for " + a + " within 60 s");
                BaselineFleetAccess.AlertCardShown c = alert(map, a);
                rig.film.remark("The card: " + c.say());
                rig.check(c.title().endsWith(a) && (c.title().startsWith("MOTION - ") || c.title().startsWith("LIGHT MOVING - ")), "its title names the motion and the drone: " + c.title());
                rig.check(edt(() -> BaselineFleetAccess.alertPulsing(map)), "the map's alert pulses");
                rig.check("CARD".equals(edt(() -> SceneBenchAccess.alertShown(rig.main(), a))), "the window holds it as a CARD");
                rig.check(within(5000, () -> edt(() -> BaselineFleetAccess.overwatchMarks(map)).stream().anyMatch(m -> m.startsWith(a) && m.contains("ALERT"))),
                        "the map's mark of it is the alert's (red, with its bearing): " + edt(() -> BaselineFleetAccess.overwatchMarks(map)));
                Color frame = pixel(c.card(), 0, edt(c.card()::getHeight) / 2);
                rig.check(nearest(frame, BaselineFleetAccess.theme("ALERT"), BaselineFleetAccess.theme("WARN"), BaselineFleetAccess.theme("PANEL_2")) == 0,
                        "the card's frame is the alert's red: " + hex(frame));
                for (String w : List.of("CONNECT", "DISMISS", "CLIPS", "GO LOOK", "X", "-")) {
                    rig.check(edt(() -> BaselineFleetAccess.alertButton(map, a, w)) != null, "the card has " + w);
                }
                rig.check(within(30_000, () -> alert(map, a).picture()), "its live picture comes: " + alert(map, a).say());
                rig.check(within(10_000, () -> card(map, a).events() >= 1), "FLEET counts the event: " + say(map, a));
                JButton clips = edt(() -> BaselineFleetAccess.stripButton(map, "clips"));
                rig.check(within(5000, () -> BaselineFleetAccess.theme("ACCENT").equals(edt(clips::getForeground))), "FLEET's CLIPS is lit (red) for " + a
                        + ": " + BaselineFleetAccess.nameOf(edt(clips::getForeground)));
                rig.check(rig.loggedWithin("overwatch alert", 5000) || rig.loggedWithin("MOTION", 1000), "the log says the alert");
                ui.front(map);
                ui.shot("2 the alert card: " + alert(map, a).title());
            });

            step(rig, "3 the card minimized to its name, and back", () -> {
                AbstractButton fold = edt(() -> BaselineFleetAccess.alertButton(map, a, "-"));
                press(ui, fold);
                rig.check(within(2000, () -> alert(map, a).minimized()), "minimized");
                rig.check(within(2000, () -> edt(() -> BaselineFleetAccess.alertButton(map, a, "CONNECT")) == null), "its picture and buttons hidden");
                ui.shot("3 the card minimized: its title alone");
                AbstractButton open = edt(() -> BaselineFleetAccess.alertButton(map, a, "+"));
                rig.check(open != null, "its button says + now");
                if (open != null) press(ui, open);
                rig.check(within(2000, () -> !alert(map, a).minimized() && edt(() -> BaselineFleetAccess.alertButton(map, a, "CONNECT")) != null), "back: picture and buttons");
                ui.shot("3 the card again");
            });

            step(rig, "4 FLEET's CLIPS on a drone with none: NO CLIPS", () -> {
                pick(ui, map, b);
                JButton clips = edt(() -> BaselineFleetAccess.stripButton(map, "clips"));
                rig.check(BaselineFleetAccess.theme("MUTED").equals(edt(clips::getForeground)), "CLIPS is grey for " + b + " (no events)");
                LabGroupKit.frontOf(ui, clips, null);
                shakeAndNotice(rig, clips, "NO CLIPS");
                ui.shot("4 NO CLIPS on " + b);
                rig.check(!"true".equals(edt(() -> BaselineFleetAccess.clips(map))[0]), "the clip list didn't open");
            });

            step(rig, "5 MOTION ENDED: the pulse stops", () -> {
                rig.check(within(120_000, () -> alert(map, a) != null && alert(map, a).title().startsWith("MOTION ENDED")), "the card says MOTION ENDED: " + sayAlert(alert(map, a)));
                rig.check(within(3000, () -> !edt(() -> BaselineFleetAccess.alertPulsing(map))), "the map's alert pulse stops");
                ui.front(map);
                ui.shot("5 MOTION ENDED - " + a);
            });

            step(rig, "6 FLEET's CLIPS: the clip list; PLAY, FOLDER, X", () -> {
                pick(ui, map, a);
                JButton clips = edt(() -> BaselineFleetAccess.stripButton(map, "clips"));
                LabGroupKit.frontOf(ui, clips, null);
                press(ui, clips);
                rig.check(within(5000, () -> "true".equals(edt(() -> BaselineFleetAccess.clips(map))[0])), "the clip list opens");
                rig.check(a.equalsIgnoreCase(edt(() -> BaselineFleetAccess.clips(map))[1]), "for " + a + ": " + edt(() -> BaselineFleetAccess.clips(map))[1]);
                rig.check(within(90_000, () -> Integer.parseInt(edt(() -> BaselineFleetAccess.clips(map))[2]) >= 1), "its clip is listed: " + String.join(" | ", edt(() -> BaselineFleetAccess.clips(map))));
                String line = edt(() -> BaselineFleetAccess.clips(map))[3];
                rig.check(line.contains("clip") && line.contains("folder"), "the line under it counts the clips and the folder: " + line);
                ui.shot("6 the clip list of " + a);
                javax.swing.JList<?> list = edt(() -> BaselineFleetAccess.clipList(map));
                ui.clickRow(list, 0);
                Component library = edt(() -> BaselineFleetAccess.clipLibrary(map));
                press(ui, inside(ui, library, "PLAY"));
                rig.check(within(20_000, () -> edt(() -> BaselineFleetAccess.playing(map)).contains("a frame")), "PLAY plays it: " + edt(() -> BaselineFleetAccess.playing(map)));
                Window clip = ui.window("Clip " + a);
                rig.check(clip != null, "in its window \"Clip " + a + " ...\"");
                rig.check(edt(() -> BaselineFleetAccess.overwatchMarks(map)).stream().anyMatch(m -> m.contains("REPLAY")), "the map shows where it was seen (the replay's mark)");
                ui.shot("6 the clip playing");
                if (clip != null) ui.closeWindow(clip);
                rig.doors.forget();
                press(ui, inside(ui, library, "FOLDER"));
                within(3000, () -> !rig.doors.asked("start").isEmpty());
                List<String> opened = rig.doors.asked("start"); // Explorer started with /select, the clip's file (Outside.start)
                rig.check(opened.stream().anyMatch(p -> p.toLowerCase(Locale.ROOT).contains("explorer") && p.contains("Overwatch")),
                        "FOLDER asks for Explorer on the clip's file (through the bench's door; nothing starts): " + opened);
                press(ui, inside(ui, library, "X"));
                rig.check(within(3000, () -> !"true".equals(edt(() -> BaselineFleetAccess.clips(map))[0])), "X closes the list");
                ui.shot("6 the list closed");
            });

            step(rig, "7 1.5 min after the end: a badge; its CLIPS, REMOVE (the files stay), its X", () -> {
                rig.check(within(150_000, () -> alert(map, a) != null && "BADGE".equals(alert(map, a).shown())), "the card shrinks to a badge: " + sayAlert(alert(map, a)));
                BaselineFleetAccess.AlertCardShown c = alert(map, a);
                rig.check(c.badgeText().startsWith("OVERWATCH " + a + " - motion"), "the badge says the drone and the motion's time: " + c.badgeText());
                Color frame = pixel(c.card(), 0, edt(c.card()::getHeight) / 2);
                rig.check(nearest(frame, BaselineFleetAccess.theme("ALERT"), BaselineFleetAccess.theme("WARN"), BaselineFleetAccess.theme("PANEL_2")) == 1,
                        "its frame is yellow: " + hex(frame));
                ui.front(map);
                ui.shot("7 the badge");
                press(ui, edt(() -> BaselineFleetAccess.alertButton(map, a, "CLIPS")));
                rig.check(within(5000, () -> "true".equals(edt(() -> BaselineFleetAccess.clips(map))[0])), "the badge's CLIPS opens the list");
                rig.check(within(20_000, () -> Integer.parseInt(edt(() -> BaselineFleetAccess.clips(map))[2]) >= 1), "with the clip");
                int rows = Integer.parseInt(edt(() -> BaselineFleetAccess.clips(map))[2]);
                javax.swing.JList<?> list = edt(() -> BaselineFleetAccess.clipList(map));
                ui.clickRow(list, 0);
                Component library = edt(() -> BaselineFleetAccess.clipLibrary(map));
                press(ui, inside(ui, library, "REMOVE"));
                rig.check(within(5000, () -> Integer.parseInt(edt(() -> BaselineFleetAccess.clips(map))[2]) == rows - 1), "REMOVE takes it off the list: "
                        + String.join(" | ", edt(() -> BaselineFleetAccess.clips(map))));
                Path dir = rig.sandbox.documents().resolve("Overwatch").resolve(a); // documents() is Documents\DRAUPNE Link already
                long files;
                try (java.util.stream.Stream<Path> s = Files.isDirectory(dir) ? Files.list(dir) : java.util.stream.Stream.empty()) {
                    files = s.count();
                }
                rig.check(files > 0, "its files stay in Documents\\DRAUPNE Link\\Overwatch\\" + a + ": " + files + " files");
                ui.shot("7 removed from the list");
                press(ui, inside(ui, library, "X"));
                AbstractButton x = edt(() -> BaselineFleetAccess.alertButton(map, a, "X"));
                press(ui, x);
                rig.check(within(5000, () -> alert(map, a) == null), "the badge's X hides it");
                ui.shot("7 the badge hidden");
            });

            step(rig, "8 a new motion: DISMISS - the card goes, it overwatches on", () -> {
                drone.someoneNow();
                rig.check(within(60_000, () -> alert(map, a) != null && "CARD".equals(alert(map, a).shown())), "a new card for the new motion");
                ui.front(map);
                ui.shot("8 a new alert");
                press(ui, edt(() -> BaselineFleetAccess.alertButton(map, a, "DISMISS")));
                rig.check(within(5000, () -> alert(map, a) == null), "DISMISS: the card goes");
                rig.check(within(3000, () -> !edt(() -> BaselineFleetAccess.alertPulsing(map))), "and its pulse");
                Ui.pause(3000);
                rig.check(drone.mode() == VirtualDrone.OVERWATCH && "OVERWATCH".equals(card(map, a).badge()), a + " overwatches on: " + say(map, a));
                ui.shot("8 dismissed");
            });

            step(rig, "9 a new motion: CONNECT on its card wakes it and flies it", () -> {
                Ui.pause(15_000); // the walker out of the picture first: the next one is a new motion
                drone.someoneNow();
                rig.check(within(60_000, () -> alert(map, a) != null && "CARD".equals(alert(map, a).shown())), "a card for the next motion");
                ui.front(map);
                press(ui, edt(() -> BaselineFleetAccess.alertButton(map, a, "CONNECT")));
                rig.check(within(60_000, pilot::linkUp), "CONNECT: the link is up");
                rig.check(a.equalsIgnoreCase(edt(() -> DemoBenchAccess.flown(rig.main()))), "to " + a + ": " + edt(() -> DemoBenchAccess.flown(rig.main())));
                rig.check(within(10_000, () -> drone.mode() == VirtualDrone.NORMAL), a + " is awake");
                rig.check(within(15_000, () -> "CONNECTED".equals(card(map, a).badge())), "FLEET says CONNECTED: " + say(map, a));
                ui.front(rig.main());
                ui.shot("9 flown from the alert's CONNECT");
                Pilot.endLink(ui);
                ui.waitForControl("PILOT UAV", 30_000);
            });
        });
    }

    /**
     * 2026-11-30 baseline: the map's hover over a drone's sign - a sleeping one shows its camera picture from its check-in
     * with the picture's age and asks it for no video (Q-1); an awake one its live picture; the hover goes when the
     * pointer leaves.
     */
    @Test
    void theHoverOfASleepingAndAnAwakeDrone() throws Exception {
        AppRig.scenario("baseline-fleet-hover").drones(2).run(rig -> {
            Ui ui = rig.ui;
            String a = String.valueOf(edt(() -> ui.all(JComboBox.class).get(0).getSelectedItem())).trim().split("\\s+")[0];
            String b = rig.fleet.drones().stream().map(VirtualDrone::name).filter(n -> !n.equals(a)).findFirst().orElseThrow();
            Window map = openFleet(rig);
            Component mapView = edt(() -> DemoBenchAccess.map(map));
            // run baselineB-1819: the two made-up drones stand on one spot - a hover finds either. The awake one is put
            // down 150 m east first (the stand-in's ground, not a button), and its sign on the map waited for
            double[] was = rig.drone(b).position();
            rig.drone(b).moveTo(was[0], was[1] + 150 / (111_320.0 * Math.cos(Math.toRadians(was[0]))));
            within(20_000, () -> {
                double[] s = edt(() -> SceneBenchAccess.signOf(mapView, b));
                return s != null && Math.abs(s[1] - was[1]) > 0.001;
            });

            step(rig, "1 DEEP SLEEP, checking in every minute: its picture at a check-in", () -> {
                pick(ui, map, a);
                JComboBox<String> every = edt(() -> BaselineFleetAccess.every(map));
                LabGroupKit.frontOf(ui, every, null);
                ui.choose(every, "EVERY 1M");
                JButton sleep = edt(() -> BaselineFleetAccess.stripButton(map, "sleep"));
                LabGroupKit.frontOf(ui, sleep, null);
                press(ui, sleep);
                rig.check(within(30_000, () -> rig.drone(a).asleep()), a + "'s phone sleeps (its own word)");
                // run baselineB-1819: FLEET confirmed at the phone's first check-in only (F-236, fixed by 2026-12-01; the finding
                // scene BaselineFleetRowsScenario.aModeFromFleetIsConfirmedWhenThePhoneTakesIt holds it to "at once")
                rig.check(within(100_000, () -> "ASLEEP".equals(card(map, a).badge())), a + " ASLEEP in FLEET by its first check-in: " + say(map, a));
                rig.check(within(150_000, () -> edt(() -> BenchAccess.snapshotId(rig.main(), a)) >= 0), "its camera picture comes with a check-in: id "
                        + edt(() -> BenchAccess.snapshotId(rig.main(), a)));
                ui.front(map);
                ui.shot("1 " + a + " asleep, its picture in");
            });

            step(rig, "2 the hover of the sleeping drone: its picture with its age, no video", () -> {
                zoomApart(rig, map, mapView, a, b);
                pick(ui, map, a); // the map goes to it
                Ui.pause(1500);
                Point p = signAt(mapView, a);
                if (p == null) throw new AssertionError("no sign of " + a + " on the map");
                ui.front(map);
                ui.hoverAt(mapView, p.x, p.y);
                rig.check(within(8000, () -> edt(() -> BenchAccess.hoverShows(rig.main())) != null), "the hover view comes");
                Ui.pause(2500);
                String shows = edt(() -> BenchAccess.hoverShows(rig.main()));
                rig.check(a.equalsIgnoreCase(edt(() -> BaselineFleetAccess.hoverPhone(rig.main()))), "it is " + a + "'s: "
                        + edt(() -> BaselineFleetAccess.hoverPhone(rig.main())));
                rig.check(shows != null && shows.startsWith("PICTURE"), "it shows the sleeping drone's picture with its age: " + shows);
                rig.check(!edt(() -> BenchAccess.hoverStreaming(rig.main())), "and asks it for no video");
                Window hover = edt(() -> BenchAccess.hoverWindow(rig.main()));
                rig.check(hover != null && lit(hover) > 0.2, String.format(Locale.ROOT, "its picture is there, not black (%.0f %% lit)", hover == null ? 0 : lit(hover) * 100));
                ui.shot("2 the hover: " + shows);
                // quiet mode: the hover window fits itself to the real screen while the map is parked off it - the film's
                // picture spans both; the hover painted alone beside it
                if (hover != null) rig.film.extra("hover", Ui.paint(hover));
                ui.hoverAt(mapView, 5, 5);
                rig.check(within(6000, () -> edt(() -> BenchAccess.hoverShows(rig.main())) == null), "the hover goes when the pointer leaves");
            });

            step(rig, "3 the hover of an awake drone: LIVE", () -> {
                pick(ui, map, b);
                Ui.pause(1500);
                Point p = signAt(mapView, b);
                if (p == null) throw new AssertionError("no sign of " + b + " on the map");
                ui.front(map);
                ui.hoverAt(mapView, p.x, p.y);
                rig.check(within(8000, () -> edt(() -> BenchAccess.hoverShows(rig.main())) != null), "the hover view comes");
                rig.check(b.equalsIgnoreCase(edt(() -> BaselineFleetAccess.hoverPhone(rig.main()))), "it is " + b + "'s: "
                        + edt(() -> BaselineFleetAccess.hoverPhone(rig.main())));
                rig.check(within(20_000, () -> "LIVE".equals(edt(() -> BenchAccess.hoverShows(rig.main())))), "an awake drone's hover is LIVE: "
                        + edt(() -> BenchAccess.hoverShows(rig.main())));
                ui.shot("3 the hover of " + b + ": LIVE");
                Window live = edt(() -> BenchAccess.hoverWindow(rig.main()));
                if (live != null) rig.film.extra("hover", Ui.paint(live));
                ui.hoverAt(mapView, 5, 5);
                rig.check(within(6000, () -> edt(() -> BenchAccess.hoverShows(rig.main())) == null), "and goes when the pointer leaves");
            });
        });
    }

    /**
     * fin-ui 2026-12-01 (baseline-fleet-hover: "it is MobileZulu's: MobileYankee"): the map opens at a 200 km scale, where
     * the two drones 150 m apart are one pixel - the hover over one found the other. The map zoomed in with its wheel over
     * the drone, as a pilot does, until the two signs are 40 px apart; the second drone kept in view.
     */
    static void zoomApart(AppRig rig, Window map, Component mapView, String a, String b) {
        Ui ui = rig.ui;
        double apart = -1;
        ui.autoShot(false);
        try {
            for (int i = 0; i < 20; i++) {
                pick(ui, map, b); // the map pans to it when it is off the map
                Ui.pause(300);
                Point pa = signAt(mapView, a), pb = signAt(mapView, b);
                if (pa == null || pb == null) {
                    Ui.pause(1000);
                    continue;
                }
                apart = pa.distance(pb);
                if (apart >= 40) break;
                int w = edt(mapView::getWidth), h = edt(mapView::getHeight);
                ui.front(map);
                ui.wheel(mapView, Math.max(5, Math.min(w - 5, pb.x)), Math.max(5, Math.min(h - 5, pb.y)), -3);
                Ui.pause(400);
            }
        } finally {
            ui.autoShot(true);
        }
        rig.film.remark(String.format(Locale.ROOT, "The map zoomed in till %s and %s are %.0f px apart (zoom %.1f)", a, b, apart,
                edt(() -> DemoBenchAccess.mapZoom(map))));
        rig.check(apart >= 40, "the two drones' signs stand apart on the map (" + Math.round(apart) + " px)");
    }

    /** Where the map draws this drone's sign, in its own pixels; null: no sign of it. */
    static Point signAt(Component mapView, String drone) {
        double[] s = edt(() -> SceneBenchAccess.signOf(mapView, drone));
        return s == null ? null : edt(() -> BenchAccess.onMap(mapView, s[0], s[1]));
    }

    private static BaselineFleetAccess.AlertCardShown alert(Window map, String drone) {
        for (BaselineFleetAccess.AlertCardShown c : edt(() -> BaselineFleetAccess.alertCards(map))) if (c.drone().equalsIgnoreCase(drone)) return c;
        return null;
    }

    private static String sayAlert(BaselineFleetAccess.AlertCardShown c) {
        return c == null ? "no card" : c.say();
    }

    /** The button with these words inside that part of a window. */
    static AbstractButton inside(Ui ui, Component part, String words) {
        for (Component c : ui.all(words)) {
            if (c instanceof AbstractButton b && edt(() -> javax.swing.SwingUtilities.isDescendingFrom(c, part))) return b;
        }
        throw new AssertionError("No \"" + words + "\" in it: " + ui.buttons());
    }
}
