package de.droiddrone.pc.gui;

import de.droiddrone.pc.fleet.Fleet;
import de.droiddrone.pc.rover.demo.DemoRovers;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.virt.VirtualArduRover;
import de.droiddrone.rover.pi.virt.VirtualRover;

import javax.swing.AbstractButton;
import javax.swing.JComponent;
import java.awt.Component;
import java.awt.Container;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Rover work (K): the tour's rover steps - a virtual rover of the tour's own (DemoRovers: the real Pi program on
 * loopback, a made-up Pixhawk and camera) in the tour's fleet, and the steps that walk the pilot through it with the
 * window's own controls: pick it, PILOT, UNLOCK, ARM, drive, STOP, the switches, the camera, DISCONNECT. The rover's
 * buttons are found in the rover panel by their words, so the panel itself is not changed for the tour.
 */
final class TourRover implements AutoCloseable {
    static final String FEATURE = "rovers";

    private final MainWindow main;
    private final Supplier<Fleet> fleet;
    private DemoRovers rovers;
    private boolean tried;

    TourRover(MainWindow main, Supplier<Fleet> fleet) {
        this.main = main;
        this.fleet = fleet;
    }

    /** The tour's rover up in the tour's fleet (once; Swing thread); false when there is no fleet or it can't start. */
    boolean start() {
        if (rovers != null) return true;
        if (tried) return false;
        tried = true;
        Fleet f = fleet.get();
        if (f == null) return false;
        try {
            double[] at = de.droiddrone.pc.fleet.FleetLayout.launch();
            rovers = new DemoRovers(f, at[0], at[1], 1, true, 0, line -> main.logLine("Tour: " + line));
            main.tourHost().begin(rovers.names());
            main.tourScanNames();
            return true;
        } catch (java.io.IOException | RuntimeException e) {
            main.logLine("Tour: the rover didn't start: " + e.getMessage());
            return false;
        }
    }

    boolean started() {
        return rovers != null && rovers.running();
    }

    /** The tour's rover's name, or null. */
    String name() {
        DemoRovers r = rovers;
        return r == null || r.names().isEmpty() ? null : r.names().get(0);
    }

    private VirtualRover rover() {
        String n = name();
        return n == null ? null : rovers.rover(n);
    }

    boolean unlocked() {
        VirtualRover r = rover();
        return r != null && !r.state().has(RoverWire.FLAG_LOCKED);
    }

    boolean armed() {
        VirtualRover r = rover();
        return r != null && r.fc().snapshot().armed();
    }

    boolean stopped() {
        VirtualRover r = rover();
        if (r == null) return false;
        VirtualArduRover.Snapshot s = r.fc().snapshot();
        return s.mode() == RoverRules.MODE_HOLD && Math.abs(s.speedMs()) < 0.1;
    }

    /** The tour's rover gone: off this PC's lists now; its traces go with the tour's at the end. */
    @Override
    public void close() {
        DemoRovers r = rovers;
        rovers = null;
        if (r == null) return;
        List<String> names = r.names();
        r.close();
        main.tourHost().forget(names);
    }

    // ------------------------------------------------------------------ the steps

    /** Stands for the rover's name in the first step's text until it is up. */
    static final String ROVER = "the tour's rover";

    /**
     * The rover steps, after the spectator's (they use the main window's PHONE list and PILOT UAV as the drone steps
     * do): pick, pilot, UNLOCK, ARM, drive, STOP, the switches, the camera, DISCONNECT. The first starts the rover; all
     * are skipped without it.
     */
    List<Tour.Step> steps() {
        BooleanSupplier none = () -> !started();
        Tour.Step pick = new Tour.Step("ROVERS", "Rovers drive here too. Pick " + ROVER + ", a virtual one.", main::tourPhoneCombo)
                .needsShowcase().skip(() -> !start()).live(main::tourPhoneCombo)
                .waitFor(() -> name() != null && name().equalsIgnoreCase(main.tourChosenPhone()), "Pick it", true).of(FEATURE);
        pick.before(() -> {
            if (name() != null) pick.text = pick.text.replace(ROVER, name());
        });
        return List.of(pick,
                new Tour.Step(de.droiddrone.pc.Words.connectButton(true), "Connects and drives it. Press it.", main::tourConnectButton).skip(none)
                        .waitFor(() -> main.tourFlying(name()), "Press it", true).of(FEATURE),
                new Tour.Step("UNLOCK", "A rover starts LOCKED: nothing can move it. Press UNLOCK.", lockButton()).skip(none)
                        .waitFor(this::unlocked, "Press UNLOCK", true).of(FEATURE),
                new Tour.Step("ARM", "Pad: hold Menu 1 s, triggers released, stick centred. A radio: its ARM switch.",
                        main::tourRoverPanel).skip(none).of(FEATURE),
                new Tour.Step("DRIVE", "GO drives. Right trigger forward, left back, left stick steers. LIMIT caps the throttle.",
                        panelButton("GO")).skip(none).of(FEATURE),
                new Tour.Step("STOP", "Holds it where it is. Pad: View; held 2 s: DISARM. Press STOP.", panelButton("STOP"))
                        .skip(none).press().of(FEATURE),
                new Tour.Step("SWITCHES", "Diffs, gear and lights, as the rover reports them. Diffs and gear move only when "
                        + "almost stopped.", panelButton("FRONT DIFF")).extra(panelButton("LIGHTS")).skip(none).of(FEATURE),
                new Tour.Step("ROVER CAMERA", "Right stick aims it, LB / RB zoom. LOOK FORWARD centres it.", main::tourVideo)
                        .extra(panelButton("LOOK FORWARD")).live(main::tourVideo).skip(none).of(FEATURE),
                new Tour.Step("DISCONNECT", "Ends the link. Press it.", main::tourConnectButton).skip(none)
                        .waitFor(() -> !main.tourConnected(), "Press it", true).of(FEATURE));
    }

    /** UNLOCK, or LOCK once it is unlocked. */
    private Supplier<JComponent> lockButton() {
        return () -> {
            JComponent b = button(main.tourRoverPanel(), "UNLOCK");
            return b != null ? b : button(main.tourRoverPanel(), "LOCK");
        };
    }

    // ------------------------------------------------------------------ the rover panel's controls, by their words

    /** The first button in c whose words start with this (UNLOCK, STOP, GO, FRONT DIFF ...), or null. */
    static JComponent button(Component c, String startsWith) {
        if (c instanceof AbstractButton b && b.getText() != null && b.getText().toUpperCase(java.util.Locale.ROOT).startsWith(startsWith)) return b;
        if (c instanceof Container k) {
            for (Component x : k.getComponents()) {
                JComponent found = button(x, startsWith);
                if (found != null) return found;
            }
        }
        return null;
    }

    private Supplier<JComponent> panelButton(String words) {
        return () -> button(main.tourRoverPanel(), words);
    }
}
