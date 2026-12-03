package de.droiddrone.pc.rover.park;

import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;

import java.util.function.BiConsumer;
import java.util.function.Supplier;

/**
 * The parked rover's overwatch settings, for ROVER > PARKED (round 6; round 4: the pad menu is gone; the
 * menu shows these): how the next overwatch watches - HOLD (the camera stays) or SWEEP (between the saved views) -
 * SAVE VIEW and CLEAR VIEWS. The overwatch itself is started where it is for a drone (the LINK card's OVERWATCH).
 * Everything shown is read from the rover's own park entry each time (the chosen mode, the views): this keeps nothing.
 * Enabled only while the rover reports its parked part and is DISARMED. Pure: no Swing; any thread.
 * <p>For M, with the connection's DriveInput {@code drive}:
 * {@code new RoverParkControls(drive::freshState, (item, value) -> drive.sets().request(item, value, MonoClock.ms()))}.
 */
public final class RoverParkControls {
    private final Supplier<RoverWire.State> state;
    private final BiConsumer<Integer, Integer> set;

    /**
     * @param state the rover's newest state (null: none)
     * @param set   (ROVER_SET item, value) to the rover: RoverSets.request
     */
    public RoverParkControls(Supplier<RoverWire.State> state, BiConsumer<Integer, Integer> set) {
        this.state = state;
        this.set = set;
    }

    /** The park entry now; null while armed, without a state, or from a Pi without the parked part. */
    private RoverParkWire.Park park() {
        RoverWire.State s = state.get();
        if (s == null || s.has(RoverWire.FLAG_ARMED)) return null;
        return RoverParkWire.Park.decode(s.extra(RoverParkWire.EXTRA_PARK));
    }

    /** HOLD, SWEEP, SAVE VIEW enabled: a rover reporting its parked part, DISARMED. */
    public boolean enabled() {
        return park() != null;
    }

    /** The next watch SWEEPs (as the rover reports the choice); false: HOLD. */
    public boolean sweepChosen() {
        RoverParkWire.Park p = park();
        return p != null && (p.chosen() == RoverParkWire.OVERWATCH_SWEEP || p.overwatch() == RoverParkWire.OVERWATCH_SWEEP);
    }

    /** SWEEP may be chosen: two saved views or more (the rover refuses it with fewer). */
    public boolean sweepPossible() {
        RoverParkWire.Park p = park();
        return p != null && p.views() >= RoverParkWire.MIN_SWEEP_VIEWS;
    }

    /** CLEAR VIEWS enabled: views saved. */
    public boolean clearPossible() {
        RoverParkWire.Park p = park();
        return p != null && p.views() > 0;
    }

    public int views() {
        RoverParkWire.Park p = park();
        return p == null ? 0 : p.views();
    }

    /** "none saved", "3 saved", "8 saved (full)"; "" when not enabled. */
    public String viewsText() {
        RoverParkWire.Park p = park();
        if (p == null) return "";
        return p.views() == 0 ? "none saved" : p.views() + " saved" + (p.views() >= RoverParkWire.MAX_VIEWS ? " (full)" : "");
    }

    /** HOLD for the next watch. @return false: not enabled */
    public boolean hold() {
        if (!enabled()) return false;
        set.accept(RoverParkWire.SET_OVERWATCH, RoverParkWire.OVERWATCH_HOLD);
        return true;
    }

    /** SWEEP for the next watch. @return false: not enabled, or fewer than two views */
    public boolean sweep() {
        if (!sweepPossible()) return false;
        set.accept(RoverParkWire.SET_OVERWATCH, RoverParkWire.OVERWATCH_SWEEP);
        return true;
    }

    /** Where the camera looks now becomes the next saved view (up to 8; then the last is replaced). @return false: not enabled */
    public boolean saveView() {
        if (!enabled()) return false;
        set.accept(RoverParkWire.SET_SAVE_VIEW, RoverParkText.nextViewSlot(state.get()));
        return true;
    }

    /** Round 9 (R3): a watch runs on the rover now (PARKED's STOP THE WATCH). */
    public boolean watching() {
        RoverParkWire.Park p = park();
        return p != null && p.power() == RoverParkWire.Park.OVERWATCH;
    }

    /**
     * Round 9 (R3): the watch set on the rover, in its own words, for ROVER > PARKED - "STATIC", "SWEEP 3 zones x 20 s",
     * " - watching" behind it while it runs, "choosing zone 2 of 4" while zones are chosen; "" while not enabled.
     */
    public String watchText() {
        RoverParkWire.Park p = park();
        if (p == null) return "";
        if (p.choosingZones()) return "choosing zone " + p.choosing() + " of " + p.zonesAsked();
        boolean running = p.power() == RoverParkWire.Park.OVERWATCH;
        int mode = running && p.overwatch() != RoverParkWire.OVERWATCH_OFF ? p.overwatch() : p.chosen();
        String set = mode == RoverParkWire.OVERWATCH_SWEEP && p.views() > 0
                ? "SWEEP " + p.views() + (p.views() == 1 ? " zone x " : " zones x ") + (p.sweepS() >= 60 && p.sweepS() % 60 == 0 ? p.sweepS() / 60 + " min" : p.sweepS() + " s")
                : "STATIC";
        return running ? set + " - watching" : set;
    }

    /** The saved views forgotten (the rover goes back to HOLD itself). @return false: none saved, or not enabled */
    public boolean clearViews() {
        if (!clearPossible()) return false;
        set.accept(RoverParkWire.SET_CLEAR_VIEWS, 1);
        return true;
    }
}
