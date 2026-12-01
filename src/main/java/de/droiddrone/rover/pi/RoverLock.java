package de.droiddrone.rover.pi;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * The Pi's LOCK as a file in its state folder, so it outlives a restart of the program and of the Pi. ON unless the
 * file says exactly "unlocked": no file, an empty or unreadable one, anything else - locked. A Pi set up fresh never
 * moves the rover until the pilot unlocks it (ROVER_SET SET_LOCK 0, only while disarmed).
 * <p>
 * Thread-safe. The file is replaced whole (written aside, then moved over), never left half written.
 */
public final class RoverLock {
    public static final String FILE = "rover-lock";
    static final String UNLOCKED = "unlocked", LOCKED = "locked";

    private final Path file;
    private volatile boolean locked;

    /** @param stateDir the Pi's state folder (null: in memory only, locked - tests) */
    public RoverLock(Path stateDir) {
        this.file = stateDir == null ? null : stateDir.resolve(FILE);
        this.locked = read(file);
    }

    static boolean read(Path file) {
        if (file == null) return true;
        try {
            return !UNLOCKED.equals(Files.readString(file, StandardCharsets.UTF_8).trim());
        } catch (IOException | RuntimeException e) {
            return true;
        }
    }

    public boolean locked() {
        return locked;
    }

    /**
     * Sets the lock and keeps it in the file. Locking always takes effect in memory, even when the file can't be
     * written; unlocking takes effect only once the file says so.
     * @return false: the file could not be written
     */
    public synchronized boolean set(boolean on) {
        if (on) locked = true;
        boolean written = write(on);
        if (!on && written) locked = false;
        return written;
    }

    private boolean write(boolean on) {
        if (file == null) return true;
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(FILE + ".tmp");
            Files.writeString(tmp, on ? LOCKED : UNLOCKED, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }
}
