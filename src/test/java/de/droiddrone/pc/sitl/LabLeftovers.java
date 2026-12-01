package de.droiddrone.pc.sitl;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * 2026-12-01 (lab): what a crashed SITL lab left running, found and ended at the next lab's start. Why (fin-lab, 14:53):
 * a lab's JVM crashed natively, its close never ran, and its emulator (console 5554) kept running with its adb reverse
 * to host port 6366 - its phone app plugged into every later lab's drone 1 and took its FC from the new phone every
 * ~2.1 s. 12 scenes failed as "FC LOST" / "not armed", the cause said nowhere.
 * <p>
 * Every lab writes a marker as it starts things: one file per lab in a folder all labs share ({@link SitlLab#runsFolder},
 * beside the lab's Android device - each scene's lab has a work folder of its own, and a crashed lab's is another
 * scene's), naming its JVM and every process it started (emulators with their console port, their qemu engines, SITL
 * drones with their instance), each by its pid AND its start time - a pid Windows gives out again is another process.
 * Its close deletes it. A marker whose JVM is gone is a crashed lab's: what of it still runs is ended - and nothing
 * else, ever:
 * <ul>
 *   <li>only processes on a marker, each still the same one (pid and start time as written) and still the program it
 *   was ({@code emulator.exe}, its {@code qemu-system-*} engine, {@code ArduCopter.elf} of an instance 60 - 69): the
 *   lab's own {@code -avd draupne-lab} emulators and {@code -I6x} SITL drones;</li>
 *   <li>only when the marker's JVM is gone (not alive, or its pid now another process's). A lab that runs - the
 *   pilot's own (sitl-lab.settings), another scene's - is never touched, nor the bench's draupne-bench emulator (on no
 *   marker), nor what an emulator's engine started beside it (netsimd: shared by every emulator of this PC).</li>
 * </ul>
 * An emulator to end has its adb reverses removed first (the cable fight ends at once), then {@code emu kill} - only
 * while its own engine still holds its console port (the adb serial); what is still there after a wait is ended by
 * force. Everything ended is said, with why.
 */
final class LabLeftovers {
    private LabLeftovers() {
    }

    /** A marker's kinds of line. */
    static final String JVM = "jvm", EMULATOR = "emulator", ENGINE = "engine", SITL = "sitl";
    /** The SITL instances a lab's leftover may be ended for: the lab's own, 60 - 69 (ArduCopter's -I6x). */
    static final int SITL_LOWEST = 60, SITL_HIGHEST = 69;
    static final String PREFIX = "lab-", SUFFIX = ".run";

    /** A process as this PC has it now: its start (ms since 1970; -1 not known) and its program's file name, lower case. */
    record Proc(long pid, long startMs, String program) {
    }

    /** One line of a marker: what a lab started - an emulator's or engine's tag is its console port, a SITL's its instance. */
    record Started(String kind, long pid, long startMs, int tag) {
        String line() {
            return kind + " " + pid + " " + startMs + " " + tag;
        }

        static Started parse(String line) {
            String[] p = line.trim().split("\\s+");
            if (p.length != 4) return null;
            try {
                return new Started(p[0], Long.parseLong(p[1]), Long.parseLong(p[2]), Integer.parseInt(p[3]));
            } catch (NumberFormatException e) {
                return null;
            }
        }
    }

    /** A lab's marker as read: its JVM and what it started. */
    record Marker(Path file, Started jvm, List<Started> started) {
    }

    /** The processes of this PC (the real ones; a test's stand-ins). */
    interface Procs {
        /** The live process with this pid, or null. */
        Proc find(long pid);

        /** Its live child processes. */
        List<Proc> children(long pid);
    }

    /** What ending takes (the real adb and processes; a test's stand-ins). */
    interface Hands {
        /** {@code adb -s serial args}; throws when it could not be done. */
        void adb(String serial, String... args);

        /** The process ended at once. */
        void end(long pid);

        void pause(long ms) throws InterruptedException;
    }

    static final Procs REAL = new Procs() {
        @Override
        public Proc find(long pid) {
            return ProcessHandle.of(pid).filter(ProcessHandle::isAlive).map(LabLeftovers::proc).orElse(null);
        }

        @Override
        public List<Proc> children(long pid) {
            return ProcessHandle.of(pid).map(h -> h.children().filter(ProcessHandle::isAlive).map(LabLeftovers::proc).toList()).orElse(List.of());
        }
    };

    static Proc proc(ProcessHandle h) {
        ProcessHandle.Info i = h.info();
        return new Proc(h.pid(), i.startInstant().map(Instant::toEpochMilli).orElse(-1L), i.command().map(LabLeftovers::program).orElse(""));
    }

    /** A command's program file name, lower case ("emulator.exe"). */
    static String program(String command) {
        String c = command.replace('/', '\\');
        return c.substring(c.lastIndexOf('\\') + 1).toLowerCase(Locale.ROOT);
    }

    /** Whether the program fits the kind of line - a pid given out again to another program never does. */
    static boolean fits(String kind, String program, int tag) {
        return switch (kind) {
            case EMULATOR -> program.equals("emulator.exe") || program.equals("emulator");
            case ENGINE -> program.startsWith("qemu-system");
            case SITL -> program.equals("arducopter.elf") && tag >= SITL_LOWEST && tag <= SITL_HIGHEST;
            default -> false;
        };
    }

    // ------------------------------------------------------------------ this lab's own marker

    /** This lab's marker: made at its start, a line for each process it starts, deleted at its close. */
    static final class Mine {
        private final Path file;
        private final Set<Long> noted = new java.util.HashSet<>();

        private Mine(Path file) {
            this.file = file;
        }

        /** The marker of a lab in the JVM jvm (one file per lab: a JVM may run several, one after the other). */
        static Mine create(Path folder, Proc jvm) throws IOException {
            Files.createDirectories(folder);
            Path f = folder.resolve(PREFIX + jvm.pid() + "-" + jvm.startMs() + "-" + System.nanoTime() + SUFFIX);
            Files.writeString(f, new Started(JVM, jvm.pid(), jvm.startMs(), 0).line() + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            return new Mine(f);
        }

        Path file() {
            return file;
        }

        /** One more process of this lab (once a pid). False: it could not be written (the caller says so). */
        synchronized boolean note(String kind, Proc p, int tag) {
            if (p == null || !noted.add(p.pid())) return true;
            try {
                Files.writeString(file, new Started(kind, p.pid(), p.startMs(), tag).line() + "\n", StandardCharsets.UTF_8,
                        StandardOpenOption.APPEND);
                return true;
            } catch (IOException e) {
                noted.remove(p.pid()); // tried again with the next note of it
                return false;
            }
        }

        /** The lab closed: nothing of it is left to end. */
        void delete() {
            try {
                Files.deleteIfExists(file);
            } catch (IOException ignored) {
                // the next lab finds its JVM gone and nothing of it alive: deleted then
            }
        }
    }

    // ------------------------------------------------------------------ the markers left

    /** A marker read; null: not one (no JVM line). A line that can't be read (cut short as it was written) is left out. */
    static Marker read(Path file) {
        List<String> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
        Started jvm = null;
        List<Started> started = new ArrayList<>();
        for (String line : lines) {
            Started s = Started.parse(line);
            if (s == null) continue;
            if (s.kind().equals(JVM)) {
                if (jvm == null) jvm = s;
            } else {
                started.add(s);
            }
        }
        return jvm == null ? null : new Marker(file, jvm, started);
    }

    static List<Path> markers(Path folder) {
        if (!Files.isDirectory(folder)) return List.of();
        try (Stream<Path> files = Files.list(folder)) {
            return files.filter(p -> {
                String n = p.getFileName().toString();
                return n.startsWith(PREFIX) && n.endsWith(SUFFIX);
            }).sorted().toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    /**
     * Whether a marker's JVM still runs. Not known (its start not readable) counts as running: never touched. Its pid alive
     * with another start time is another process - the lab's JVM is gone.
     */
    static boolean jvmAlive(Marker m, Procs procs) {
        Proc p = procs.find(m.jvm().pid());
        if (p == null) return false;
        if (p.startMs() < 0 || m.jvm().startMs() < 0) return true;
        return p.startMs() == m.jvm().startMs();
    }

    /** Whether this line's process still runs as the very one the lab started: its pid, its start time, its program. */
    static boolean stillThere(Started s, Procs procs) {
        if (s.startMs() < 0) return false;
        Proc p = procs.find(s.pid());
        return p != null && p.startMs() == s.startMs() && fits(s.kind(), p.program(), s.tag());
    }

    /**
     * What is to be ended of one marker: nothing while its JVM runs; else its processes still there (stillThere), and
     * each such emulator's qemu engine(s) not on the marker (its children now, by their program only).
     */
    static List<Started> toEnd(Marker m, Procs procs) {
        if (jvmAlive(m, procs)) return List.of();
        Map<Long, Started> out = new LinkedHashMap<>();
        for (Started s : m.started()) {
            if (s.kind().equals(JVM) || !stillThere(s, procs)) continue;
            out.putIfAbsent(s.pid(), s);
            if (s.kind().equals(EMULATOR)) {
                for (Proc c : procs.children(s.pid())) {
                    if (fits(ENGINE, c.program(), s.tag()) && c.startMs() >= 0) out.putIfAbsent(c.pid(), new Started(ENGINE, c.pid(), c.startMs(), s.tag()));
                }
            }
        }
        return new ArrayList<>(out.values());
    }

    /** How long the emulators of a crashed lab get to end after their emu kill, before they are ended by force. */
    static final long WAIT_MS = 20_000;
    static final long STEP_MS = 500;

    /**
     * Every crashed lab's leftovers in folder ended (see the class): its emulators' adb reverses removed and emu kill,
     * its SITL drones ended, then whatever of it is still there after waitMs ended by force. A marker with nothing left
     * is deleted; one whose JVM runs is not read further. Returns what was done, a line each, for the lab's log.
     */
    static List<String> endLeftovers(Path folder, Procs procs, Hands hands, long waitMs) throws InterruptedException {
        List<String> said = new ArrayList<>();
        for (Path f : markers(folder)) {
            Marker m = read(f);
            if (m == null || jvmAlive(m, procs)) continue; // a lab that runs (or a marker being made): never touched
            List<Started> left = toEnd(m, procs);
            String whose = "a lab that is gone (its JVM, process " + m.jvm().pid() + " started " + when(m.jvm().startMs())
                    + ", ended without its close: crashed or killed)";
            if (left.isEmpty()) {
                delete(f);
                continue;
            }
            // the emulators first: their adb reverses off at once (a leftover phone takes no new lab's cable), then emu kill.
            // Only to a console whose engine (the qemu that holds the console port, and so the adb serial) is the crashed
            // lab's own, checked: an emulator.exe whose engine is gone holds no port - another emulator may have it now
            Set<Integer> consoles = new LinkedHashSet<>();
            for (Started s : left) if (s.kind().equals(ENGINE)) consoles.add(s.tag());
            for (int port : consoles) {
                String serial = "emulator-" + port;
                List<String> done = new ArrayList<>();
                try {
                    hands.adb(serial, "reverse", "--remove-all");
                    done.add("its adb reverses removed");
                } catch (RuntimeException e) {
                    done.add("its adb reverses not removed (" + e.getMessage() + ")");
                }
                try {
                    hands.adb(serial, "emu", "kill");
                    done.add("emu kill");
                } catch (RuntimeException e) {
                    done.add("emu kill not taken (" + e.getMessage() + ")");
                }
                said.add("Lab start: " + whose + " left " + serial + " (-avd " + SitlLab.LAB_AVD + ") running: " + String.join(", ", done) + ".");
            }
            for (Started s : left) {
                if (!s.kind().equals(SITL) || !stillThere(s, procs)) continue;
                hands.end(s.pid());
                said.add("Lab start: " + whose + " left SITL " + s.tag() + " running (ArduCopter.elf -I" + s.tag() + ", process " + s.pid() + "): ended.");
            }
            if (!consoles.isEmpty()) { // emu kill asked: its time to end by itself
                for (long waited = 0; waited < waitMs && anyThere(left, procs); waited += STEP_MS) hands.pause(STEP_MS);
            }
            List<String> forced = new ArrayList<>();
            for (Started s : left) {
                if (!stillThere(s, procs)) continue;
                hands.end(s.pid());
                forced.add(s.kind() + " " + s.pid() + (s.kind().equals(SITL) ? " (SITL " : " (emulator-") + s.tag() + ")");
            }
            if (!forced.isEmpty()) {
                said.add("Lab start: " + whose + " left running, ended by force" + (consoles.isEmpty() ? "" : " (still there " + waitMs / 1000
                        + " s after emu kill)") + ": " + String.join(", ", forced) + ".");
            }
            for (long waited = 0; waited < 5000 && anyThere(left, procs); waited += STEP_MS) hands.pause(STEP_MS);
            if (anyThere(left, procs)) {
                said.add("Lab start: NOT ended (still running): " + left.stream().filter(s -> stillThere(s, procs)).map(s -> s.kind() + " " + s.pid()).toList()
                        + " - its marker kept for the next lab: " + f);
            } else {
                delete(f);
            }
        }
        return said;
    }

    private static boolean anyThere(List<Started> left, Procs procs) {
        for (Started s : left) if (stillThere(s, procs)) return true;
        return false;
    }

    private static void delete(Path f) {
        try {
            Files.deleteIfExists(f);
        } catch (IOException ignored) {
            // tried again at the next lab's start
        }
    }

    private static String when(long ms) {
        if (ms < 0) return "when not known";
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
    }
}
