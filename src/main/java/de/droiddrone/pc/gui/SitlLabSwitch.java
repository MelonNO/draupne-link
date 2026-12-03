package de.droiddrone.pc.gui;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * TOOLS > SITL lab (2026-11-24, the pilot: "make the LAB be togglable from the tools menu"): the SITL lab - ArduPilot
 * SITL drones on emulated phones, sitl-fleet.ps1 in the repository - started and stopped from this window. Only in a
 * build run from the source tree ("dev", the script beside it): an installed app has no lab and never shows it.
 * <p>
 * On: the script runs as a process of its own, its output to logs/sitl-lab.log; the log is read for its ready line
 * (or why it didn't start) and that is said here. Off: the lab's processes end - the script's tree, and the lab's own
 * SITL instances (60 and up), its emulators (draupne-lab) and its Java, also of a lab started outside this window.
 */
final class SitlLabSwitch {
    /** The lab as the pilot runs it: six phone drones (8 ran out of memory on this PC). */
    static final String[] ARGS = {"-Phones", "6", "-Drones", "0", "-Memory", "1536", "-Cores", "2"}; // 2 cores: the pilot's choice (2026-11-24)
    /** The lab's processes: its SITL instances (-I60 and up), emulators of its AVD, and the Java running it. */
    static final String KILL = "Get-CimInstance Win32_Process | Where-Object { "
            + "($_.Name -eq 'ArduCopter.elf' -and $_.CommandLine -match ' -I(\\d+)' -and [int]$Matches[1] -ge 60) -or "
            + "($_.Name -match '^(emulator|qemu-system)' -and $_.CommandLine -match '-avd draupne-lab\\b') -or "
            + "($_.Name -match '^java' -and $_.CommandLine -match 'sitl-lab\\.settings') } | "
            + "ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }";

    private final Consumer<String> log;
    private volatile Process process;
    private volatile boolean starting;
    /** The processes are read at most this often. */
    static final long SCAN_EVERY_MS = 2000;

    /** Whether a lab's SITL drone runs on this PC: every process's command is read (40 - 50 ms here, far more under load). */
    private final java.util.function.BooleanSupplier scan;

    SitlLabSwitch(Consumer<String> log) {
        this(log, () -> ProcessHandle.allProcesses().anyMatch(h -> h.info().command().map(c -> c.endsWith("ArduCopter.elf")).orElse(false)));
    }

    SitlLabSwitch(Consumer<String> log, java.util.function.BooleanSupplier scan) {
        this.log = log;
        this.scan = scan;
    }

    /** The lab's script beside this program's working folder, or null. */
    static Path script() {
        Path p = Path.of(System.getProperty("user.dir"), "sitl-fleet.ps1");
        return Files.isRegularFile(p) ? p : null;
    }

    /** Shown in TOOLS: a build run from the source tree, with the lab's script. */
    static boolean available() {
        return "dev".equals(de.droiddrone.pc.AppInfo.version()) && script() != null;
    }

    /** The lab runs now: started here and alive, starting, or SITL drones of any lab running. */
    boolean running() {
        Process p = process;
        if (starting || p != null && p.isAlive()) return true;
        if (de.droiddrone.pc.SitlLabLock.livePid() > 0) return true; // a lab started elsewhere (a script, another window)
        return sitlSeen();
    }

    private volatile boolean sitlSeen;
    private volatile long scannedAt; // System.nanoTime of the last reading's end, 0: none yet
    private final java.util.concurrent.atomic.AtomicBoolean scanning = new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * A lab's SITL drone runs, by the last reading of the processes. 3 Dec (the bench's freeze dumps): the window asks
     * every 160 ms on its own thread and the reading was done there - 40 to 50 ms each, over 500 ms under load. Now a
     * thread of its own reads, at most every {@link #SCAN_EVERY_MS}, one at a time; the asker gets the last answer at
     * once (false before the first). A reading that fails keeps the last answer and is tried again.
     */
    private boolean sitlSeen() {
        long at = scannedAt;
        if ((at == 0 || System.nanoTime() - at >= SCAN_EVERY_MS * 1_000_000L) && scanning.compareAndSet(false, true)) {
            Thread t = new Thread(() -> {
                try {
                    sitlSeen = scan.getAsBoolean();
                    scannedAt = Math.max(1, System.nanoTime());
                } catch (RuntimeException e) {
                    // the last answer stands; the next question tries again
                } finally {
                    scanning.set(false);
                }
            }, "sitlLabScan");
            t.setDaemon(true);
            t.start();
        }
        return sitlSeen;
    }

    /** As {@link #running}, read now on this thread: for START (a click), which must not start a second lab. */
    private boolean runningNow() {
        if (running()) return true;
        try {
            return scan.getAsBoolean();
        } catch (RuntimeException e) {
            return false;
        }
    }

    void set(boolean on) {
        if (on) start();
        else stop();
    }

    private void start() {
        Path script = script();
        if (script == null || runningNow()) {
            log.accept(script == null ? "SITL lab: no sitl-fleet.ps1 here." : "SITL lab already runs.");
            return;
        }
        starting = true;
        Thread t = new Thread(() -> {
            // a lab just stopped leaves its drones' announcement fresh for a few seconds, and the lab refuses to start
            // beside it (2026-11-24: OFF then ON "did not start: the virtual fleet runs already"): wait for it to go
            // stale - a virtual fleet that really runs keeps it fresh, and then the lab says so itself
            long end = System.currentTimeMillis() + de.droiddrone.pc.fleet.VirtualFleet.STALE_MS + 3000;
            boolean said = false;
            while (!de.droiddrone.pc.fleet.VirtualFleet.announcedNow().isEmpty() && System.currentTimeMillis() < end) {
                if (!said) log.accept("SITL lab: waiting for the last lab's drones to go ...");
                said = true;
                try {
                    Thread.sleep(500);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    starting = false;
                    return;
                }
            }
            launch(script);
        }, "sitlLabStart");
        t.setDaemon(true);
        t.start();
    }

    private void launch(Path script) {
        try {
            Path logs = Files.createDirectories(de.droiddrone.pc.AppPaths.dataDir().resolve("logs"));
            Path out = logs.resolve("sitl-lab.log");
            List<String> cmd = new ArrayList<>(de.droiddrone.pc.setup.Shell.withFullPath(List.of("powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", script.toString())));
            cmd.addAll(List.of(ARGS));
            ProcessBuilder pb = new ProcessBuilder(cmd).directory(script.getParent().toFile()).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.to(out.toFile()));
            starting = true;
            process = de.droiddrone.pc.Outside.start(pb);
            log.accept("SITL lab starting (a few minutes): 6 drones, they come as VIRTUAL in the DEVICE list.");
            watch(out);
        } catch (IOException e) {
            starting = false;
            log.accept("SITL lab couldn't start: " + e.getMessage());
        }
    }

    /** Reads the lab's log until it says ready or why not (or ends); says that here. */
    private void watch(Path out) {
        Thread t = new Thread(() -> {
            try {
                for (int i = 0; i < 900; i++) { // 15 min at most
                    Thread.sleep(1000);
                    String text = Files.exists(out) ? Files.readString(out, StandardCharsets.UTF_8) : "";
                    String said = said(text);
                    if (said != null) {
                        log.accept(said);
                        return;
                    }
                    Process p = process;
                    if (p != null && !p.isAlive()) {
                        log.accept("SITL lab ended (see logs/sitl-lab.log).");
                        return;
                    }
                }
            } catch (IOException | RuntimeException e) {
                log.accept("SITL lab: its log can't be read - " + e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                starting = false;
            }
        }, "sitlLabWatch");
        t.setDaemon(true);
        t.start();
    }

    /** What the lab's output says for the pilot: ready, or why it didn't start; null: nothing yet. */
    static String said(String text) {
        if (text == null) return null;
        for (String line : text.split("\\R")) {
            String l = line.trim();
            if (l.startsWith("Ready.")) return "SITL lab ready: its drones are in the DEVICE list as VIRTUAL.";
            if (l.contains("did not start")) return "SITL lab: " + l.substring(l.indexOf("did not start"));
        }
        return null;
    }

    private void stop() {
        Process p = process;
        process = null;
        starting = false;
        log.accept("SITL lab stopping ...");
        Thread t = new Thread(() -> {
            if (p != null) {
                p.descendants().forEach(ProcessHandle::destroyForcibly);
                p.destroyForcibly();
            }
            try {
                Process k = de.droiddrone.pc.Outside.start(new ProcessBuilder(de.droiddrone.pc.setup.Shell.withFullPath(List.of("powershell", "-NoProfile", "-Command", KILL)))
                        .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD));
                if (k != null) k.waitFor(60, java.util.concurrent.TimeUnit.SECONDS);
                log.accept("SITL lab stopped.");
            } catch (IOException e) {
                log.accept("SITL lab: stopping it failed - " + e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "sitlLabStop");
        t.setDaemon(true);
        t.start();
    }
}
