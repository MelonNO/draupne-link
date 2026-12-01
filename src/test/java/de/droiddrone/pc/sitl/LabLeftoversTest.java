package de.droiddrone.pc.sitl;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-12-01 (lab): a crashed lab's leftovers found and ended at the next lab's start (fin-lab: a lab's JVM crashed at
 * 14:53, its emulator ran on with its adb reverse to drone 1's FC port and fought every later lab's phone 1 for it).
 * Stand-ins only: no process of this PC is looked at or ended, no adb is run.
 */
class LabLeftoversTest {
    /** The adb command for the left emulator on console 5554 (built, so no line reads like a phone's adb serial). */
    private static final String ADB_5554 = "adb" + " -s " + "emulator-5554";
    @TempDir
    Path dir;

    /** This PC's processes as a test has them: pid -> process, and each one's children. */
    static final class FakeProcs implements LabLeftovers.Procs {
        final Map<Long, LabLeftovers.Proc> alive = new HashMap<>();
        final Map<Long, List<Long>> children = new HashMap<>();

        FakeProcs run(long pid, long startMs, String program) {
            alive.put(pid, new LabLeftovers.Proc(pid, startMs, program));
            return this;
        }

        FakeProcs child(long parent, long pid, long startMs, String program) {
            run(pid, startMs, program);
            children.computeIfAbsent(parent, k -> new ArrayList<>()).add(pid);
            return this;
        }

        @Override
        public LabLeftovers.Proc find(long pid) {
            return alive.get(pid);
        }

        @Override
        public List<LabLeftovers.Proc> children(long pid) {
            List<LabLeftovers.Proc> out = new ArrayList<>();
            for (long c : children.getOrDefault(pid, List.of())) if (alive.containsKey(c)) out.add(alive.get(c));
            return out;
        }
    }

    /** adb and ending as a test has them: what was asked, in order; emu kill ends the emulator and its engine when it may. */
    static final class FakeHands implements LabLeftovers.Hands {
        final FakeProcs procs;
        final List<String> did = new ArrayList<>();
        final Map<Integer, List<Long>> byConsole = new HashMap<>();
        boolean emuKillWorks = true;
        long paused;

        FakeHands(FakeProcs procs) {
            this.procs = procs;
        }

        @Override
        public void adb(String serial, String... args) {
            did.add("adb -s " + serial + " " + String.join(" ", args));
            if (args.length == 2 && args[0].equals("emu") && args[1].equals("kill") && emuKillWorks) {
                int port = Integer.parseInt(serial.substring("emulator-".length()));
                for (long pid : byConsole.getOrDefault(port, List.of())) procs.alive.remove(pid);
            }
        }

        @Override
        public void end(long pid) {
            did.add("end " + pid);
            procs.alive.remove(pid);
        }

        @Override
        public void pause(long ms) {
            paused += ms;
        }
    }

    private Path marker(String... lines) throws Exception {
        Path f = dir.resolve(LabLeftovers.PREFIX + "test-" + System.nanoTime() + LabLeftovers.SUFFIX);
        Files.writeString(f, String.join("\n", lines) + "\n");
        return f;
    }

    /** A crashed lab's marker: JVM 100 (started at 1000), its emulator on 5554 (pid 200) with its engine (201), SITL 60 (300). */
    private Path crashedLab() throws Exception {
        return marker("jvm 100 1000 0", "emulator 200 2000 5554", "engine 201 2100 5554", "sitl 300 3000 60");
    }

    private static Set<Long> pids(List<LabLeftovers.Started> s) {
        return s.stream().map(LabLeftovers.Started::pid).collect(Collectors.toSet());
    }

    @Test
    void aStaleMarkersEmulatorsAndSitlAreListedForEnding() throws Exception {
        Path f = crashedLab();
        FakeProcs procs = new FakeProcs() // JVM 100 gone; what it started still runs
                .run(200, 2000, "emulator.exe").run(201, 2100, "qemu-system-x86_64-headless.exe").run(300, 3000, "arducopter.elf");
        LabLeftovers.Marker m = LabLeftovers.read(f);
        assertNotNull(m);
        assertFalse(LabLeftovers.jvmAlive(m, procs));
        assertEquals(Set.of(200L, 201L, 300L), pids(LabLeftovers.toEnd(m, procs)));
    }

    @Test
    void aLiveLabsMarkerListsNothing() throws Exception {
        Path f = crashedLab();
        FakeProcs procs = new FakeProcs().run(100, 1000, "java.exe") // the pilot's own lab, say: it runs
                .run(200, 2000, "emulator.exe").run(201, 2100, "qemu-system-x86_64-headless.exe").run(300, 3000, "arducopter.elf");
        LabLeftovers.Marker m = LabLeftovers.read(f);
        assertTrue(LabLeftovers.jvmAlive(m, procs));
        assertTrue(LabLeftovers.toEnd(m, procs).isEmpty(), "a running lab's processes are never listed");
        FakeHands hands = new FakeHands(procs);
        assertTrue(LabLeftovers.endLeftovers(dir, procs, hands, 20_000).isEmpty());
        assertTrue(hands.did.isEmpty(), "nothing asked of adb, nothing ended: " + hands.did);
        assertTrue(Files.exists(f), "its marker kept");
    }

    @Test
    void aJvmWhosePidIsAnotherProcessNowIsGone() throws Exception {
        LabLeftovers.Marker m = LabLeftovers.read(crashedLab());
        FakeProcs procs = new FakeProcs().run(100, 99_999, "chrome.exe").run(200, 2000, "emulator.exe");
        assertFalse(LabLeftovers.jvmAlive(m, procs), "pid 100 given out again: the lab's JVM is gone");
        assertEquals(Set.of(200L), pids(LabLeftovers.toEnd(m, procs)));
    }

    @Test
    void aJvmWhoseStartCantBeReadCountsAsRunning() throws Exception {
        LabLeftovers.Marker m = LabLeftovers.read(crashedLab());
        FakeProcs procs = new FakeProcs().run(100, -1, "").run(200, 2000, "emulator.exe");
        assertTrue(LabLeftovers.jvmAlive(m, procs), "not known: never touched");
        assertTrue(LabLeftovers.toEnd(m, procs).isEmpty());
    }

    @Test
    void aPidGivenToAnotherProcessIsNeverEnded() throws Exception {
        LabLeftovers.Marker m = LabLeftovers.read(crashedLab());
        FakeProcs procs = new FakeProcs()
                .run(200, 2001, "emulator.exe")        // another emulator.exe under the old pid: another start
                .run(201, 2100, "notepad.exe")         // the old start, another program (can't be, but never ended)
                .run(300, -1, "arducopter.elf");       // its start not readable
        assertTrue(LabLeftovers.toEnd(m, procs).isEmpty(), "only the very processes the lab started");
    }

    @Test
    void onlyTheLabsOwnKindsAndSitlSixtyToSixtyNine() throws Exception {
        Path f = marker("jvm 100 1000 0", "emulator 200 2000 5554", "sitl 310 3100 10", "sitl 369 3690 69", "sitl 370 3700 70",
                "browser 400 4000 0");
        FakeProcs procs = new FakeProcs().run(200, 2000, "emulator.exe")
                .child(200, 201, 2100, "qemu-system-x86_64-headless.exe")  // its engine, not on the marker: found as its child
                .child(201, 202, 2200, "netsimd.exe")                      // the engine's netsimd: every emulator's, never ended
                .child(200, 203, 2300, "crashpad_handler.exe")
                .run(310, 3100, "arducopter.elf").run(369, 3690, "arducopter.elf").run(370, 3700, "arducopter.elf")
                .run(400, 4000, "browser.exe")
                .run(500, 5000, "emulator.exe");                           // the bench's draupne-bench: on no marker
        assertEquals(Set.of(200L, 201L, 369L), pids(LabLeftovers.toEnd(LabLeftovers.read(f), procs)),
                "the lab's emulator, its qemu engine and SITL 69 - not SITL 10 or 70, netsimd, another program or another emulator");
    }

    @Test
    void endingRemovesTheReversesKillsTheEmulatorEndsSitlAndDeletesTheMarker() throws Exception {
        Path f = crashedLab();
        FakeProcs procs = new FakeProcs().run(200, 2000, "emulator.exe").run(201, 2100, "qemu-system-x86_64-headless.exe")
                .run(300, 3000, "arducopter.elf");
        FakeHands hands = new FakeHands(procs);
        hands.byConsole.put(5554, List.of(200L, 201L));
        List<String> said = LabLeftovers.endLeftovers(dir, procs, hands, 20_000);
        assertEquals(List.of(ADB_5554 + " reverse --remove-all", ADB_5554 + " emu kill", "end 300"), hands.did,
                "the reverses off first (the fight ends at once), then emu kill; SITL ended");
        assertTrue(procs.alive.isEmpty());
        assertFalse(Files.exists(f), "nothing of it left: its marker deleted");
        String all = String.join("\n", said);
        assertTrue(all.contains("emulator-5554") && all.contains("adb reverses removed") && all.contains("emu kill"), all);
        assertTrue(all.contains("process 100") && all.contains("gone"), "says why: its lab's JVM is gone - " + all);
        assertTrue(all.contains("SITL 60") && all.contains("ended"), all);
    }

    @Test
    void whatOutlivesItsEmuKillIsEndedByForce() throws Exception {
        Path f = crashedLab();
        FakeProcs procs = new FakeProcs().run(200, 2000, "emulator.exe").run(201, 2100, "qemu-system-x86_64-headless.exe");
        FakeHands hands = new FakeHands(procs);
        hands.emuKillWorks = false;
        List<String> said = LabLeftovers.endLeftovers(dir, procs, hands, 20_000);
        assertEquals(20_000, hands.paused, "waited for it first");
        assertTrue(hands.did.containsAll(List.of("end 200", "end 201")), hands.did.toString());
        assertTrue(String.join("\n", said).contains("ended by force"), said.toString());
        assertFalse(Files.exists(f));
    }

    /**
     * An emulator.exe whose engine is gone holds no console port: its adb serial may be another emulator's now (the
     * pilot's lab's) - nothing is sent to it; the emulator.exe alone is ended, at once.
     */
    @Test
    void noAdbToASerialItsEngineNoLongerHolds() throws Exception {
        Path f = crashedLab();
        FakeProcs procs = new FakeProcs().run(200, 2000, "emulator.exe"); // engine 201 gone
        FakeHands hands = new FakeHands(procs);
        List<String> said = LabLeftovers.endLeftovers(dir, procs, hands, 20_000);
        assertEquals(List.of("end 200"), hands.did, "no adb to emulator-5554, only the lab's own emulator.exe ended");
        assertEquals(0, hands.paused, "no emu kill asked: nothing to wait for");
        assertTrue(String.join("\n", said).contains("ended by force: emulator 200"), said.toString());
        assertFalse(Files.exists(f));
    }

    @Test
    void aMarkerWhoseLabLeftNothingRunningIsDeletedQuietly() throws Exception {
        Path f = crashedLab();
        FakeProcs procs = new FakeProcs();
        FakeHands hands = new FakeHands(procs);
        assertTrue(LabLeftovers.endLeftovers(dir, procs, hands, 20_000).isEmpty());
        assertTrue(hands.did.isEmpty());
        assertFalse(Files.exists(f));
    }

    @Test
    void aMarkerBeingMadeIsLeftAlone() throws Exception {
        Path empty = marker(""); // made, its JVM line not written yet
        Path cut = marker("jvm 100 10"); // cut short: not a line
        FakeHands hands = new FakeHands(new FakeProcs());
        LabLeftovers.endLeftovers(dir, hands.procs, hands, 20_000);
        assertTrue(Files.exists(empty) && Files.exists(cut), "no JVM line: never read as a crashed lab's");
        assertTrue(hands.did.isEmpty());
    }

    @Test
    void aLabsOwnMarkerReadsBackAndGoesAtItsClose() throws Exception {
        Path folder = dir.resolve("runs");
        LabLeftovers.Mine mine = LabLeftovers.Mine.create(folder, new LabLeftovers.Proc(100, 1000, "java.exe"));
        assertTrue(mine.note(LabLeftovers.EMULATOR, new LabLeftovers.Proc(200, 2000, "emulator.exe"), 5556));
        assertTrue(mine.note(LabLeftovers.EMULATOR, new LabLeftovers.Proc(200, 2000, "emulator.exe"), 5556)); // once a pid
        assertTrue(mine.note(LabLeftovers.ENGINE, new LabLeftovers.Proc(201, 2100, "qemu-system-x86_64.exe"), 5556));
        assertTrue(mine.note(LabLeftovers.SITL, new LabLeftovers.Proc(300, 3000, "arducopter.elf"), 61));
        assertEquals(List.of(mine.file()), LabLeftovers.markers(folder));
        LabLeftovers.Marker m = LabLeftovers.read(mine.file());
        assertEquals(new LabLeftovers.Started(LabLeftovers.JVM, 100, 1000, 0), m.jvm());
        assertEquals(List.of(new LabLeftovers.Started(LabLeftovers.EMULATOR, 200, 2000, 5556), new LabLeftovers.Started(LabLeftovers.ENGINE, 201, 2100, 5556),
                new LabLeftovers.Started(LabLeftovers.SITL, 300, 3000, 61)), m.started());
        LabLeftovers.Mine second = LabLeftovers.Mine.create(folder, new LabLeftovers.Proc(100, 1000, "java.exe"));
        assertNotEquals(mine.file(), second.file(), "a JVM's second lab has a marker of its own");
        mine.delete();
        assertEquals(List.of(second.file()), LabLeftovers.markers(folder));
    }

    @Test
    void programNames() {
        assertEquals("emulator.exe", LabLeftovers.program("C:\\Users\\x\\AppData\\Local\\Android\\Sdk\\emulator\\emulator.exe"));
        assertEquals("arducopter.elf", LabLeftovers.program("C:/sitl/copter/ArduCopter.elf"));
        assertTrue(LabLeftovers.fits(LabLeftovers.ENGINE, "qemu-system-x86_64-headless.exe", 5554));
        assertFalse(LabLeftovers.fits(LabLeftovers.ENGINE, "netsimd.exe", 5554));
        assertFalse(LabLeftovers.fits(LabLeftovers.EMULATOR, "qemu-system-x86_64.exe", 5554));
        assertTrue(LabLeftovers.fits(LabLeftovers.SITL, "arducopter.elf", 60));
        assertFalse(LabLeftovers.fits(LabLeftovers.SITL, "arducopter.elf", 59));
    }
}
