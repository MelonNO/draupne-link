package de.droiddrone.pc.sitl;

import com.MAVLink.common.msg_rc_channels_override;
import com.MAVLink.minimal.msg_heartbeat;
import de.droiddrone.pc.setup.ardu.MavSession;

/**
 * What the rover's Pi does on the Pixhawk's port, played over SITL's TCP port for the experiments: a ground station's
 * heartbeat once a second and the pilot's sticks as RC_CHANNELS_OVERRIDE at 20 Hz. Each part can be stopped and started
 * on its own ({@link #beats}, {@link #overrides}), and the system id it speaks as changed ({@link #sysId}), to see what
 * ArduRover does when the Pi dies, or half of it.
 *
 * <p>Channels: {@link #steerCh} and {@link #throttleCh} (1-based) carry {@link #steer} and {@link #throttle}; any other
 * channel 1-16 is sent as {@link #extra}[ch-1] when that is not -1 (0 there = "release" on channels 1-8). Everything else
 * is sent as UINT16_MAX ("ignore this field").
 */
public final class RoverPi implements AutoCloseable {
    public static final int IGNORE = 65535;

    private final MavSession fc;
    public volatile boolean beats = true, overrides = true, open = true;
    public volatile int sysId = MavSession.GCS_SYSID, compId = 191;
    public volatile int steerCh = 1, throttleCh = 2;
    public volatile int steer = 1500, throttle = 1500;
    public final int[] extra = new int[16];
    public volatile int overrideHz = 20;
    public volatile long lastOverrideAt, lastBeatAt;

    public RoverPi(MavSession fc) {
        this.fc = fc;
        java.util.Arrays.fill(extra, -1);
        Thread t = new Thread(this::run, "roverPi");
        t.setDaemon(true);
        t.start();
    }

    /** Both parts stop at once: the Pi died (or its cable came out). */
    public void die() {
        beats = false;
        overrides = false;
    }

    public void revive() {
        beats = true;
        overrides = true;
    }

    private void run() {
        long beatAt = 0, ovAt = 0;
        while (open) {
            long now = System.currentTimeMillis();
            try {
                if (beats && now - beatAt >= 1000) {
                    beatAt = now;
                    fc.send(new msg_heartbeat(0, (short) 6, (short) 8, (short) 0, (short) 4, (short) 3, sysId, compId, true).pack());
                    lastBeatAt = now;
                }
                if (overrides && now - ovAt >= 1000 / Math.max(1, overrideHz)) {
                    ovAt = now;
                    sendOverride();
                    lastOverrideAt = now;
                }
                Thread.sleep(5);
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                // the next round
            }
        }
    }

    /** One override frame now, from the Pi's current values. */
    public void sendOverride() throws java.io.IOException {
        int[] ch = new int[18];
        java.util.Arrays.fill(ch, IGNORE);
        for (int i = 0; i < 16; i++) if (extra[i] >= 0) ch[i] = extra[i];
        ch[steerCh - 1] = steer;
        ch[throttleCh - 1] = throttle;
        int target = Math.max(1, fc.fcSysId());
        fc.send(new msg_rc_channels_override(ch[0], ch[1], ch[2], ch[3], ch[4], ch[5], ch[6], ch[7], (short) target, (short) 1,
                ch[8], ch[9], ch[10], ch[11], ch[12], ch[13], ch[14], ch[15], 0, 0, sysId, compId, true).pack());
    }

    @Override
    public void close() {
        open = false;
    }
}
