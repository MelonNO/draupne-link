package de.droiddrone.pc.gui;

import de.droiddrone.pc.fleet.LabBtrLink;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 2026-11-25, the pilot's BTR scenario: its steps go on when what they wait for happened. */
class LabBtrScenarioTest {
    private static LabBtrLink.State lab(int hits) {
        return new LabBtrLink.State(0, hits == 0 ? LabBtrLink.Phase.DRIVING : hits == 1 ? LabBtrLink.Phase.STOPPED : LabBtrLink.Phase.BURNING,
                hits, 61.19, 11.36, 90, "127.0.0.100", List.of("127.0.0.101", "127.0.0.104"), List.of());
    }

    private static LabBtrScenario.Facts f(long t, int hits, boolean alert, String flown, String r1, String r2) {
        return new LabBtrScenario.Facts(t, lab(hits), alert, flown, r1, r2);
    }

    /** 2026-11-25, the pilot: "the setup does not work" - the BTR waits until the three really are set up. */
    @Test
    void theBtrSetsOffOnlyOnceTheThreeAreSetUp() {
        LabBtrScenario.Machine m = new LabBtrScenario.Machine("MobileLima", "MobileMike", "MobileOscar", 0);
        for (long t = 0; t <= 120_000; t += 500) {
            m.update(new LabBtrScenario.Facts(t, null, false, null, null, null, false));
        }
        assertEquals(LabBtrScenario.Step.SETTING_UP, m.step(), "two minutes not set up: still setting up");
        assertFalse(m.takeStart());
        m.update(new LabBtrScenario.Facts(130_000, null, false, null, null, null, true));
        m.update(new LabBtrScenario.Facts(130_000 + LabBtrScenario.SETTLE_MS - 1000, null, false, null, null, null, true));
        assertEquals(LabBtrScenario.Step.SETTING_UP, m.step(), "set up, still settling");
        m.update(new LabBtrScenario.Facts(130_000 + LabBtrScenario.SETTLE_MS, null, false, null, null, null, true));
        assertEquals(LabBtrScenario.Step.WATCH, m.step());
        assertTrue(m.takeStart());
    }

    /**
     * F-158 (2026-11-25, the pilot: "the BTR setup did not work"): started with the drones still out from earlier, the
     * watcher landed where it flew, away from the post that sees the road. The setup says what keeps each one.
     */
    @Test
    void theSetupSaysWhichOfTheThreeIsNotOnItsPost() {
        java.util.Map<String, String> names = java.util.Map.of("127.0.0.100", "MobileLima", "127.0.0.101", "MobileMike", "127.0.0.104", "MobileQuebec");
        LabBtrLink.State ready = lab(0);
        assertEquals(List.of(), LabBtrScenario.postWhy(ready, names::get), "all on their posts");
        LabBtrLink.State away = new LabBtrLink.State(0, LabBtrLink.Phase.WAITING, 0, 61.19, 11.36, 90, "127.0.0.100",
                List.of("127.0.0.101", "127.0.0.104"), List.of("127.0.0.101"),
                List.of(new LabBtrLink.Away("127.0.0.100", 850, false), new LabBtrLink.Away("127.0.0.104", 40, true)));
        assertEquals(List.of("MOBILELIMA: 850 M FROM ITS POST - RESTART THE LAB", "MOBILEMIKE: BROKEN - RESTART THE LAB",
                "MOBILEQUEBEC: FLYING HOME TO ITS POST"), LabBtrScenario.postWhy(away, names::get));
        assertEquals(List.of(), LabBtrScenario.postWhy(null, names::get), "no lab: nothing said here (the card says it)");
    }

    /**
     * F-214 (2026-11-26, the pilot's SITL session): the setup stuck and the card never said why; the lab's console did
     * ("drone 1 is on the ground 938 m from its post"). The lab's own reason, with the drones' names, is the card's.
     */
    @Test
    void theCardSaysTheLabsOwnReasonWithTheDronesNames() {
        java.util.Map<String, String> names = java.util.Map.of("127.0.0.100", "MobileNovember", "127.0.0.101", "MobileMike", "127.0.0.104", "MobileOscar");
        LabBtrLink.State s = new LabBtrLink.State(0, LabBtrLink.Phase.WAITING, 0, 61.19, 11.36, 90, "127.0.0.100",
                List.of("127.0.0.101", "127.0.0.104"), List.of(), List.of(new LabBtrLink.Away("127.0.0.100", 938, false)),
                "127.0.0.100 is landed 938 m from its post: fly it there");
        assertEquals("November is landed 938 m from its post: fly it there", LabBtrScenario.labWhy(s, names::get));
        assertNull(LabBtrScenario.labWhy(lab(0), names::get), "an older lab says none: the window's own words then (postWhy)");
        assertNull(LabBtrScenario.labWhy(null, names::get));
    }

    /** A made-up fleet for the setup's marks: who flies, who is marked, what the PC and the phones refuse. */
    private static final class Fleet implements LabBtrScenario.Marks.Fleet {
        final java.util.Set<String> flying = new java.util.HashSet<>(), marked = new java.util.HashSet<>(), saysArmed = new java.util.HashSet<>();
        final java.util.Map<String, String> pcRefuses = new java.util.HashMap<>(), phoneRefused = new java.util.HashMap<>();
        final List<String> marksSent = new java.util.ArrayList<>();

        public boolean isMarked(String d) {
            return marked.contains(d);
        }

        public String mark(String d) {
            if (flying.contains(d)) return de.droiddrone.pc.launch.MarkRules.NOT_LANDED;
            if (pcRefuses.containsKey(d)) return pcRefuses.get(d);
            marksSent.add(d);
            marked.add(d);
            return null;
        }

        public String refusedBy(String d) {
            return phoneRefused.get(d);
        }

        public boolean flying(String d) {
            return saysArmed.contains(d);
        }
    }

    /**
     * F-210 (2026-11-26, the pilot's SITL session): the setup marked the drones it had sent home every 16 s while they
     * flew, each refusal an alert with sound. It waits quietly ("MIKE, OSCAR: COMING HOME TO BE MARKED"), marks each once
     * landed and disarmed; a refusal is said once, naming the drone; a mark its phone refused goes again only after a while.
     */
    @Test
    void theSetupWaitsQuietlyForTheDronesItSentHomeAndMarksThemLanded() {
        LabBtrScenario.Marks marks = new LabBtrScenario.Marks();
        Fleet fleet = new Fleet();
        List<String> said = new java.util.ArrayList<>();
        List<String> reserves = List.of("MobileMike", "MobileOscar");
        fleet.flying.addAll(reserves);
        for (long t = 0; t <= 60_000; t += LabBtrScenario.SET_UP_EVERY_MS) {
            assertEquals(List.of("MIKE, OSCAR: COMING HOME TO BE MARKED"), marks.step(t, reserves, fleet, said::add));
        }
        assertEquals(List.of(), said, "flying home: nothing said");
        assertEquals(List.of(), fleet.marksSent);
        fleet.flying.remove("MobileMike"); // landed and disarmed: marked
        assertEquals(List.of("OSCAR: COMING HOME TO BE MARKED"), marks.step(64_000, reserves, fleet, said::add));
        assertEquals(List.of("MobileMike"), fleet.marksSent);
        // Oscar lands without a fix: the PC refuses its mark - said once, naming it
        fleet.flying.remove("MobileOscar");
        fleet.pcRefuses.put("MobileOscar", "no GPS fix");
        for (long t = 68_000; t <= 90_000; t += LabBtrScenario.SET_UP_EVERY_MS) {
            assertEquals(List.of("MOBILEOSCAR: NOT MARKED - NO GPS FIX"), marks.step(t, reserves, fleet, said::add));
        }
        assertEquals(List.of("SAFE TO AUTOLAUNCH: MobileOscar - no GPS fix"), said);
        // its fix back: marked; its phone refuses it (moved) - its word on the card, the mark again only after a while
        fleet.pcRefuses.clear();
        assertEquals(List.of(), marks.step(92_000, reserves, fleet, said::add));
        fleet.marked.remove("MobileOscar");
        fleet.phoneRefused.put("MobileOscar", "MOVED");
        assertEquals(List.of("MOBILEOSCAR: SAFE TO AUTOLAUNCH REFUSED - MOVED"), marks.step(96_000, reserves, fleet, said::add));
        assertEquals(List.of("MobileMike", "MobileOscar"), fleet.marksSent, "not again at once");
        marks.step(92_000 + LabBtrScenario.MARK_AGAIN_MS, reserves, fleet, said::add);
        assertEquals(List.of("MobileMike", "MobileOscar", "MobileOscar"), fleet.marksSent, "again after a while");
        assertEquals(1, said.size(), "the phone's refusal is FleetOps' to say (once): " + said);
    }

    /**
     * F-210: a drone the PC has no fresh fleet report of - its phone's own word (or the lab's) says it flies: no mark is
     * tried; one whose phone refused the mark as armed is still on its way home - both waited for quietly.
     */
    @Test
    void theSetupWaitsForADroneItsPhoneSaysIsArmed() {
        LabBtrScenario.Marks marks = new LabBtrScenario.Marks();
        Fleet fleet = new Fleet();
        List<String> said = new java.util.ArrayList<>();
        List<String> reserves = List.of("MobileMike", "MobileOscar");
        fleet.saysArmed.add("MobileMike");
        assertEquals(List.of("MIKE: COMING HOME TO BE MARKED"), marks.step(0, reserves, fleet, said::add));
        assertEquals(List.of("MobileOscar"), fleet.marksSent, "Mike: no mark tried while it flies");
        fleet.marked.remove("MobileOscar");
        fleet.phoneRefused.put("MobileOscar", LabBtrScenario.Marks.ARMED);
        assertEquals(List.of("MIKE, OSCAR: COMING HOME TO BE MARKED"), marks.step(4000, reserves, fleet, said::add));
        assertEquals(List.of(), said);
    }

    @Test
    void theWholeScenarioStepByStep() {
        LabBtrScenario.Machine m = new LabBtrScenario.Machine("MobileLima", "MobileMike", "MobileOscar", 0);
        assertEquals(LabBtrScenario.Step.SETTING_UP, m.step());
        assertTrue(m.text().contains("LIMA WATCHES"), m.text());
        assertFalse(m.update(f(0, 0, false, null, null, null)), "set up now: settling (SETTLE_MS from here)");
        assertFalse(m.takeStart());
        assertTrue(m.update(f(LabBtrScenario.SETTLE_MS, 0, false, null, null, null)));
        assertEquals(LabBtrScenario.Step.WATCH, m.step());
        assertTrue(m.takeStart(), "the BTR sets off now");
        assertFalse(m.takeStart(), "once");
        m.update(f(50_000, 0, true, null, null, null)); // the watcher's alert
        assertEquals(LabBtrScenario.Step.CONNECT, m.step());
        m.update(f(60_000, 0, true, "MobileOscar", null, null));
        assertEquals(LabBtrScenario.Step.CONNECT, m.step(), "another drone flown: not yet");
        m.update(f(61_000, 0, true, "mobilelima", null, null));
        assertEquals(LabBtrScenario.Step.CALL_RESERVES, m.step());
        m.update(f(70_000, 0, false, "MobileLima", "IN GROUP", "ON THE WAY"));
        assertEquals(LabBtrScenario.Step.CALL_RESERVES, m.step(), "one still on its way");
        m.update(f(80_000, 0, false, "MobileLima", "IN GROUP", "CATCHING UP"));
        assertEquals(LabBtrScenario.Step.CRASH_1, m.step());
        m.update(f(90_000, 1, false, null, "IN GROUP", "IN GROUP")); // the lab: hit one, link lost
        assertEquals(LabBtrScenario.Step.TAKE_SECOND, m.step());
        m.update(f(95_000, 1, false, "MobileOscar", null, "IN GROUP"));
        assertEquals(LabBtrScenario.Step.CRASH_2, m.step());
        assertTrue(m.text().contains("AGAIN"));
        m.update(f(120_000, 2, false, null, "IN GROUP", null));
        assertEquals(LabBtrScenario.Step.TAKE_LAST, m.step());
        m.update(f(121_000, 2, false, "MobileOscar", null, null));
        assertEquals(LabBtrScenario.Step.TAKE_LAST, m.step(), "the second one again: not the last");
        m.update(f(125_000, 2, false, "MobileMike", null, null));
        assertEquals(LabBtrScenario.Step.DONE, m.step());
        assertTrue(m.text().contains("BURNS"));
    }

    @Test
    void skipGoesOnAndLeavingTheSetUpSetsTheBtrOff() {
        LabBtrScenario.Machine m = new LabBtrScenario.Machine("MobileLima", "MobileMike", "MobileOscar", 0);
        m.skip(1000);
        assertEquals(LabBtrScenario.Step.WATCH, m.step());
        assertTrue(m.takeStart());
        for (int i = 0; i < 20; i++) m.skip(2000 + i);
        assertEquals(LabBtrScenario.Step.DONE, m.step(), "no further than the end");
    }

    @Test
    void aCrashBeforeTheReservesAreInStillGoesOn() {
        LabBtrScenario.Machine m = new LabBtrScenario.Machine("MobileLima", "MobileMike", "MobileOscar", 0);
        m.skip(0);
        m.skip(0);
        m.skip(0);
        assertEquals(LabBtrScenario.Step.CALL_RESERVES, m.step());
        m.update(f(5000, 1, false, null, "ON THE WAY", null));
        assertEquals(LabBtrScenario.Step.TAKE_SECOND, m.step());
    }
}
