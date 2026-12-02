package de.droiddrone.pc.rover;

import java.util.ArrayList;
import java.util.List;

/**
 * The pad menu (round 3, B): the quick settings on the OSD, worked from the pad. D-pad left opens it; B, D-pad left
 * again (on an item with nothing to turn left) or {@link #TIMEOUT_MS} without a press close it. Inside: D-pad up /
 * down moves, D-pad left / right changes the item's value, A acts. While it is open, A / B / X / Y and the D-pad are
 * the menu's only - they switch no diff, gear, lights, mode, photo or look back ({@link #takes}); sticks, triggers,
 * Menu and View stay live. Each owner adds its own items ({@link #add}); a disabled item is shown grey and skipped.
 * <p>
 * Threads: {@link #poll} on the joystick thread; the items' calls from there too (they ask the rover through
 * RoverSets, which is thread-safe); the OSD reads {@link #view} on the window's thread.
 */
public final class PadMenu {
    /** Shut by itself after this long without a press. */
    public static final long TIMEOUT_MS = 10_000;

    /** One line of the menu. */
    public interface Item {
        /** The heading it sits under (DRIVING, CAMERA, PARKED ...). */
        String section();

        String label();

        /** The value as shown ("40 %", "ON", ""); read for every frame drawn. */
        String value();

        /** Shown and selectable now (a parked item only while disarmed ...). */
        default boolean enabled() {
            return true;
        }

        /** D-pad left: the value one step down. @return false: nothing to turn (D-pad left then closes the menu) */
        default boolean left() {
            return false;
        }

        /** D-pad right: one step up. @return false: nothing to turn */
        default boolean right() {
            return false;
        }

        /** A: do it. */
        default void act() {
        }
    }

    /** What the OSD draws: the items in order, the selected one, open or not. */
    public record View(boolean open, List<Line> lines, int selected) {}

    /** One drawn line: its section (the heading goes before the first of a section), label, value, enabled. */
    public record Line(String section, String label, String value, boolean enabled) {}

    private final List<Item> items = new java.util.concurrent.CopyOnWriteArrayList<>();
    private volatile boolean open;
    private volatile int selected;
    private volatile long lastPressAt;
    private boolean[] last = new boolean[PadState.BUTTONS];

    /** Adds an item at the end of its section (a new section goes at the end). */
    public void add(Item item) {
        if (item == null) return;
        int at = -1;
        for (int i = 0; i < items.size(); i++) if (items.get(i).section().equals(item.section())) at = i;
        if (at < 0) items.add(item);
        else items.add(at + 1, item);
    }

    public List<Item> items() {
        return List.copyOf(items);
    }

    public boolean isOpen() {
        return open;
    }

    /** The selected item (null: none enabled). */
    public Item selectedItem() {
        int i = selected;
        return i >= 0 && i < items.size() ? items.get(i) : null;
    }

    public void open(long now) {
        open = true;
        lastPressAt = now;
        if (selectedItem() == null || !selectedItem().enabled()) selected = next(-1, 1);
    }

    public void close() {
        open = false;
    }

    /**
     * One poll of the pad (its raw state; null: no pad). @return true when the menu takes the face buttons and the D-pad
     * this poll (it is open, or was just opened or closed by them) - the caller then gives them to nothing else.
     */
    public boolean poll(PadState s, long now) {
        boolean[] b = new boolean[PadState.BUTTONS];
        if (s != null) for (int i = 0; i < b.length; i++) b[i] = s.button(i);
        boolean[] was = last;
        last = b;
        if (s == null) {
            boolean wasOpen = open;
            open = false; // the pad gone: the menu with it
            return wasOpen;
        }
        boolean wasOpen = open;
        if (open && now - lastPressAt > TIMEOUT_MS) open = false;
        if (!open) {
            if (pressed(b, was, PadState.DPAD_LEFT)) {
                open(now);
                return true;
            }
            return wasOpen; // a timeout this poll: its buttons still the menu's
        }
        boolean any = false;
        for (int i = 0; i < b.length; i++) any |= b[i] && !was[i];
        if (any) lastPressAt = now;
        if (pressed(b, was, PadState.B)) {
            open = false;
            return true;
        }
        if (pressed(b, was, PadState.DPAD_UP)) selected = next(selected, -1);
        if (pressed(b, was, PadState.DPAD_DOWN)) selected = next(selected, 1);
        Item it = selectedItem();
        if (it != null && it.enabled()) {
            if (pressed(b, was, PadState.DPAD_LEFT) && !it.left()) open = false;
            if (pressed(b, was, PadState.DPAD_RIGHT)) it.right();
            if (pressed(b, was, PadState.A)) it.act();
        } else if (pressed(b, was, PadState.DPAD_LEFT)) {
            open = false;
        }
        return true;
    }

    /** The buttons the open menu keeps from everything else. */
    public static boolean takes(int button) {
        return button == PadState.A || button == PadState.B || button == PadState.X || button == PadState.Y
                || button == PadState.DPAD_UP || button == PadState.DPAD_DOWN || button == PadState.DPAD_LEFT
                || button == PadState.DPAD_RIGHT;
    }

    /** The next enabled item from i in this direction (wrapping); -1 when none is enabled. */
    private int next(int i, int dir) {
        int n = items.size();
        for (int k = 1; k <= n; k++) {
            int j = Math.floorMod(i + dir * k, n);
            if (items.get(j).enabled()) return j;
        }
        return -1;
    }

    private static boolean pressed(boolean[] b, boolean[] was, int i) {
        return b[i] && !was[i];
    }

    /** For the OSD. */
    public View view() {
        List<Line> lines = new ArrayList<>();
        for (Item it : items) {
            String v;
            try {
                v = it.value();
            } catch (RuntimeException e) {
                v = "?";
            }
            lines.add(new Line(it.section(), it.label(), v == null ? "" : v, it.enabled()));
        }
        Item sel = selectedItem();
        return new View(open, lines, sel == null || !sel.enabled() ? -1 : selected);
    }

    // ------------------------------------------------------------------ the keyboard's way in (KEYS: M, arrows, Enter)

    /** M: open or close. */
    public void toggle(long now) {
        if (open) close();
        else open(now);
    }

    /** Arrows and Enter while open (KEYS). @return true if the menu took it */
    public boolean key(int dir, long now) {
        if (!open) return false;
        lastPressAt = now;
        Item it = selectedItem();
        switch (dir) {
            case -2 -> selected = next(selected, -1); // up
            case 2 -> selected = next(selected, 1); // down
            case -1 -> {
                if (it != null && it.enabled() && !it.left()) open = false;
            }
            case 1 -> {
                if (it != null && it.enabled()) it.right();
            }
            case 0 -> {
                if (it != null && it.enabled()) it.act();
            }
            default -> {
                return false;
            }
        }
        return true;
    }
}
