package de.droiddrone.pc;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * One SITL lab at a time (2026-11-25: TOOLS > SITL lab and a lab started from a script came up together, took each
 * other's SITL instances and emulators, and both ended empty): the running lab's process id in sitl-lab.pid beside
 * DRAUPNE Link's settings. A pid whose process is gone (a lab that died) counts as no lab.
 */
public final class SitlLabLock {
    private SitlLabLock() {
    }

    static Path file() {
        return AppPaths.dataDir().resolve("sitl-lab.pid");
    }

    /** The running lab's process id, or 0: none (no file, unreadable, or its process gone). */
    public static long livePid() {
        try {
            Path f = file();
            if (!Files.isRegularFile(f)) return 0;
            long pid = Long.parseLong(Files.readString(f, StandardCharsets.UTF_8).trim());
            if (pid == ProcessHandle.current().pid()) return 0;
            return ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false) ? pid : 0;
        } catch (IOException | RuntimeException e) {
            return 0;
        }
    }

    /** This process is the lab now. */
    public static void take() {
        try {
            Files.createDirectories(file().getParent());
            Files.writeString(file(), Long.toString(ProcessHandle.current().pid()), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // without the file a second lab is not stopped - as before
        }
    }

    /** The lab ends: its mark goes (only its own). */
    public static void release() {
        try {
            Path f = file();
            if (Files.isRegularFile(f) && Files.readString(f, StandardCharsets.UTF_8).trim().equals(Long.toString(ProcessHandle.current().pid())))
                Files.delete(f);
        } catch (IOException | RuntimeException ignored) {
            // a dead pid in it counts as no lab
        }
    }
}
