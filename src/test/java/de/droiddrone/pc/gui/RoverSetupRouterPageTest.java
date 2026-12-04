package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.setup.RoverSetupSteps;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.AbstractButton;
import javax.swing.JPasswordField;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static de.droiddrone.testing.Waits.waitForOnSwing;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 8: the router page for a router that is already set up - CHECK runs the check through the rover's Pi and shows
 * its lines; the admin password, the APN and CONFIRM are greyed with the reason when this PC does not set routers up.
 */
class RoverSetupRouterPageTest {
    private WizardDialog wizard;
    private RoverSetupPiPages.RouterPage page;
    private volatile int checks, applies;

    /** A router this PC only checks: two lines, done. */
    private final RoverSetupSteps.Router router = new RoverSetupSteps.Router() {
        @Override
        public RoverSetupSteps.Outcome reachable() {
            return RoverSetupSteps.Outcome.no("not this one");
        }

        @Override
        public List<String> plan(String apn) {
            return List.of("Set up in the router's own page for now.");
        }

        @Override
        public RoverSetupSteps.Outcome apply(char[] pw, String apn, Consumer<String> log) {
            applies++;
            return RoverSetupSteps.Outcome.no("no");
        }

        @Override
        public RoverSetupSteps.Outcome check(Consumer<String> log) {
            checks++;
            log.accept("OK: gateway 192.168.144.1 answers.");
            log.accept("OK: internet.");
            return RoverSetupSteps.Outcome.ok("The router is ready for the rover.");
        }

        @Override
        public String setUpRefused() {
            return "Set up in the router's own page for now: this PC only checks it.";
        }
    };

    @BeforeEach
    void setUp() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            Theme.install();
            RoverSetupPages.State state = new RoverSetupPages.State();
            RoverSetupSteps later = RoverSetupSteps.later();
            state.steps = new RoverSetupSteps(router, later.pi, later.camera, later.link);
            page = new RoverSetupPiPages.RouterPage(state);
            wizard = RoverSetupPages.create(null, state, List.of(page), () -> { });
            wizard.pack();
        });
    }

    @AfterEach
    void tearDown() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            if (wizard != null && wizard.isDisplayable()) wizard.closeAs("test over");
        });
    }

    private static <T extends Component> List<T> all(Component root, Class<T> type) {
        List<T> out = new ArrayList<>();
        if (type.isInstance(root)) out.add(type.cast(root));
        if (root instanceof Container c) for (Component x : c.getComponents()) out.addAll(all(x, type));
        return out;
    }

    private AbstractButton button(String text) {
        for (AbstractButton b : all(page.view(), AbstractButton.class)) if (text.equalsIgnoreCase(b.getText())) return b;
        return null;
    }

    private String text() {
        StringBuilder sb = new StringBuilder();
        for (JTextArea a : all(page.view(), JTextArea.class)) sb.append(a.getText());
        for (javax.swing.JLabel l : all(page.view(), javax.swing.JLabel.class)) sb.append(l.getText()).append('\n');
        return sb.toString();
    }

    @Test
    void checkShowsTheLinesAndTheSetupIsGreyedWithItsReason() throws Exception {
        AbstractButton check = button("CHECK"), confirm = button("CONFIRM");
        assertNotNull(check, "a CHECK button");
        assertNotNull(confirm, "CONFIRM stays, greyed");
        assertFalse(confirm.isEnabled(), "CONFIRM greyed");
        assertFalse(all(page.view(), JPasswordField.class).get(0).isEnabled(), "the password greyed");
        for (JTextField f : all(page.view(), JTextField.class)) assertFalse(f.isEnabled(), "the APN greyed");
        // the page's lines are put on it by the window's thread a moment after the page is built (GitHub's run of 4 Dec
        // read it in between): wait for the line itself
        waitForOnSwing(() -> text().contains("this PC only checks it"), 5000, "the reason on the page");
        assertEquals(0, checks, "nothing asked when the page opens");
        SwingUtilities.invokeAndWait(check::doClick);
        // the outcome line reaches the page a moment after the step is done (seen under load): wait for the line itself
        waitForOnSwing(() -> page.done && text().contains("The router is ready for the rover."), 5000, "checked, with its outcome line");
        assertTrue(text().contains("OK: gateway 192.168.144.1 answers."), text());
        assertTrue(text().contains("The router is ready for the rover."), text());
        SwingUtilities.invokeAndWait(confirm::doClick);
        assertEquals(0, applies, "nothing applied");
    }
}
