package de.droiddrone.pc.gui;

import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.JoystickService;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverSettings;

import java.awt.Window;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * The rover's controller calibration window and its lifetime. Round 3 (the pilot, 2 Dec) made CALIBRATE ask DRONE or
 * ROVER first; round 10 (the pilot: "create an item called 'set up the controller' ... the option to calibrate for
 * rovers or drones") replaced that question by the two buttons of SETUP > Set up the controller - CALIBRATE FOR A DRONE
 * is {@code MainWindow.calibrate} as before, CALIBRATE FOR A ROVER is {@link #openRover}: the rover's own window
 * ({@link RoverControlsDialog}):
 * <ul>
 *   <li>connected to a rover: on that connection's driving, with every rule of the review (LEARN only on the rover
 *       known disarmed, no controller's frames while it learns, every control seen safe before it counts, a switch
 *       learnt the way it is held); the window ends with its connection, and the same connection gets the same window;</li>
 *   <li>no link: this PC's radio read directly - nothing receives sticks; LEARN refused as soon as a link is up, and
 *       the window closes then;</li>
 *   <li>connected to a drone: refused (its radio flies the drone; the screen says why).</li>
 * </ul>
 * Window thread only.
 */
final class RoverCalibration {
    static final String DRONE_NOT_ROVER = "Connected to a drone: end the link first. Its radio flies it while you calibrate.";

    private RoverControlsDialog open;

    /**
     * CALIBRATE FOR A ROVER: the rover's window, shown.
     * @param rover     the connected rover's driving (null: none)
     * @param connected a link is up now (asked again while the window is open)
     */
    RoverControlsDialog openRover(Window owner, BooleanSupplier connected, RoverDriving rover, JoystickService service, RoverSettings settings) {
        RoverControlsDialog d = roverWindow(owner, connected, rover, service, settings);
        if (d != null) {
            d.setVisible(true);
            d.toFront();
        }
        return d;
    }

    /** {@link #openRover} up to the window it would show (null: refused - a drone's link); tests stop here. */
    RoverControlsDialog roverWindow(Window owner, BooleanSupplier connected, RoverDriving rover, JoystickService service, RoverSettings settings) {
        if (connected.getAsBoolean() && rover == null) return null;
        return dialogFor(owner, rover, () -> standalone(settings, service == null ? () -> null : service::getSnapshot, connected));
    }

    /**
     * Round 7 night (the walk and builder S1's runs: opening a calibration held the window reading its 3D models): the
     * pad's and the TX16S's models read on their render threads, once, ahead of the window that shows them - when a rover
     * is connected, when CALIBRATE asks DRONE or ROVER, when the ROVER menu opens. Returns at once.
     */
    static void readAhead() {
        PadRender.preload();
        ControllerRender.preload();
    }

    /**
     * As {@link #readAhead}, and one picture of each rendered on its render thread, once (the walk: the pad's first
     * picture came 0.7 s after the click - a render's first run is slow): when a calibration is about to be asked for,
     * the ROVER menu open or CALIBRATE's question. Not at a connect (no burst on every core while the link comes up).
     */
    static void warmAhead() {
        PadRender.warm();
        ControllerRender.warm();
    }

    /** The ROVER window for this connection's driving - the same one while it lives - or, d null, one with no link. */
    RoverControlsDialog dialogFor(Window owner, RoverDriving d, Supplier<RoverControlsDialog.Source> noLink) {
        if (open != null && open.isDisplayable() && open.driving() == d) return open;
        close();
        open = d != null ? new RoverControlsDialog(owner, d) : new RoverControlsDialog(owner, noLink.get(), null);
        return open;
    }

    /**
     * Review R4-6: the window never outlives its connection - another connection or none closes a connected one's; a
     * link coming up closes one opened with no link.
     */
    void follow(RoverDriving d, boolean connected) {
        if (d != null && d.port().isGroundVehicle()) readAhead(); // a rover connected: before CALIBRATION... asks for them
        RoverControlsDialog c = open;
        if (c == null) return;
        if (!c.isDisplayable()) {
            open = null;
            return;
        }
        if (c.driving() != d || c.driving() == null && connected) close();
    }

    void close() {
        RoverControlsDialog c = open;
        open = null;
        if (c != null) {
            c.dispose();
            c.endLearning(); // at once: its windowClosed comes later, on the window thread's next turn
        }
    }

    /** The window open now (tests). */
    RoverControlsDialog open() {
        return open;
    }

    /**
     * No link: the radio read straight from the joystick list (its selected device, when it is no pad), the pad's picture
     * from it when it is one. LEARN refused once a link is up; nothing else to stop - no vehicle gets sticks.
     */
    static RoverControlsDialog.Source standalone(RoverSettings settings, Supplier<JoystickService.Snapshot> snapshot, BooleanSupplier connected) {
        return new RoverControlsDialog.Source() {
            private JoystickService.Snapshot snap() {
                return snapshot.get();
            }

            public RoverSettings settings() {
                return settings;
            }

            public Joystick.State radioState() {
                JoystickService.Snapshot s = snap();
                return s == null || s.selected() == null || PadView.looksLikePad(s.selected().name()) ? null : s.state();
            }

            public Joystick.Info radioDevice() {
                JoystickService.Snapshot s = snap();
                return s == null || s.selected() == null || PadView.looksLikePad(s.selected().name()) ? null : s.selected();
            }

            public String learnRefused() {
                return connected.getAsBoolean() ? "end the link first (no sticks may reach a vehicle while learning)" : null;
            }

            public void learning(boolean on) {
                // no link: nothing receives sticks
            }

            public PadState padState() {
                JoystickService.Snapshot s = snap();
                return s == null || s.selected() == null || !PadView.looksLikePad(s.selected().name()) ? null : PadView.fromRaw(s.state());
            }

            public Joystick.Info padDevice() { // round 10: the pad's layout is kept under its name and id
                JoystickService.Snapshot s = snap();
                return s == null || s.selected() == null || !PadView.looksLikePad(s.selected().name()) ? null : s.selected();
            }
        };
    }
}
