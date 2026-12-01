package de.droiddrone.pc.gui;

import de.droiddrone.pc.PossiblyFlying;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-12-01 (F-178): the tour (and the Overwatch and Fleet demos) doesn't start while a drone on this PC may be flying.
 * Read from the code: its steps ask to close the virtual fleet (in the lab, the drones in the air), hide the map window,
 * turn FOLLOW off and move the map to drones of its own, and ask for PILOT UAV on one of them. Its own flag here
 * (PossiblyFlying's), never this PC's.
 */
class TourInTheAirTest {
    private final long[] now = {1_000_000};
    private final PossiblyFlying flag = new PossiblyFlying(() -> now[0]);

    @Test
    void aDroneArmedNowOrLostArmedKeepsTheTourFromStarting() {
        assertNull(Tour.whyNotNow(flag), "nothing flies: it starts");
        PossiblyFlying.Word[] word = {new PossiblyFlying.Word(true, now[0])};
        Object link = new Object();
        flag.attach(link, "MobileAlpha", () -> word[0]);
        assertEquals(Tour.NOT_IN_THE_AIR, Tour.whyNotNow(flag), "armed now");
        now[0] += 5000;
        flag.detach(link); // the link ended while it said armed: it may still fly (the lost-drone window)
        assertEquals(Tour.NOT_IN_THE_AIR, Tour.whyNotNow(flag), "lost armed");
        now[0] += PossiblyFlying.LOST_DRONE_WINDOW_MS + 1000;
        assertNull(Tour.whyNotNow(flag), "the window over: it starts");

        Object again = new Object();
        word[0] = new PossiblyFlying.Word(false, now[0]);
        flag.attach(again, "MobileAlpha", () -> word[0]);
        assertNull(Tour.whyNotNow(flag), "linked and DISARMED: it starts");
    }

    @Test
    void itsWordIsShortAndSaysWhatToDo() {
        assertTrue(Tour.NOT_IN_THE_AIR.startsWith("Land first"), Tour.NOT_IN_THE_AIR);
        assertTrue(Tour.NOT_IN_THE_AIR.length() <= 70, Tour.NOT_IN_THE_AIR);
    }
}
