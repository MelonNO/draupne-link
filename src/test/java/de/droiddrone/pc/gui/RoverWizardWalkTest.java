package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.setup.FakeRoverBoard;
import de.droiddrone.pc.rover.setup.RoverSetupSteps;
import de.droiddrone.pc.rover.setup.RoverTools;
import de.droiddrone.pc.rover.setup.SwitchScript;
import de.droiddrone.pc.setup.BetaflightUsb;
import de.droiddrone.pc.setup.ardu.ArduUsb;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.AbstractButton;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static de.droiddrone.testing.Waits.waitForOnSwing;
import static org.junit.jupiter.api.Assertions.*;

/**
 * SETUP &gt; Set up a new rover through the real guide, page by page against a made-up ArduRover on made-up USB and
 * made-up router / Pi / camera / link steps, its buttons pressed as the owner does: the settings planned, CONFIRMed,
 * the Pixhawk restarted (twice: the network's addresses show only after one), the switch script put on the card,
 * the compass by a known heading, the outputs with the wheels off the ground - nothing moves when a page opens, every
 * move asks first, a CANCEL sends nothing, the throttle is refused while a switch is between its ends. The window is
 * never shown; no real port, router or Pi is touched.
 */
class RoverWizardWalkTest {
    @TempDir
    Path home;
    private String oldHome;
    private FakeRoverBoard board;
    private WizardDialog wizard;
    private RoverSetupPages.State state;
    private List<WizardDialog.Page> pages;
    private final List<String> asked = new java.util.concurrent.CopyOnWriteArrayList<>();
    private volatile int answer = javax.swing.JOptionPane.OK_OPTION;
    private final List<String> stepsRun = new java.util.concurrent.CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        oldHome = System.getProperty("user.home");
        System.setProperty("user.home", home.toString());
        BetaflightUsb.use(new BetaflightUsb.Usb() {
            public List<BetaflightUsb.Port> ports() {
                return List.of(new BetaflightUsb.Port("COMFAKE1", "ArduPilot (made up)"));
            }

            public BetaflightUsb.Wire open(BetaflightUsb.Port port) throws java.io.IOException {
                throw new java.io.IOException("no Betaflight here");
            }
        });
        board = new FakeRoverBoard();
        ArduUsb.use(p -> board.reopen());
        Dialogs.testAnswers = (message, title) -> {
            asked.add(title);
            return answer;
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
        board.close();
        RoverSetupPages.restartWaitMs = 6000;
        System.setProperty("user.home", oldHome);
    }

    /** Made-up router, Pi, camera and link: each answers done and is written down. */
    private RoverSetupSteps steps() {
        RoverSetupSteps.Router r = new RoverSetupSteps.Router() {
            public RoverSetupSteps.Outcome reachable() {
                stepsRun.add("router?");
                return RoverSetupSteps.Outcome.ok("Router at 192.0.2.1");
            }

            public List<String> plan(String apn) {
                return de.droiddrone.pc.rover.setup.PiCard.routerPlan(apn);
            }

            public RoverSetupSteps.Outcome apply(char[] pw, String apn, java.util.function.Consumer<String> log) {
                stepsRun.add("router " + pw.length + " " + apn);
                return RoverSetupSteps.Outcome.ok("Router set up.");
            }
        };
        RoverSetupSteps.Pi pi = new RoverSetupSteps.Pi() {
            public String publicKey() {
                return "ssh-ed25519 AAAAmadeup test";
            }

            public RoverSetupSteps.Outcome find() {
                stepsRun.add("pi?");
                return RoverSetupSteps.Outcome.ok("Pi at 192.0.2.26");
            }

            public RoverSetupSteps.Outcome install(String name, java.util.function.Consumer<String> log) {
                stepsRun.add("install " + name);
                return RoverSetupSteps.Outcome.ok("Installed.");
            }
        };
        return new RoverSetupSteps(r, pi, (c, log) -> {
            stepsRun.add("camera " + c);
            return RoverSetupSteps.Outcome.ok(c + " ok");
        }, (s, log) -> {
            stepsRun.add("link " + s);
            return RoverSetupSteps.Outcome.ok(s.words + " ok");
        });
    }

    private void open() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            state = new RoverSetupPages.State();
            state.backupDirForTest = home.resolve("backups");
            state.steps = steps();
            pages = RoverSetupPages.pages(state);
            wizard = RoverSetupPages.create(null, state, pages, () -> asked.add("finished"));
            wizard.pack();
        });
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

    private AbstractButton footer(String text) {
        for (AbstractButton b : all(wizard.getContentPane(), AbstractButton.class)) {
            if (text.equalsIgnoreCase(b.getText()) && pages.stream().noneMatch(p -> p.isBuilt() && SwingUtilities.isDescendingFrom(b, p.view()))) return b;
        }
        throw new AssertionError("no footer button " + text);
    }

    private static String text(WizardDialog.Page p) {
        StringBuilder sb = new StringBuilder();
        for (JTextArea a : all(p.view(), JTextArea.class)) sb.append(a.getText());
        for (javax.swing.JLabel l : all(p.view(), javax.swing.JLabel.class)) sb.append(l.getText()).append('\n');
        return sb.toString();
    }

    private void click(AbstractButton b) throws Exception {
        SwingUtilities.invokeAndWait(b::doClick);
    }

    /** The footer's NEXT (FINISH on the last page). */
    private AbstractButton nextButton() {
        for (AbstractButton b : all(wizard.getContentPane(), AbstractButton.class)) {
            String t = b.getText();
            if (("NEXT".equals(t) || "FINISH".equals(t)) && pages.stream().noneMatch(p -> p.isBuilt() && SwingUtilities.isDescendingFrom(b, p.view()))) return b;
        }
        throw new AssertionError("no NEXT");
    }

    private void next() throws Exception {
        waitForOnSwing(this::nextOn, 10_000, "NEXT on: " + wizard.titleText());
        click(nextButton());
    }

    private boolean nextOn() {
        return nextButton().isEnabled();
    }

    @SuppressWarnings("unchecked")
    private <P extends WizardDialog.Page> P page(Class<P> type) {
        for (WizardDialog.Page p : pages) if (type.isInstance(p)) return (P) p;
        throw new AssertionError("no page " + type);
    }

    private void confirmAndWait(WizardDialog.Page p, String doneMark) throws Exception {
        AbstractButton confirm = button(p.view(), "CONFIRM");
        waitForOnSwing(confirm::isEnabled, 10_000, "CONFIRM on: " + text(p));
        int before = text(p).split(doneMark, -1).length;
        click(confirm);
        try {
            waitForOnSwing(() -> text(p).split(doneMark, -1).length > before || text(p).contains("STOPPED"), 20_000, "written");
        } catch (AssertionError e) { // what the page and the board say by then
            throw new AssertionError(e.getMessage() + ": " + text(p) + " | card " + board.files.keySet() + " | ftp " + board.ftpOps + " | " + p.status(), e);
        }
    }

    // ------------------------------------------------------------------ the whole walk

    @Test
    void everyPageAsTheOwnerWalksIt() throws Exception {
        open();
        assertEquals("BEFORE YOU START", wizard.titleText(), "the guide opens on its first step");
        next();
        // 2. ROUTER: a short password is refused before anything is sent
        RoverSetupPiPages.RouterPage router = page(RoverSetupPiPages.RouterPage.class);
        waitForOnSwing(() -> text(router).contains("Fixed addresses: Pi 192.168.144.26"), 3000, text(router));
        click(button(router.view(), "CONFIRM"));
        waitForOnSwing(() -> text(router).contains("8 characters or more"), 3000, text(router));
        SwingUtilities.invokeAndWait(() -> all(router.view(), javax.swing.JPasswordField.class).get(0).setText("made-up-secret"));
        click(button(router.view(), "CONFIRM"));
        waitForOnSwing(() -> router.done, 5000, "router done");
        assertEquals(List.of("router 14 "), stepsRun);
        next();
        // 3. PI CARD
        WizardDialog.Page card = page(RoverSetupPiPages.PiCardPage.class);
        waitForOnSwing(() -> text(card).contains("This PC's key: ssh-ed25519"), 5000, text(card));
        assertTrue(text(card).contains("Host name: roveralpha"), text(card));
        assertTrue(text(card).contains("User name: draupne"), "the Pi's user: " + text(card));
        next();
        // 4. PI INSTALL
        RoverSetupPiPages.PiInstallPage install = page(RoverSetupPiPages.PiInstallPage.class);
        click(button(install.view(), "INSTALL"));
        waitForOnSwing(() -> install.done, 5000, "installed");
        assertTrue(stepsRun.contains("install RoverAlpha"), "the install asked for RoverAlpha: " + stepsRun);
        next();
        // 5. PIXHAWK: found, ArduRover
        waitForOnSwing(() -> state.found != null && nextOn(), 10_000, "the Pixhawk found");
        // the label comes with the end of the search (after the board's identity is read): waited for, not assumed
        waitForOnSwing(() -> text(page(RoverSetupPages.PixhawkPage.class)).contains("ArduRover on COMFAKE1"), 10_000, "the board named");
        next();

        // 6. SETTINGS: the plan, CONFIRM, RESTART, CONFIRM what showed after it, RESTART
        RoverSetupPixhawkPages.SettingsPage settings = page(RoverSetupPixhawkPages.SettingsPage.class);
        waitForOnSwing(() -> text(settings).contains("Compass and level: on CALIBRATE."), 10_000, "the whole plan shown"); // its last line
        assertTrue(text(settings).contains("SERVO3_FUNCTION 70 -> 94"), text(settings));
        assertTrue(text(settings).contains("RCMAP_THROTTLE 3 -> 2"), "throttle moved to channel 2 in the plan: " + text(settings));
        assertTrue(text(settings).contains("Then RESTART PIXHAWK"), "the plan says a restart follows: " + text(settings));
        assertFalse(settings.canContinue(), "NEXT waits for CONFIRM");
        confirmAndWait(settings, "Done:");
        assertTrue(text(settings).contains("Done:"), text(settings));
        assertEquals(70f, board.params.get("SERVO2_FUNCTION"));
        assertEquals(94f, board.params.get("SERVO3_FUNCTION"));
        assertEquals(0.5f, board.params.get("RC_FS_TIMEOUT"));
        assertEquals(26f, board.params.get("NET_P2_IP3"));
        assertFalse(board.params.containsKey("NET_IPADDR3"), "the network's addresses wait for a restart");
        assertTrue(state.restartOwed, "a restart owed after writing RCMAP / NET / MNT1 / SCR settings");
        waitForOnSwing(() -> !settings.canContinue(), 2000, "NEXT off until the restart");
        int sets = board.sets;
        click(button(settings.view(), "CONFIRM"));
        assertEquals(sets, board.sets, "CONFIRM after the write writes nothing again");
        for (int round = 1; round <= 2; round++) {
            int r = round;
            click(button(settings.view(), "RESTART PIXHAWK"));
            waitForOnSwing(() -> board.restarts == r && state.params != null && !settings.restarting, 15_000, "restarted: " + text(settings));
            if (round == 1) {
                waitForOnSwing(() -> text(settings).contains("NET_IPADDR3 0 -> 14"), 5000, "the addresses now: " + text(settings));
                confirmAndWait(settings, "Done:");
                assertEquals(14f, board.params.get("NET_IPADDR3"));
                assertEquals(0f, board.params.get("NET_DHCP"));
            }
        }
        waitForOnSwing(this::nextOn, 5000, "all written, restarted: " + settings.status());
        try (var files = Files.list(home.resolve("backups"))) {
            assertTrue(files.count() >= 2, "a backup before each write");
        }
        next();

        // 6b. SWITCH SCRIPT
        RoverSetupPixhawkPages.ScriptPage script = page(RoverSetupPixhawkPages.ScriptPage.class);
        waitForOnSwing(() -> text(script).contains("Then the scripts restart"), 10_000, "the card read"); // its last line
        assertTrue(text(script).contains("WRITE: /APM/scripts/" + SwitchScript.NAME), text(script));
        assertFalse(nextOn(), "no NEXT before the script is on the card: " + text(script));
        confirmAndWait(script, "Done");
        waitForOnSwing(this::nextOn, 5000, "the script runs: " + text(script));
        assertArrayEquals(SwitchScript.content(), board.files.get("/APM/scripts/" + SwitchScript.NAME));
        next();

        // 7. CALIBRATE: the compass by a known heading, the level
        RoverSetupBenchPages.CalibratePage cal = page(RoverSetupBenchPages.CalibratePage.class);
        assertTrue(board.motorTests.isEmpty() && board.overrides.isEmpty(), "nothing moved so far");
        SwingUtilities.invokeAndWait(() -> cal.heading.setValue(90));
        click(button(cal.view(), "COMPASS BY HEADING"));
        waitForOnSwing(() -> cal.compassDone, 8000, "compass: " + text(cal));
        float[] c = board.commands.stream().filter(x -> Math.round(x[0]) == RoverTools.MAV_CMD_FIXED_MAG_CAL_YAW).findFirst().orElseThrow();
        assertEquals(90f, c[1], 1e-4, "the heading given: 90 deg");
        click(button(cal.view(), "LEVEL"));
        waitForOnSwing(() -> cal.levelDone, 8000, "level: " + text(cal));
        assertTrue(asked.contains("Compass") && asked.contains("Level"), asked.toString());
        next();

        // 8. OUTPUTS: nothing moves on entry; every move asks; CANCEL sends nothing
        RoverSetupBenchPages.OutputsPage outs = page(RoverSetupBenchPages.OutputsPage.class);
        Thread.sleep(500);
        assertTrue(board.motorTests.isEmpty(), "no motor test on entry");
        assertTrue(board.overrides.isEmpty(), "no switch pressed on entry");
        answer = javax.swing.JOptionPane.CANCEL_OPTION;
        click(button(outs.view(), "STEER RIGHT"));
        waitForOnSwing(() -> text(outs).contains("not sent"), 3000, text(outs));
        assertTrue(board.motorTests.isEmpty(), "CANCEL: nothing sent");
        answer = javax.swing.JOptionPane.OK_OPTION;
        int wheels = (int) asked.stream().filter("Wheels off the ground"::equals).count();
        click(button(outs.view(), "STEER RIGHT"));
        waitForOnSwing(() -> board.motorTests.size() == 1 && !outs.busy, 3000, "steered");
        assertArrayEquals(new float[]{RoverTools.TEST_STEERING, RoverTools.TYPE_PERCENT, 30, 2}, board.motorTests.get(0), 1e-4f, "steer right 30 % for 2 s");
        waitForOnSwing(() -> text(outs).contains("front diff 1100"), 5000, "the outputs read: " + text(outs));
        click(button(outs.view(), "DRIVE FORWARD 10 %"));
        waitForOnSwing(() -> board.motorTests.size() == 2 && !outs.busy, 3000, "driven: " + text(outs));
        assertArrayEquals(new float[]{RoverTools.TEST_THROTTLE, RoverTools.TYPE_PERCENT, 10, 2}, board.motorTests.get(1), 1e-4f, "forward 10 % for 2 s");
        click(button(outs.view(), "FRONT DIFF"));
        waitForOnSwing(() -> text(outs).contains("front diff 1900"), 5000, "front diff on: " + text(outs));
        waitForOnSwing(() -> !outs.busy, 3000, "the press over");
        click(button(outs.view(), "LIGHTS ON"));
        waitForOnSwing(() -> text(outs).contains("lights 1900"), 5000, "lights on: " + text(outs));
        assertEquals(wheels + 4, asked.stream().filter("Wheels off the ground"::equals).count(), "each move asked once");
        // the script stopped: the switches read nothing - the throttle is refused, nothing sent
        board.running.clear();
        waitForOnSwing(() -> text(outs).contains("THROTTLE BLOCKED"), 5000, text(outs));
        click(button(outs.view(), "DRIVE FORWARD 10 %"));
        waitForOnSwing(() -> text(outs).contains("for 2 s: THROTTLE BLOCKED: front diff (output 3)"), 3000, text(outs));
        waitForOnSwing(() -> !outs.busy, 3000, "over");
        assertEquals(2, board.motorTests.size(), "no throttle while a switch is not at an end");
        // directions and ends: written as every setup write is
        click(button(outs.view(), "STEERING WRONG WAY"));
        waitForOnSwing(() -> Float.valueOf(1f).equals(board.params.get("SERVO1_REVERSED")) && !outs.busy, 8000, text(outs));
        SwingUtilities.invokeAndWait(() -> {
            outs.min.setValue(1050);
            outs.centre.setValue(1520);
            outs.max.setValue(1950);
        });
        click(button(outs.view(), "SAVE ENDS"));
        waitForOnSwing(() -> Float.valueOf(1950f).equals(board.params.get("SERVO1_MAX")) && !outs.busy, 8000, text(outs));
        assertEquals(1520f, board.params.get("SERVO1_TRIM"));
        assertEquals(1050f, board.params.get("SERVO1_MIN"));
        assertTrue(board.overrides.stream().anyMatch(ch -> ch[0] == 1500 && ch[1] == 1500), "neutral sticks held while moving things");
        for (int[] ch : board.overrides) {
            assertTrue(ch[0] == 1500 || ch[0] == RoverTools.IGNORE, "steering only ever neutral: " + ch[0]);
            assertTrue(ch[1] == 1500 || ch[1] == RoverTools.IGNORE, "throttle only ever neutral: " + ch[1]);
        }
        next();

        // 9. CAMERA, 10. CONTROLS, 11. LINK: the made-up steps; the moving ones ask first
        RoverSetupPiPages.CameraPage cam = page(RoverSetupPiPages.CameraPage.class);
        for (RoverSetupSteps.CameraCheck k : RoverSetupSteps.CameraCheck.values()) {
            click(button(cam.view(), k.name()));
            waitForOnSwing(() -> cam.passed.contains(k) && !cam.busy, 3000, k.name());
        }
        assertTrue(cam.done, "every camera check passed: " + cam.passed);
        next();
        next();
        RoverSetupPiPages.LinkPage link = page(RoverSetupPiPages.LinkPage.class);
        int before = (int) asked.stream().filter("Wheels off the ground"::equals).count();
        for (RoverSetupSteps.LinkStep s : RoverSetupSteps.LinkStep.values()) {
            click(button(link.view(), s.words.toUpperCase(java.util.Locale.ROOT)));
            waitForOnSwing(() -> link.passed.contains(s) && !link.busy, 3000, s.words);
        }
        assertEquals(before + 4, asked.stream().filter("Wheels off the ground"::equals).count(), "arm, drive, cut the mobile network, stop the Pi asked");
        assertTrue(link.done, "every link step passed: " + link.passed);
        next();
        assertEquals("FIRST DRIVE", wizard.titleText(), "the last step");
        // no page asked the rover for a mode (a self-driving one while disarmed breaks ArduRover 4.7.3 until a restart)
        assertTrue(board.commands.stream().noneMatch(x -> Math.round(x[0]) == 176), "no DO_SET_MODE");
        assertEquals(List.of(), board.setModes, "no SET_MODE");
        click(footer("FINISH"));
        assertTrue(asked.contains("finished"), "FINISH ran the guide's end: " + asked);
    }

    @Test
    void aCopterOnUsbIsNotARoverAndNothingIsWritten() throws Exception {
        board.mavType = 2; // a quad's heartbeat
        open();
        for (int i = 0; i < 4; i++) next();
        RoverSetupPages.PixhawkPage px = page(RoverSetupPages.PixhawkPage.class);
        waitForOnSwing(() -> state.found != null && text(px).contains("This is a drone's board. Use ArduPilot drone setup."), 10_000, text(px));
        assertFalse(nextOn(), "no NEXT past a copter");
        assertEquals("This is a drone's board. Use ArduPilot drone setup.", px.status(), "the footer says why");
        int sets = board.sets;
        Thread.sleep(300);
        assertEquals(sets, board.sets, "nothing written");
    }
}
