package de.droiddrone.pc.gui;

import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.rover.RoverOsdElement;
import de.droiddrone.pc.rover.RoverUiPart;
import de.droiddrone.rover.RoverWire;

import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The rover's movable OSD elements in the app's OSD layout system (round 3): every {@link RoverUiPart}'s
 * {@link RoverOsdElement}s as {@link OsdItem}s - listed, dragged, switched and sized in SETTINGS > OSD, saved in the
 * settings file by {@link OsdLayout} - where each is now ({@link #box}), drawn on a ground vehicle's video only
 * ({@link #paintAll}) and in the editor's preview with sample values ({@link #paintPreview}). A drone's OSD draws none.
 */
final class RoverOsdItems {
    private RoverOsdItems() {}

    /** A dial's or a light's size against its standard: small, normal, large. */
    static final double[] SIZE_FACTOR = {0.8, 1.0, 1.3};

    /** One declared element as the OSD editor and layout see it. */
    record Item(RoverOsdElement e) implements OsdItem {
        @Override
        public String key() {
            return e.key();
        }

        @Override
        public String title() {
            return e.title();
        }

        @Override
        public String help() {
            return e.help();
        }

        @Override
        public boolean defaultOn() {
            return e.defaultOn();
        }

        @Override
        public boolean movable() {
            return true;
        }

        @Override
        public boolean hideable() {
            return e.hideable(); // round 3 (G): the safety words are always on
        }

        @Override
        public boolean sized() {
            return e.sized();
        }
    }

    private static volatile List<Item> all;

    /** Every declared element, in the parts' order (found once); a key used twice or a drone's key: the later left out. */
    static List<Item> all() {
        List<Item> a = all;
        if (a == null) {
            List<RoverOsdElement> declared = new ArrayList<>();
            for (RoverUiPart p : RoverUiPart.all()) {
                try {
                    declared.addAll(p.osdElements());
                } catch (RuntimeException e) {
                    System.err.println("RoverOsdItems: " + p.getClass().getSimpleName() + " " + e); // the others still join
                }
            }
            a = make(declared);
            all = a;
        }
        return a;
    }

    /** The items for these declarations: unique keys, none of the drone's. */
    static List<Item> make(List<RoverOsdElement> declared) {
        Set<String> keys = new HashSet<>();
        for (OsdElement e : OsdElement.values()) keys.add(e.key);
        List<Item> out = new ArrayList<>();
        for (RoverOsdElement d : declared) {
            if (d == null || d.key() == null || d.key().isBlank() || d.painter() == null || !keys.add(d.key())) continue;
            out.add(new Item(d));
        }
        return List.copyOf(out);
    }

    /** The declared element with this key, or null. */
    static Item find(String key) {
        for (Item i : all()) if (i.key().equals(key)) return i;
        return null;
    }

    // ------------------------------------------------------------------ where it is

    /** At its default place and size (whether on or not). */
    static boolean standard(Item i, OsdLayout.Placement p) {
        return p != null && p.size() == OsdLayout.SIZE_NORMAL && Math.abs(p.x() - i.e().x()) < 1e-6 && Math.abs(p.y() - i.e().y()) < 1e-6;
    }

    /**
     * The element's box on this picture for its placement: at the default place and size its standard box exactly (when
     * it has one); else from the placement (x the box's left edge, centre or right edge by its third, y its top) and
     * the size, wholly inside the picture.
     */
    static Rectangle2D box(Rectangle picture, Item i, OsdLayout.Placement p) {
        RoverOsdElement e = i.e();
        Rectangle2D standard = e.standardBox() == null ? null : e.standardBox().apply(picture);
        if (standard != null && (p == null || standard(i, p))) return standard;
        if (p == null) p = OsdLayout.defaultPlacement(i);
        double base = standard != null ? standard.getHeight() : e.heightShare() * picture.height;
        double h = base * SIZE_FACTOR[Math.max(0, Math.min(2, p.size()))];
        double w = h * (e.aspect() > 0 ? e.aspect() : 1);
        if (w > picture.width) { // never wider than the picture: smaller, its shape kept
            h *= picture.width / w;
            w = picture.width;
        }
        h = Math.min(h, picture.height);
        double ax = picture.x + p.x() * picture.width, x = switch (p.align()) {
            case LEFT -> ax;
            case CENTER -> ax - w / 2;
            case RIGHT -> ax - w;
        };
        double y = picture.y + p.y() * picture.height;
        x = Math.max(picture.x, Math.min(picture.x + picture.width - w, x)); // never outside the picture
        y = Math.max(picture.y, Math.min(picture.y + picture.height - h, y));
        return new Rectangle2D.Double(x, y, w, h);
    }

    /** The layout a ground vehicle's video was last drawn with: where the elements are now. */
    private static volatile OsdLayout shown = OsdLayout.forGround(OsdLayout.defaults());

    /** Where the element with this key is now on a ground vehicle's video (null: none such, or hidden). */
    static Rectangle2D boxNow(Rectangle picture, String key) {
        return boxIn(picture, shown, key);
    }

    /** Where the element with this key is in this layout (null: none such, or hidden in it). */
    static Rectangle2D boxIn(Rectangle picture, OsdLayout l, String key) {
        Item i = find(key);
        if (i == null || l == null || !l.isOn(i)) return null;
        return box(picture, i, l.get(i));
    }

    // ------------------------------------------------------------------ drawing

    /** Every element the ground layout shows, where it puts it (VideoView, a ground vehicle's video only). */
    static void paintAll(Graphics2D g, Rectangle picture, OsdLayout ground, RoverWire.State s, FcTelemetry t, boolean fcLost) {
        if (picture == null || picture.width < 200 || picture.height < 150 || ground == null || !ground.ground()) return;
        shown = ground;
        RoverOsdElement.Context c = new RoverOsdElement.Context(RoverOsd.current, s, t, fcLost, false, MonoClock.ms(), picture);
        for (Item i : all()) {
            if (!ground.isOn(i)) continue;
            paintOne(g, i, box(picture, i, ground.get(i)), c);
        }
    }

    /** The editor's preview: every element switched on, with sample values; its box noted for picking and dragging. */
    static void paintPreview(Graphics2D g, Rectangle picture, OsdLayout l, Map<OsdItem, Rectangle2D> bounds) {
        RoverOsdElement.Context c = new RoverOsdElement.Context(null, null, null, false, true, MonoClock.ms(), picture);
        for (Item i : all()) {
            OsdLayout.Placement p = l.get(i);
            if (!p.on()) continue;
            Rectangle2D b = box(picture, i, p);
            paintOne(g, i, b, c);
            if (bounds != null) bounds.put(i, b);
        }
    }

    private static void paintOne(Graphics2D g0, Item i, Rectangle2D box, RoverOsdElement.Context c) {
        Graphics2D g = (Graphics2D) g0.create();
        try {
            i.e().painter().paint(g, box, c);
        } catch (RuntimeException e) {
            // its own problem: the rest is drawn
        } finally {
            g.dispose();
        }
    }
}
