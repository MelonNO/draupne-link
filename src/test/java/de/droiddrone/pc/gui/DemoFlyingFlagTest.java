package de.droiddrone.pc.gui;

import de.droiddrone.pc.Names;
import de.droiddrone.pc.PossiblyFlying;
import org.junit.jupiter.api.Test;

import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-26 Q-99 demo: DEMO's made-up drones never hold this PC back - map tiles, clips, previews and downloads at full
 * speed, alerts not quiet - while the SITL lab's and the virtual fleet program's count as before (their own tests
 * check that), a real phone always does, and with the lab running beside DEMO everything does.
 */
class DemoFlyingFlagTest {
    private static final long NOW = 1_764_150_000_000L;
    private static final Names.Entry MADE_UP = new Names.Entry("MobileZulu", Names.Kind.PHONE, "127.0.0.11", "VIRTUAL DRONE", "virtual fleet", "", NOW, true);
    private static final Names.Entry REAL = new Names.Entry("MobileAlpha", Names.Kind.PHONE, "100.64.0.7", "", "phone", "", NOW, true);

    @Test
    void onlyDemosMadeUpDronesAreLeftOut() {
        assertTrue(MADE_UP.isVirtual());
        assertFalse(REAL.isVirtual());
        assertFalse(MainWindow.countsAsFlying(MADE_UP, true, false), "DEMO's made-up drone: nothing real flies");
        assertTrue(MainWindow.countsAsFlying(MADE_UP, false, false), "the virtual fleet program's (no DEMO): as before");
        assertTrue(MainWindow.countsAsFlying(MADE_UP, false, true), "the SITL lab's: as before");
        assertTrue(MainWindow.countsAsFlying(MADE_UP, true, true), "the lab beside DEMO: everything counts");
        assertTrue(MainWindow.countsAsFlying(REAL, true, false), "a real phone in DEMO counts");
        assertTrue(MainWindow.countsAsFlying(REAL, false, false));
        assertTrue(MainWindow.countsAsFlying(null, true, false), "not known: counts");
    }

    /** As MainWindow.connect attaches a link: armed and then lost armed - DEMO's leaves the flag down, the lab's holds it. */
    @Test
    void anArmedDemoDroneLostArmedHoldsNothingTheLabsHoldsItsWindow() {
        long[] clock = {1_000_000};
        PossiblyFlying flag = new PossiblyFlying(() -> clock[0]);
        Supplier<PossiblyFlying.Word> armed = () -> new PossiblyFlying.Word(true, clock[0]);

        Object demoLink = new Object();
        if (MainWindow.countsAsFlying(MADE_UP, true, false)) flag.attach(demoLink, MADE_UP.name(), armed);
        assertFalse(flag.holds(), "armed in DEMO: the map and downloads go on");
        flag.detach(demoLink); // its link lost while armed (a NET LOSS from DEMO CONTROLS, the BTR crash)
        clock[0] += 1000;
        assertFalse(flag.holds(), "no lost-drone window either");
        assertNull(flag.reason());

        Object labLink = new Object();
        if (MainWindow.countsAsFlying(MADE_UP, false, true)) flag.attach(labLink, MADE_UP.name(), armed);
        assertTrue(flag.holds(), "the lab's armed drone holds it");
        clock[0] += 500;
        flag.detach(labLink);
        clock[0] += PossiblyFlying.LOST_DRONE_WINDOW_MS - 5000;
        assertTrue(flag.holds(), "and its lost-drone window, as before");
        clock[0] += 10_000;
        assertFalse(flag.holds(), "until the window ends");
    }
}
