package de.droiddrone.pc.gui;

/**
 * One thing SETTINGS > OSD lists, places and switches (round 3): the drone's OSD elements ({@link OsdElement}) and the
 * rover's own, declared by the rover's screen parts ({@link RoverOsdItems}). Its key is what the settings file stores it
 * under ({@code osd.<key>}), so it must never change.
 */
interface OsdItem {
    String key();

    String title();

    String help();

    boolean defaultOn();

    /** Can be dragged to another place. */
    boolean movable();

    /** Can be turned off. */
    boolean hideable();

    /** Has a size of its own: small, normal, large ({@link OsdLayout#SIZE_NORMAL} and the others). */
    default boolean sized() {
        return false;
    }
}
