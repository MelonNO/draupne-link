package de.droiddrone.pc.rover.park;

import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;

/**
 * The parked rover's items in the pad menu (round 3: no row under the video - the pad's D-pad-left menu instead),
 * shown only while the rover is DISARMED and reports its parked part:
 * <ul>
 * <li>OVERWATCH - HOLD or SWEEP (left / right): how the overwatch watches (the overwatch itself is the LINK card's
 * OVERWATCH, as for a drone). SWEEP needs two saved views; with fewer it stays HOLD and says so.</li>
 * <li>SAVE VIEW (A): where the camera looks now becomes the next saved view (up to 8).</li>
 * <li>CLEAR VIEWS (A): the saved views forgotten.</li>
 * </ul>
 * Each press goes to the rover as a ROVER_SET item through the caller's sender (RoverSets.request); what the menu shows
 * is read from the rover's own park entry (the chosen mode, the views), so the menu keeps nothing. Pure: no Swing; the
 * pad menu (builder G's) shows {@link #items} and calls {@link Item#left}, {@link Item#right}, {@link Item#act}.
 */
public final class RoverParkMenu {
    /** One menu row: its words, its value (may be empty), and what left / right / A do. */
    public interface Item {
        String label();

        String value();

        /** D-pad left / right; false: nothing to change here. */
        default boolean left() {
            return false;
        }

        default boolean right() {
            return false;
        }

        /** A; false: nothing to do. */
        default boolean act() {
            return false;
        }
    }

    public static final String OVERWATCH = "OVERWATCH", SAVE_VIEW = "SAVE VIEW", CLEAR_VIEWS = "CLEAR VIEWS";

    private final BiConsumer<Integer, Integer> set;

    /** @param set (ROVER_SET item, value) to the rover */
    public RoverParkMenu(BiConsumer<Integer, Integer> set) {
        this.set = set;
    }

    /** The items now: none while armed, none from a Pi without the parked part, none without a state. */
    public List<Item> items(RoverWire.State s) {
        List<Item> l = new ArrayList<>();
        RoverParkWire.Park p = s == null ? null : RoverParkWire.Park.decode(s.extra(RoverParkWire.EXTRA_PARK));
        if (p == null || s.has(RoverWire.FLAG_ARMED)) return l;
        boolean sweepChosen = p.chosen() == RoverParkWire.OVERWATCH_SWEEP || p.overwatch() == RoverParkWire.OVERWATCH_SWEEP;
        boolean canSweep = p.views() >= RoverParkWire.MIN_SWEEP_VIEWS;
        l.add(new Item() {
            @Override
            public String label() {
                return OVERWATCH;
            }

            @Override
            public String value() {
                return sweepChosen && canSweep ? "SWEEP" : canSweep ? "HOLD" : "HOLD (SWEEP: save 2 views)";
            }

            @Override
            public boolean left() {
                if (!sweepChosen) return false;
                set.accept(RoverParkWire.SET_OVERWATCH, RoverParkWire.OVERWATCH_HOLD);
                return true;
            }

            @Override
            public boolean right() {
                if (sweepChosen || !canSweep) return false;
                set.accept(RoverParkWire.SET_OVERWATCH, RoverParkWire.OVERWATCH_SWEEP);
                return true;
            }
        });
        boolean full = p.views() >= RoverParkWire.MAX_VIEWS;
        l.add(new Item() {
            @Override
            public String label() {
                return SAVE_VIEW;
            }

            @Override
            public String value() {
                return p.views() == 0 ? "none saved" : p.views() + " saved" + (full ? " (full: replaces the last)" : "");
            }

            @Override
            public boolean act() {
                set.accept(RoverParkWire.SET_SAVE_VIEW, RoverParkText.nextViewSlot(s));
                return true;
            }
        });
        if (p.views() > 0) {
            l.add(new Item() {
                @Override
                public String label() {
                    return CLEAR_VIEWS;
                }

                @Override
                public String value() {
                    return "";
                }

                @Override
                public boolean act() {
                    set.accept(RoverParkWire.SET_CLEAR_VIEWS, 1); // the Pi falls back to HOLD itself
                    return true;
                }
            });
        }
        return l;
    }

}
