package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.setup.RoverSetupSteps;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.AbstractButton;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;

import static de.droiddrone.testing.Waits.waitFor;
import static de.droiddrone.testing.Waits.waitForOnSwing;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 8: the link check's page around the real steps - WHEELS OFF THE GROUND before every moving step (CANCEL: nothing
 * run), the steps' question to the pilot through the page's dialog from the wizard's worker, DISARM while a step runs
 * (it wins), and the guide closed mid-way (the link's close: neutral, disarm). The window is never shown.
 */
class RoverSetupLinkPageTest {
    private final List<String> calls = new CopyOnWriteArrayList<>();
    private final List<String> dialogs = new CopyOnWriteArrayList<>();
    private volatile int answer = javax.swing.JOptionPane.OK_OPTION;
    private final CountDownLatch release = new CountDownLatch(1);
    private WizardDialog wizard;
    private RoverSetupPiPages.LinkPage page;

    /** A made-up link: each step written down; DRIVE waits until released (a step that runs); STOP_PI asks the pilot. */
    private final RoverSetupSteps.Link link = new RoverSetupSteps.Link() {
        private volatile Predicate<String> ask = q -> false;

        @Override
        public RoverSetupSteps.Outcome run(RoverSetupSteps.LinkStep step, Consumer<String> log) {
            calls.add("run " + step);
            if (step == RoverSetupSteps.LinkStep.DRIVE) {
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return RoverSetupSteps.Outcome.no("DISARM pressed: disarmed.");
            }
            if (step == RoverSetupSteps.LinkStep.STOP_PI) {
                boolean yes = ask.test("Did the wheels stop?");
                calls.add("pilot said " + yes);
                return yes ? RoverSetupSteps.Outcome.ok("stopped") : RoverSetupSteps.Outcome.no("STOP");
            }
            return RoverSetupSteps.Outcome.ok(step + " ok");
        }

        @Override
        public void pilot(Predicate<String> a) {
            ask = a;
        }

        @Override
        public void close() {
            calls.add("close");
        }

        @Override
        public void abort() {
            calls.add("abort");
            release.countDown();
        }
    };

    @BeforeEach
    void setUp() throws Exception {
        Dialogs.testAnswers = (message, title) -> {
            dialogs.add(title + ": " + message);
            return answer;
        };
        SwingUtilities.invokeAndWait(() -> {
            Theme.install();
            RoverSetupPages.State state = new RoverSetupPages.State();
            state.steps = new RoverSetupSteps(RoverSetupSteps.later().router, RoverSetupSteps.later().pi, RoverSetupSteps.later().camera, link);
            page = new RoverSetupPiPages.LinkPage(state);
            wizard = RoverSetupPages.create(null, state, List.of(page), () -> { });
            wizard.pack();
        });
    }

    @AfterEach
    void tearDown() throws Exception {
        release.countDown();
        SwingUtilities.invokeAndWait(() -> {
            if (wizard != null && wizard.isDisplayable()) wizard.closeAs("test over");
        });
        Dialogs.testAnswers = null;
    }

    private static AbstractButton button(Component root, String text) {
        if (root instanceof AbstractButton b && text.equalsIgnoreCase(b.getText())) return b;
        if (root instanceof Container c) {
            for (Component x : c.getComponents()) {
                AbstractButton b = button(x, text);
                if (b != null) return b;
            }
        }
        return null;
    }

    private void click(RoverSetupSteps.LinkStep s) throws Exception {
        AbstractButton b = button(page.view(), s.words.toUpperCase(java.util.Locale.ROOT));
        assertNotNull(b, "a button for " + s);
        SwingUtilities.invokeAndWait(b::doClick);
    }

    @Test
    void cancelAtTheWheelsQuestionRunsNothing() throws Exception {
        answer = javax.swing.JOptionPane.CANCEL_OPTION;
        click(RoverSetupSteps.LinkStep.ARM);
        waitForOnSwing(() -> !page.busy, 2000, "idle");
        assertTrue(dialogs.stream().anyMatch(d -> d.startsWith("Wheels off the ground")), dialogs.toString());
        assertFalse(calls.contains("run ARM"), "CANCEL: nothing run " + calls);
        answer = javax.swing.JOptionPane.OK_OPTION;
        click(RoverSetupSteps.LinkStep.ARM);
        waitFor(() -> calls.contains("run ARM"), 3000, "OK: ARM run");
    }

    @Test
    void theStepsQuestionReachesThePilotFromTheWorker() throws Exception {
        answer = javax.swing.JOptionPane.YES_OPTION; // OK_OPTION and YES_OPTION are both 0
        click(RoverSetupSteps.LinkStep.STOP_PI);
        waitFor(() -> calls.contains("pilot said true"), 5000, "asked: " + calls + " " + dialogs);
        assertTrue(dialogs.stream().anyMatch(d -> d.startsWith("Link check: Did the wheels stop?")), dialogs.toString());
        waitForOnSwing(() -> page.passed.contains(RoverSetupSteps.LinkStep.STOP_PI), 3000, "passed");
    }

    @Test
    void disarmWhileAStepRunsWins() throws Exception {
        click(RoverSetupSteps.LinkStep.DRIVE);
        waitForOnSwing(() -> page.busy && calls.contains("run DRIVE"), 3000, "DRIVE runs");
        click(RoverSetupSteps.LinkStep.DISARM);
        waitFor(() -> calls.contains("abort"), 3000, "DISARM: abort " + calls);
        waitForOnSwing(() -> !page.busy, 3000, "the step ended");
        assertFalse(page.passed.contains(RoverSetupSteps.LinkStep.DRIVE));
    }

    @Test
    void closingTheGuideClosesTheLink() throws Exception {
        click(RoverSetupSteps.LinkStep.CONNECT);
        waitFor(() -> calls.contains("run CONNECT"), 3000, "connected");
        SwingUtilities.invokeAndWait(() -> wizard.closeAs("CLOSE"));
        waitFor(() -> calls.contains("close"), 3000, "closed: " + calls);
    }
}
