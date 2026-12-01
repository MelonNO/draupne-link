package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static de.droiddrone.testing.Waits.waitForOnSwing;
import static org.junit.jupiter.api.Assertions.*;

/**
 * F-073 (the bench's guide-first-start, 1.0.71): the setup guide said "STEP 1 OF 9" on its first page, then "STEP 2 OF
 * 8". The last of the checks that decide the skipped steps was counted as done before its result was in, so its page
 * still counted as shown. The count is now right from the first page, or has no total until it is known. Never shown
 * on screen.
 */
class WizardStepCountTest {
    private static class Plain extends WizardDialog.Page {
        @Override
        String title() {
            return "Test";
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

    /** A step whose check (in the background, as the PC's steps do) finds it done: then it is skipped. */
    private static final class Checked extends Plain {
        final CountDownLatch answer = new CountDownLatch(1);
        private boolean done;

        @Override
        boolean isApplicable() {
            return !done;
        }

        @Override
        void prepare() {
            background(() -> {
                try {
                    return answer.await(20, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    return false;
                }
            }, found -> done = Boolean.TRUE.equals(found));
        }
    }

    private static WizardDialog open(Checked checked) throws Exception {
        return open(List.of(new Plain(), checked, new Plain()));
    }

    private static WizardDialog open(List<WizardDialog.Page> pages) throws Exception {
        WizardDialog[] w = new WizardDialog[1];
        SwingUtilities.invokeAndWait(() -> {
            w[0] = new WizardDialog(null, "Drone setup", pages, null);
            w[0].pack(); // displayable as when open, never shown
        });
        return w[0];
    }

    /** 2026-12-01 (F-245): a page with a title of its own. */
    private static class Named extends Plain {
        private final String name;

        Named(String name) {
            this.name = name;
        }

        @Override
        String title() {
            return name;
        }
    }

    /**
     * 2026-12-01 (F-245): a step whose check finds it done, and that asks again while shown (its first refresh), as PC
     * setup's TAILSCALE ON THIS PC does.
     */
    private static final class Polling extends Named {
        final CountDownLatch answer = new CountDownLatch(1);
        private volatile boolean done;
        volatile boolean polled;

        Polling(String name) {
            super(name);
        }

        @Override
        boolean isApplicable() {
            return !done;
        }

        @Override
        void prepare() {
            background(() -> {
                try {
                    return answer.await(20, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    return false;
                }
            }, found -> done = Boolean.TRUE.equals(found));
        }

        @Override
        void refresh() {
            if (polled) return;
            polled = true;
            background(() -> true, r -> { });
        }
    }

    private static String title(WizardDialog w) throws Exception {
        String[] text = new String[1];
        SwingUtilities.invokeAndWait(() -> text[0] = w.titleText());
        return text[0];
    }

    private static javax.swing.JButton button(java.awt.Container in, String text) {
        for (java.awt.Component c : in.getComponents()) {
            if (c instanceof javax.swing.JButton b && text.equals(b.getText())) return b;
            if (c instanceof java.awt.Container k) {
                javax.swing.JButton b = button(k, text);
                if (b != null) return b;
            }
        }
        return null;
    }

    /**
     * F-245 (2026-12-01, the window scenes' baseline-tools-guides-phone): PC setup on a set-up PC opened on TAILSCALE ON
     * THIS PC, done, counted "STEP 1 OF 1" - the first page was chosen before its check answered. Every check in, a step
     * found done gives way to the first step not done: here THE PC IS READY, STEP 1 OF 1.
     */
    @Test
    void aStepFoundDoneAsTheGuideOpensGivesWayToTheFirstStepNotDone() throws Exception {
        Polling tailscale = new Polling("Tailscale on this PC");
        WizardDialog w = open(List.of(tailscale, new Named("The PC is ready")));
        try {
            assertEquals("TAILSCALE ON THIS PC", title(w), "shown while its check is out");
            tailscale.answer.countDown();
            waitForOnSwing(() -> w.stepCounterText().contains("OF"), 5000, "the step count");
            assertEquals("THE PC IS READY", title(w), "the step found done is not shown");
            assertEquals("STEP 1 OF 1", counter(w));
        } finally {
            close(w);
        }
    }

    /**
     * F-245: the shown step's own poll, started right after the checks, ended the wait for them one check early - the
     * count came while the check was out ("STEP 1 OF 2"), and the step it found done stayed.
     */
    @Test
    void theShownStepsOwnPollIsNotTakenForItsCheck() throws Exception {
        Polling tailscale = new Polling("Tailscale on this PC");
        WizardDialog w = open(List.of(tailscale, new Named("The PC is ready")));
        try {
            waitForOnSwing(() -> tailscale.polled && w.stepCounterText().startsWith("STEP"), 5000, "its poll, and the step after the second's wait");
            Thread.sleep(300);
            assertEquals("STEP 1", counter(w), "no total while its check is out");
            tailscale.answer.countDown();
            waitForOnSwing(() -> w.stepCounterText().contains("OF"), 5000, "the step count");
            assertEquals("THE PC IS READY", title(w));
            assertEquals("STEP 1 OF 1", counter(w));
        } finally {
            close(w);
        }
    }

    /**
     * F-245: a step the pilot went on to before its check answered is never changed under them, and is counted - it
     * and the next page were both "STEP 2 OF 2".
     */
    @Test
    void aStepThePilotMovedToStaysWhenItsCheckFindsItDoneAndIsCounted() throws Exception {
        Polling firewall = new Polling("Firewall");
        WizardDialog w = open(List.of(new Named("Tailscale"), firewall, new Named("Ready")));
        try {
            SwingUtilities.invokeAndWait(() -> button(w.getContentPane(), "NEXT").doClick());
            assertEquals("FIREWALL", title(w));
            firewall.answer.countDown();
            waitForOnSwing(() -> w.stepCounterText().contains("OF"), 5000, "the step count");
            assertEquals("FIREWALL", title(w), "the page the pilot looks at stays");
            assertEquals("STEP 2 OF 3", counter(w), "and counts as a step");
            SwingUtilities.invokeAndWait(() -> button(w.getContentPane(), "NEXT").doClick());
            assertEquals("READY", title(w));
            assertEquals("STEP 3 OF 3", counter(w), "the next page is the next step");
        } finally {
            close(w);
        }
    }

    private static String counter(WizardDialog w) throws Exception {
        String[] text = new String[1];
        SwingUtilities.invokeAndWait(() -> text[0] = w.stepCounterText());
        return text[0];
    }

    private static void close(WizardDialog w) throws Exception {
        SwingUtilities.invokeAndWait(() -> w.closeAs("test"));
    }

    @Test
    void theFirstPagesCountLeavesOutTheStepItsCheckSkips() throws Exception {
        Checked checked = new Checked();
        WizardDialog w = open(checked);
        try {
            assertFalse(counter(w).contains("OF"), "no total while the check is out: " + counter(w));
            checked.answer.countDown();
            waitForOnSwing(() -> w.stepCounterText().contains("OF"), 5000, "the step count");
            assertEquals("STEP 1 OF 2", counter(w), "the skipped step is not counted");
        } finally {
            close(w);
        }
    }

    @Test
    void aCheckSlowerThanTheSecondsWaitShowsNoTotalThenTheRightOne() throws Exception {
        Checked checked = new Checked();
        WizardDialog w = open(checked);
        try {
            waitForOnSwing(() -> w.stepCounterText().startsWith("STEP"), 5000, "the step shown after the second's wait");
            assertEquals("STEP 1", counter(w), "no total until it is known");
            checked.answer.countDown();
            waitForOnSwing(() -> w.stepCounterText().contains("OF"), 5000, "the step count");
            assertEquals("STEP 1 OF 2", counter(w));
        } finally {
            close(w);
        }
    }
}
