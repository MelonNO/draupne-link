package de.droiddrone.pc.gui;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.fleet.Fleet;
import de.droiddrone.testing.Waits;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import javax.swing.SwingUtilities;

import org.junit.jupiter.api.Test;

/**
 * Round 11: the tour's rover is made as DEMO's are since 3 Dec night (DemoRovers.startLater): the window's thread asks
 * and goes on, the rover - the real Pi program on loopback with a made-up Pixhawk and camera - comes back to it when up;
 * its name is the tour's at once (gone with the tour even if it never comes up); the tour's end closes it off the
 * window's thread and takes it off this PC's lists. A fleet without an announcement file: nothing written to this PC.
 */
class TourRoverStartTest {
    private static <T> T onSwing(java.util.function.Supplier<T> read) throws Exception {
        java.util.concurrent.atomic.AtomicReference<T> got = new java.util.concurrent.atomic.AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> got.set(read.get()));
        return got.get();
    }

    @Test
    void theRoverIsMadeOffTheWindowsThreadAndGoesWithTheTour() throws Exception {
        List<String> lines = new CopyOnWriteArrayList<>(), ours = new CopyOnWriteArrayList<>(), forgot = new CopyOnWriteArrayList<>();
        Fleet fleet = new Fleet(PcConfig.defaults(), null, lines::add);
        // (its own names: the made-up window has fields called log and traced)
        TourRoverWalkTest.Window w = new TourRoverWalkTest.Window() {
            @Override
            public Fleet tourFleet() {
                return fleet;
            }

            @Override
            public void log(String line) {
                lines.add(line);
            }

            @Override
            public void traces(List<String> names) {
                ours.addAll(names);
            }

            @Override
            public void forget(List<String> names) {
                forgot.addAll(names);
            }
        };
        TourRover part = new TourRover(w);
        long[] tookMs = {-1};
        boolean[] asked = {false};
        try {
            SwingUtilities.invokeAndWait(() -> {
                long t0 = System.nanoTime();
                asked[0] = part.startLater(true);
                tookMs[0] = (System.nanoTime() - t0) / 1_000_000;
            });
            assertTrue(asked[0], "asked: " + lines);
            assertTrue(tookMs[0] < 250, "the window's thread went on at once: " + tookMs[0] + " ms");
            assertFalse(ours.isEmpty(), "its name is the tour's at once");
            Waits.waitForOnSwing(part::started, 20_000, "the rover up: " + lines);
            String name = onSwing(part::name);
            assertTrue(name.startsWith("Rover"), name);
            assertTrue(ours.contains(name), ours + " holds " + name);
            assertEquals(1, fleet.extras().size(), "announced in the tour's fleet");
            assertFalse(onSwing(part::armed), "it starts disarmed");
            boolean[] ran = {false};
            SwingUtilities.invokeAndWait(() -> part.whenUp(() -> ran[0] = true));
            assertTrue(ran[0], "up: a step waiting for it goes on at once");

            SwingUtilities.invokeAndWait(part::close);
            assertFalse(onSwing(part::started), "gone with the tour");
            assertTrue(forgot.contains(name), "off this PC's lists: " + forgot);
            Waits.waitFor(() -> fleet.extras().isEmpty(), 10_000, "its announcement withdrawn", lines);
        } finally {
            SwingUtilities.invokeAndWait(part::close);
            fleet.close();
        }
    }
}
