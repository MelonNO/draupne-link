package de.droiddrone.rover.pi;

import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.function.Consumer;

/**
 * The driving settings the Pi keeps for the pilot (RoverDriveWire): the hand and self-driving speed limits and the
 * link-loss wait - each in its own file of the state folder, as the throttle limit is, so they outlive a restart - and
 * "continue without link", which is never kept: it ends with the route it was given for, or with any change to a mode
 * other than AUTO, or a disarm.
 * <p>
 * Thread-safe. Files are written by the caller's slow thread ({@link #keep}), never on the session thread.
 */
public final class RoverDrive {
    static final String HAND_FILE = "rover-hand-limit", AUTO_FILE = "rover-auto-limit", WAIT_FILE = "rover-linkloss-wait";

    private final Path stateDir;
    private volatile int handX10, autoX10, waitS;
    private volatile boolean continueWithoutLink;
    /** The mode last seen while the flag was set (-1 none): a change to anything but AUTO ends it. */
    private int continueMode = -1;

    public RoverDrive(Path stateDir) {
        this.stateDir = stateDir;
        handX10 = read(HAND_FILE, RoverDriveWire.DEFAULT_HAND_LIMIT_X10, RoverDrive::handOk);
        autoX10 = read(AUTO_FILE, RoverDriveWire.DEFAULT_AUTO_LIMIT_X10, RoverDrive::autoOk);
        waitS = read(WAIT_FILE, RoverDriveWire.DEFAULT_WAIT, RoverDrive::waitOk);
    }

    static boolean handOk(int v) {
        return v == 0 || v >= RoverDriveWire.AUTO_LIMIT_MIN_X10 && v <= RoverDriveWire.AUTO_LIMIT_MAX_X10;
    }

    static boolean autoOk(int v) {
        return v >= RoverDriveWire.AUTO_LIMIT_MIN_X10 && v <= RoverDriveWire.AUTO_LIMIT_MAX_X10;
    }

    static boolean waitOk(int v) {
        return v == RoverDriveWire.WAIT_NEVER || v >= 5 && v <= 3600;
    }

    private int read(String name, int fallback, java.util.function.IntPredicate ok) {
        if (stateDir == null) return fallback;
        try {
            Path f = stateDir.resolve(name);
            if (Files.exists(f)) {
                int v = Integer.parseInt(Files.readString(f, StandardCharsets.UTF_8).trim());
                if (ok.test(v)) return v;
            }
        } catch (IOException | RuntimeException ignored) {
            // the default
        }
        return fallback;
    }

    /** The hand limit, km/h x10 (0: none). */
    public int handLimitX10() {
        return handX10;
    }

    /** The self-driving limit, km/h x10. */
    public int autoLimitX10() {
        return autoX10;
    }

    /** The self-driving limit in m/s. */
    public double autoLimitMs() {
        return autoX10 / 36.0;
    }

    /**
     * The speed the rover is told to drive itself at, a share of the limit: ArduRover's speed controller overshoots
     * while it speeds up (SITL 4.7.3: +9 to +12 % for 1-3 s, then steady at the speed asked; docs/rover/SITL-FINDINGS.md
     * "Self-driving speed") - forwards +9 to +12 %, BACKWARDS (a route's DO_SET_REVERSE) +17 % - at 80 % every peak stays
     * under the limit (85 % left a backwards route at 6.0-6.1 km/h with a 6 km/h limit: builder I and SITL s3). Every speed
     * the Pi sends or lets through is capped here.
     */
    public static final double CRUISE_SHARE = 0.80;

    /** The self-driving cruise speed in m/s: {@link #CRUISE_SHARE} of the limit. */
    public double autoCruiseMs() {
        return autoX10 / 36.0 * CRUISE_SHARE;
    }

    /** Seconds the rover holds after a link loss before it drives back, or RoverDriveWire.WAIT_NEVER. */
    public int waitS() {
        return waitS;
    }

    public boolean continueWithoutLink() {
        return continueWithoutLink;
    }

    /**
     * A ROVER_SET item of the driving part (17, 18, 80, 81), or -1 when it is not one.
     * @param keep runs the file write later (the slow thread); null: not kept
     */
    public int set(int item, int value, int modeNow, Consumer<Runnable> keep) {
        switch (item) {
            case RoverDriveWire.SET_SPEED_LIMIT_HAND -> {
                if (!handOk(value)) return RoverWire.RESULT_BAD_VALUE;
                handX10 = value;
                keep(keep, HAND_FILE, value);
                return RoverWire.RESULT_DONE;
            }
            case RoverDriveWire.SET_SPEED_LIMIT_AUTO -> {
                if (!autoOk(value)) return RoverWire.RESULT_BAD_VALUE;
                autoX10 = value;
                keep(keep, AUTO_FILE, value);
                return RoverWire.RESULT_DONE;
            }
            case RoverDriveWire.SET_LINKLOSS_WAIT -> {
                if (!waitOk(value)) return RoverWire.RESULT_BAD_VALUE;
                waitS = value;
                keep(keep, WAIT_FILE, value);
                return RoverWire.RESULT_DONE;
            }
            case RoverDriveWire.SET_CONTINUE_WITHOUT_LINK -> {
                if (value != 0 && value != 1) return RoverWire.RESULT_BAD_VALUE;
                synchronized (this) {
                    continueWithoutLink = value == 1;
                    continueMode = value == 1 ? modeNow : -1;
                }
                return RoverWire.RESULT_DONE;
            }
            default -> {
                return -1;
            }
        }
    }

    /**
     * The mode and armed state now (the state thread): "continue without link" ends with a change to any mode but AUTO
     * (the route it was given for ended, or the pilot picked another), and with a disarm.
     */
    public synchronized void watch(int mode, boolean armed, boolean disarmedKnown) {
        if (!continueWithoutLink) return;
        if (disarmedKnown) {
            continueWithoutLink = false;
            continueMode = -1;
            return;
        }
        if (mode < 0 || mode == continueMode) return;
        if (mode != RoverRules.MODE_AUTO) {
            continueWithoutLink = false;
            continueMode = -1;
        } else {
            continueMode = mode;
        }
    }

    /** "Continue without link" ends now: its route ended (complete), a new route came, or the pilot's own word. */
    public synchronized void endContinue() {
        continueWithoutLink = false;
        continueMode = -1;
    }

    private void keep(Consumer<Runnable> keep, String name, int value) {
        if (keep == null || stateDir == null) return;
        keep.accept(() -> {
            try {
                Files.createDirectories(stateDir);
                Path tmp = stateDir.resolve(name + ".tmp");
                Files.writeString(tmp, String.valueOf(value), StandardCharsets.UTF_8);
                try {
                    Files.move(tmp, stateDir.resolve(name), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException e) {
                    Files.move(tmp, stateDir.resolve(name), StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException | RuntimeException e) {
                RoverPi.logLine(name + " not kept in the state folder: " + e);
            }
        });
    }

    /** The extras entry: the settings, and the phase, countdown and flags the caller gives. */
    public RoverDriveWire.State state(int phase, int leftS, int flags) {
        RoverDriveWire.State s = new RoverDriveWire.State();
        s.phase = phase;
        s.leftS = leftS;
        s.flags = flags | (continueWithoutLink ? RoverDriveWire.FLAG_CONTINUE_WITHOUT_LINK : 0);
        s.waitS = waitS;
        s.handLimitX10 = handX10;
        s.autoLimitX10 = autoX10;
        return s;
    }
}
