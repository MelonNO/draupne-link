package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.setup.FakeRoverBoard;
import de.droiddrone.pc.rover.setup.MadeUpPx4Board;
import de.droiddrone.pc.rover.setup.RoverPlan;
import de.droiddrone.pc.rover.setup.RoverSetupWriter;
import de.droiddrone.pc.setup.BetaflightUsb;
import de.droiddrone.pc.setup.ardu.ArduPlan;
import de.droiddrone.pc.setup.ardu.ArduUsb;
import de.droiddrone.pc.setup.ardu.MavSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.AbstractButton;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static de.droiddrone.testing.Waits.waitForOnSwing;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 8, section C: every board the pilot may plug in by USB as a new rover's Pixhawk, through the real PIXHAWK page
 * (made-up boards on made-up USB, the window never shown): a Pixhawk 6X with PX4 (a quad's airframe, and a rover's), one
 * that says nothing (no firmware, only its bootloader), ArduCopter and ArduPlane, ArduRover as it comes, and ArduRover
 * set up by this guide whose second USB port speaks MAVLink too (the first rover's SERIAL8_PROTOCOL 2). For each: what
 * the pilot reads is the truth, and the next step is the right one - where the app cannot put ArduRover on the board,
 * Mission Planner's way, step by step.
 */
class RoverPixhawkBoardsTest {
    @TempDir
    Path home;
    private String oldHome;
    private final Map<String, Supplier<MavSession.Wire>> usb = new LinkedHashMap<>();
    private final Map<String, String> names = new LinkedHashMap<>();
    private final List<MavSession.Wire> boards = new ArrayList<>();
    private WizardDialog wizard;
    private RoverSetupPages.State state;
    private List<WizardDialog.Page> pages;
    private final List<String> asked = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final List<RoverSetupPages.FlashRequest> flashes = new java.util.concurrent.CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        oldHome = System.getProperty("user.home");
        System.setProperty("user.home", home.toString());
        BetaflightUsb.use(new BetaflightUsb.Usb() {
            public List<BetaflightUsb.Port> ports() {
                List<BetaflightUsb.Port> l = new ArrayList<>();
                for (Map.Entry<String, String> e : names.entrySet()) l.add(new BetaflightUsb.Port(e.getKey(), e.getValue()));
                return l;
            }

            public BetaflightUsb.Wire open(BetaflightUsb.Port port) throws java.io.IOException {
                throw new java.io.IOException("no Betaflight here");
            }
        });
        ArduUsb.use(p -> usb.get(p.systemName()).get());
        Dialogs.testAnswers = (message, title) -> {
            asked.add(title);
            return javax.swing.JOptionPane.OK_OPTION;
        };
        RoverSetupPages.restartWaitMs = 100;
        SwingUtilities.invokeAndWait(Theme::install);
    }

    @AfterEach
    void tearDown() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            if (wizard != null) wizard.closeAs("test over");
        });
        Dialogs.testAnswers = null;
        ArduUsb.use(null);
        BetaflightUsb.use(null);
        for (MavSession.Wire b : boards) b.close();
        RoverSetupPages.restartWaitMs = 6000;
        RoverSetupPages.PixhawkPage.flasher = RoverSetupPages.PixhawkPage.REAL_FLASHER;
        System.setProperty("user.home", oldHome);
    }

    private void plug(String port, String name, Supplier<MavSession.Wire> wire) {
        names.put(port, name);
        usb.put(port, wire);
    }

    private FakeRoverBoard ardu(int mavType) {
        FakeRoverBoard b = new FakeRoverBoard();
        b.mavType = mavType;
        boards.add(b);
        return b;
    }

    private MadeUpPx4Board px4(int mavType) {
        MadeUpPx4Board b = new MadeUpPx4Board();
        b.mavType = mavType;
        boards.add(b);
        return b;
    }

    /** A port that says nothing: a board with no firmware, or one sitting in its bootloader. */
    private static MavSession.Wire silent() {
        return new MavSession.Wire() {
            public void write(byte[] data) {
            }

            public int read(byte[] buf, int timeoutMs) {
                try {
                    Thread.sleep(Math.min(timeoutMs, 50));
                } catch (InterruptedException e) {
                    return 0;
                }
                return 0;
            }

            public void close() {
            }
        };
    }

    private RoverSetupPages.PixhawkPage toPixhawk() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            state = new RoverSetupPages.State();
            state.backupDirForTest = home.resolve("backups");
            pages = RoverSetupPages.pages(state);
            wizard = RoverSetupPages.create(null, state, pages, () -> asked.add("finished"));
            wizard.pack();
        });
        for (int i = 0; i < 4; i++) next();
        RoverSetupPages.PixhawkPage px = page(RoverSetupPages.PixhawkPage.class);
        waitForOnSwing(() -> !text(px).contains("Listening"), 15_000, "searched");
        return px;
    }

    private static <T extends Component> List<T> all(Component root, Class<T> type) {
        List<T> out = new ArrayList<>();
        collect(root, type, out);
        return out;
    }

    private static <T extends Component> void collect(Component c, Class<T> type, List<T> out) {
        if (type.isInstance(c)) out.add(type.cast(c));
        if (c instanceof Container k) for (Component x : k.getComponents()) collect(x, type, out);
    }

    private static AbstractButton button(Component root, String text) {
        for (AbstractButton b : all(root, AbstractButton.class)) if (text.equalsIgnoreCase(b.getText())) return b;
        throw new AssertionError("no button " + text);
    }

    /** What the page shows: its labels and text areas, the hidden ones left out. */
    private static String text(WizardDialog.Page p) {
        StringBuilder sb = new StringBuilder();
        for (JTextArea a : all(p.view(), JTextArea.class)) if (shown(a, p.view())) sb.append(a.getText()).append('\n');
        for (javax.swing.JLabel l : all(p.view(), javax.swing.JLabel.class)) if (shown(l, p.view())) sb.append(l.getText()).append('\n');
        return sb.toString();
    }

    /** Visible within the page (the window itself is never shown). */
    private static boolean shown(Component c, Component page) {
        for (Component x = c; x != null && x != page; x = x.getParent()) if (!x.isVisible()) return false;
        return true;
    }

    private AbstractButton nextButton() {
        for (AbstractButton b : all(wizard.getContentPane(), AbstractButton.class)) {
            if ("NEXT".equals(b.getText()) && pages.stream().noneMatch(p -> p.isBuilt() && SwingUtilities.isDescendingFrom(b, p.view()))) return b;
        }
        throw new AssertionError("no NEXT");
    }

    private void next() throws Exception {
        waitForOnSwing(() -> nextButton().isEnabled(), 10_000, "NEXT on: " + wizard.titleText());
        SwingUtilities.invokeAndWait(nextButton()::doClick);
    }

    @SuppressWarnings("unchecked")
    private <P extends WizardDialog.Page> P page(Class<P> type) {
        for (WizardDialog.Page p : pages) if (type.isInstance(p)) return (P) p;
        throw new AssertionError("no page " + type);
    }

    private boolean nextOn() throws Exception {
        boolean[] on = {false};
        SwingUtilities.invokeAndWait(() -> on[0] = nextButton().isEnabled());
        return on[0];
    }

    private static void assertMissionPlannersWay(String t) {
        for (String s : new String[]{"Mission Planner", "SETUP > Install Firmware", "Rover", "Pixhawk6X", "unplug", "SEARCH AGAIN",
                "firmware.ardupilot.org/Rover/stable/Pixhawk6X/ardurover.apj"}) {
            assertTrue(t.contains(s), "Mission Planner's way says \"" + s + "\": " + t);
        }
    }

    // ------------------------------------------------------------------ PX4

    @Test
    void aPixhawkWithPx4IsNamedAndMissionPlannersWayIsGivenStepByStep() throws Exception {
        MadeUpPx4Board b = px4(2);
        plug("COMFAKE7", "PX4 FMU v6X.x", () -> b);
        RoverSetupPages.PixhawkPage px = toPixhawk();
        waitForOnSwing(() -> text(px).contains("PX4"), 5000, text(px));
        String t = text(px);
        assertTrue(t.contains("PX4 1.15.4 on COMFAKE7"), "the firmware and its port: " + t);
        assertTrue(t.contains("not ArduPilot"), t);
        assertFalse(t.contains("ArduPilot drone setup"), "Drone setup is for ArduPilot: no use for a PX4 board: " + t);
        assertMissionPlannersWay(t);
        assertFalse(shown(button(px.view(), "MAKE THIS BOARD A ROVER"), px.view()), "the app's own write cannot reach PX4's bootloader: not offered");
        assertFalse(nextOn(), "no NEXT");
        assertTrue(px.status() != null && px.status().contains("Mission Planner"), "the footer says what to do: " + px.status());
        waitForOnSwing(b::closed, 3000, "the port let go: Mission Planner needs it");
        assertTrue(b.commands.stream().noneMatch(c -> Math.round(c[0]) == 246), "no restart asked of it");
        assertEquals(List.of(), b.paramSets);
    }

    @Test
    void aPx4RoverAirframeIsNoArduRover() throws Exception {
        MadeUpPx4Board b = px4(10); // PX4 set up as a rover: the heartbeat says "ground rover" too
        plug("COMFAKE7", "PX4 FMU v6X.x", () -> b);
        RoverSetupPages.PixhawkPage px = toPixhawk();
        waitForOnSwing(() -> text(px).contains("PX4"), 5000, text(px));
        String t = text(px);
        assertFalse(t.contains("ArduRover on COMFAKE7"), "never called ArduRover: " + t);
        assertTrue(t.contains("PX4 1.15.4 on COMFAKE7: not ArduPilot"), t);
        assertMissionPlannersWay(t);
        assertFalse(nextOn(), "no NEXT to SETTINGS for PX4");
        assertNotNull(px.status());
        assertEquals(List.of(), b.paramSets);
    }

    // ------------------------------------------------------------------ nothing heard

    @Test
    void aBoardThatSaysNothingIsNamedAndMissionPlannersWayIsGiven() throws Exception {
        plug("COMFAKE7", "PX4 BL FMU v6X.x", RoverPixhawkBoardsTest::silent); // a Pixhawk 6X in its bootloader, no firmware
        RoverSetupPages.PixhawkPage px = toPixhawk();
        waitForOnSwing(() -> text(px).contains("Mission Planner"), 15_000, text(px));
        String t = text(px);
        assertTrue(t.contains("first, then SEARCH AGAIN"), t);
        assertTrue(t.contains("COMFAKE7 - PX4 BL FMU v6X.x"), "the silent port named: " + t);
        assertMissionPlannersWay(t);
        assertFalse(nextOn());
    }

    // ------------------------------------------------------------------ ArduPilot of another vehicle

    @Test
    void arduCopterOrArduPlaneOnANewPixhawkGetsTheDeliberateWayAndMissionPlannersAsTheOther() throws Exception {
        for (int type : new int[]{2, 1}) {
            FakeRoverBoard b = ardu(type);
            names.clear();
            usb.clear();
            plug("COMFAKE1", "ArduPilot (made up)", b::reopen);
            RoverSetupPages.PixhawkPage px = toPixhawk();
            waitForOnSwing(() -> text(px).contains("This is a drone's board. Use ArduPilot drone setup."), 5000, text(px));
            String t = text(px);
            assertTrue(t.contains(type == 2 ? "ArduPilot 4.7.3, quad" : "ArduPilot 4.7.3, plane"), t);
            assertTrue(shown(button(px.view(), "MAKE THIS BOARD A ROVER"), px.view()), "the deliberate way is there");
            assertMissionPlannersWay(t);
            assertFalse(nextOn());
            SwingUtilities.invokeAndWait(() -> wizard.closeAs("next board"));
            b.close();
        }
    }

    @Test
    void aFailedMakeLetsGoOfThePortAndSaysMissionPlannersWay() throws Exception {
        RoverSetupPages.PixhawkPage.flasher = (r, st, fc, say) -> {
            flashes.add(r);
            return "Firmware: no ArduPilot bootloader came up on USB"; // a factory 6X's PX4 bootloader is not seen
        };
        FakeRoverBoard b = ardu(2);
        plug("COMFAKE1", "ArduPilot (made up)", b::reopen);
        RoverSetupPages.PixhawkPage px = toPixhawk();
        waitForOnSwing(() -> text(px).contains("drone's board"), 5000, text(px));
        SwingUtilities.invokeAndWait(button(px.view(), "This is the new rover's Pixhawk, not a drone's")::doClick);
        SwingUtilities.invokeAndWait(button(px.view(), "MAKE THIS BOARD A ROVER")::doClick);
        waitForOnSwing(() -> flashes.size() == 1 && text(px).contains("no ArduPilot bootloader"), 5000, text(px));
        String t = text(px);
        assertMissionPlannersWay(t);
        assertNull(state.found, "the port let go: Mission Planner needs it");
    }

    // ------------------------------------------------------------------ ArduRover

    @Test
    void arduRoverAsItComesGoesOnToItsSettings() throws Exception {
        FakeRoverBoard b = ardu(10);
        plug("COMFAKE1", "ArduPilot (made up)", b::reopen);
        RoverSetupPages.PixhawkPage px = toPixhawk();
        waitForOnSwing(() -> text(px).contains("ArduRover on COMFAKE1") && nextOnQuietly(), 5000, text(px));
        assertFalse(text(px).contains("Mission Planner, NOT connected"), "no firmware steps for ArduRover: " + text(px));
        assertNull(px.status());
    }

    /**
     * The first rover's Pixhawk: its second USB port is MAVLink too (SERIAL8_PROTOCOL 2), so one board answers on two
     * ports - one board, not "several". Set up by this guide (the plan written, restarted, written again) and its
     * WP_SPEED where the Pi keeps it (80 % of the limit): SETTINGS has nothing to change.
     */
    @Test
    void arduRoverSetUpByThisGuideOnTwoPortsIsOneBoardWithNothingToChange() throws Exception {
        FakeRoverBoard b = ardu(10), second = ardu(10); // the second: the same board's other USB port (its chip id the same)
        second.uid = b.uid;
        setUpByThisGuide(b);
        plug("COMFAKE1", "ArduPilot (made up)", b::reopen);
        plug("COMFAKE2", "ArduPilot (made up)", second::reopen);
        RoverSetupPages.PixhawkPage px = toPixhawk();
        waitForOnSwing(() -> text(px).contains("ArduRover on COMFAKE1") && nextOnQuietly(), 8000, text(px));
        assertFalse(text(px).contains("Several"), text(px));
        next();
        RoverSetupPixhawkPages.SettingsPage settings = page(RoverSetupPixhawkPages.SettingsPage.class);
        waitForOnSwing(() -> text(settings).contains("Compass and level: on CALIBRATE."), 10_000, text(settings));
        assertTrue(text(settings).contains("Nothing to change."), "a rover set up by this guide, its Pi run: " + text(settings));
        waitForOnSwing(this::nextOnQuietly, 5000, "NEXT on: " + settings.status());
        // RESTART PIXHAWK: found again on its two ports as the same one board
        int restarts = b.restarts;
        SwingUtilities.invokeAndWait(button(settings.view(), "RESTART PIXHAWK")::doClick);
        waitForOnSwing(() -> b.restarts == restarts + 1 && state.params != null && !settings.restarting, 20_000, "restarted: " + text(settings));
        assertFalse(text(settings).contains("Several"), text(settings));
        assertFalse(text(settings).contains("Not the same Pixhawk"), text(settings));
        assertEquals("COMFAKE1", state.found.port().systemName());
    }

    private boolean nextOnQuietly() {
        return nextButton().isEnabled();
    }

    /** The plan written as SETTINGS writes it, a restart, the rest written; then WP_SPEED as the Pi keeps it. */
    private void setUpByThisGuide(FakeRoverBoard b) throws Exception {
        RoverPlan.Choices c = RoverPlan.Choices.defaults(1);
        try (MavSession s = new MavSession(b)) {
            assertTrue(s.awaitHeartbeat(3000));
            for (int round = 0; round < 2; round++) {
                List<ArduPlan.Change> plan = RoverPlan.plan(c, s.readAllParams(10_000));
                RoverSetupWriter.Result r = new RoverSetupWriter(s, null).write(plan, home.resolve("backups"), java.time.LocalDateTime.now());
                assertTrue(r.ok(), r.failure());
                b.restart();
            }
            float cruise = (float) (c.autoLimitKmh() / 3.6 * de.droiddrone.rover.pi.RoverDrive.CRUISE_SHARE);
            assertEquals(cruise, s.setParam("WP_SPEED", cruise, 1500), 1e-4f, "the Pi's own WP_SPEED");
            assertEquals(List.of(), RoverPlan.plan(c, s.readAllParams(10_000)).stream()
                    .filter(ArduPlan.Change::writable).filter(x -> !x.name().equals("WP_SPEED")).map(ArduPlan.Change::name).toList());
        }
    }
}
