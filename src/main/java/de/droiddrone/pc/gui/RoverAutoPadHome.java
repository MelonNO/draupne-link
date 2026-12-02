package de.droiddrone.pc.gui;

import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.rover.auto.AutoCheck;
import de.droiddrone.pc.rover.auto.RoverAuto;

import java.util.function.LongSupplier;

/**
 * HOME from the pad menu (rover round 3): the pad menu's HOME item (armed only) opens an approval on the OSD - where to
 * (where it was armed, the home point, or the way it came: D-pad left / right), the distance, the speed, the diffs and
 * gear as the rover says them, or why not - and only A held {@link #HOLD_MS} starts it (judged again then, as the box's
 * GO); B cancels; {@link #IDLE_MS} without a press closes it. A refusal (the PC's or the Pi's) is said on the OSD in plain
 * words. Window thread only (the pad's events come to it there).
 */
final class RoverAutoPadHome {
    /** A held this long starts it. */
    static final long HOLD_MS = 1000;
    /** Open this long without a press: closed. */
    static final long IDLE_MS = 15_000;

    private final RoverAutoUi ui;
    private final LongSupplier clock;
    private boolean open;
    private long aDownAt = -1, lastPressAt;
    private RoverAuto.Plan shown;
    /** The pad menu is open (its B closes it: the approval with it), and the pad's A held now; null: not bound. */
    private java.util.function.BooleanSupplier menuOpen, aHeld;

    /** The pad's side (RoverAutoUiPart): the menu's open state and A's. */
    void bind(java.util.function.BooleanSupplier menuOpen, java.util.function.BooleanSupplier aHeld) {
        this.menuOpen = menuOpen;
        this.aHeld = aHeld;
    }

    RoverAutoPadHome(RoverAutoUi ui) {
        this(ui, MonoClock::ms);
    }

    RoverAutoPadHome(RoverAutoUi ui, LongSupplier clock) {
        this.ui = ui;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ the pad menu's item

    /** The item's word in the pad menu. */
    String itemWord() {
        return "HOME";
    }

    /** Offered: a rover flown here, armed (never anything self-driving to a disarmed one). */
    boolean itemEnabled() {
        return ui.ground() && ui.armed();
    }

    /** Why not, for the greyed item; null: offered. */
    String itemWhyNot() {
        if (!ui.ground()) return "no rover";
        return ui.armed() ? null : "arm first";
    }

    /** A on the item: the approval on the OSD (nothing is sent). False: not offered now. */
    boolean openApproval() {
        if (!itemEnabled()) {
            ui.osdSay(AutoCheck.ARM_FIRST);
            return false;
        }
        open = true;
        aDownAt = -1;
        lastPressAt = clock.getAsLong();
        shown = ui.homePlan();
        return true;
    }

    // ------------------------------------------------------------------ while the approval is shown

    /** The approval is on the OSD: the pad's A, B and D-pad are its own. */
    boolean isOpen() {
        return open;
    }

    /** A pressed (down) or let go (up). Held HOLD_MS: started (see tick). */
    void a(boolean down) {
        if (!open) return;
        long now = clock.getAsLong();
        lastPressAt = now;
        aDownAt = down ? (aDownAt < 0 ? now : aDownAt) : -1;
    }

    /** B: cancelled, nothing sent. */
    void b() {
        if (!open) return;
        close();
    }

    /** D-pad left / right: the next way home (where armed, my point if set, the way it came). */
    void change(int dir) {
        if (!open) return;
        lastPressAt = clock.getAsLong();
        RoverAutoUi.HomeWay[] ways = RoverAutoUi.HomeWay.values();
        RoverAutoUi.HomeWay w = ui.homeWay();
        for (int i = 0; i < ways.length; i++) {
            w = ways[Math.floorMod(w.ordinal() + (dir < 0 ? -1 : 1), ways.length)];
            if (w != RoverAutoUi.HomeWay.POINT || ui.auto().homePoint() != null) break;
        }
        ui.setHomeWay(w);
        shown = ui.homePlan();
    }

    /** How far A's hold has come, 0..1 (the OSD's bar); 0: not held. */
    double holdShare() {
        if (!open || aDownAt < 0) return 0;
        return Math.min(1, (clock.getAsLong() - aDownAt) / (double) HOLD_MS);
    }

    /** The plan shown now; null: closed. */
    RoverAuto.Plan shown() {
        return open ? shown : null;
    }

    /** The way home shown, in words. */
    String wayWord() {
        return switch (ui.homeWay()) {
            case POINT -> "MY HOME POINT";
            case TRACK -> "THE WAY IT CAME";
            default -> "WHERE IT WAS ARMED";
        };
    }

    /** A few times a second: the plan looked at again; A held long enough - started; idle - closed; disarmed - closed. */
    void tick() {
        if (!open) return;
        long now = clock.getAsLong();
        if (!ui.ground() || !ui.armed()) { // disarmed (or gone) meanwhile: nothing self-driving is offered
            close();
            ui.osdSay(AutoCheck.ARM_FIRST);
            return;
        }
        if (menuOpen != null && !menuOpen.getAsBoolean()) { // B (or the menu's own timeout) closed the pad menu: cancelled
            close();
            return;
        }
        if (aDownAt >= 0 && aHeld != null && !aHeld.getAsBoolean()) aDownAt = -1; // let go before 1 s: nothing
        shown = ui.homePlan();
        if (aDownAt >= 0 && now - aDownAt >= HOLD_MS) {
            aDownAt = -1;
            String why = ui.auto().start(shown); // judged again now; the only way it starts
            if (why != null) ui.osdSay("HOME: " + why);
            close();
            return;
        }
        if (now - lastPressAt > IDLE_MS) close();
    }

    private void close() {
        open = false;
        aDownAt = -1;
        shown = null;
    }
}
