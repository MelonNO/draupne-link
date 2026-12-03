package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import javax.swing.JComponent;
import javax.swing.JPanel;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover round 6, section 8 (the pilot: "Make sure the first time setup has set selector of what type of vehicle is to
 * be used. the same selector as the set up a new vehicle"): the first-time setup begins with ROVER / DRONE; a rover's
 * has the welcome, this PC's steps but the radio (the rover guide calibrates its own controls) and every step of the
 * rover guide, and no phone part.
 */
class SetupWizardVehicleTest {
    static final class Stub extends WizardDialog.Page {
        private final String name;

        Stub(String name) {
            this.name = name;
        }

        @Override
        String title() {
            return name;
        }

        @Override
        String hint() {
            return "";
        }

        @Override
        JComponent build() {
            return new JPanel();
        }
    }

    @Test
    void aRoversFirstTimeSetupIsThisPcThenEveryRoverStep() {
        WizardDialog.Page radio = new PcSetupWizard.RadioPage(null);
        List<WizardDialog.Page> pc = List.of(new Stub("connection"), new Stub("tailscale"), radio, new Stub("latency"));
        List<WizardDialog.Page> rover = RoverSetupPages.pages(new RoverSetupPages.State());
        WizardDialog.Page welcome = new Stub("welcome");

        List<WizardDialog.Page> all = SetupWizard.roverFirstTimePages(pc, rover, welcome);

        assertSame(welcome, all.get(0));
        assertFalse(all.contains(radio), "the drone's radio step is not a rover's: its guide calibrates its controls");
        for (WizardDialog.Page p : rover) {
            assertTrue(all.contains(p), p.title() + " is missing");
            assertEquals("ROVER", p.section);
        }
        assertEquals(1 + 3 + rover.size(), all.size(), "nothing twice, no phone part");
        assertEquals("THIS PC", pc.get(0).section);
        assertTrue(all.indexOf(pc.get(3)) < all.indexOf(rover.get(0)), "this PC first, then the rover");
        assertSame(rover.get(rover.size() - 1), all.get(all.size() - 1), "the rover's first drive is the last step");
    }

    @Test
    void theChoiceIsTheSameAsSetUpANewVehicle() throws Exception {
        // SETUP > First-time setup and the very first start both go through SetupWizard.choose: VehicleSetupChooser's
        // own pages (ROVER / DRONE, then ARDUPILOT / BETAFLIGHT), built here without being shown
        VehicleSetupChooser[] c = {null};
        String[] chosen = {null};
        javax.swing.SwingUtilities.invokeAndWait(() -> c[0] = new VehicleSetupChooser(null, () -> chosen[0] = "ROVER",
                () -> chosen[0] = "ARDUPILOT", () -> chosen[0] = "BETAFLIGHT"));
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            assertEquals(VehicleSetupChooser.FIRST, c[0].page());
            assertTrue(c[0].press("ROVER"));
            c[0].dispose();
        });
        assertEquals("ROVER", chosen[0]);
    }
}
