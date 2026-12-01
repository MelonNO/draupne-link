package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.fleet.VirtualDrone;
import de.droiddrone.pc.gui.BaselineWindowAccess;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.Window;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static de.droiddrone.bench.ui.BaselineWindowKit.*;

/**
 * 2026-11-30 baseline (area A): the video card's own buttons and keys, on a made-up Betaflight drone, each pressed and
 * its effect looked at where the pilot sees it - MUTE and M (the glyph, its tip, the choice kept for the phone), STILL
 * and S (two PNGs, with and without the OSD, and STILL SAVED on the video for its two seconds), MARK and P (armed, a
 * click on the picture drops a pin, Esc ends it), POP OUT VIDEO / VIDEO BACK (the picture goes on in its own window and
 * comes back), BEEPER held (the drone beeps while it is held, stops when let go), DETECTION AREAS (the picture takes
 * boxes and says how), a double-click on the picture (the video alone and back), F2 (the OSD gone from the paint and
 * back). The second scene: CAMERA UPSIDE DOWN turns the picture itself (its pixels compared), and the recording's REC
 * mark - its dot blinking - goes with RECORD VIDEO off and comes back with it on. FULL SCREEN is not pressed: it takes
 * the PC's real screen, which quiet mode can't park (as LabVideoScenario).
 */
@Tag("ui")
class BaselineWindowVideoScenario {
    /** The stills in the sandbox's Videos. */
    static List<Path> stills(AppRig rig) {
        Path dir = rig.sandbox.videos();
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> all = Files.walk(dir)) {
            return all.filter(p -> p.getFileName().toString().startsWith("still-") && p.getFileName().toString().endsWith(".png")).sorted().toList();
        } catch (java.io.IOException e) {
            return List.of();
        }
    }

    /** A key as the pilot types it with the main window in front; the focus first off a text field (the letters skip one). */
    static void key(AppRig rig, int code) {
        Ui ui = rig.ui;
        ui.front(rig.main());
        Component focus = Ui.edt(() -> KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner());
        if (focus instanceof JTextComponent) {
            rig.film.remark("The focus was in a text field (" + focus.getClass().getSimpleName() + "): moved off it before the key, as a pilot clicks away.");
            Ui.edt(() -> {
                rig.main().getRootPane().requestFocusInWindow();
                return null;
            });
            ui.settle();
        }
        ui.key(code);
    }

    /** A press held this long and let go (BEEPER): through the app's event queue, at the button's middle. */
    static void hold(Ui ui, Component c, long ms) {
        String why = ui.whyNotPressable(c, null);
        if (why != null) throw new Ui.NotPressable("Can't hold " + c + ": " + why);
        java.awt.Point mid = Ui.edt(() -> new java.awt.Point(c.getWidth() / 2, c.getHeight() / 2));
        java.awt.EventQueue q = java.awt.Toolkit.getDefaultToolkit().getSystemEventQueue();
        long t = System.currentTimeMillis();
        q.postEvent(new MouseEvent(c, MouseEvent.MOUSE_ENTERED, t, 0, mid.x, mid.y, 0, false, MouseEvent.NOBUTTON));
        q.postEvent(new MouseEvent(c, MouseEvent.MOUSE_PRESSED, t, InputEvent.BUTTON1_DOWN_MASK, mid.x, mid.y, 1, false, MouseEvent.BUTTON1));
        ui.settle();
        Ui.pause(ms);
        q.postEvent(new MouseEvent(c, MouseEvent.MOUSE_RELEASED, System.currentTimeMillis(), 0, mid.x, mid.y, 1, false, MouseEvent.BUTTON1));
        ui.settle();
    }

    @Test
    void theVideoStripsButtonsAndKeysDoWhatTheySay() throws Exception {
        AppRig.scenario("baseline-window-video-strip").drones(1).run(rig -> {
            Ui ui = rig.ui;
            Pilot pilot = new Pilot(rig);
            Window main = rig.main();
            VirtualDrone drone = BaselineLinkTroubleScenario.connected(rig, pilot);
            String phone = drone.name();

            // ---- MUTE and M
            Component mute = in(ui, main, "Mute");
            String glyph0 = Ui.edt(() -> BaselineWindowAccess.glyph(mute));
            rig.check("SOUND".equals(glyph0) && tip(mute).startsWith("SOUND:"), "MUTE shows the sound on: " + glyph0 + ", \"" + tip(mute) + "\"");
            int at = rig.log().size();
            ui.click(mute);
            rig.check("MUTED".equals(Ui.edt(() -> BaselineWindowAccess.glyph(mute))) && tip(mute).startsWith("SOUND MUTED"),
                    "MUTE pressed: its glyph and tip say muted: " + Ui.edt(() -> BaselineWindowAccess.glyph(mute)) + ", \"" + tip(mute) + "\"");
            rig.check(!logSince(rig, at, "Sound muted (M).").isEmpty(), "the log says the sound was muted");
            pilot.until("the choice kept for this phone", 5000, () -> "true".equals(LabSceneKit.settings(rig).get("audio.muted." + phone)));
            at = rig.log().size();
            key(rig, KeyEvent.VK_M);
            long soundBack = firstTrue(2000, 50, () -> "SOUND".equals(Ui.edt(() -> BaselineWindowAccess.glyph(mute))));
            rig.check(soundBack >= 0 && !logSince(rig, at, "Sound on (M).").isEmpty(), "M puts the sound on again: the glyph and the log");
            pilot.until("the choice kept: not muted", 5000, () -> "false".equals(LabSceneKit.settings(rig).get("audio.muted." + phone)));

            // ---- STILL and S: two pictures, STILL SAVED on the video for its while
            int before = stills(rig).size();
            ui.click(in(ui, main, "Still"));
            long saidAt = firstTrue(4000, 40, () -> osd(ui).has(STILL_SAVED));
            long saidWall = System.currentTimeMillis();
            long goneAfter = saidAt < 0 ? -1 : firstTrue(5000, 60, () -> !osd(ui).has(STILL_SAVED));
            long shownFor = System.currentTimeMillis() - saidWall;
            pilot.until("STILL: two pictures in Videos", 10_000, () -> stills(rig).size() >= before + 2);
            List<Path> made = stills(rig).subList(before, stills(rig).size());
            rig.film.remark("STILL made: " + made.stream().map(p -> p.getFileName().toString()).toList());
            rig.check(made.size() == 2 && made.stream().anyMatch(p -> p.toString().endsWith("-osd.png")), "STILL saves the picture twice, one with the OSD: " + made);
            BufferedImage plain = javax.imageio.ImageIO.read(made.stream().filter(p -> !p.toString().endsWith("-osd.png")).findFirst().orElseThrow().toFile());
            BufferedImage withOsd = javax.imageio.ImageIO.read(made.stream().filter(p -> p.toString().endsWith("-osd.png")).findFirst().orElseThrow().toFile());
            rig.check(plain != null && withOsd != null && plain.getWidth() == withOsd.getWidth() && plain.getWidth() >= 320,
                    "both are pictures of the stream's size: " + (plain == null ? "none" : plain.getWidth() + "x" + plain.getHeight()));
            rig.check(saidAt >= 0, "STILL SAVED shows on the video " + saidAt + " ms after the press");
            rig.check(goneAfter >= 0 && shownFor >= 1200 && shownFor <= 3500, "and goes again after about 2 s: shown for about " + shownFor + " ms");
            Ui.pause(1100); // the stills' names carry the second
            int beforeKey = stills(rig).size();
            key(rig, KeyEvent.VK_S);
            pilot.until("S: two more pictures", 10_000, () -> stills(rig).size() >= beforeKey + 2);
            rig.check(stills(rig).size() == beforeKey + 2, "S saves a still as the button does");

            // ---- MARK and P: armed, a click on the picture drops a pin, it ends by itself; P again and Esc
            Component mark = in(ui, main, "Mark");
            ui.click(mark);
            rig.check(selected(mark), "MARK pressed: it is lit, the next click on the picture drops a pin");
            Component picture = video(ui);
            Rectangle r = Ui.edt(() -> BaselineWindowAccess.pictureRect(picture));
            at = rig.log().size();
            ui.clickAt(picture, r.x + r.width / 2, r.y + r.height * 3 / 4); // below the horizon: the ground
            long pinned = firstTrue(5000, 100, () -> !logSince(rig, 0, "from the video").isEmpty());
            List<String> pin = logSince(rig, at, "from the video");
            rig.film.remark("MARK and a click on the picture: " + pin);
            rig.check(pinned >= 0 && !pin.isEmpty(), "a pin from the video, said in the log");
            rig.check(!selected(mark), "MARK goes out after the pin");
            key(rig, KeyEvent.VK_P);
            rig.check(selected(mark), "P lights MARK");
            key(rig, KeyEvent.VK_ESCAPE);
            rig.check(!selected(mark), "Esc ends it");
            ui.shot("MARK: a pin from the video");

            // ---- POP OUT VIDEO / VIDEO BACK
            Component pop = in(ui, main, "Pop out video");
            ui.click(pop);
            rig.waitForLog("Video in its own window.", 5000);
            Window own = Ui.edt(() -> SwingUtilities.getWindowAncestor(video(ui)));
            rig.check(own != null && own != main && Ui.edt(own::isShowing), "POP OUT VIDEO: the picture is in a window of its own: "
                    + (own == null ? "none" : Ui.edt(() -> own instanceof java.awt.Frame f ? f.getTitle() : "?")));
            rig.check(ui.sees("VIDEO IS IN ITS OWN WINDOW"), "the main window says where the video went");
            rig.check("Video back".equals(Ui.edt(() -> Ui.textOf(pop))) && "VIDEO_BACK".equals(Ui.edt(() -> BaselineWindowAccess.glyph(pop))),
                    "the button turns into VIDEO BACK: " + Ui.edt(() -> Ui.textOf(pop)) + " " + Ui.edt(() -> BaselineWindowAccess.glyph(pop)));
            Ui.pause(2000);
            rig.check(Ui.edt(() -> de.droiddrone.pc.gui.BenchAccess.shownFps(main)) > 0, "the picture goes on in its own window: "
                    + Ui.edt(() -> de.droiddrone.pc.gui.BenchAccess.shownFps(main)) + " fps");
            rig.check(osd(ui).has("DISARMED"), "with its OSD");
            ui.shot("the video in its own window");
            ui.front(main);
            ui.click(pop);
            rig.waitForLog("Video back in the main window.", 5000);
            rig.check(Ui.edt(() -> SwingUtilities.getWindowAncestor(video(ui))) == main && !ui.sees("VIDEO IS IN ITS OWN WINDOW"),
                    "VIDEO BACK: the picture is in the main window again");
            rig.check("POP_OUT".equals(Ui.edt(() -> BaselineWindowAccess.glyph(pop))), "and the button says POP OUT VIDEO again");
            rig.check(own == null || !Ui.edt(own::isDisplayable), "the video's own window is gone");

            // ---- BEEPER on a drone whose BEEPER Drone setup has not put on AUX14 (this bench pilot's): it says so and sends
            // nothing. 2026-12-01 (fin-ui): the first run expected a beep here; the app said "BEEPER off: not set up" - as
            // it should. The beep itself: the second scene, as a pilot who has run Drone setup
            Component beeper = in(ui, main, "Beeper");
            rig.check(tip(beeper).startsWith("BEEPER off: not set up"), "BEEPER's tip says it is not set up: \"" + tip(beeper) + "\"");
            int fleetAt = rig.fleetLog.size();
            at = rig.log().size();
            hold(ui, beeper, 1500);
            Ui.pause(800);
            List<String> heard = rig.fleetLog.subList(fleetAt, rig.fleetLog.size()).stream().filter(l -> l.contains("beeping")).toList();
            rig.film.remark("BEEPER held 1.5 s, not set up: the app's log " + logSince(rig, at, "BEEPER") + "; the drone: " + heard);
            rig.check(!logSince(rig, at, "BEEPER off: not set up").isEmpty(), "BEEPER held: the log says it is not set up (Drone setup puts it on AUX14)");
            rig.check(heard.isEmpty(), "and the drone does not beep: " + heard);

            // ---- DETECTION AREAS: the picture takes boxes, and says how
            Component areas = in(ui, main, "Detection areas");
            ui.click(areas);
            rig.check(selected(areas) && osd(ui).has("Drag a box"), "DETECTION AREAS on: lit, the picture says \"Drag a box\": " + osd(ui).find("Drag a box"));
            ui.shot("DETECTION AREAS on");
            ui.click(areas);
            rig.check(!selected(areas) && !osd(ui).has("Drag a box"), "again: done, the hint gone");

            // ---- a double-click on the picture: the video alone, and back
            Component card = in(ui, main, "STANDBY MODE");
            Rectangle rr = Ui.edt(() -> BaselineWindowAccess.pictureRect(video(ui)));
            int wide0 = Ui.edt(() -> video(ui).getWidth());
            ui.doubleClickAt(video(ui), rr.x + rr.width / 2, rr.y + rr.height / 3);
            Ui.pause(400);
            int wide1 = Ui.edt(() -> video(ui).getWidth());
            rig.check(!Ui.edt(card::isShowing) && wide1 > wide0, "a double-click on the picture: the LINK card goes, the video takes the room (" + wide0 + " -> " + wide1 + " px)");
            ui.shot("the video alone");
            ui.doubleClickAt(video(ui), Ui.edt(() -> video(ui).getWidth()) / 2, Ui.edt(() -> video(ui).getHeight()) / 3);
            Ui.pause(400);
            rig.check(Ui.edt(card::isShowing) && Ui.edt(() -> video(ui).getWidth()) == wide0, "again: the LINK card and the video as they were");

            // ---- F2: the OSD gone from the paint, and back
            rig.check(osd(ui).has("DISARMED"), "the OSD is on before F2");
            key(rig, KeyEvent.VK_F2);
            long off = firstTrue(2000, 50, () -> !osd(ui).has("DISARMED"));
            PaintedWords.Painted bare = osd(ui);
            rig.check(off >= 0 && !Ui.edt(() -> BaselineWindowAccess.osdOn(video(ui))) && bare.startingWith("VID ").isEmpty(),
                    "F2: no OSD painted on the picture: " + bare.texts());
            rig.check("false".equals(LabSceneKit.settings(rig).get("osd")), "and the OSD's setting is off");
            ui.shot("F2: the OSD off");
            key(rig, KeyEvent.VK_F2);
            long on = firstTrue(2000, 50, () -> osd(ui).has("DISARMED"));
            rig.check(on >= 0 && "true".equals(LabSceneKit.settings(rig).get("osd")), "F2 again: the OSD back, kept");

            // ---- the LOG's COPY: the log to the clipboard (the bench's door), COPIED for a moment
            int copies = rig.doors.copied().size();
            Component copy = in(ui, main, "COPY");
            ui.click(copy);
            String copied = rig.doors.copied().size() > copies ? rig.doors.copied().get(rig.doors.copied().size() - 1) : "";
            rig.check(copied.contains("DRAUPNE Link") && copied.contains("Video in its own window."), "COPY copies the log (" + copied.length() + " characters)");
            rig.check("COPIED".equals(Ui.edt(() -> Ui.textOf(copy))), "the button says COPIED: " + Ui.edt(() -> Ui.textOf(copy)));
            long backToCopy = firstTrue(4000, 50, () -> "COPY".equals(Ui.edt(() -> Ui.textOf(copy))));
            rig.check(backToCopy >= 1000 && backToCopy <= 2500, "and COPY again after its moment: " + backToCopy + " ms");
            pilot.standby();
        });
    }

    static final String STILL_SAVED = "STILL SAVED";

    /** The picture's pixels where the view shows it, the OSD off (the caller's): a copy. */
    static BufferedImage picture(Ui ui) {
        Component v = video(ui);
        Rectangle r = Ui.edt(() -> BaselineWindowAccess.pictureRect(v));
        BufferedImage all = Ui.paint(v);
        Rectangle in = r.intersection(new Rectangle(0, 0, all.getWidth(), all.getHeight()));
        BufferedImage out = new BufferedImage(in.width, in.height, BufferedImage.TYPE_INT_RGB);
        out.getGraphics().drawImage(all.getSubimage(in.x, in.y, in.width, in.height), 0, 0, null);
        return out;
    }

    /** How alike two pictures are: the mean difference per channel (0 the same), b turned 180 degrees first when asked. */
    static double difference(BufferedImage a, BufferedImage b, boolean turnB) {
        int w = Math.min(a.getWidth(), b.getWidth()), h = Math.min(a.getHeight(), b.getHeight());
        long sum = 0, n = 0;
        for (int y = 0; y < h; y += 3) {
            for (int x = 0; x < w; x += 3) {
                int p = a.getRGB(x, y), q = turnB ? b.getRGB(w - 1 - x, h - 1 - y) : b.getRGB(x, y);
                sum += Math.abs(((p >> 16) & 0xff) - ((q >> 16) & 0xff)) + Math.abs(((p >> 8) & 0xff) - ((q >> 8) & 0xff)) + Math.abs((p & 0xff) - (q & 0xff));
                n += 3;
            }
        }
        return n == 0 ? 0 : sum / (double) n;
    }

    @Test
    void cameraUpsideDownTurnsThePictureAndRecordVideoTakesTheRecMark() throws Exception {
        // a pilot who has run Drone setup: BEEPER on AUX14 (RcSession.BEEPER_KEY), for the beep at the end
        AppRig.scenario("baseline-window-video-turn-rec").drones(1).setting("advanced", "true")
                .setting(de.droiddrone.pc.RcSession.BEEPER_KEY, "true").run(rig -> {
            Ui ui = rig.ui;
            Pilot pilot = new Pilot(rig);
            Window main = rig.main();
            BaselineLinkTroubleScenario.connected(rig, pilot);

            // ---- the REC mark while the flight is recorded: REC steady, its dot blinking
            ui.until("the recording to be said", 10_000, () -> !logSince(rig, 0, "Recording to").isEmpty());
            int samples = 0, dots = 0, recs = 0;
            for (int i = 0; i < 30; i++) {
                PaintedWords.Painted p = osd(ui);
                samples++;
                if (p.find("REC") != null && p.words().stream().anyMatch(w -> w.text().equals("REC"))) recs++;
                if (p.strokes().stream().anyMatch(s -> s.width() < 0 && same(s.colour(), BaselineWindowAccess.theme("BAD")))) dots++;
                Ui.pause(70);
            }
            rig.film.remark("While recording: REC in " + recs + " of " + samples + " paints, its red dot in " + dots);
            rig.check(recs == samples, "the OSD says REC all the while the flight is recorded: " + recs + " of " + samples);
            rig.check(dots > 0 && dots < samples, "its red dot blinks: in " + dots + " of " + samples + " paints");
            ui.shot("recording: REC on the OSD");
            int at = rig.log().size();
            Map<String, String> before = LabSceneKit.settings(rig);
            ui.click(LabSceneKit.openRow(rig, "VIDEO", "RECORD VIDEO"));
            LabSceneKit.closeMenus(ui);
            rig.waitForLog("Recording stopped.", 5000);
            long recGone = firstTrue(3000, 60, () -> osd(ui).words().stream().noneMatch(w -> w.text().equals("REC")));
            rig.check(recGone >= 0, "RECORD VIDEO off: the recording stops and REC goes from the OSD");
            rig.check(LabSceneKit.changed(before, LabSceneKit.settings(rig)).stream().anyMatch(s -> s.startsWith("recordVideo=")), "and the choice is kept");
            ui.click(LabSceneKit.openRow(rig, "VIDEO", "RECORD VIDEO"));
            LabSceneKit.closeMenus(ui);
            pilot.until("the recording said again", 5000, () -> !logSince(rig, at, "Recording to").isEmpty());
            long recBack = firstTrue(3000, 60, () -> osd(ui).words().stream().anyMatch(w -> w.text().equals("REC")));
            rig.check(recBack >= 0, "RECORD VIDEO on again: REC back on the OSD");

            // ---- CAMERA UPSIDE DOWN turns the picture itself
            ui.front(main);
            key(rig, KeyEvent.VK_F2); // the OSD off: the picture alone is compared
            pilot.until("the OSD off", 3000, () -> !Ui.edt(() -> BaselineWindowAccess.osdOn(video(ui))));
            Ui.pause(300);
            BufferedImage a = picture(ui);
            Ui.pause(250);
            BufferedImage a2 = picture(ui);
            double still = difference(a, a2, false);
            rig.check(!Ui.edt(() -> BaselineWindowAccess.upsideDown(video(ui))), "the picture the right way up to begin with");
            ui.click(LabSceneKit.openRow(rig, "VIDEO", "CAMERA UPSIDE DOWN"));
            LabSceneKit.closeMenus(ui);
            pilot.until("the picture turned", 3000, () -> Ui.edt(() -> BaselineWindowAccess.upsideDown(video(ui))));
            Ui.pause(400);
            BufferedImage b = picture(ui);
            double same = difference(a, b, false), turned = difference(a, b, true);
            rig.film.remark(String.format(java.util.Locale.ROOT, "CAMERA UPSIDE DOWN: the picture against the one before %.1f as it is, %.1f turned 180 degrees (two pictures 0.25 s apart: %.1f)",
                    same, turned, still));
            javax.imageio.ImageIO.write(a, "png", rig.film.dir().resolve("upright.png").toFile());
            javax.imageio.ImageIO.write(b, "png", rig.film.dir().resolve("upside-down.png").toFile());
            rig.check(turned < same, "CAMERA UPSIDE DOWN turns the picture itself: it matches the one before turned (" + String.format(java.util.Locale.ROOT, "%.1f", turned)
                    + ") better than as it was (" + String.format(java.util.Locale.ROOT, "%.1f", same) + ")");
            rig.check(LabSceneKit.settings(rig).keySet().stream().anyMatch(k -> k.toLowerCase(java.util.Locale.ROOT).contains("upside")), "and it is kept");
            ui.shot("the picture upside down");
            ui.click(LabSceneKit.openRow(rig, "VIDEO", "CAMERA UPSIDE DOWN"));
            LabSceneKit.closeMenus(ui);
            pilot.until("the picture the right way up again", 3000, () -> !Ui.edt(() -> BaselineWindowAccess.upsideDown(video(ui))));
            Ui.pause(400);
            BufferedImage c = picture(ui);
            rig.check(difference(a, c, false) < difference(a, c, true), "again: the right way up");
            key(rig, KeyEvent.VK_F2);

            // ---- BEEPER held, set up by Drone setup: the drone beeps while it is held, and stops when let go
            Component beeper = in(ui, main, "Beeper");
            int fleetAt = rig.fleetLog.size(), beepAt = rig.log().size();
            hold(ui, beeper, 1500);
            Ui.pause(1500);
            List<String> heard = rig.fleetLog.subList(fleetAt, rig.fleetLog.size()).stream().filter(l -> l.contains("beeping")).toList();
            rig.film.remark("BEEPER held 1.5 s, set up: the app's log " + logSince(rig, beepAt, "BEEPER") + "; the drone: " + heard);
            rig.check(!logSince(rig, beepAt, "BEEPER held").isEmpty(), "BEEPER held: the log says it beeps while DISARMED");
            rig.check(heard.stream().anyMatch(l -> l.contains("beeping (")), "the drone beeps while BEEPER is held: " + heard);
            rig.check(heard.stream().anyMatch(l -> l.contains("beeping stopped")), "and stops when it is let go: " + heard);
            pilot.standby();
        });
    }
}
