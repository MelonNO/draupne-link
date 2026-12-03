package de.droiddrone.pc.rover.demo;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.pc.Names;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.fleet.Fleet;
import de.droiddrone.testing.Waits;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import javax.swing.SwingUtilities;

import org.junit.jupiter.api.Test;

/**
 * The real-window suite of 3 Dec (run 1203-0414-ui, three thread dumps): DEMO mode froze the window 1.2 - 1.3 s - its two
 * rovers were made on the window's thread (DemoMode.startRovers: each one's Pi program loads ffmpeg's natives for its
 * camera). They are made in a lane of their own now: the window's thread hands the work over and goes on; the rovers come
 * back to it when up. A stop while they are still being made (End demo at once) closes them as soon as they are; a start
 * after it waits for that close (one lane: never two sets of DEMO rovers on the same loopback addresses and names).
 */
class DemoRoversStartTest {
    private static Fleet fleet(List<String> log) throws Exception {
        return new Fleet(PcConfig.defaults(), null, log::add);
    }

    @Test
    void theWindowsThreadHandsTheWorkOverAndGoesOn() throws Exception {
        List<String> log = new CopyOnWriteArrayList<>();
        Fleet fleet = fleet(log);
        AtomicReference<Thread> built = new AtomicReference<>(), told = new AtomicReference<>();
        AtomicReference<DemoRovers> got = new AtomicReference<>();
        long[] tookMs = {-1};
        try {
            SwingUtilities.invokeAndWait(() -> {
                long t0 = System.nanoTime();
                DemoRovers.startLater(fleet, 59.9, 10.7, DemoRovers.COUNT, false, 100, line -> {
                    if (line.startsWith("Rovers:") && line.contains("up")) built.set(Thread.currentThread());
                    log.add(line);
                }, s -> {
                    told.set(Thread.currentThread());
                    got.set(s.take());
                });
                tookMs[0] = (System.nanoTime() - t0) / 1_000_000;
            });
            Waits.waitFor(() -> got.get() != null, 20_000, "the rovers back on the window's thread", log);
            assertNotNull(built.get(), "made: " + log);
            assertFalse(built.get().getName().startsWith("AWT-EventQueue"), "made off the window's thread: " + built.get().getName());
            assertTrue(told.get().getName().startsWith("AWT-EventQueue"), "handed back on the window's thread: " + told.get().getName());
            assertTrue(tookMs[0] < 250, "the window's thread went on at once: " + tookMs[0] + " ms");
            assertTrue(got.get().running(), "up");
            assertEquals(DemoRovers.COUNT, fleet.extras().size(), "announced");
        } finally {
            DemoRovers r = got.get();
            if (r != null) r.close();
            fleet.close();
        }
    }

    @Test
    void aStopWhileTheyAreMadeClosesThemAndTheNextStartWaitsForThat() throws Exception {
        List<String> log = new CopyOnWriteArrayList<>();
        Fleet fleet = fleet(log);
        AtomicReference<DemoRovers.Starting> first = new AtomicReference<>(), second = new AtomicReference<>();
        AtomicReference<DemoRovers> firstGot = new AtomicReference<>(), secondGot = new AtomicReference<>();
        List<String> order = new CopyOnWriteArrayList<>();
        try {
            SwingUtilities.invokeAndWait(() -> {
                // End demo at once: dropped before (or while) they are made
                first.set(DemoRovers.startLater(fleet, 59.9, 10.7, DemoRovers.COUNT, false, 100, line -> order.add("1 " + line), s -> {
                    order.add("1 back");
                    firstGot.set(s.take());
                }));
                first.get().drop();
                // Demo mode again at once: the same loopback addresses, free only once the first two are closed
                second.set(DemoRovers.startLater(fleet, 59.9, 10.7, DemoRovers.COUNT, false, 100, line -> order.add("2 " + line), s -> {
                    order.add("2 back");
                    secondGot.set(s.take());
                }));
            });
            int z = Names.LETTERS.length - 1;
            assertEquals(List.of(Names.Kind.ROVER.name(z), Names.Kind.ROVER.name(z - 1)), first.get().names(), "named at once, before they are up");
            assertTrue(java.util.Collections.disjoint(first.get().names(), second.get().names()),
                    "never two with one name: " + first.get().names() + " " + second.get().names());
            Waits.waitFor(() -> secondGot.get() != null, 20_000, "the second start's rovers", order);
            assertNull(firstGot.get(), "a dropped start hands nothing back: " + order);
            int gone = order.indexOf("1 Rovers: gone."), up2 = -1;
            for (int i = 0; i < order.size(); i++) if (order.get(i).startsWith("2 Rovers:") && order.get(i).contains("up")) up2 = i;
            assertTrue(gone >= 0 && up2 > gone, "the first two closed before the next two came up: " + order);
            assertEquals(second.get().names(), secondGot.get().names(), "up with the names claimed: " + order);
            assertEquals(DemoRovers.COUNT, fleet.extras().size(), "only the second two announced");
        } finally {
            DemoRovers r = secondGot.get();
            if (r != null) r.close();
            fleet.close();
        }
    }

    @Test
    void aStopAfterTheyAreMadeButBeforeTheyAreTakenClosesThem() throws Exception {
        List<String> log = new CopyOnWriteArrayList<>();
        Fleet fleet = fleet(log);
        AtomicReference<DemoRovers.Starting> s = new AtomicReference<>();
        try {
            SwingUtilities.invokeAndWait(() -> s.set(DemoRovers.startLater(fleet, 59.9, 10.7, 1, false, 100, log::add, x -> { })));
            Waits.waitFor(() -> log.stream().anyMatch(l -> l.startsWith("Rovers:") && l.contains("up")), 20_000, "made", log);
            SwingUtilities.invokeAndWait(() -> s.get().drop());
            Waits.waitFor(() -> log.contains("Rovers: gone."), 20_000, "closed after the stop", log);
            Waits.waitFor(() -> fleet.extras().isEmpty(), 5000, "the announcement withdrawn", log);
            SwingUtilities.invokeAndWait(() -> assertNull(s.get().take(), "nothing to take once dropped"));
            try (DemoRovers again = new DemoRovers(fleet, 59.9, 10.7, 1, false, 100, log::add)) {
                assertEquals(s.get().names(), again.names(), "its name free again");
            }
        } finally {
            fleet.close();
        }
    }
}
