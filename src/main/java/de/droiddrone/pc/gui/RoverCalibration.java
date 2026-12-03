package de.droiddrone.pc.gui;

import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.JoystickService;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverSettings;

import javax.swing.JOptionPane;
import java.awt.Component;
import java.awt.Window;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Round 3 (the pilot, 2 Dec: "when calibrate is pressed, the user must get a option for rovers or drones"): CALIBRATE
 * asks DRONE or ROVER first - the connected vehicle's kind chosen beforehand, with no link an Xbox-style pad's ROVER.
 * DRONE is the controller calibration as it was ({@code MainWindow.calibrate}, untouched; refused while connected, as
 * before). ROVER is the rover's own ({@link RoverControlsDialog}, which the rover panel's CONTROLS opened before):
 * <ul>
 *   <li>connected to a rover: on that connection's driving, with every rule of the review (LEARN only on the rover
 *       known disarmed, no controller's frames while it learns, every control seen safe before it counts, a switch
 *       learnt the way it is held); the window ends with its connection, and the same connection gets the same window;</li>
 *   <li>no link: this PC's radio read directly - nothing receives sticks; LEARN refused as soon as a link is up, and
 *       the window closes then;</li>
 *   <li>connected to a drone: refused (its radio flies the drone).</li>
 * </ul>
 * Window thread only.
 */
final class RoverCalibration {
    enum Kind { DRONE, ROVER }

    static final Object[] CHOICES = {"DRONE", "ROVER"};
    static final String DRONE_LINKED = "Connected: end the link first. No sticks may reach the drone while calibrating.";
    static final String DRONE_NOT_ROVER = "Connected to a drone: end the link first. Its radio flies it while you calibrate.";

    private RoverControlsDialog open;

    /** What CALIBRATE offers first: the connected vehicle's kind; with no link, ROVER for a pad, DRONE for a radio. */
    static Kind preselect(boolean connected, boolean connectedIsRover, String controllerName) {
        if (connected) return connectedIsRover ? Kind.ROVER : Kind.DRONE;
        return PadView.looksLikePad(controllerName) ? Kind.ROVER : Kind.DRONE;
    }

    /** DRONE or ROVER, the preselected one first (null: closed). */
    static Kind ask(Component near, Kind preselected) {
        Kind p = preselected == null ? Kind.DRONE : preselected;
        int a = Dialogs.option(near, "Calibrate the controller for a drone or for a rover?", "Calibrate", JOptionPane.DEFAULT_OPTION,
                JOptionPane.QUESTION_MESSAGE, null, CHOICES, CHOICES[p.ordinal()]);
        return a == 0 ? Kind.DRONE : a == 1 ? Kind.ROVER : null;
    }

    /**
     * CALIBRATE: asks, then the drone's calibration or the rover's window.
     * @param rover     the connected rover's driving (null: none)
     * @param connected a link is up now (asked again while the window is open)
     */
    void choose(Window owner, BooleanSupplier connected, RoverDriving rover, JoystickService service, RoverSettings settings,
                Runnable droneCalibration) {
        RoverControlsDialog d = prepare(owner, connected, rover, service, settings, droneCalibration);
        if (d == null) return;
        d.setVisible(true);
        d.toFront();
    }

    /** {@link #choose} up to the window it would show (null: none - the drone's ran, refused or closed); tests stop here. */
    RoverControlsDialog prepare(Window owner, BooleanSupplier connected, RoverDriving rover, JoystickService service, RoverSettings settings,
                                Runnable droneCalibration) {
        JoystickService.Snapshot snap = service == null ? null : service.getSnapshot();
        String controller = snap == null || snap.selected() == null ? null : snap.selected().name();
        boolean linked = connected.getAsBoolean();
        warmAhead(); // while DRONE or ROVER is asked (the TX16S is in both windows)
        Kind k = ask(owner, preselect(linked, rover != null, controller));
        if (k == null) return null;
        if (k == Kind.DRONE) {
            if (linked) Dialogs.message(owner, DRONE_LINKED, "Calibrate", JOptionPane.WARNING_MESSAGE);
            else droneCalibration.run();
            return null;
        }
        if (linked && rover == null) {
            Dialogs.message(owner, DRONE_NOT_ROVER, "Calibrate", JOptionPane.WARNING_MESSAGE);
            return null;
        }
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
