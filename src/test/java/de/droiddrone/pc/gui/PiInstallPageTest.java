package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.setup.PiLogin;
import de.droiddrone.pc.rover.setup.PiSettings;
import de.droiddrone.pc.rover.setup.RoverSetupSteps;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.AbstractButton;
import javax.swing.JComboBox;
import javax.swing.JPasswordField;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import static de.droiddrone.testing.Waits.waitForOnSwing;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 8, SETUP &gt; ROVER's Pi install page (built, never shown): the PI list from the tailnet, the next free rover name,
 * the fields reaching CHECK and INSTALL as a login and settings, each click's password copy wiped when its step ends,
 * the password field emptied after a good install and when the guide closes. Made-up Pi steps; nothing is connected.
 */
class PiInstallPageTest {
    record Call(String what, String host, String user, boolean hadPassword, PiLogin login, PiSettings settings) {
    }

    final List<Call> calls = new CopyOnWriteArrayList<>();
    RoverSetupPiPages.PiInstallPage page;

    @BeforeEach
    void setUp() throws Exception {
        SwingUtilities.invokeAndWait(Theme::install);
        RoverSetupSteps.Pi pi = new RoverSetupSteps.Pi() {
            public String publicKey() {
                return null;
            }

            public RoverSetupSteps.Outcome find() {
                return RoverSetupSteps.Outcome.no("not used");
            }

            public RoverSetupSteps.Outcome install(String roverName, Consumer<String> log) {
                return RoverSetupSteps.Outcome.no("not used");
            }

            @Override
            public List<RoverSetupSteps.PiDevice> devices() {
                return List.of(new RoverSetupSteps.PiDevice("alpha-pi", "100.64.0.10", true), new RoverSetupSteps.PiDevice("old-pi", "100.64.0.11", false));
            }

            @Override
            public String nextName() {
                return "RoverCharlie";
            }

            @Override
            public RoverSetupSteps.Outcome check(PiLogin login, Consumer<String> log) {
                calls.add(new Call("check", login.host, login.user, login.hasPassword(), login, null));
                log.accept("Logged in.");
                return RoverSetupSteps.Outcome.ok("Ready to INSTALL.");
            }

            @Override
            public RoverSetupSteps.Outcome install(PiLogin login, PiSettings s, Consumer<String> log) {
                calls.add(new Call("install", login.host, login.user, login.hasPassword(), login, s));
                return RoverSetupSteps.Outcome.ok(s.name() + " found (100.64.0.10).");
            }
        };
        SwingUtilities.invokeAndWait(() -> {
            RoverSetupPages.State state = new RoverSetupPages.State();
            state.steps = RoverSetupSteps.later().withPi(pi);
            page = new RoverSetupPiPages.PiInstallPage(state);
            page.view();
        });
    }

    static <T extends Component> List<T> all(Component root, Class<T> type) {
        List<T> out = new ArrayList<>();
        collect(root, type, out);
        return out;
    }

    static <T extends Component> void collect(Component c, Class<T> type, List<T> out) {
        if (type.isInstance(c)) out.add(type.cast(c));
        if (c instanceof Container k) for (Component x : k.getComponents()) collect(x, type, out);
    }

    AbstractButton button(String text) {
        for (AbstractButton b : all(page.view(), AbstractButton.class)) if (text.equals(b.getText())) return b;
        throw new AssertionError("no button " + text);
    }

    @SuppressWarnings("unchecked")
    JComboBox<Object> combo() {
        return all(page.view(), JComboBox.class).get(0);
    }

    JPasswordField password() {
        return all(page.view(), JPasswordField.class).get(0);
    }

    List<JTextField> texts() {
        List<JTextField> out = new ArrayList<>();
        for (JTextField t : all(page.view(), JTextField.class)) if (!(t instanceof JPasswordField) && !SwingUtilities.isDescendingFrom(t, combo())) out.add(t);
        return out; // USER, ROVER NAME, CAMERA
    }

    @Test
    void theFieldsReachCheckAndInstallAndThePasswordIsWipedAfter() throws Exception {
        waitForOnSwing(() -> combo().getItemCount() == 2 && "RoverCharlie".equals(texts().get(1).getText()), 5000, "the list and the name");
        List<JTextField> t = texts();
        assertEquals("admin", t.get(0).getText(), "USER: admin by default");
        assertEquals(PiSettings.CAMERA, t.get(2).getText(), "CAMERA: the factory address");
        assertEquals("alpha-pi  100.64.0.10", combo().getEditor().getItem().toString(), "the first online device picked");

        SwingUtilities.invokeAndWait(() -> password().setText("made up 7731"));
        SwingUtilities.invokeAndWait(() -> button("CHECK").doClick());
        waitForOnSwing(() -> !calls.isEmpty() && !page.busy, 5000, "CHECK ran");
        Call c = calls.get(0);
        assertEquals("100.64.0.10", c.host(), "the device's address, not its text");
        assertEquals("admin", c.user());
        assertTrue(c.hadPassword());
        assertFalse(c.login().hasPassword(), "the click's copy wiped once CHECK ended");
        assertEquals("made up 7731", new String(password().getPassword()), "kept in the field for INSTALL");

        SwingUtilities.invokeAndWait(() -> combo().getEditor().setItem("192.0.2.26")); // typed by hand
        SwingUtilities.invokeAndWait(() -> button("INSTALL").doClick());
        waitForOnSwing(() -> page.done, 5000, "installed");
        Call i = calls.get(1);
        assertEquals("192.0.2.26", i.host());
        assertEquals("RoverCharlie", i.settings().name());
        assertEquals("", i.settings().port());
        assertEquals(PiSettings.CAMERA, i.settings().cameraUrl());
        assertEquals(PiSettings.FC_USB, i.settings().fc());
        assertFalse(i.login().hasPassword(), "wiped once INSTALL ended");
        assertEquals(0, password().getPassword().length, "the field emptied after a good install");
        assertNull(page.status(), "done");
    }

    @Test
    void aTypedNameIsKeptAndClosingEmptiesThePassword() throws Exception {
        SwingUtilities.invokeAndWait(() -> texts().get(1).setText("RoverDelta"));
        waitForOnSwing(() -> combo().getItemCount() == 2, 5000, "the list");
        assertEquals("RoverDelta", texts().get(1).getText(), "the next free name never over a typed one");
        SwingUtilities.invokeAndWait(() -> password().setText("made up 7731"));
        SwingUtilities.invokeAndWait(() -> page.closed());
        assertEquals(0, password().getPassword().length);
    }
}
