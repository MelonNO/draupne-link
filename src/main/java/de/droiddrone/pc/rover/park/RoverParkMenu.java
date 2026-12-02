package de.droiddrone.pc.rover.park;

import de.droiddrone.pc.rover.PadMenu;
import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;

import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

/**
 * The parked rover's items in the pad menu (round 3: no row under the video - the pad's D-pad-left menu instead), under
 * PARKED, enabled only while the rover is DISARMED and reports its parked part:
 * <ul>
 * <li>OVERWATCH - HOLD or SWEEP (D-pad left / right): how the overwatch watches. The overwatch itself is started where it
 * is for a drone (the LINK card's OVERWATCH). SWEEP needs two saved views; with fewer the value says so.</li>
 * <li>SAVE VIEW (A): where the camera looks now becomes the next saved view (up to 8; then the last is replaced).</li>
 * <li>CLEAR VIEWS (A): the saved views forgotten (only with views saved).</li>
 * </ul>
 * Each press goes to the rover as a ROVER_SET item through the caller's sender (RoverSets.request). What the items show
 * is read from the rover's own park entry each time (the chosen mode, the views): the menu keeps nothing. Pure: no Swing.
 */
public final class RoverParkMenu {
    public static final String PARKED = "PARKED", OVERWATCH = "OVERWATCH", SAVE_VIEW = "SAVE VIEW", CLEAR_VIEWS = "CLEAR VIEWS";

    private final Supplier<RoverWire.State> state;
    private final BiConsumer<Integer, Integer> set;

    /**
     * @param state the rover's newest state (null: none)
     * @param set   (ROVER_SET item, value) to the rover
     */
    public RoverParkMenu(Supplier<RoverWire.State> state, BiConsumer<Integer, Integer> set) {
        this.state = state;
        this.set = set;
    }

    /** The rover's park entry now, null while armed, without a state or from a Pi without the parked part. */
    private RoverParkWire.Park park() {
        RoverWire.State s = state.get();
        if (s == null || s.has(RoverWire.FLAG_ARMED)) return null;
        return RoverParkWire.Park.decode(s.extra(RoverParkWire.EXTRA_PARK));
    }

    private static boolean sweepChosen(RoverParkWire.Park p) {
        return p.chosen() == RoverParkWire.OVERWATCH_SWEEP || p.overwatch() == RoverParkWire.OVERWATCH_SWEEP;
    }

    /** The three items, in their order. */
    public List<PadMenu.Item> items() {
        return List.of(overwatch(), saveView(), clearViews());
    }

    PadMenu.Item overwatch() {
        return new Item(OVERWATCH) {
            @Override
            public String value() {
                RoverParkWire.Park p = park();
                if (p == null) return "";
                boolean canSweep = p.views() >= RoverParkWire.MIN_SWEEP_VIEWS;
                return sweepChosen(p) && canSweep ? "SWEEP" : canSweep ? "HOLD" : "HOLD (SWEEP: 2 views)";
            }

            @Override
            public boolean left() {
                RoverParkWire.Park p = park();
                if (p == null || !sweepChosen(p)) return false;
                set.accept(RoverParkWire.SET_OVERWATCH, RoverParkWire.OVERWATCH_HOLD);
                return true;
            }

            @Override
            public boolean right() {
                RoverParkWire.Park p = park();
                if (p == null || sweepChosen(p) || p.views() < RoverParkWire.MIN_SWEEP_VIEWS) return false;
                set.accept(RoverParkWire.SET_OVERWATCH, RoverParkWire.OVERWATCH_SWEEP);
                return true;
            }
        };
    }

    PadMenu.Item saveView() {
        return new Item(SAVE_VIEW) {
            @Override
            public String value() {
                RoverParkWire.Park p = park();
                if (p == null) return "";
                return p.views() == 0 ? "none saved" : p.views() + " saved" + (p.views() >= RoverParkWire.MAX_VIEWS ? " (full)" : "");
            }

            @Override
            public void act() {
                if (park() == null) return;
                set.accept(RoverParkWire.SET_SAVE_VIEW, RoverParkText.nextViewSlot(state.get()));
            }
        };
    }

    PadMenu.Item clearViews() {
        return new Item(CLEAR_VIEWS) {
            @Override
            public String value() {
                return "";
            }

            @Override
            public boolean enabled() {
                RoverParkWire.Park p = park();
                return p != null && p.views() > 0;
            }

            @Override
            public void act() {
                if (enabled()) set.accept(RoverParkWire.SET_CLEAR_VIEWS, 1); // the Pi falls back to HOLD itself
            }
        };
    }

    /** An item under PARKED, enabled while the rover stands disarmed with its parked part. */
    private abstract class Item implements PadMenu.Item {
        private final String label;

        Item(String label) {
            this.label = label;
        }

        @Override
        public String section() {
            return PARKED;
        }

        @Override
        public String label() {
            return label;
        }

        @Override
        public boolean enabled() {
            return park() != null;
        }
    }
}
