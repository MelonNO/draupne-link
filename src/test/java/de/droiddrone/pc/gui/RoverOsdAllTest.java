package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.PadMenu;
import de.droiddrone.rover.RoverCamWire;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 3: every rover OSD element drawn together, as VideoView draws them - G's lights (with LOCKED), words (every
 * warning and a refusal) and hold ring, the pad menu open, L's instruments and REC / PHOTO / zoom lights, N's health
 * and parked lines, I's self-driving approval, the link-loss banner, THROTTLE BLOCKED - at 1280x720 and 1920x1080: no
 * two elements' boxes overlap, none in the picture's middle third, all inside it. Each element is drawn alone and its
 * painted regions found; the pictures go to round3\\shots\\all-osd-*.png when that folder is there.
 */
class RoverOsdAllTest {
    static final int OFF = RoverWire.POS_OFF, ON = RoverWire.POS_ON;

    static RoverWire.State state() {
        RoverWire.State s = new RoverWire.State();
        s.flags = RoverWire.FLAG_FC_LINK | RoverWire.FLAG_LOCKED | RoverWire.FLAG_THROTTLE_BLOCKED | RoverWire.FLAG_GIMBAL;
        for (int i = 0; i < RoverWire.AUX_COUNT; i++) s.aux[i] = ON;
        s.piTempC = 52;
        s.zoomX10 = 30;
        RoverDriveWire.State d = new RoverDriveWire.State();
        d.phase = RoverDriveWire.PHASE_WAITING;
        d.waitS = 30;
        d.leftS = 21;
        s.extras.put(RoverDriveWire.EXTRA_ID, d.encode());
        s.extras.put(RoverParkWire.EXTRA_HEALTH, new RoverParkWire.Health(RoverParkWire.Health.UNDER_VOLTAGE, 9000, 10, 900, 100).encode());
        s.extras.put(RoverParkWire.EXTRA_ROUTER, new RoverParkWire.Router(RoverParkWire.Router.READ_OK, -60, -97, -10, 5, 4,
                "op", 3, 10, 20).encode());
        return s;
    }

    /** Each element, drawn alone. */
    static Map<String, Consumer<Graphics2D>> elements(Rectangle p) {
        RoverWire.State s = state();
        Map<String, Consumer<Graphics2D>> m = new LinkedHashMap<>();
        m.put("G lights", g -> RoverDriveOsd.paintLights(g, p, s, false, 0));
        m.put("G words", g -> RoverDriveOsd.paintText(g, p, List.of(new RoverDriveOsd.Line("PAD", Theme.TEXT),
                new RoverDriveOsd.Line("THROTTLE BLOCKED", Theme.BAD), new RoverDriveOsd.Line("THROTTLE 40 %", Theme.TEXT), new RoverDriveOsd.Line("HAND 12 km/h", RoverDriveOsd.AMBER),
                new RoverDriveOsd.Line("SELF 6 km/h", RoverDriveOsd.AMBER), new RoverDriveOsd.Line("DRIVE BACK 30 s", RoverDriveOsd.AMBER),
                new RoverDriveOsd.Line("BATTERY CRITICAL", Theme.BAD), new RoverDriveOsd.Line("TILT", Theme.BAD),
                new RoverDriveOsd.Line("NO GPS", Theme.WARN), new RoverDriveOsd.Line("ARM refused: centre steering", Theme.BAD))));
        m.put("G hold ring", g -> RoverDriveOsd.paintHold(g, p, new DriveInput.Hold("UNLOCK", 0.6f)));
        m.put("G LOCKED", g -> RoverDriveOsd.paintLocked(g, p));
        m.put("G pad menu", g -> RoverOsd.paintMenu(g, p, RoverMenuShots.VIEW));
        m.put("link-loss banner", g -> RoverOsd.paintBanner(g, p, s));
        m.put("VideoView's old rover line (empty now)", g -> VideoView.paintRoverLine(g, p, s));
        m.put("N health line", g -> RoverOsd.paintHealth(g, p, s));
        m.put("N parked line", g -> RoverParkUi.paintLine(g, p, "watching, sweeping 2 of 4 \u00B7 1 alert, 3 views saved"));
        m.put("L instruments", g -> RoverInstruments.paint(g, p, new RoverInstruments.Values(40, 90, 12, -6),
                de.droiddrone.pc.rover.cam.RoverCamView.tilt()));
        RoverCamWire.State cam = new RoverCamWire.State();
        cam.flags = RoverCamWire.FLAG_RECORDING;
        cam.recordS = 75;
        m.put("L REC / PHOTO / zoom", g -> RoverCamUi.paintLights(g, p, cam, new de.droiddrone.pc.rover.cam.RoverCamControl.Flash(true, 3),
                null, 30));
        m.put("I status lines", g -> RoverAutoOsd.paintLinesIn(g, RoverDriveElements.autoStatusBox(p), List.of(
                new RoverAutoOsd.Line("ROUTE 3 OF 7 - 120 m", false), new RoverAutoOsd.Line("HOME: no position", true)),
                Math.max(11f, p.height / 38f)));
        m.put("I approval", g -> {
            Graphics2D r = (Graphics2D) g.create();
            r.translate(p.x, p.y);
            RoverAutoOsd.paint(r, p.width, p.height, List.of(), new RoverAutoOsd.Approval("HOME", List.<String[]>of(
                    new String[]{"WAY", "its own track back"}, new String[]{"SPEED", "6 km/h"},
                    new String[]{"DIFFS, GEAR", "as they are"}), null, 0.4));
            r.dispose();
        });
        return m;
    }

    /** The painted regions of an element (8-connected cells of `cell` px with any paint), as boxes. */
    static List<Rectangle> regions(BufferedImage img, int cell) {
        int cw = (img.getWidth() + cell - 1) / cell, ch = (img.getHeight() + cell - 1) / cell;
        boolean[][] on = new boolean[cw][ch];
        for (int x = 0; x < img.getWidth(); x++)
            for (int y = 0; y < img.getHeight(); y++) if ((img.getRGB(x, y) >>> 24) > 16) on[x / cell][y / cell] = true;
        boolean[][] seen = new boolean[cw][ch];
        List<Rectangle> out = new ArrayList<>();
        for (int i = 0; i < cw; i++)
            for (int j = 0; j < ch; j++) {
                if (!on[i][j] || seen[i][j]) continue;
                int x0 = i, y0 = j, x1 = i, y1 = j;
                java.util.ArrayDeque<int[]> q = new java.util.ArrayDeque<>();
                q.add(new int[]{i, j});
                seen[i][j] = true;
                while (!q.isEmpty()) {
                    int[] c = q.poll();
                    x0 = Math.min(x0, c[0]);
                    y0 = Math.min(y0, c[1]);
                    x1 = Math.max(x1, c[0]);
                    y1 = Math.max(y1, c[1]);
                    for (int dx = -1; dx <= 1; dx++)
                        for (int dy = -1; dy <= 1; dy++) {
                            int a = c[0] + dx, b = c[1] + dy;
                            if (a >= 0 && b >= 0 && a < cw && b < ch && on[a][b] && !seen[a][b]) {
                                seen[a][b] = true;
                                q.add(new int[]{a, b});
                            }
                        }
                }
                out.add(new Rectangle(x0 * cell, y0 * cell, (x1 - x0 + 1) * cell, (y1 - y0 + 1) * cell));
            }
        return out;
    }

    @Test
    void everythingTogetherNothingOverlaps() throws Exception {
        List<String> problems = new ArrayList<>();
        for (int[] size : new int[][]{{1280, 720}, {1920, 1080}}) {
            int w = size[0], h = size[1];
            Rectangle p = new Rectangle(0, 0, w, h);
            Rectangle middle = new Rectangle(w / 3, h / 3, w / 3, h / 3);
            Map<String, List<Rectangle>> boxes = new LinkedHashMap<>();
            BufferedImage all = RoverMenuShots.picture(w, h, false), busy = RoverMenuShots.picture(w, h, true);
            for (Map.Entry<String, Consumer<Graphics2D>> e : elements(p).entrySet()) {
                BufferedImage alone = new BufferedImage(w + 40, h + 40, BufferedImage.TYPE_INT_ARGB); // a margin: outside shows
                Graphics2D g = alone.createGraphics();
                g.translate(20, 20);
                e.getValue().accept(g);
                g.dispose();
                List<Rectangle> r = new ArrayList<>();
                for (Rectangle b : regions(alone, 4)) {
                    b.translate(-20, -20);
                    r.add(b);
                }
                if (!e.getKey().startsWith("VideoView")) assertFalse(r.isEmpty(), e.getKey() + " drew nothing");
                boxes.put(e.getKey(), r);
                for (BufferedImage target : new BufferedImage[]{all, busy}) {
                    Graphics2D t = target.createGraphics();
                    e.getValue().accept(t);
                    t.dispose();
                }
            }
            for (Map.Entry<String, List<Rectangle>> e : boxes.entrySet()) {
                for (Rectangle b : e.getValue()) {
                    if (!p.contains(b)) problems.add(w + ": " + e.getKey() + " outside the picture " + b);
                    if (b.intersects(middle)) problems.add(w + ": " + e.getKey() + " in the middle third " + b);
                }
            }
            List<String> names = new ArrayList<>(boxes.keySet());
            for (int i = 0; i < names.size(); i++)
                for (int j = i + 1; j < names.size(); j++)
                    for (Rectangle a : boxes.get(names.get(i)))
                        for (Rectangle b : boxes.get(names.get(j)))
                            if (a.intersects(b)) problems.add(w + ": " + names.get(i) + " " + a + " overlaps " + names.get(j) + " " + b);
            File dir = new File(System.getenv().getOrDefault("LOCALAPPDATA", ""), "DraupneRover/round3/shots");
            if (dir.isDirectory()) {
                javax.imageio.ImageIO.write(all, "png", new File(dir, "all-osd-" + w + "-grey.png"));
                javax.imageio.ImageIO.write(busy, "png", new File(dir, "all-osd-" + w + "-busy.png"));
            }
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }
}
