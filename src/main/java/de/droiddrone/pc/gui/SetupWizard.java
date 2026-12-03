package de.droiddrone.pc.gui;

import de.droiddrone.pc.gui.WizardDialog.Page;

import javax.swing.JComponent;
import javax.swing.JPanel;
import java.util.List;
import java.util.Map;

/**
 * The first-time setup: PC, drone, radio, phone, connection. Whatever this PC can do itself it does (Tailscale,
 * firewall, power plan, Betaflight settings, serving the phone app, finding the phone), and finished steps are
 * skipped, so the pilot reads and clicks as little as possible. It uses the connection method in the settings
 * (Tailscale unless changed in PC setup). Opens by itself on the very first start; SETUP &rarr; First-time setup
 * opens it again. FINISH plays the finale, and the first time round offers the tour of the window.
 */
final class SetupWizard {
    static final String DONE_KEY = "setup.done";
    /** Set on the very first start, when the wizard opens by itself; it never opens by itself again. */
    static final String OFFERED_KEY = "setup.offered";

    private SetupWizard() {
    }

    /** I-005: SETUP's row for it - "Not finished" until FINISH was pressed once (CLOSE before the end left no sign). */
    static String menuLine(boolean finishedOnce) {
        return finishedOnce ? "Everything, step by step" : "Not finished";
    }

    static boolean finishedOnce(de.droiddrone.pc.PcConfig config) {
        return "true".equalsIgnoreCase(config.getString(DONE_KEY));
    }

    static void open(MainWindow main) {
        open(main, firstTimePages(PcSetupWizard.pages(main), DroneSetup.pages(main), PhoneGuideWizard.pages(main), new WelcomePage(true)), null);
    }

    /**
     * Round 6 (builder I, the pilot: "Make sure the first time setup has set selector of what type of vehicle is to be
     * used. the same selector as the set up a new vehicle"): the first-time setup begins with VehicleSetupChooser's
     * ROVER / DRONE (a drone: ARDUPILOT / BETAFLIGHT); BETAFLIGHT is the setup as before, ARDUPILOT has the ArduPilot
     * guide's steps in the drone's place, ROVER the rover guide's (no phone part: the rover is its own device).
     */
    static void choose(MainWindow main) {
        VehicleSetupChooser.open(main, () -> {
            RoverSetupPages.State st = new RoverSetupPages.State();
            open(main, roverFirstTimePages(PcSetupWizard.pages(main), RoverSetupPages.pages(st), new WelcomePage(false)), st::close);
        }, () -> {
            ArduSetupPages.State st = new ArduSetupPages.State();
            st.radioFrom(main.config());
            st.save = main::save;
            open(main, firstTimePages(PcSetupWizard.pages(main), ArduSetupPages.pages(st), PhoneGuideWizard.pages(main), new WelcomePage(true)), st::close);
        }, () -> open(main));
    }

    /** A rover's first-time setup: the welcome, this PC (the rover guide calibrates its own controls), the rover. */
    static List<Page> roverFirstTimePages(List<Page> pc, List<Page> rover, Page welcome) {
        List<Page> pages = new java.util.ArrayList<>();
        pages.add(welcome);
        for (Page p : pc) if (!(p instanceof PcSetupWizard.RadioPage)) pages.add(p.in("THIS PC"));
        for (Page p : rover) pages.add(p.in("ROVER"));
        return pages;
    }

    private static void open(MainWindow main, List<Page> pages, Runnable closed) {
        boolean firstTime = !"true".equalsIgnoreCase(main.config().getString(DONE_KEY));
        boolean[] finished = {false};
        new WizardDialog(main, "DRAUPNE Link setup", pages, () -> {
            // it covered every part: PC, drone and phone setup count as done too
            main.save(Map.of(DONE_KEY, "true", "setup.pcDone", "true", "setup.droneDone", "true", "setup.phoneDone", "true"));
            main.logLine("Setup finished.");
            finished[0] = true;
        }).setVisible(true);
        if (closed != null) closed.run();
        main.reloadSettings();
        if (finished[0]) SetupFinale.play(main, firstTime ? () -> Tour.offer(main) : null);
    }

    /**
     * The first-time setup: every step of PC, drone and phone setup - their own lists, so none is left out - in the
     * order a new pilot needs them: this PC, the drone, the radio, the phone, the first
     * connection. The radio after the drone: its calibration names each switch after what Drone setup put on it.
     */
    static List<Page> firstTimePages(List<Page> pc, List<Page> drone, List<Page> phone, Page welcome) {
        List<Page> pages = new java.util.ArrayList<>();
        List<Page> radio = new java.util.ArrayList<>();
        pages.add(welcome);
        for (Page p : pc) { // this PC's steps together; the radio after the drone
            if (p instanceof PcSetupWizard.RadioPage) radio.add(p.in("RADIO"));
            else pages.add(p.in("THIS PC"));
        }
        for (Page p : drone) pages.add(p.in("DRONE"));
        pages.addAll(radio);
        for (Page p : phone) pages.add(p.in(p instanceof PhoneGuideWizard.ConnectPage ? "CONNECT" : "DEVICE"));
        return pages;
    }

    private static final class WelcomePage extends Page {
        private final boolean drone;

        WelcomePage(boolean drone) {
            this.drone = drone;
        }

        @Override
        String title() {
            return drone ? "Fly your drone over 5G and mobile" : "Drive your rover over 5G and mobile";
        }

        @Override
        String hint() {
            return "The PC does what it can. You do the rest.";
        }

        @Override
        JComponent build() {
            JPanel col = WizardDialog.column();
            WizardDialog.addRow(col, WizardDialog.subheading("Have ready"));
            WizardDialog.addRow(col, WizardDialog.paragraph(drone
                    ? "&bull; Radio + USB cable<br>"
                            + "&bull; Drone, battery + USB data cable<br>"
                            + "&bull; Android phone with mobile data + USB cable to the drone"
                    : "&bull; Radio or game pad<br>"
                            + "&bull; Rover, battery + USB data cable to its Pixhawk<br>"
                            + "&bull; Its Raspberry Pi, memory card and router"));
            WizardDialog.addRow(col, WizardDialog.paragraph(
                    drone ? "<b style='color:" + Theme.BAD_HEX + "'>Propellers OFF</b> during setup."
                            : "<b style='color:" + Theme.BAD_HEX + "'>Wheels OFF the ground</b> during setup."));
            return col;
        }
    }
}
