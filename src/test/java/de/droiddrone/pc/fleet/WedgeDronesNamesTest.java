package de.droiddrone.pc.fleet;

import de.droiddrone.pc.Names;
import de.droiddrone.pc.PcConfig;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-27 Q-99 demo (the pilot's own PC, 07:50: "Wedge: not started - no free drone names left"): the pilot's name map
 * had 12 phones, DEMO's own drones took 7 more names, and the wedge's ten didn't fit in the 26. The wedge now takes the
 * names left - never one of the pilot's phones' - down to one to fly and three to call.
 * <p>
 * 2026-11-27 Q-99 demo, shared world (the pilot's window, 08:12:18: a quick End demo and Demo mode, the wedge took ten
 * names before the virtual pilot PC's drone took one - "Demo: Virtual drone 7: up", "PCEcho: flying "): DEMO's own drones
 * take their names first, whenever they come up (Fleet.expectOwn), the wedge what is left; no drone is ever nameless or
 * shares a name.
 */
class WedgeDronesNamesTest {
    private static final double LAT = 59.91, LON = 10.73;

    /** A fleet whose name map has the pilot's phones on the first n letters (Alpha up), DEMO's own taking `demo` more. */
    private static Fleet fleet(int phones, int demo, List<String> log) throws IOException {
        PcConfig config = PcConfig.defaults();
        for (int i = 0; i < phones; i++) config.set("name." + Names.Kind.PHONE.name(i), "PHONE|100.64.0." + (i + 1) + "|phone|phone|2.3.0|1");
        Fleet f = new Fleet(config, null, log::add);
        for (int i = 0; i < demo; i++) assertNotNull(f.claimName(), "DEMO's own drone " + i);
        return f;
    }

    @Test
    void withTwelvePhonesSavedAndDemosSevenTheWedgeTakesTheSevenNamesLeft() throws IOException {
        List<String> log = new ArrayList<>();
        Fleet fleet = fleet(12, 7, log);
        try (WedgeDrones w = new WedgeDrones(fleet, LAT, LON, 4, 5, log::add)) {
            assertEquals(7, w.names().size(), "the names left: " + w.names());
            assertEquals(w.names(), w.reserves(), "all of them reserves on the ground at the start");
            for (String n : w.names()) {
                int letter = java.util.Arrays.asList(Names.LETTERS).indexOf(n.substring("Mobile".length()));
                assertTrue(letter >= 12, "never one of the pilot's phones' names: " + n);
                assertFalse(w.phone(n).armed(), n + " on the ground, disarmed");
            }
            // 2026-12-01 (Q-103, the pilot: "five", not "forget"): seven - one to fly and more than four to call - asks nothing
            assertTrue(log.stream().anyMatch(l -> l.startsWith("Wedge: 7 ArduPilot drones on the ground") && !l.contains("forget")), log.toString());
        }
    }

    /**
     * 2026-12-01 (Q-103; the pilot: "five" - "5, and the scenario works (a lead + 4 called in)"): the pilot's PC - his ten
     * phones keep their names, DEMO's own eleven (its six, the virtual pilot PC's, the scenario's four) are kept for them -
     * gives the wedge five: one to fly, four to call, and the log asks nothing more of him. One name fewer, and the wedge is
     * four with the log saying what PHONE would free; under four it doesn't come up (as before).
     */
    @Test
    void onThePilotsPcTheWedgeIsFiveALeadAndFourToCall() throws IOException {
        assertEquals(5, WedgeDrones.SHOW_COUNT);
        List<String> log = new ArrayList<>();
        Fleet fleet = fleet(10, 0, log);
        fleet.expectOwn(() -> 6 + 1 + 4); // DemoMode.ownDrones
        try {
            for (int i = 0; i < 6; i++) fleet.add(fleet.freeName(), LAT, LON, 0); // the six, up first
            try (WedgeDrones w = new WedgeDrones(fleet, LAT, LON, 4, 5, log::add)) {
                assertEquals(5, w.names().size(), "five: " + w.names());
                assertEquals(w.names(), w.reserves(), "all five on the ground, to be marked: one flown, four called");
                assertTrue(log.stream().anyMatch(l -> l.equals("Wedge: 5 ArduPilot drones on the ground, to be marked SAFE TO AUTOLAUNCH.")),
                        "nothing more asked: " + log);
                fleet.add(fleet.freeName(), LAT, LON, 0); // the virtual pilot PC's drone
                for (int i = 0; i < 4; i++) assertFalse(fleet.add(fleet.freeName(), LAT, LON, 0).name().isEmpty(), "SET UP SCENARIO's four named");
            }
        } finally {
            fleet.close();
        }

        List<String> fewer = new ArrayList<>();
        Fleet one = fleet(11, 0, fewer);
        one.expectOwn(() -> 6 + 1 + 4);
        try (WedgeDrones w = new WedgeDrones(one, LAT, LON, 4, 5, fewer::add)) {
            assertEquals(4, w.names().size(), "a name fewer: four");
            assertTrue(fewer.stream().anyMatch(l -> l.startsWith("Wedge: 4 ArduPilot drones on the ground") && l.contains("5 if more drone names were free")),
                    fewer.toString());
        } finally {
            one.close();
        }
    }

    @Test
    void withNamesForAllTenItIsTheFullRow() throws IOException {
        List<String> log = new ArrayList<>();
        try (WedgeDrones w = new WedgeDrones(fleet(2, 7, log), LAT, LON, 4, 5, log::add)) {
            assertEquals(WedgeDrones.COUNT, w.names().size());
            assertArrayEquals(new double[]{-4.5 * WedgeDrones.ROW_GAP_M, 0}, w.spot(w.names().get(0)), 1e-9, "the row's west end");
            assertArrayEquals(new double[]{4.5 * WedgeDrones.ROW_GAP_M, 0}, w.spot(w.names().get(9)), 1e-9, "its east end");
        }
    }

    @Test
    void underFourNamesItSaysWhyAndLeavesNothing() throws IOException {
        List<String> log = new ArrayList<>();
        Fleet fleet = fleet(16, 7, log); // 3 left
        IOException e = assertThrows(IOException.class, () -> new WedgeDrones(fleet, LAT, LON, 4, 5, log::add));
        assertTrue(e.getMessage().contains("only 3 free drone names"), e.getMessage());
        assertTrue(fleet.extras().isEmpty(), "nothing announced");
        assertNotNull(fleet.claimName(), "its names free again");
    }

    /**
     * The pilot's PC at 08:12: 16 names free at Demo mode. DEMO's six up at once, the virtual pilot PC's drone on a thread
     * of its own, the scenario's four at SET UP SCENARIO - whichever comes before the wedge, the wedge leaves their names
     * and takes the same number of the rest; every drone has a name of its own.
     */
    @Test
    void demosOwnDronesTakeTheirNamesFirstWhateverTheOrderAndNoneIsNameless() throws IOException {
        for (boolean pilotFirst : new boolean[]{false, true}) {
            List<String> log = new ArrayList<>();
            Fleet fleet = fleet(10, 0, log); // 16 free
            fleet.expectOwn(() -> 6 + 1 + 4); // DemoMode.ownDrones: the six, the pilot PC's, the scenario's four
            try {
                for (int i = 0; i < 6; i++) fleet.add(fleet.freeName(), LAT, LON, 0); // the six
                if (pilotFirst) fleet.add(fleet.freeName(), LAT, LON, 0); // the pilot PC's drone before the wedge (08:02)
                try (WedgeDrones w = new WedgeDrones(fleet, LAT, LON, 4, 5, log::add)) {
                    if (!pilotFirst) fleet.add(fleet.freeName(), LAT, LON, 0); // after it (08:12:18)
                    for (int i = 0; i < 4; i++) fleet.add(fleet.freeName(), LAT, LON, 0); // SET UP SCENARIO
                    assertEquals(5, w.names().size(), "the wedge takes what DEMO's own leave (pilot first: " + pilotFirst + ")");
                    Set<String> all = new HashSet<>();
                    for (VirtualDrone d : fleet.drones()) {
                        assertFalse(d.name().isEmpty(), "never nameless (pilot first: " + pilotFirst + ")");
                        assertTrue(all.add(d.name().toLowerCase(Locale.ROOT)), "never shared: " + d.name());
                    }
                    for (String n : w.names()) assertTrue(all.add(n.toLowerCase(Locale.ROOT)), "never shared: " + n);
                    assertEquals(16, all.size(), "all 16 free names in use, each once");
                    assertTrue(fleet.drones().get(6).name().endsWith("Tango"), "the pilot PC's drone takes the next name after the six: "
                            + fleet.drones().get(6).name());
                }
            } finally {
                fleet.close();
            }
        }
    }

    /**
     * A name picked on another thread (the virtual pilot PC's: freeName, then add) and claimed by the wedge meanwhile is
     * picked again at add, under the fleet's lock: never two drones with one name.
     */
    @Test
    void aNamePickedBeforeTheWedgeClaimedItIsPickedAgainNeverShared() throws IOException {
        List<String> log = new ArrayList<>();
        Fleet fleet = fleet(2, 0, log); // 24 free, nothing expected: the wedge may claim any
        try {
            String picked = fleet.freeName();
            try (WedgeDrones w = new WedgeDrones(fleet, LAT, LON, 4, 5, log::add)) {
                assertTrue(w.names().contains(picked), "the wedge took it meanwhile: " + w.names());
                VirtualDrone d = fleet.add(picked, LAT, LON, 0);
                assertFalse(d.name().isEmpty(), "named");
                assertFalse(w.names().stream().anyMatch(n -> n.equalsIgnoreCase(d.name())), "not one of the wedge's: " + d.name());
                VirtualDrone e = fleet.add(d.name(), LAT, LON, 0);
                assertNotEquals(d.name(), e.name(), "nor another of the fleet's own");
            }
        } finally {
            fleet.close();
        }
    }
}
