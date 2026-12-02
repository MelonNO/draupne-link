package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.setup.FakeRoverBoard;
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
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static de.droiddrone.testing.Waits.waitForOnSwing;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The rover guide's safety findings (review R4, 2 Dec), each walked through the real pages against made-up boards on
 * made-up USB, never shown: a drone's board gets no firmware offer; a different board after RESTART PIXHAWK is refused
 * and nothing is written to it; leaving OUTPUTS cancels what was about to move; the switch script's CONFIRM and RESTART
 * say the diffs and gear will move to OFF, and ask first.
 */
class RoverSetupSafetyWalkTest {
    @TempDir
    Path home;
    private String oldHome;
    private final List<FakeRoverBoard> boards = new ArrayList<>();
    private volatile FakeRoverBoard onUsb;
    private WizardDialog wizard;
    private RoverSetupPages.State state;
    private List<WizardDialog.Page> pages;
    private final List<String> asked = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final List<String> messages = new java.util.concurrent.CopyOnWriteArrayList<>();
    private volatile int answer = javax.swing.JOptionPane.OK_OPTION;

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
        ArduUsb.use(p -> onUsb.reopen());
        Dialogs.testAnswers = (message, title) -> {
            asked.add(title);
            messages.add(String.valueOf(message));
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
        for (FakeRoverBoard b : boards) b.close();
        RoverSetupPages.restartWaitMs = 6000;
        RoverSetupBenchPages.OutputsPage.NEUTRAL_LEAD_MS = 700;
        RoverSetupPages.PixhawkPage.flasher = RoverSetupPages.PixhawkPage.REAL_FLASHER;
        System.setProperty("user.home", oldHome);
    }

    private FakeRoverBoard board() {
        FakeRoverBoard b = new FakeRoverBoard();
        boards.add(b);
        return b;
    }

    /** A board as the settings left it: steering 1, throttle 2, the script's outputs, scripting on, the script running. */
    private FakeRoverBoard setUpRover() {
        FakeRoverBoard b = board();
        for (Map.Entry<String, Integer> e : Map.of("SERVO2_FUNCTION", 70, "SERVO3_FUNCTION", 94, "SERVO4_FUNCTION", 95, "SERVO5_FUNCTION", 55,
                "SERVO6_FUNCTION", 96, "SCR_ENABLE", 1, "RCMAP_THROTTLE", 2, "RCMAP_PITCH", 12, "RCMAP_YAW", 11).entrySet()) {
            b.params.put(e.getKey(), (float) e.getValue());
        }
        b.folders.add(SwitchScript.CARD_DIR);
        b.files.put(SwitchScript.CARD_DIR + "/" + SwitchScript.NAME, SwitchScript.content());
        b.restart();
        return b;
    }

    private void open() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            state = new RoverSetupPages.State();
            state.backupDirForTest = home.resolve("backups");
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

    private void next() throws Exception {
        waitForOnSwing(() -> footer("NEXT").isEnabled(), 10_000, "NEXT on: " + wizard.titleText());
        click(footer("NEXT"));
    }

    @SuppressWarnings("unchecked")
    private <P extends WizardDialog.Page> P page(Class<P> type) {
        for (WizardDialog.Page p : pages) if (type.isInstance(p)) return (P) p;
        throw new AssertionError("no page " + type);
    }

    /** Through the router and Pi pages to the PIXHAWK page, the board found. */
    private RoverSetupPages.PixhawkPage toPixhawk() throws Exception {
        open();
        for (int i = 0; i < 4; i++) next();
        RoverSetupPages.PixhawkPage px = page(RoverSetupPages.PixhawkPage.class);
        waitForOnSwing(() -> state.found != null && !text(px).contains("Listening"), 10_000, "found");
        return px;
    }

    // ------------------------------------------------------------------ 1. a drone's board: no firmware offer

    @Test
    void aDronesBoardGetsNoFirmwareOfferAndTheConfirmNamesTheBoard() throws Exception {
        onUsb = board();
        onUsb.mavType = 2; // a quad's flight controller
        RoverSetupPages.PixhawkPage px = toPixhawk();
        waitForOnSwing(() -> text(px).contains("This is a drone's board. Use ArduPilot drone setup."), 5000, text(px));
        assertFalse(button(px.view(), "NEWEST ARDUROVER").isEnabled(), "no flash offer on a drone's board");
        assertFalse(button(px.view(), "FIRMWARE FILE...").isEnabled());
        SwingUtilities.invokeAndWait(() -> px.flash(true)); // even asked directly: nothing
        assertFalse(asked.contains("Firmware"), "not even asked: " + asked);
        assertTrue(onUsb.commands.stream().noneMatch(c -> Math.round(c[0]) == 246), "no restart into the bootloader");
        // a rover's board: offered, and the question names the board
        onUsb = board();
        click(button(px.view(), "SEARCH AGAIN"));
        waitForOnSwing(() -> state.isRover() && button(px.view(), "NEWEST ARDUROVER").isEnabled(), 10_000, text(px));
        answer = javax.swing.JOptionPane.CANCEL_OPTION;
        click(button(px.view(), "NEWEST ARDUROVER"));
        assertTrue(asked.contains("Firmware"), asked.toString());
        String q = messages.get(asked.lastIndexOf("Firmware"));
        assertTrue(q.contains("COMFAKE1") && q.contains("ArduPilot (made up)") && q.contains("ArduRover"), q);
        assertTrue(onUsb.commands.stream().noneMatch(c -> Math.round(c[0]) == 246), "CANCEL: nothing done");
    }

    // ------------------------------------------------------------------ 2. another board after a restart

    @Test
    void anotherBoardAfterTheRestartIsRefusedAndNothingIsWrittenToIt() throws Exception {
        FakeRoverBoard mine = setUpRover();
        onUsb = mine;
        toPixhawk();
        next();
        RoverSetupPixhawkPages.SettingsPage settings = page(RoverSetupPixhawkPages.SettingsPage.class);
        waitForOnSwing(() -> text(settings).contains("Compass and level: on CALIBRATE."), 10_000, "planned");
        // the restart window: another ArduRover on the cable
        FakeRoverBoard other = board();
        other.uid = 0x0FEDCBA987654321L;
        other.params.put("SCR_ENABLE", 1f);
        other.folders.add(SwitchScript.CARD_DIR);
        other.files.put(SwitchScript.CARD_DIR + "/toggle_old.lua", "SRV_Channels:set_output_pwm(94, 1500)".getBytes());
        onUsb = other;
        click(button(settings.view(), "RESTART PIXHAWK"));
        waitForOnSwing(() -> !settings.restarting, 15_000, "restart over");
        waitForOnSwing(() -> text(settings).contains("Not the same Pixhawk"), 5000, text(settings));
        assertNull(state.found, "the other board is not taken");
        int sets = other.sets;
        click(button(settings.view(), "CONFIRM"));
        Thread.sleep(500);
        assertEquals(sets, other.sets, "nothing written to the other board");
        assertTrue(other.ftpOps.isEmpty(), "its card not touched");
        assertTrue(other.files.containsKey(SwitchScript.CARD_DIR + "/toggle_old.lua"));
        // a non-rover after the restart: refused too
        onUsb = mine;
        mine.mavType = 2;
        click(button(page(RoverSetupPages.PixhawkPage.class).view(), "SEARCH AGAIN"));
        waitForOnSwing(() -> state.found != null, 10_000, "found");
        assertFalse(state.isRover());
    }

    // ------------------------------------------------------------------ 3. leaving OUTPUTS cancels what was about to move

    /** The OUTPUTS page shown on a set-up rover (found and read as the guide does), without walking the pages before. */
    private RoverSetupBenchPages.OutputsPage outputsShown() throws Exception {
        onUsb = setUpRover();
        open();
        ArduUsb.Found f = ArduUsb.find();
        assertNotNull(f);
        state.use(f);
        state.params = f.session().readAllParams(10_000);
        RoverSetupBenchPages.OutputsPage outs = page(RoverSetupBenchPages.OutputsPage.class);
        SwingUtilities.invokeAndWait(() -> {
            outs.view();
            outs.onShow();
        });
        return outs;
    }

    @Test
    void leavingOutputsCancelsAMoveAboutToStart() throws Exception {
        RoverSetupBenchPages.OutputsPage.NEUTRAL_LEAD_MS = 400;
        RoverSetupBenchPages.OutputsPage outs = outputsShown();
        Thread.sleep(300);
        // STEER RIGHT asked and answered, then BACK at once (the page left before the move ran)
        SwingUtilities.invokeAndWait(() -> {
            button(outs.view(), "STEER RIGHT").doClick();
            outs.onHide();
        });
        Thread.sleep(1500);
        assertTrue(onUsb.motorTests.isEmpty(), "nothing moved after the page was left: " + onUsb.motorTests.size());
        int frames = onUsb.overrides.size();
        Thread.sleep(500);
        assertEquals(frames, onUsb.overrides.size(), "no stick frames after the page was left");
        // shown again: a move works as before
        SwingUtilities.invokeAndWait(outs::onShow);
        click(button(outs.view(), "STEER RIGHT"));
        waitForOnSwing(() -> onUsb.motorTests.size() == 1 && !outs.busy, 5000, "steered once the page is back");
        SwingUtilities.invokeAndWait(outs::onHide);
        frames = onUsb.overrides.size();
        Thread.sleep(500);
        assertTrue(onUsb.overrides.size() <= frames + 1, "neutral sticks stopped with the page");
    }

    // ------------------------------------------------------------------ 4. the script's start moves the diffs and gear

    @Test
    void theScriptPageSaysTheDiffsAndGearMoveAndAsksFirst() throws Exception {
        onUsb = setUpRover();
        onUsb.files.clear(); // no script on the card yet
        open();
        ArduUsb.Found f = ArduUsb.find();
        state.use(f);
        state.params = f.session().readAllParams(10_000);
        RoverSetupPixhawkPages.ScriptPage script = page(RoverSetupPixhawkPages.ScriptPage.class);
        SwingUtilities.invokeAndWait(() -> {
            script.view();
            script.onShow();
        });
        waitForOnSwing(() -> text(script).contains("Then the scripts restart"), 10_000, "the card read");
        assertTrue(script.hint().contains("the diffs and gear move to OFF"), script.hint());
        assertTrue(text(script).contains("The diffs and gear will move to OFF"), text(script));
        // CONFIRM asks first; CANCEL writes nothing
        answer = javax.swing.JOptionPane.CANCEL_OPTION;
        click(button(script.view(), "CONFIRM"));
        assertTrue(asked.contains("Diffs and gear"), asked.toString());
        Thread.sleep(300);
        assertTrue(onUsb.ftpOps.stream().noneMatch(op -> op == 6 || op == 7), "nothing written: " + onUsb.ftpOps);
        int restarts = onUsb.restarts;
        click(button(script.view(), "RESTART PIXHAWK"));
        Thread.sleep(300);
        assertEquals(restarts, onUsb.restarts, "CANCEL: no restart");
        assertEquals(2, asked.stream().filter("Diffs and gear"::equals).count());
        // OK: written, and the script starts
        answer = javax.swing.JOptionPane.OK_OPTION;
        click(button(script.view(), "CONFIRM"));
        waitForOnSwing(() -> script.running, 10_000, "the script runs: " + text(script));
        // SETTINGS' RESTART PIXHAWK starts the script again: it asks too
        RoverSetupPixhawkPages.SettingsPage settings = page(RoverSetupPixhawkPages.SettingsPage.class);
        SwingUtilities.invokeAndWait(settings::view);
        answer = javax.swing.JOptionPane.CANCEL_OPTION;
        restarts = onUsb.restarts;
        click(button(settings.view(), "RESTART PIXHAWK"));
        Thread.sleep(300);
        assertEquals(restarts, onUsb.restarts, "CANCEL: no restart");
        assertEquals(4, asked.stream().filter("Diffs and gear"::equals).count(), "CONFIRM, RESTART, CONFIRM, SETTINGS' RESTART: each asked");
    }

    // ------------------------------------------------------------------ 1b. a new rover's board that runs other firmware

    /** The flashes asked for (a made-up flasher: nothing is written anywhere). */
    private final List<RoverSetupPages.FlashRequest> flashes = new java.util.concurrent.CopyOnWriteArrayList<>();

    private RoverSetupPages.PixhawkPage dronesBoardFound() throws Exception {
        RoverSetupPages.PixhawkPage.flasher = (r, st, fc, say) -> {
            flashes.add(r);
            return null;
        };
        onUsb = board();
        onUsb.mavType = 2; // what a factory board may say: a quad's firmware
        RoverSetupPages.PixhawkPage px = toPixhawk();
        waitForOnSwing(() -> text(px).contains("This is a drone's board. Use ArduPilot drone setup.") && text(px).contains("now ArduPilot 4.7.3, quad"),
                5000, text(px));
        return px;
    }

    @Test
    void aDronesBoardWithoutTheTickCanDoNothing() throws Exception {
        RoverSetupPages.PixhawkPage px = dronesBoardFound();
        assertFalse(button(px.view(), "NEWEST ARDUROVER").isEnabled(), "no one-click offer");
        AbstractButton make = button(px.view(), "MAKE THIS BOARD A ROVER");
        assertTrue(make.isShowing() || make.isVisible(), "the deliberate way is there");
        assertFalse(make.isEnabled(), "not without the tick");
        SwingUtilities.invokeAndWait(px::make); // even asked directly
        assertFalse(asked.contains("Make this board a rover"), asked.toString());
        assertEquals(List.of(), flashes, "nothing flashed");
    }

    @Test
    void withTheTickAndBothConfirmsTheRoverFirmwareIsAskedFor() throws Exception {
        RoverSetupPages.PixhawkPage px = dronesBoardFound();
        AbstractButton make = button(px.view(), "MAKE THIS BOARD A ROVER");
        click(button(px.view(), "This is the new rover's Pixhawk, not a drone's"));
        waitForOnSwing(make::isEnabled, 3000, "enabled once ticked");
        assertNotSame(make, wizard.getRootPane().getDefaultButton(), "never the default button");
        answer = javax.swing.JOptionPane.CANCEL_OPTION;
        click(make);
        assertEquals(List.of(), flashes, "CANCEL: nothing");
        answer = javax.swing.JOptionPane.OK_OPTION;
        click(make);
        waitForOnSwing(() -> flashes.size() == 1, 5000, "asked for");
        String q = messages.get(asked.lastIndexOf("Make this board a rover"));
        assertTrue(q.contains("COMFAKE1") && q.contains("ArduPilot (made up)") && q.contains("system id 1") && q.contains("ArduPilot 4.7.3, quad"), q);
        RoverSetupPages.FlashRequest r = flashes.get(0);
        assertTrue(r.makeRover(), "the deliberate way");
        assertEquals("COMFAKE1", r.port());
        assertEquals(53, r.boardId(), "the rover firmware of that board");
        assertNull(r.file(), "the newest ArduRover for it");
        assertEquals(2, asked.stream().filter("Make this board a rover"::equals).count());
    }

    @Test
    void anArmedDronesBoardIsRefused() throws Exception {
        RoverSetupPages.PixhawkPage px = dronesBoardFound();
        click(button(px.view(), "This is the new rover's Pixhawk, not a drone's"));
        onUsb.armed = true;
        waitForOnSwing(() -> state.fc().armedFlag(), 3000, "armed said");
        SwingUtilities.invokeAndWait(px::make);
        waitForOnSwing(() -> text(px).contains("Armed"), 3000, text(px));
        assertFalse(asked.contains("Make this board a rover"), "not even asked");
        assertEquals(List.of(), flashes);
    }

    @Test
    void noArduPilotHeardSaysHowToGoOn() throws Exception {
        onUsb = board();
        ArduUsb.use(p -> new de.droiddrone.pc.setup.ardu.MavSession.Wire() { // a port that says nothing (no firmware, a bootloader)
            public void write(byte[] data) {
            }

            public int read(byte[] buf, int timeoutMs) throws java.io.IOException {
                try {
                    Thread.sleep(Math.min(timeoutMs, 50));
                } catch (InterruptedException e) {
                    return 0;
                }
                return 0;
            }

            public void close() {
            }
        });
        open();
        for (int i = 0; i < 4; i++) next();
        RoverSetupPages.PixhawkPage px = page(RoverSetupPages.PixhawkPage.class);
        waitForOnSwing(() -> text(px).contains("Mission Planner"), 15_000, text(px));
        assertTrue(text(px).contains("first, then SEARCH AGAIN"), text(px));
    }
}
