package de.droiddrone.pc.gui;

import de.droiddrone.common.FcCommand;
import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.GamepadInput;
import de.droiddrone.pc.rover.PadMenu;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverLinkPort;
import de.droiddrone.pc.rover.RoverUiPart;
import de.droiddrone.rover.RoverRules;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover round 3: the self-driving part joined to builder G's pad menu (RoverUiPart, META-INF/services) - the menu's HOME
 * item, through the real PadMenu and RoverDriving with a made-up pad: A on HOME shows the approval on the OSD (nothing
 * sent); A held 1 s goes; let go early or B (closing the menu) - nothing; disarmed - the item greyed, nothing.
 */
class RoverAutoUiPartTest {
    static final Joystick.Info PAD = new Joystick.Info(0, "Xbox Controller", "pad-guid");
    private long now = 50_000;
    private PadState padNow = PadState.rest();
    private RoverAutoGoHereTest.Port rover;
    private RoverAutoUi ui;
    private RoverDriving d;

    private void up() throws Exception {
        rover = new RoverAutoGoHereTest.Port();
        RoverLinkPort link = new RoverLinkPort() {
            public boolean send(byte packetId, byte[] payload) {
                return true;
            }

            public boolean stop() {
                return true;
            }

            public boolean go() {
                return true;
            }

            public int mode() {
                return RoverRules.MODE_HOLD;
            }

            public boolean isGroundVehicle() {
                return true;
            }
        };
        GamepadInput.Source pads = new GamepadInput.Source() {
            public List<Joystick.Info> pads() {
                return List.of(PAD);
            }

            public PadState read(Joystick.Info pad) {
                return padNow;
            }

            public boolean isPad(Joystick.Info device) {
                return device.sameDevice(PAD);
            }
        };
        SwingUtilities.invokeAndWait(() -> {
            ui = new RoverAutoUi(null, rover, () -> now);
            ui.showBoxes = false;
        });
        d = new RoverDriving(link, new DriveInput(link, DriveInput.Layout.DEFAULT, () -> now), new GamepadInput(pads),
                () -> RoverDriving.Pick.AUTO, () -> now);
    }

    /** One pad poll with this state, then the window's tick. */
    private void pad(PadState s, long ms) throws Exception {
        padNow = s;
        now += ms;
        d.poll(null, null);
        SwingUtilities.invokeAndWait(() -> { }); // the item's acts come to the window's thread
        SwingUtilities.invokeAndWait(() -> {
            rover.state = RoverAutoGoHereTest.Port.ready();
            ui.tick();
        });
    }

    private void press(int button) throws Exception {
        pad(PadState.rest().press(button, true), 20);
        pad(PadState.rest(), 20);
    }

    /**
     * Round 4 (G): the pad menu is gone (the pilot) - HOME is no longer reached from the pad; its item is still the part's
     * (for TOOLS > Rover settings). The pad-menu route's tests (HOME held a second, the overlay with the menu, B closing
     * it) went with the menu.
     */
    @Test
    void joinedByTheServiceFileWithItsHomeItem() throws Exception {
        assertTrue(RoverUiPart.all().stream().anyMatch(p -> p instanceof RoverAutoUiPart), "joined (META-INF/services)");
        up();
        assertTrue(d.menu().items().stream().anyMatch(i -> i.label().equals("HOME") && i.section().equals(RoverAutoUiPart.SECTION)));
        assertFalse(d.menu().isOpen(), "no pad menu");
    }

    @Test
    void disarmedTheItemIsGreyAndOffersNothing() throws Exception {
        up();
        rover.armed = false;
        PadMenu.Item home = d.menu().items().stream().filter(i -> i.label().equals("HOME")).findFirst().orElseThrow();
        assertFalse(home.enabled());
        assertEquals("ARM FIRST", home.value());
        home.act(); // even if reached
        SwingUtilities.invokeAndWait(() -> { });
        assertFalse(ui.padHome().isOpen());
        assertTrue(rover.sent.isEmpty());
    }
}
