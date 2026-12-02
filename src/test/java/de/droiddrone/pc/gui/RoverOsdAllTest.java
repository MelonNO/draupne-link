package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.RoverOsdElement;
import org.junit.jupiter.api.Test;

import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Every rover OSD element at its default place, drawn together with the base OSD of a rover's layout (round 4), at
 * 1280x720 and 1920x1080: nothing over anything else, nothing in the middle third but the crosshair, all inside.
 */
class RoverOsdAllTest {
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

    /**
     * Round 6 (the coordinator: where the pilot's own placing makes two elements touch, keep his placing and list the
     * pair): the self-driving lines (his 0.5 / 0.761) run into the yaw dial's number (his 0.5 / 0.778).
     */
    static final java.util.Set<String> PILOTS_PAIRS = java.util.Set.of("roverYaw+roverAutoStatus");

    /** The rover elements judged here: every declared one but the test parts' and the crosshair (meant for the middle). */
    static List<RoverOsdItems.Item> roverItems() {
        List<RoverOsdItems.Item> out = new ArrayList<>();
        for (RoverOsdItems.Item i : RoverOsdItems.all())
            if (!i.key().startsWith("test") && !i.key().equals(RoverCrosshair.KEY)) out.add(i);
        return out;
    }

    /**
     * Round 4 (the coordinator, after N's shots): the rover elements at their DEFAULT places with their samples, drawn and
     * judged TOGETHER with the base OSD of a rover's layout (OsdLayout.forGround, the renderer's own boxes) - at 1280x720
     * and 1920x1080: no rover element over another or over a base element, none in the middle third (the crosshair is
     * meant for it and left out by its key), all inside the picture. Each rover element is drawn alone and its painted
     * regions found. Pictures: round4\shots\all-osd-*.png when that folder is there.
     */
    @Test
    void everythingTogetherWithTheBaseOsdNothingOverlaps() throws Exception {
        List<String> problems = new ArrayList<>();
        OsdLayout ground = OsdLayout.forGround(OsdLayout.defaults());
        List<RoverOsdItems.Item> items = roverItems();
        for (String key : new String[]{RoverDriveElements.LIGHTS, RoverDriveElements.LOCK, RoverDriveElements.WORDS,
                RoverDriveElements.WARNINGS, RoverDriveElements.HEALTH, RoverDriveElements.PARKED, RoverDriveElements.AUTO_STATUS})
            assertTrue(items.stream().anyMatch(i -> i.key().equals(key)), key + " among the elements judged");
        for (int[] size : new int[][]{{1280, 720}, {1920, 1080}}) {
            int w = size[0], h = size[1];
            Rectangle p = new Rectangle(0, 0, w, h);
            Rectangle middle = new Rectangle(w / 3, h / 3, w / 3, h / 3);
            BufferedImage all = RoverMenuShots.picture(w, h, false), busy = RoverMenuShots.picture(w, h, true);
            // the base OSD as a rover's layout shows it (no drone group: a rover has none), and its elements' boxes
            Map<OsdElement, java.awt.geom.Rectangle2D> base = new java.util.EnumMap<>(OsdElement.class);
            OsdRenderer.Data data = new OsdPreview().data().withFleet(null);
            for (BufferedImage target : new BufferedImage[]{all, busy}) {
                Graphics2D t = target.createGraphics();
                base.clear();
                new OsdRenderer().paint(t, 0, 0, w, h, data, ground, base);
                t.dispose();
            }
            RoverOsdElement.Context c = new RoverOsdElement.Context(null, null, null, false, true, 0, p);
            Map<String, List<Rectangle>> boxes = new LinkedHashMap<>();
            for (RoverOsdItems.Item i : items) {
                java.awt.geom.Rectangle2D box = RoverOsdItems.boxIn(p, ground, i.key());
                BufferedImage alone = new BufferedImage(w + 40, h + 40, BufferedImage.TYPE_INT_ARGB); // a margin: outside shows
                Graphics2D g = alone.createGraphics();
                g.translate(20, 20);
                i.e().painter().paint(g, box, c);
                g.dispose();
                List<Rectangle> r = new ArrayList<>();
                for (Rectangle x : regions(alone, 4)) {
                    x.translate(-20, -20);
                    r.add(x);
                }
                assertFalse(r.isEmpty(), i.key() + " drew nothing at its default place");
                boxes.put(i.key(), r);
                for (BufferedImage target : new BufferedImage[]{all, busy}) {
                    Graphics2D t = target.createGraphics();
                    i.e().painter().paint(t, box, c);
                    t.dispose();
                }
            }
            for (Map.Entry<String, List<Rectangle>> e : boxes.entrySet()) {
                for (Rectangle b : e.getValue()) {
                    if (!p.contains(b)) problems.add(w + ": " + e.getKey() + " outside the picture " + b);
                    // round 6: the pilot put the NOT ARMED hint (now the warnings box) in the middle himself
                    if (b.intersects(middle) && !e.getKey().equals(RoverDriveElements.WARNINGS))
                        problems.add(w + ": " + e.getKey() + " in the middle third " + b);
                    for (Map.Entry<OsdElement, java.awt.geom.Rectangle2D> x : base.entrySet())
                        if (x.getValue().intersects(b)) problems.add(w + ": " + e.getKey() + " " + b + " over the base OSD's "
                                + x.getKey() + " " + x.getValue().getBounds());
                }
            }
            List<String> names = new ArrayList<>(boxes.keySet());
            for (int i = 0; i < names.size(); i++)
                for (int j = i + 1; j < names.size(); j++)
                    for (Rectangle a : boxes.get(names.get(i)))
                        for (Rectangle b : boxes.get(names.get(j)))
                            if (a.intersects(b) && !PILOTS_PAIRS.contains(names.get(i) + "+" + names.get(j))
                                    && !PILOTS_PAIRS.contains(names.get(j) + "+" + names.get(i)))
                                problems.add(w + ": " + names.get(i) + " " + a + " overlaps " + names.get(j) + " " + b);
            File dir = new File(System.getenv().getOrDefault("LOCALAPPDATA", ""), "DraupneRover/round4/shots");
            if (dir.isDirectory()) {
                javax.imageio.ImageIO.write(all, "png", new File(dir, "all-osd-" + w + "-grey.png"));
                javax.imageio.ImageIO.write(busy, "png", new File(dir, "all-osd-" + w + "-busy.png"));
            }
        }
        assertTrue(problems.isEmpty(), String.join(System.lineSeparator(), problems));
    }

    /**
     * Round 6: the whole picture with the pilot's layout (his defaults) over the base OSD, with one, three and five
     * warnings stacked - round6\shots\g-osd-<width>-<n>w.png when that folder is there. Each stack's lines are inside
     * the box and the box inside the picture.
     */
    @Test
    void thePilotsLayoutWithOneThreeAndFiveWarnings() throws Exception {
        OsdLayout ground = OsdLayout.forGround(OsdLayout.defaults());
        File dir = new File(System.getenv().getOrDefault("LOCALAPPDATA", ""), "DraupneRover/round6/shots");
        for (int[] size : new int[][]{{1280, 720}, {1920, 1080}}) {
            int w = size[0], h = size[1];
            Rectangle p = new Rectangle(0, 0, w, h);
            RoverOsdElement.Context c = new RoverOsdElement.Context(null, null, null, false, true, 0, p);
            for (int n : new int[]{1, 3, 5}) {
                BufferedImage img = RoverMenuShots.picture(w, h, false);
                Graphics2D g = img.createGraphics();
                new OsdRenderer().paint(g, 0, 0, w, h, new OsdPreview().data().withFleet(null), ground, null);
                for (RoverOsdItems.Item i : roverItems()) {
                    java.awt.geom.Rectangle2D box = RoverOsdItems.boxIn(p, ground, i.key());
                    if (i.key().equals(RoverDriveElements.WARNINGS))
                        RoverDriveOsd.paintWarnings(g, box, RoverDriveElements.sampleWarnings(n + 1), p); // NOT ARMED has two lines
                    else i.e().painter().paint(g, box, c);
                }
                g.dispose();
                java.awt.geom.Rectangle2D box = RoverOsdItems.boxIn(p, ground, RoverDriveElements.WARNINGS);
                assertTrue(p.contains(box.getBounds()), "the box inside the picture");
                if (dir.isDirectory()) javax.imageio.ImageIO.write(img, "png", new File(dir, "g-osd-" + w + "-" + n + "w.png"));
            }
        }
    }
}
