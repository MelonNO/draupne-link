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

    /** The menu opened (D-pad left) and HOME selected (D-pad down until it is). */
    private void toHome() throws Exception {
        pad(PadState.rest(), 20);
        press(PadState.DPAD_LEFT);
        assertTrue(d.menu().isOpen());
        for (int i = 0; i < 10 && !"HOME".equals(d.menu().selectedItem().label()); i++) press(PadState.DPAD_DOWN);
        assertEquals("HOME", d.menu().selectedItem().label());
    }

    @Test
    void joinedByTheServiceFileAndHomeHeldASecondGoes() throws Exception {
        assertTrue(RoverUiPart.all().stream().anyMatch(p -> p instanceof RoverAutoUiPart), "joined (META-INF/services)");
        up();
        assertTrue(d.menu().items().stream().anyMatch(i -> i.label().equals("HOME") && i.section().equals(RoverAutoUiPart.SECTION)));
        toHome();
        press(PadState.A); // the approval, nothing sent
        assertTrue(ui.padHome().isOpen());
        assertNotNull(ui.osdApproval());
        assertTrue(rover.sent.isEmpty());
        pad(PadState.rest().press(PadState.A, true), 20); // A down: held from now
        pad(PadState.rest().press(PadState.A, true), 500);
        assertTrue(rover.sent.isEmpty(), "0.5 s");
        pad(PadState.rest(), 20); // let go early: nothing
        pad(PadState.rest(), 900);
        assertTrue(rover.sent.isEmpty());
        pad(PadState.rest().press(PadState.A, true), 20);
        pad(PadState.rest().press(PadState.A, true), 600);
        pad(PadState.rest().press(PadState.A, true), 500);
        assertEquals(1, rover.sent.size(), "held 1 s: HOME");
        assertEquals(RoverRules.MODE_RTL, FcCommand.read(rover.sent.get(0), rover.sent.get(0).length).mode);
        assertFalse(ui.padHome().isOpen());
    }

    /**
     * The whole rover OSD as the window draws it (G's RoverOsd.paintOverlay: every part, then the pad menu) with the menu
     * open on HOME and its approval up, A half held: the menu at the left, the approval at the right, the line at the top,
     * the middle free. With DRAUPNE_ROUND3_SHOTS set: i-osd-menu-home-*.png.
     */
    @Test
    void theWholeOverlayWithTheMenuAndTheApproval() throws Exception {
        up();
        toHome();
        press(PadState.A);
        pad(PadState.rest().press(PadState.A, true), 20);
        pad(PadState.rest().press(PadState.A, true), 500);
        assertTrue(ui.padHome().isOpen());
        assertTrue(d.menu().isOpen());
        String shots = System.getenv("DRAUPNE_ROUND3_SHOTS");
        java.nio.file.Path out = shots == null ? null : java.nio.file.Path.of(System.getenv("LOCALAPPDATA"), "DraupneRover", "round3", "shots");
        RoverDriving was = RoverOsd.current;
        RoverOsd.current = d;
        try {
            for (int[] size : RoverAutoOsdTest.SIZES) {
                for (boolean busy : new boolean[]{false, true}) {
                    java.awt.image.BufferedImage plain = RoverAutoOsdTest.background(size[0], size[1], busy);
                    java.awt.image.BufferedImage img = RoverAutoOsdTest.background(size[0], size[1], busy);
                    java.awt.Graphics2D g = img.createGraphics();
                    SwingUtilities.invokeAndWait(() -> RoverOsd.paintOverlay(g, new java.awt.Rectangle(0, 0, size[0], size[1]),
                            RoverAutoGoHereTest.Port.ready()));
                    g.dispose();
                    int cx = size[0] / 2, cy = size[1] / 2;
                    for (int x = cx - 80; x < cx + 80; x += 4)
                        for (int y = cy - 80; y < cy + 80; y += 4) assertEquals(plain.getRGB(x, y), img.getRGB(x, y), "the middle left alone");
                    if (out != null) {
                        java.nio.file.Files.createDirectories(out);
                        javax.imageio.ImageIO.write(img, "png", out.resolve("i-osd-menu-home-" + size[0] + "x" + size[1] + (busy ? "-busy" : "-grey") + ".png").toFile());
                    }
                }
            }
        } finally {
            RoverOsd.current = was;
        }
    }

    @Test
    void bClosesTheMenuAndCancels() throws Exception {
        up();
        toHome();
        press(PadState.A);
        assertTrue(ui.padHome().isOpen());
        press(PadState.B);
        assertFalse(d.menu().isOpen());
        assertFalse(ui.padHome().isOpen(), "cancelled with the menu");
        pad(PadState.rest().press(PadState.A, true), 1500); // A is the lights again: nothing self-driving
        assertTrue(rover.sent.isEmpty());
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
