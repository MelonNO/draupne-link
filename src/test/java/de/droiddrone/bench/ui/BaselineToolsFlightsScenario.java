package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.gui.BaselineToolsAccess;
import de.droiddrone.pc.map.Coordinates;
import de.droiddrone.pc.map.Mercator;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.Window;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static de.droiddrone.bench.ui.BaselineToolsKit.*;

/**
 * 2026-11-30 baseline (AREA C, the tools): FLIGHTS and the clips proven still to work after main's 1.0.73 was merged
 * with the fleet work, on a made-up drone's armed flight (the bench lets made-up drones save as real ones). PREVIOUS
 * FLIGHTS: the flight listed and chosen, its figures and its strip (CLOSEST among them), its recording's first picture
 * shown; PLAY runs the clock and the picture, PAUSE holds it, the speed goes 1X 2X 4X 0.5X 1X, the bar seeks; BOOKMARK
 * and NOTE in the flight's notes file; SEARCH narrows and says when nothing is found; ON MAP draws it; FOLDER opens
 * Tracks; DELETE asks, Cancel keeps it, OK takes every file. LAST KNOWN's COPY and SHOW ON MAP; FIND DRONE's lines, its
 * COPY POSITION, COPY MGRS, the two web maps and TRACKS FOLDER. An overwatch clip on disk: MAP TOOLS > TOOLS > CLIPS
 * lists it, PLAY opens its player and its clock runs, FOLDER shows it, REMOVE hides it (its files stay).
 */
@Tag("ui")
class BaselineToolsFlightsScenario {
    /** The playing time "0:03 / 1:12" of a window. */
    private static String time(Ui ui, Window w) {
        for (JLabel l : ui.all(JLabel.class)) {
            String t = Ui.edt(() -> SwingUtilities.getWindowAncestor(l) == w ? Ui.textOf(l) : null);
            if (t != null && t.matches("\\d+:\\d\\d(:\\d\\d)? / \\d+:\\d\\d(:\\d\\d)?")) return t;
        }
        return "";
    }

    private static int seconds(String clock) {
        String now = clock.split(" / ")[0];
        int s = 0;
        for (String p : now.split(":")) s = s * 60 + Integer.parseInt(p.trim());
        return s;
    }

    @SuppressWarnings("rawtypes")
    private static JList flightList(Ui ui, Window w) {
        return ui.first(JList.class, l -> SwingUtilities.getWindowAncestor(l) == w);
    }

    private static int rows(JList<?> list) {
        return Ui.edt(() -> list.getModel().getSize());
    }

    private static Component part(Ui ui, Window w, String simpleName) {
        return ui.first(Component.class, c -> c.getClass().getSimpleName().equals(simpleName) && SwingUtilities.getWindowAncestor(c) == w);
    }

    /** Pixels of a picture that are not near black (a frame of video, not the pane's own ground). */
    private static int lit(BufferedImage img) {
        int n = 0;
        for (int y = 0; y < img.getHeight(); y += 2) {
            for (int x = 0; x < img.getWidth(); x += 2) {
                int p = img.getRGB(x, y);
                if ((p >> 16 & 255) + (p >> 8 & 255) + (p & 255) > 90) n++;
            }
        }
        return n;
    }

    private static int differing(BufferedImage a, BufferedImage b) {
        int n = 0;
        for (int y = 0; y < Math.min(a.getHeight(), b.getHeight()); y += 2) {
            for (int x = 0; x < Math.min(a.getWidth(), b.getWidth()); x += 2) {
                int p = a.getRGB(x, y), q = b.getRGB(x, y);
                if (Math.abs((p >> 16 & 255) - (q >> 16 & 255)) + Math.abs((p >> 8 & 255) - (q >> 8 & 255)) + Math.abs((p & 255) - (q & 255)) > 40) n++;
            }
        }
        return n;
    }

    private static Path notesFile(AppRig rig) {
        List<Path> n = files(rig.sandbox.tracks(), ".notes.txt");
        return n.isEmpty() ? null : n.get(0);
    }

    /**
     * One armed flight on a made-up drone, then PREVIOUS FLIGHTS with each of its buttons and fields, from the first
     * picture to DELETE.
     */
    @Test
    void previousFlightsPlaysSeeksBookmarksNotesSearchesAndDeletes() throws Exception {
        AppRig.scenario("baseline-tools-previous-flights").drones(2).run(rig -> {
            Ui ui = rig.ui;
            Pilot pilot = new Pilot(rig);
            String name = FlightsScenario.fly(rig, pilot, true);
            pilot.until("the flight's record on disk", 20_000, () -> !files(rig.sandbox.tracks(), ".record").isEmpty());
            rig.film.remark("Tracks: " + FlyScenario.names(rig.sandbox.tracks()) + "  Videos: " + FlyScenario.names(rig.sandbox.videos()));
            Window mapWindow = mapWindow(ui);
            list(ui, mapWindow, "DATA");
            ui.click(in(ui, mapWindow, "PREVIOUS FLIGHTS"));
            Window w = waitDialog(ui, "Previous flights", 10_000);
            Component play = in(ui, w, "PLAY");
            ui.until("the flight loaded (PLAY)", 30_000, play::isEnabled);
            @SuppressWarnings("rawtypes")
            JList list = flightList(ui, w);
            rig.check(rows(list) == 1 && Ui.edt(list::getSelectedIndex) == 0, "one flight listed and chosen as the window opens: " + rows(list));
            rig.check(FlightsScenario.texts(ui).stream().anyMatch(t -> t.contains(name)), "the flight carries its drone's name " + name);
            for (String heading : List.of("DURATION", "ARMED", "DISTANCE", "FURTHEST", "CLOSEST", "ALT", "SPEED", "BATT", "DIST", "MODE")) {
                rig.check(has(ui, w, heading) || ui.sees(heading), "the window shows " + heading);
            }
            List<String> says = new ArrayList<>(List.of(LabMoreScenario.saysIn(ui, w).split(" \\| ")));
            int closest = says.indexOf("CLOSEST");
            String closestValue = closest >= 0 && closest + 1 < says.size() ? says.get(closest + 1) : "";
            rig.film.remark("The window: " + String.join(" | ", says));
            rig.check(closestValue.equals("NONE") || closestValue.matches("\\d+ M"), "CLOSEST has a value for an armed flight (NONE: no other drone near): " + closestValue);
            Component video = part(ui, w, "VideoPane");
            rig.check(within(20_000, () -> lit(Ui.paint(video)) > 2000), "the flight's recording shows its first picture before PLAY: "
                    + lit(Ui.paint(video)) + " lit pixels");
            BufferedImage first = picture(rig, video, "video-first");
            ui.shot("PREVIOUS FLIGHTS: the flight chosen, its first picture");

            // ---- PLAY, PAUSE
            String t0 = time(ui, w);
            ui.click(play);
            rig.check(within(2000, () -> has(ui, w, "PAUSE")), "PLAY turns into PAUSE");
            Ui.pause(3000);
            String t1 = time(ui, w);
            BufferedImage playing = picture(rig, video, "video-playing");
            ui.shot("playing");
            rig.check(seconds(t1) >= seconds(t0) + 2, "PLAY: the clock runs (" + t0 + " -> " + t1 + ")");
            rig.check(differing(first, playing) > 200, "the picture moves on: " + differing(first, playing) + " pixels differ from the first");
            ui.click(in(ui, w, "PAUSE"));
            rig.check(within(2000, () -> has(ui, w, "PLAY")), "PAUSE turns back into PLAY");
            String held = time(ui, w);
            Ui.pause(1500);
            rig.check(held.equals(time(ui, w)), "paused, the clock stands: " + held + " / " + time(ui, w));

            // ---- the speed button goes round
            for (String[] s : new String[][]{{"1X", "2X"}, {"2X", "4X"}, {"4X", "0.5X"}, {"0.5X", "1X"}}) {
                ui.click(in(ui, w, s[0]));
                rig.check(within(1500, () -> has(ui, w, s[1])), "the speed " + s[0] + " pressed: " + s[1]);
            }

            // ---- the bar seeks
            Component bar = part(ui, w, "Timeline");
            int bw = Ui.edt(bar::getWidth), bh = Ui.edt(bar::getHeight);
            ui.clickAt(bar, bw - 12, bh * 3 / 4);
            String nearEnd = time(ui, w);
            String[] halves = nearEnd.split(" / ");
            rig.check(halves.length == 2 && seconds(halves[1] + " / x") - seconds(nearEnd) <= 2, "a click near the bar's end: the clock near the end (" + nearEnd + ")");
            ui.clickAt(bar, 9, bh * 3 / 4);
            rig.check(seconds(time(ui, w)) <= 1, "a click at its start: the clock at the start (" + time(ui, w) + ")");
            ui.shot("the bar clicked back to the start");

            // ---- BOOKMARK and NOTE: the flight's notes file
            ui.click(in(ui, w, "BOOKMARK"));
            ui.until("the bookmark's text asked", 5000, () -> ui.window("Bookmark at") != null);
            Window ask = ui.window("Bookmark at");
            ui.fill(field(ui, ask), "baseline mark");
            ui.click(in(ui, ask, "OK"));
            rig.check(within(10_000, () -> notesFile(rig) != null && read(notesFile(rig)).contains("baseline mark")),
                    "BOOKMARK: its text in the flight's notes file " + notesFile(rig));
            JTextComponent note = ui.first(JTextComponent.class, f -> f.isShowing() && f.isEditable() && SwingUtilities.getWindowAncestor(f) == w
                    && f instanceof javax.swing.JTextArea);
            ui.fill(note, "baseline note");
            rig.check(within(8000, () -> notesFile(rig) != null && read(notesFile(rig)).contains("baseline note")), "NOTE: kept in the notes file a moment after the last key");
            ui.shot("a bookmark and a note");

            // ---- SEARCH
            JTextComponent search = ui.first(JTextComponent.class, f -> f.isShowing() && f.isEditable() && SwingUtilities.getWindowAncestor(f) == w
                    && f instanceof javax.swing.JTextField);
            ui.fill(search, name.substring(0, Math.min(6, name.length())));
            rig.check(within(3000, () -> rows(list) == 1), "SEARCH with the drone's name: the flight stays");
            ui.fill(search, "zzzz");
            rig.check(within(3000, () -> rows(list) == 0 && ui.sees("No flight found.")), "SEARCH with no match: none listed, \"No flight found.\"");
            ui.shot("SEARCH that matches nothing");
            erase(ui, search, "SEARCH emptied (Ctrl+A, Backspace)");
            rig.check(within(3000, () -> Ui.edt(search::getText).isEmpty()), "SEARCH is empty: \"" + Ui.edt(search::getText) + "\"");
            rig.check(within(3000, () -> rows(list) == 1), "SEARCH emptied: the flight back");
            ui.until("the flight loaded again", 20_000, () -> in(ui, w, "PLAY").isEnabled());

            // ---- ON MAP, FOLDER
            Component bigMap = mapIn(ui, mapWindow);
            ui.click(in(ui, w, "ON MAP"));
            rig.check(within(5000, () -> BaselineToolsAccess.hasOldTrack(bigMap)), "ON MAP: the flight drawn on the map window's map");
            int opened = rig.doors.asked("open").size();
            ui.front(w);
            ui.click(in(ui, w, "FOLDER"));
            Ui.pause(800);
            List<String> doors = rig.doors.asked("open");
            List<String> asked = doors.subList(Math.min(opened, doors.size()), doors.size());
            rig.check(asked.size() == 1 && Path.of(asked.get(0)).toAbsolutePath().normalize().equals(rig.sandbox.tracks().toAbsolutePath().normalize()),
                    "FOLDER opens Tracks (through the bench's door): " + asked);

            // ---- DELETE: Cancel keeps, OK takes
            ui.front(w);
            ui.click(in(ui, w, "DELETE"));
            Window sure = waitDialog(ui, "Delete flight", 5000);
            rig.film.remark("DELETE asks: " + LabMoreScenario.saysIn(ui, sure));
            rig.check(ui.sees("Can't be undone"), "DELETE says it can't be undone");
            ui.click(in(ui, sure, "Cancel"));
            Ui.pause(600);
            rig.check(!files(rig.sandbox.tracks(), ".record").isEmpty() && rows(list) == 1, "Cancel: the flight and its files stay");
            int from = rig.log().size();
            ui.click(in(ui, w, "DELETE"));
            sure = waitDialog(ui, "Delete flight", 5000);
            ui.click(in(ui, sure, "OK"));
            rig.check(within(10_000, () -> files(rig.sandbox.tracks(), ".record").isEmpty() && files(rig.sandbox.tracks(), ".gpx").isEmpty()
                    && files(rig.sandbox.tracks(), ".notes.txt").isEmpty()), "OK: the record, the track and the notes gone: " + FlyScenario.names(rig.sandbox.tracks()));
            rig.check(files(rig.sandbox.videos(), ".mkv").isEmpty(), "and the recording: " + FlyScenario.names(rig.sandbox.videos()));
            rig.check(rig.loggedWithin("deleted.", 5000) && !logSince(rig, from, "deleted").isEmpty(), "the log says the flight was deleted");
            rig.check(within(5000, () -> rows(list) == 0 && ui.sees("No armed flights yet.")), "the list says: No armed flights yet.");
            ui.shot("the flight deleted");
            ui.closeWindow(w);
        });
    }

    /**
     * After a flight: LAST KNOWN's COPY (name, grid, time to the clipboard), SHOW ON MAP (the map there); FIND DRONE's
     * lines, COPY POSITION and COPY MGRS (said COPIED, on the clipboard, at the drone's grid), GOOGLE MAPS and
     * OPENSTREETMAP (the browser asked for that place), TRACKS FOLDER, CLOSE.
     */
    @Test
    void lastKnownAndFindDroneCopyShowAndOpen() throws Exception {
        AppRig.scenario("baseline-tools-last-known-find").drones(2).run(rig -> {
            Ui ui = rig.ui;
            Pilot pilot = new Pilot(rig);
            String name = FlightsScenario.fly(rig, pilot, true);
            Window mapWindow = mapWindow(ui);
            Component map = mapIn(ui, mapWindow);
            list(ui, mapWindow, "DATA");
            ui.click(in(ui, mapWindow, "LAST KNOWN"));
            Window w = waitDialog(ui, "Last known", 5000);
            JTable table = ui.first(JTable.class, t -> SwingUtilities.getWindowAncestor(t) == w);
            int row = Ui.edt(() -> {
                for (int r = 0; r < table.getRowCount(); r++) if (String.valueOf(table.getValueAt(r, 0)).startsWith(name)) return r;
                return -1;
            });
            rig.check(row >= 0, "LAST KNOWN lists " + name);
            if (row < 0) return;
            String grid = Ui.edt(() -> String.valueOf(table.getValueAt(row, 1)));
            double[] there = Coordinates.parse(grid);
            rig.check(there != null, "its grid reads as a place: " + grid);
            Rectangle cell = Ui.edt(() -> table.getCellRect(row, 0, true));
            ui.clickAt(table, cell.x + cell.width / 2, cell.y + cell.height / 2);
            ui.click(in(ui, w, "COPY"));
            String copied = rig.doors.lastCopied();
            rig.check(copied != null && copied.startsWith(name) && copied.contains(grid), "COPY: name and grid on the clipboard: " + copied);
            ui.click(in(ui, w, "SHOW ON MAP"));
            double[] c = Ui.edt(() -> BaselineToolsAccess.centre(map));
            rig.check(there != null && Mercator.distanceM(c[0], c[1], there[0], there[1]) < 30, "SHOW ON MAP: the map centred on its grid");
            rig.check(Ui.edt(() -> BaselineToolsAccess.zoom(map)) >= 15, "and zoomed in to 15 at least");
            ui.shot("LAST KNOWN: the drone shown on the map");
            ui.click(in(ui, w, "CLOSE"));
            ui.until("the Last known window gone", 5000, () -> !w.isShowing());

            // ---- FIND DRONE
            ui.front(mapWindow);
            ui.click(in(ui, mapWindow, "FIND DRONE"));
            ui.until("the Find drone window", 5000, () -> ui.window("Find drone") != null);
            Window find = ui.window("Find drone");
            String says = LabMoreScenario.saysIn(ui, find);
            rig.film.remark("FIND DRONE: " + says);
            rig.check(says.contains("Last position") && says.contains("MGRS") && says.contains("Track file"), "FIND DRONE says the last position, its MGRS, the track file");
            ui.shot("FIND DRONE");
            ui.click(in(ui, find, "COPY POSITION"));
            String position = rig.doors.lastCopied();
            double[] p = Coordinates.parse(String.valueOf(position));
            rig.check(p != null && there != null && Mercator.distanceM(p[0], p[1], there[0], there[1]) < 50, "COPY POSITION: lat, lon on the clipboard, at the drone: " + position);
            rig.check(within(2000, () -> has(ui, find, "COPIED")), "and the button says COPIED");
            ui.click(in(ui, find, "COPY MGRS"));
            String mgrs = rig.doors.lastCopied();
            double[] q = Coordinates.parse(String.valueOf(mgrs));
            rig.check(q != null && p != null && Mercator.distanceM(p[0], p[1], q[0], q[1]) < 5, "COPY MGRS: the same place as MGRS: " + mgrs);
            int browsed = rig.doors.asked("browse").size();
            ui.click(in(ui, find, "GOOGLE MAPS"));
            ui.click(in(ui, find, "OPENSTREETMAP"));
            List<String> web = rig.doors.asked("browse").subList(browsed, rig.doors.asked("browse").size());
            String lat = p == null ? "?" : String.format(Locale.ROOT, "%.6f", p[0]);
            rig.check(web.size() == 2 && web.get(0).startsWith("https://www.google.com/maps?q=" + lat) && web.get(1).startsWith("https://www.openstreetmap.org/?mlat=" + lat),
                    "GOOGLE MAPS and OPENSTREETMAP ask the browser for the drone's place: " + web);
            int opened = rig.doors.asked("open").size();
            ui.click(in(ui, find, "TRACKS FOLDER"));
            List<String> folders = rig.doors.asked("open").subList(opened, rig.doors.asked("open").size());
            rig.check(folders.size() == 1 && Path.of(folders.get(0)).toAbsolutePath().normalize().equals(rig.sandbox.tracks().toAbsolutePath().normalize()),
                    "TRACKS FOLDER opens Tracks: " + folders);
            ui.click(in(ui, find, "CLOSE"));
            ui.until("FIND DRONE closed", 5000, () -> !find.isShowing());
        });
    }

    /**
     * The clip's pre-roll pictures: 500 ms each, so 16 are an 8 s clip. 2026-12-01 (fin-ui): with three it lasted
     * 1.5 s and had ended before its clock was first read ("1 s / 1 s" both times).
     */
    private static final int CLIP_PICTURES = 16;

    /** A clip as overwatch leaves one: its .properties and the pictures of its pre-roll. */
    private static void clipOnDisk(Path folder, long startedAt) throws Exception {
        Files.createDirectories(folder);
        String id = de.droiddrone.pc.overwatch.ClipIndex.baseId(startedAt);
        String props = "startedAt=" + startedAt + "\nendedAt=" + (startedAt + CLIP_PICTURES * 500L) + "\nlat=60.8669\nlon=11.7381\nheadingDeg=90\naltM=30\n";
        Files.writeString(folder.resolve(id + ".properties"), props, StandardCharsets.UTF_8);
        for (int i = 0; i < CLIP_PICTURES; i++) {
            BufferedImage img = new BufferedImage(320, 180, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = img.createGraphics();
            g.setColor(new Color(40 + 12 * i, 120, 200 - 10 * i));
            g.fillRect(0, 0, 320, 180);
            g.setColor(Color.WHITE);
            g.fillRect(10 + 18 * i, 60, 30, 30);
            g.dispose();
            ImageIO.write(img, "jpg", folder.resolve(String.format(Locale.ROOT, "%s-pre-%02d.jpg", id, i)).toFile());
        }
    }

    /**
     * The clip player's clock "3 s / 8 s" (OverwatchPanel.length: seconds under a minute, m:ss above): {now, length} in
     * seconds; null while it shows none.
     */
    private static int[] clipClock(Ui ui, Window w) {
        for (JLabel l : ui.all(JLabel.class)) {
            String t = Ui.edt(() -> SwingUtilities.getWindowAncestor(l) == w ? Ui.textOf(l) : null);
            if (t == null) continue;
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+(?::\\d\\d){0,2})( s)? / (\\d+(?::\\d\\d){0,2})( s)?").matcher(t);
            if (m.matches()) return new int[]{seconds(m.group(1)), seconds(m.group(3))};
        }
        return null;
    }

    /**
     * An overwatch clip of MobileOscar on disk before the start: MAP TOOLS > TOOLS > CLIPS lists it ("1 clip"); PLAY
     * opens its player, its clock runs over the pictures; FOLDER shows its file in Explorer (asked of the bench's door);
     * REMOVE takes it off the list, its files stay; CLIPS again folds the list.
     */
    @Test
    void anOverwatchClipIsListedPlayedShownAndRemoved() throws Exception {
        long startedAt = System.currentTimeMillis() - 3_600_000;
        AppRig.scenario("baseline-tools-clips").drones(0)
                .before(user -> clipOnDisk(user.documents().resolve("Overwatch").resolve("MobileOscar"), startedAt)).run(rig -> {
                    Ui ui = rig.ui;
                    Path folder = rig.sandbox.documents().resolve("Overwatch").resolve("MobileOscar");
                    Window mapWindow = mapWindow(ui);
                    list(ui, mapWindow, "TOOLS");
                    ui.click(in(ui, mapWindow, "CLIPS"));
                    rig.check(within(5000, () -> ui.sees("1 clip")), "CLIPS lists the clip on disk: " + ui.texts().stream().filter(t -> t.contains("clip")).toList());
                    rig.check(!ui.sees("No clips yet"), "and does not say there are none");
                    ui.shot("CLIPS: the clip listed");
                    ui.click(in(ui, mapWindow, "PLAY"));
                    ui.until("the clip's player", 10_000, () -> ui.window("Clip MobileOscar") != null);
                    Window player = ui.window("Clip MobileOscar");
                    int[] c0 = clipClock(ui, player);
                    Ui.pause(2500);
                    int[] c1 = clipClock(ui, player);
                    ui.shot("the clip playing");
                    String said = (c0 == null ? "none" : c0[0] + " of " + c0[1] + " s") + " -> " + (c1 == null ? "none" : c1[0] + " of " + c1[1] + " s");
                    rig.film.remark("The player: " + LabMoreScenario.saysIn(ui, player) + " (" + said + ")");
                    rig.check(c1 != null && c1[1] >= CLIP_PICTURES / 2 - 1, "the player knows the clip's length (" + CLIP_PICTURES / 2 + " s of pictures): " + said);
                    rig.check(c1 != null && c1[0] >= (c0 == null ? 0 : c0[0]) + 1, "PLAY: the clip's clock runs (" + said + ")");
                    ui.closeWindow(player);
                    ui.until("the player closed", 5000, () -> !player.isShowing());
                    int started = rig.doors.asked("start").size();
                    ui.front(mapWindow);
                    ui.click(in(ui, mapWindow, "FOLDER"));
                    Ui.pause(600);
                    List<String> shown = rig.doors.asked("start").subList(started, rig.doors.asked("start").size());
                    List<String> opened = rig.doors.asked("open");
                    rig.check(shown.stream().anyMatch(s -> s.contains("explorer") && s.contains("MobileOscar")) || opened.stream().anyMatch(s -> s.contains("MobileOscar")),
                            "FOLDER shows the clip's files (Explorer asked of the bench's door): " + shown + " " + opened);
                    ui.click(in(ui, mapWindow, "REMOVE"));
                    rig.check(within(5000, () -> !ui.sees("1 clip")), "REMOVE: the clip off the list");
                    rig.check(files(folder, ".properties").size() == 1 && files(folder, ".jpg").size() == CLIP_PICTURES, "its files stay: " + FlyScenario.names(folder));
                    rig.check(read(folder.resolve("hidden.txt")).contains(de.droiddrone.pc.overwatch.ClipIndex.baseId(startedAt)), "hidden.txt names it");
                    ui.shot("the clip removed from the list");
                    ui.click(in(ui, mapWindow, "CLIPS"));
                    rig.check(within(3000, () -> !has(ui, mapWindow, "PLAY")), "CLIPS again folds the list");
                });
    }
}
