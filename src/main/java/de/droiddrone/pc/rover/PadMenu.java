package de.droiddrone.pc.rover;

import java.util.List;

/**
 * Round 4: the pad menu is GONE (the pilot: "Remove the menu when pressing right on the dpad"). What is left is its
 * items' list: each screen part's settings (camera, parked, HOME - RoverUiPart.menuItems), collected per connection
 * for TOOLS > Rover settings to show; nothing on the pad opens, moves through or draws them any more.
 */
public final class PadMenu {
    /** One setting (as the menu had it). */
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

    private final List<Item> items = new java.util.concurrent.CopyOnWriteArrayList<>();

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

    /** Never open any more (round 4): kept for the parts that ask it until they are changed. */
    public boolean isOpen() {
        return false;
    }
}
