package de.droiddrone.pc.sitl;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_rc_channels;
import com.MAVLink.common.msg_servo_output_raw;
import com.MAVLink.common.msg_statustext;
import com.MAVLink.common.msg_vfr_hud;
import com.MAVLink.minimal.msg_heartbeat;
import de.droiddrone.pc.setup.ardu.MavSession;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

/**
 * What the simulated rover says, with times: its mode and armed flag (heartbeat), ground speed (VFR_HUD), outputs
 * (SERVO_OUTPUT_RAW), RC input as ArduPilot sees it (RC_CHANNELS) and its texts. Every change of mode / armed and every
 * text goes to the experiment's log as "+ms" since {@link #mark()}, so the findings quote measured times.
 */
public final class RoverWatch {
    private final PrintStream out;
    private final Path file;
    private volatile long t0 = System.currentTimeMillis();
    public volatile int mode = -1;
    public volatile boolean armed;
    public volatile float speed;
    public volatile int[] servo = new int[16];
    public volatile int[] rc = new int[18];
    public volatile int rcCount = -1;
    public final List<String> texts = new CopyOnWriteArrayList<>();
    /** Messages seen per message id since the last {@link #resetCounts()}. */
    public final Map<Integer, Integer> counts = new ConcurrentHashMap<>();
    private volatile long countsFrom = System.currentTimeMillis();

    public RoverWatch(MavSession fc, Path file) throws IOException {
        this.out = System.out;
        this.file = file;
        Files.createDirectories(file.getParent());
        Files.writeString(file, "", StandardCharsets.UTF_8);
        fc.onPacket(this::on);
    }

    public void mark() {
        t0 = System.currentTimeMillis();
    }

    public long since() {
        return System.currentTimeMillis() - t0;
    }

    public void log(String s) {
        String line = String.format("%+7d ms  %s", since(), s);
        out.println(line);
        try {
            Files.writeString(file, line + "\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            // the console has it
        }
    }

    public void resetCounts() {
        counts.clear();
        countsFrom = System.currentTimeMillis();
    }

    /** Messages per second of each id since resetCounts. */
    public String rates(int... ids) {
        double s = (System.currentTimeMillis() - countsFrom) / 1000.0;
        StringBuilder b = new StringBuilder();
        for (int id : ids) b.append(id).append('=').append(String.format("%.1f/s ", counts.getOrDefault(id, 0) / s));
        return b.toString().trim();
    }

    private void on(MAVLinkPacket p) {
        counts.merge(p.msgid, 1, Integer::sum);
        switch (p.msgid) {
            case msg_heartbeat.MAVLINK_MSG_ID_HEARTBEAT -> {
                msg_heartbeat h = new msg_heartbeat(p);
                if (h.type == 6) return; // a ground station's (our own echoed by nobody, but be sure)
                int m = (int) h.custom_mode;
                boolean a = (h.base_mode & 128) != 0;
                if (m != mode) log("MODE " + mode + " -> " + m + " (" + de.droiddrone.rover.RoverRules.modeName(m) + "), MAV_TYPE " + h.type);
                if (a != armed) log(a ? "ARMED" : "DISARMED");
                mode = m;
                armed = a;
            }
            case msg_vfr_hud.MAVLINK_MSG_ID_VFR_HUD -> speed = new msg_vfr_hud(p).groundspeed;
            case msg_servo_output_raw.MAVLINK_MSG_ID_SERVO_OUTPUT_RAW -> {
                msg_servo_output_raw s = new msg_servo_output_raw(p);
                servo = new int[]{s.servo1_raw, s.servo2_raw, s.servo3_raw, s.servo4_raw, s.servo5_raw, s.servo6_raw, s.servo7_raw,
                        s.servo8_raw, s.servo9_raw, s.servo10_raw, s.servo11_raw, s.servo12_raw, s.servo13_raw, s.servo14_raw,
                        s.servo15_raw, s.servo16_raw};
            }
            case msg_rc_channels.MAVLINK_MSG_ID_RC_CHANNELS -> {
                msg_rc_channels r = new msg_rc_channels(p);
                rc = new int[]{r.chan1_raw, r.chan2_raw, r.chan3_raw, r.chan4_raw, r.chan5_raw, r.chan6_raw, r.chan7_raw, r.chan8_raw,
                        r.chan9_raw, r.chan10_raw, r.chan11_raw, r.chan12_raw, r.chan13_raw, r.chan14_raw, r.chan15_raw, r.chan16_raw,
                        r.chan17_raw, r.chan18_raw};
                rcCount = r.chancount;
            }
            case msg_statustext.MAVLINK_MSG_ID_STATUSTEXT -> {
                String t = new msg_statustext(p).getText();
                if (t != null) {
                    texts.add(t.trim());
                    log("TEXT \"" + t.trim() + "\"");
                }
            }
            default -> {
            }
        }
    }

    /** Waits up to ms for ok; the time it took since mark(), or -1. */
    public long await(BooleanSupplier ok, long ms) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            if (ok.getAsBoolean()) return since();
            Thread.sleep(10);
        }
        return -1;
    }

    public String outputs(int n) {
        StringBuilder b = new StringBuilder("out");
        for (int i = 0; i < n; i++) b.append(' ').append(i + 1).append('=').append(servo[i]);
        return b.toString();
    }

    public String rcIn(int n) {
        StringBuilder b = new StringBuilder("rc(" + rcCount + ")");
        for (int i = 0; i < n; i++) b.append(' ').append(i + 1).append('=').append(rc[i]);
        return b.toString();
    }
}
