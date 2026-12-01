package de.droiddrone.bench;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JButton;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P1 (2026-11-25, SITL flights pressing the buttons): the census - a file per scene with its first line, each press
 * marked in the air or on the ground, the radio's moves, a scene's missing presses - without the app or a lab.
 */
class CensusTest {
    @TempDir
    Path run;

    private static List<String> lines(Path f) throws Exception {
        return Files.readAllLines(f, StandardCharsets.UTF_8);
    }

    @Test
    void eachSceneWritesAFileOfItsOwnWithItsFirstLine() throws Exception {
        Census a = new Census().named("lab more dispatch", "LabMoreScenario", "dispatchOver", "lab");
        a.pressed("MainWindow", "button", "PILOT UAV");
        Census b = new Census().named("lab-more-fly-here", "LabMoreScenario", "flyHere", "lab");
        b.pressed("MainWindow", "button", "STANDBY MODE");
        Path fa = a.write(run, "passed"), fb = b.write(run, "failed (2 problems)");
        long pid = ProcessHandle.current().pid();
        assertEquals(run.resolve("census").resolve("lab_more_dispatch-" + pid + ".tsv"), fa);
        assertEquals(run.resolve("census").resolve("lab-more-fly-here-" + pid + ".tsv"), fb);
        // the one before is still there: before P1 each scene of a JVM wrote census-PID.tsv over the last
        assertEquals("# scene=lab more dispatch class=LabMoreScenario method=dispatchOver tag=lab result=passed", lines(fa).get(0));
        assertEquals(List.of("used\tMainWindow\tbutton\tPILOT UAV"), lines(fa).subList(1, lines(fa).size()));
        assertEquals("# scene=lab-more-fly-here class=LabMoreScenario method=flyHere tag=lab result=failed (2 problems)", lines(fb).get(0));
        // a second scene of the same name in the JVM (a restart) gets a file of its own too
        Path again = new Census().named("lab-more-fly-here", "LabMoreScenario", "flyHere", "lab").write(run, "passed");
        assertEquals(run.resolve("census").resolve("lab-more-fly-here-" + pid + "-2.tsv"), again);
        assertTrue(Files.exists(fb));
        // the first line has no tab: BenchReport takes a line with a tab for a control
        assertFalse(new Census().named("a\tb", "C", "m", "x").header("passed").contains("\t"));
    }

    @Test
    void eachPressIsMarkedInTheAirOrOnTheGround() throws Exception {
        Census c = new Census().named("s", "C", "m", "lab");
        c.pressed("MainWindow", "button", "PILOT UAV"); // no lab yet: plain "used"
        AtomicBoolean armed = new AtomicBoolean(false);
        c.inFlight(armed::get);
        c.pressed("MapWindow", "menu row", "SAFE TO AUTOLAUNCH, ADD TO RESERVE");
        c.pressed("MainWindow", "button", "STANDBY MODE");
        armed.set(true);
        c.pressed("MainWindow", "button", "STANDBY MODE");
        c.radio("switch", "GPS RESCUE up");
        c.inFlight(() -> {
            throw new IllegalStateException("the lab is gone");
        });
        c.pressed("MainWindow", "button", "LOST DRONE");
        List<String> l = lines(c.write(run, "passed"));
        assertTrue(l.contains("used\tMainWindow\tbutton\tPILOT UAV"), l.toString());
        assertTrue(l.contains("used ground\tMapWindow\tmenu row\tSAFE TO AUTOLAUNCH, ADD TO RESERVE"), l.toString());
        assertTrue(l.contains("used air\tMainWindow\tbutton\tSTANDBY MODE"), l.toString());
        assertTrue(l.contains("used ground\tMainWindow\tbutton\tSTANDBY MODE"), l.toString()); // both: two lines
        assertTrue(l.contains("used air\tRadio\tswitch\tGPS RESCUE up"), l.toString());
        assertTrue(l.contains("used\tMainWindow\tbutton\tLOST DRONE"), l.toString()); // a sense that throws: no mark
        assertEquals(5, c.usedCount());
    }

    @Test
    void theLabMarksTheRunningCensusAndOneStartedWhileItIsUp() {
        Census first = new Census();
        try {
            Census.current(first);
            Census.lab(() -> true);
            first.pressed("MainWindow", "button", "PILOT UAV");
            Census restart = new Census(); // the app started again, the lab still up
            Census.current(restart);
            restart.pressed("MainWindow", "button", "PILOT UAV");
            assertEquals(Census.AIR, first.usedKeys().get("MainWindow\tbutton\tPILOT UAV"));
            assertEquals(Census.AIR, restart.usedKeys().get("MainWindow\tbutton\tPILOT UAV"));
            Census.lab(null);
            Census after = new Census();
            Census.current(after);
            after.pressed("MainWindow", "button", "PILOT UAV");
            assertEquals(Census.USED, after.usedKeys().get("MainWindow\tbutton\tPILOT UAV"));
        } finally {
            Census.lab(null);
            Census.current(null);
        }
    }

    @Test
    void seenAndUsedControls() throws Exception {
        Census c = new Census();
        JButton seenOnly = new JButton("CLEAR ALL"), used = new JButton("<html>PILOT<br>UAV</html>");
        c.see(seenOnly);
        c.see(used);
        c.used(used);
        c.see(new javax.swing.JLabel("not a control"));
        assertEquals(2, c.seenCount());
        assertEquals(1, c.usedCount());
        List<String> l = lines(c.write(run, ""));
        assertTrue(l.contains("seen\t?\tbutton\tCLEAR ALL"), l.toString());
        assertTrue(l.contains("used\t?\tbutton\tPILOT UAV"), l.toString());
        c.dragged(seenOnly);
        c.key(null, "F2");
        assertTrue(c.usedKeys().containsKey("?\tdrag\tCLEAR ALL"));
        assertTrue(c.usedKeys().containsKey("?\tbutton\tCLEAR ALL")); // a control dragged is used
        assertTrue(c.usedKeys().containsKey("?\tkey\tF2"));
    }

    @Test
    void keysHaveTheSameNameOnEveryPc() {
        assertEquals("F2", Ui.keyName(KeyEvent.VK_F2, 0));
        assertEquals("SPACE", Ui.keyName(KeyEvent.VK_SPACE, 0));
        assertEquals("CTRL+S", Ui.keyName(KeyEvent.VK_S, InputEvent.CTRL_DOWN_MASK));
        assertEquals("CTRL+SHIFT+Z", Ui.keyName(KeyEvent.VK_Z, InputEvent.CTRL_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK));
    }

    @Test
    void theRadiosSwitchMovesAndButtonPressesAreCounted() {
        Census c = new Census();
        FakeRadio r = new FakeRadio();
        r.countIn(c);
        r.aux(1, 1); // ARM up
        r.aux(1, 1); // held: no move
        r.aux(2, -1); // MODE starts low: no move
        r.aux(2, 0).aux(2, 1); // middle, up
        r.aux(4, 1).aux(4, -1); // GPS RESCUE up, low again
        r.aux(3, 0.9); // PREARM: near enough up
        r.press(5, 1);
        r.press(6, 2);
        r.sticks(0, 0, 0, 0.6); // the sticks: not counted
        r.plugged(false).plugged(true).plugged(true);
        r.frozen(true).frozen(true).frozen(false);
        Map<String, Integer> used = c.usedKeys();
        assertEquals(List.of("Radio\tbutton\tCALL RESERVE", "Radio\tbutton\tDISCARD LEAD", "Radio\tcable\tunplugged",
                "Radio\tstate\tfrozen", "Radio\tswitch\tARM up", "Radio\tswitch\tGPS RESCUE low", "Radio\tswitch\tGPS RESCUE up",
                "Radio\tswitch\tMODE middle", "Radio\tswitch\tMODE up", "Radio\tswitch\tPREARM up"), List.copyOf(used.keySet()));
    }

    @Test
    void aRefusedArmIsNoMoveAndAMovedArmSwitchIsStillArm() {
        Census c = new Census();
        FakeRadio r = new FakeRadio();
        r.countIn(c);
        r.handsOff();
        r.aux(1, 1); // refused: ARM stays off
        assertTrue(c.usedKeys().isEmpty(), c.usedKeys().toString());
        r.handsOn().armSwitch(5).aux(5, 1).aux(1, 1);
        assertEquals(List.of("Radio\tswitch\tARM up", "Radio\tswitch\tAUX1 up"), List.copyOf(c.usedKeys().keySet()));
        assertEquals("up", FakeRadio.position(1f));
        assertEquals("middle", FakeRadio.position(0.2f));
        assertEquals("low", FakeRadio.position(-0.5f));
    }

    @Test
    void missingSaysWhichDeclaredPressesTheSceneLacks() {
        Census c = new Census();
        AtomicBoolean armed = new AtomicBoolean(false);
        c.inFlight(armed::get);
        c.pressed("MainWindow", "button", "PILOT UAV"); // ground
        armed.set(true);
        c.radio("switch", "GPS RESCUE up"); // air
        c.pressed("MapWindow", "menu row", "TAKE CONTROL: MobileZulu"); // air
        c.pressed("MapWindow", "menu row", "AUTOLAUNCH (40 M) (no GPS fix)"); // a greyed one is no AUTOLAUNCH
        List<String> presses = List.of("link.pilot-uav", "radio.gps-rescue", "fleet.take-control", "fleet.autolaunch", "route.upload",
                "Radio switch GPS RESCUE up", "TAKE CONTROL: *", "key F2", "link.pilot-uav @air", "link.pilot-uav @ground",
                "fleet.take-control @air", "fleet.take-control @ground", "MapWindow\tTAKE CONTROL: *", "RouteWindow\tTAKE CONTROL: *");
        assertEquals(List.of("fleet.autolaunch", "route.upload", "key F2", "link.pilot-uav @air", "fleet.take-control @ground",
                "RouteWindow\tTAKE CONTROL: *"), c.missing(presses));
        assertTrue(c.missing(List.of()).isEmpty());
    }

    @Test
    void aFileReadsBackAsItWasWritten() throws Exception {
        Census c = new Census().named("lab-link-cut", "LabLinkScenario", "aCutLink", "lab,night");
        AtomicBoolean armed = new AtomicBoolean(true);
        c.inFlight(armed::get);
        c.pressed("MainWindow", "button", "STANDBY MODE");
        armed.set(false);
        c.pressed("MainWindow", "button", "STANDBY MODE");
        c.see(new JButton("CLEAR ALL"));
        Census.Sheet s = Census.read(c.write(run, "failed (1 problem)"));
        assertTrue(s.header());
        assertEquals("lab-link-cut", s.scene());
        assertEquals("LabLinkScenario.aCutLink", s.label());
        assertEquals(List.of("lab", "night"), List.copyOf(s.tagSet()));
        assertFalse(s.passed());
        assertEquals(Census.AIR | Census.GROUND, s.lines().get("MainWindow\tbutton\tSTANDBY MODE"));
        assertEquals(0, s.lines().get("?\tbutton\tCLEAR ALL"));
        // a file of the bench before P1: no first line
        Path old = Files.createDirectories(run.resolve("old")).resolve("census-4711.tsv");
        Files.writeString(old, "used\tMainWindow\tbutton\tPILOT UAV\nseen\tMapWindow\tbutton\tFLEET\n", StandardCharsets.UTF_8);
        Census.Sheet o = Census.read(old);
        assertFalse(o.header());
        assertEquals(Census.USED, o.lines().get("MainWindow\tbutton\tPILOT UAV"));
    }

    @Test
    void theTestOnTheStackIsNamedWithItsTags() {
        String[] me = Census.junitTest();
        assertEquals("CensusTest", me[0]);
        assertEquals("theTestOnTheStackIsNamedWithItsTags", me[1]);
        assertEquals("", me[2]);
        assertArrayEquals(new String[]{"CensusTest$Probe", "flies", "lab,night"}, Census.testOf(Probe.class, "flies"));
        assertNull(Census.testOf(Probe.class, "helper"));
        assertNotEquals("", Census.junitTest()[1]);
    }

    /** A test class as a lab scene's (abstract: never run itself). */
    @Tag("night")
    abstract static class Probe {
        @Test
        @Tag("lab")
        void flies() {
        }

        void helper() {
        }
    }
}
