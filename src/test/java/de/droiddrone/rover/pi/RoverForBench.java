package de.droiddrone.rover.pi;

import com.MAVLink.common.msg_rc_channels_override;
import de.droiddrone.rover.pi.outputs.OutputsConfig;

import java.net.InetAddress;
import java.nio.file.Path;

/**
 * The test bench's virtual rover: the real Pi program (RoverPi) on a loopback address, its Pixhawk the made-up
 * ArduRover 4.7.3 (FakeArduRover), the switched outputs as on the rover - and, standing in for the pilot's Lua script on
 * the Pixhawk, an output that flips its end when its RC channel is pulsed above 1800 (after a short move between its
 * ends). For the bench's scenes (bench/ui/RoverWalkScenario), which live in another package.
 */
public final class RoverForBench implements AutoCloseable {
    /** The script's flip: the channel this long above 1800 us. The output then stands between its ends this long. */
    static final long PULSE_MS = 60, MOVE_MS = 400;
    private final FakeArduRover fc;
    private final RoverPi pi;
    private final Thread script;
    private volatile boolean open = true;

    private RoverForBench(FakeArduRover fc, RoverPi pi) {
        this.fc = fc;
        this.pi = pi;
        script = new Thread(this::scriptLoop, "benchRoverScript");
        script.setDaemon(true);
        script.start();
    }

    /** The Pi program up on bind:0 with the app's link key and this name, its state (lock, limit) in stateDir: LOCKED. */
    public static RoverForBench start(InetAddress bind, String key, String name, Path stateDir) throws Exception {
        FakeArduRover fc = new FakeArduRover();
        fc.servo = new int[]{1500, 1500, 1100, 1100, 1100, 1100, 0, 0}; // diffs, lights, gear at their off ends
        fc.mode = 4; // HOLD, as a rover left alone stands
        fc.groundspeed = 0; // standing: diffs and gear may move
        RoverPi.Options o = new RoverPi.Options();
        o.bind = bind;
        o.allowAnyNetwork = true; // loopback: tests and the bench only
        o.port = 0;
        o.key = key;
        o.stateDir = stateDir;
        o.name = name;
        o.outputs = OutputsConfig.defaults();
        o.systemCommands = false; // round 7 night: on this PC no program (vcgencmd) - a healthy Pi's made-up figures
        o.router = false; // nor a router's API
        return new RoverForBench(fc, new RoverPi(o, fc).start());
    }

    /** The Pi's link port (on the bind address). */
    public int port() {
        return pi.link().localPort();
    }

    /** The made-up Pixhawk's ground speed, m/s (VFR_HUD). */
    public void groundspeed(float ms) {
        fc.groundspeed = ms;
    }

    /** The Pixhawk's mode now (ArduRover's number) and whether it is armed. */
    public int mode() {
        return fc.mode;
    }

    public boolean armed() {
        return fc.armed;
    }

    /** The last RC override the Pi sent its Pixhawk, channels 1-18 (null: none yet). */
    public int[] lastOverride() {
        msg_rc_channels_override o = fc.lastOverride();
        return o == null ? null : FakeArduRover.fields(o);
    }

    /** How many RC overrides the Pi has sent. */
    public int overrides() {
        return fc.overrides().size();
    }

    /** The Pixhawk's output n (1-8) as it reports it. */
    public int servo(int output) {
        return fc.servo[output - 1];
    }

    /** Why the Pi holds the throttle now (its own words), for the scene's log. */
    public String throttleWhy() {
        return String.valueOf(pi.throttleWhy());
    }

    /** The pilot's Lua script: RC3..RC6 held above 1800 for PULSE_MS flips servo 3..6, which moves for MOVE_MS. */
    private void scriptLoop() {
        long[] highSince = new long[9];
        boolean[] flipped = new boolean[9];
        while (open) {
            int[] f = lastOverride();
            long now = System.currentTimeMillis();
            if (f != null) {
                for (int ch = 3; ch <= 6; ch++) {
                    boolean high = f[ch - 1] > 1800 && f[ch - 1] != 0xFFFF;
                    if (!high) {
                        highSince[ch] = 0;
                        flipped[ch] = false;
                        continue;
                    }
                    if (highSince[ch] == 0) highSince[ch] = now;
                    if (!flipped[ch] && now - highSince[ch] >= PULSE_MS) {
                        flipped[ch] = true;
                        int out = ch; // the default outputs: RC n drives servo n
                        int from = fc.servo[out - 1];
                        int to = from >= 1800 ? 1100 : 1900;
                        setServo(out, 1500); // between its ends while it moves
                        Thread mover = new Thread(() -> {
                            try {
                                Thread.sleep(MOVE_MS);
                            } catch (InterruptedException e) {
                                return;
                            }
                            setServo(out, to);
                        }, "benchRoverServo");
                        mover.setDaemon(true);
                        mover.start();
                    }
                }
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private synchronized void setServo(int output, int us) {
        int[] s = fc.servo.clone();
        s[output - 1] = us;
        fc.servo = s;
    }

    @Override
    public void close() {
        open = false;
        script.interrupt();
        try {
            pi.close();
        } catch (Exception ignored) {
            // the scene ends anyway
        }
        fc.close();
    }
}
