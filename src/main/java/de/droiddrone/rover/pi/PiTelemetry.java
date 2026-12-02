package de.droiddrone.rover.pi;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_attitude;
import com.MAVLink.common.msg_battery_status;
import com.MAVLink.common.msg_global_position_int;
import com.MAVLink.common.msg_gps_raw_int;
import com.MAVLink.common.msg_home_position;
import com.MAVLink.common.msg_rc_channels;
import com.MAVLink.common.msg_statustext;
import com.MAVLink.common.msg_sys_status;
import com.MAVLink.common.msg_system_time;
import com.MAVLink.common.msg_vfr_hud;
import com.MAVLink.minimal.msg_heartbeat;
import de.droiddrone.common.DataWriter;
import de.droiddrone.common.FcCommon;
import de.droiddrone.common.FcInfo;
import de.droiddrone.common.TelemetryData;
import de.droiddrone.common.TelemetryRecords;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The Pixhawk's messages as the telemetry records the PC already reads from an ArduPilot drone's phone - the same
 * codes and fields as the phone's Mavlink.processData writes them (DD_MAVLINK_MODE with every heartbeat, attitude,
 * battery, SYS_STATUS, GPS, position with the distance and direction home, home, times, RC rssi, VFR_HUD throttle,
 * status texts), plus the phone app's version record once a second. Nothing before the Pixhawk is known (its FC info),
 * as the phone. No GPS fix is no problem: the link and the other records go on without a position.
 * <p>
 * The reader thread queues records ({@link #take}); the Pi's tick sends what is queued ({@link #drain}).
 */
public final class PiTelemetry {
    /** The phone app's version record (FcTelemetry.PHONE_APP_VERSION). */
    static final short PHONE_APP_VERSION = 0x40F1;
    /** A TelemetryData packet carries at most this many bytes of records (the link's packet is 1100). */
    static final int MAX_BYTES = 900;
    static final int MAX_QUEUED = 64;

    private final FcLink fc;
    private final String version;
    private final List<byte[]> queue = new ArrayList<>();
    // the phone's figures for the position record
    private double homeLat = Double.NaN, homeLon = Double.NaN, lastLat = Double.NaN, lastLon = Double.NaN;
    private double travelledM;
    private int cellsDetected;
    private long armedSinceMs;
    private long versionAt;
    private volatile double lat = Double.NaN, lon = Double.NaN, headingDeg = Double.NaN;
    /** The velocity north and east (GLOBAL_POSITION_INT vx, vy), m/s, and when. */
    private volatile double velN = Double.NaN, velE = Double.NaN;
    private volatile long velAt;

    /**
     * The speed along the rover's nose, m/s: + forwards, - backwards (the velocity against the heading), NaN when the
     * velocity or the heading is not known within 1 s. The hand-limit governor judges forward speed only.
     */
    public double forwardSpeedMs() {
        long at = velAt;
        double h = headingDeg;
        if (at == 0 || FcLink.now() - at > 1000 || Double.isNaN(h) || Double.isNaN(velN)) return Double.NaN;
        double r = Math.toRadians(h);
        return velN * Math.cos(r) + velE * Math.sin(r);
    }
    private volatile long positionAt;
    private volatile boolean fix3d;

    public PiTelemetry(FcLink fc, String version) {
        this.fc = fc;
        this.version = version;
        fc.onEveryMessage(this::take);
    }

    /** The newest GPS position with a 3D fix {lat, lon} (degrees) and how old it is, or null: none within 10 s. */
    public double[] position() {
        long at = positionAt;
        if (at == 0 || FcLink.now() - at > 10_000 || Double.isNaN(lat)) return null;
        return new double[]{lat, lon, FcLink.now() - at};
    }

    /** Heading from the attitude, degrees 0..360, NaN: none. */
    public double headingDeg() {
        return headingDeg;
    }

    private void queue(short code, DataWriter w) {
        FcInfo info = fc.fcInfo();
        if (info == null) return;
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            TelemetryRecords.write(new TelemetryData(code, w == null ? new byte[0] : w.getData()), info, new DataOutputStream(bytes));
            byte[] r = bytes.toByteArray();
            synchronized (queue) {
                if (queue.size() >= MAX_QUEUED) queue.remove(0);
                queue.add(r);
            }
        } catch (IOException | RuntimeException ignored) {
            // the next one
        }
    }

    /** A record of the Pi's own (an FcCommand's answer): queued as it is. */
    public void queueRecord(short code, byte[] data) {
        DataWriter w = new DataWriter(true);
        if (data != null) w.writeArray(data, 0, data.length);
        queue(code, w);
    }

    /** The phone's state record (FcTelemetry.PHONE_STATE), as a phone sends it: [flags u8][last RC seq u8][RC write age u16][RC in to out u16]. */
    static final short PHONE_STATE = 0x40F4;

    /**
     * The phone's state record, as the phone's PcLinkStats writes it: bit 0 the Pixhawk's stick map is known, the last
     * stick frame's sequence (low byte, 255 none), the RC write age - how long ago the newest PILOT frame was written to
     * the Pixhawk, ms (65535 none), at the moment the record is written (the PC adds the record's own age and shows it
     * as "STICKS n MS", red over 100). Not the Pi's own repeats, which go on without a pilot. In to out: 65535 unknown.
     */
    public void queuePhoneState(boolean mapKnown, int lastRcSeq, long writeAgeMs) {
        if (fc.fcInfo() == null) return;
        int age = writeAgeMs < 0 ? 65535 : (int) Math.min(65534, writeAgeMs);
        byte[] r = {(byte) (PHONE_STATE >> 8), (byte) PHONE_STATE, (byte) (mapKnown ? 1 : 0), (byte) (lastRcSeq < 0 ? 255 : lastRcSeq & 0xff),
                (byte) (age >> 8), (byte) age, (byte) 0xff, (byte) 0xff};
        synchronized (queue) {
            if (queue.size() >= MAX_QUEUED) queue.remove(0);
            queue.add(r);
        }
    }

    /** One message from the Pixhawk (FcLink's reader thread). */
    void take(MAVLinkPacket p) {
        long now = FcLink.now();
        switch (p.msgid) {
            case msg_heartbeat.MAVLINK_MSG_ID_HEARTBEAT -> {
                msg_heartbeat h = new msg_heartbeat(p);
                boolean armed = (h.base_mode & 128) != 0;
                if (armed && armedSinceMs == 0) armedSinceMs = System.currentTimeMillis();
                if (!armed) armedSinceMs = 0;
                DataWriter w = new DataWriter(true);
                w.writeInt((int) h.custom_mode);
                w.writeBoolean(armed);
                queue(FcCommon.DD_MAVLINK_MODE, w);
            }
            case msg_attitude.MAVLINK_MSG_ID_ATTITUDE -> {
                msg_attitude m = new msg_attitude(p);
                headingDeg = (Math.toDegrees(m.yaw) + 360) % 360;
                DataWriter w = new DataWriter(true);
                w.writeShort((short) (Math.toDegrees(m.roll) * 10));
                w.writeShort((short) (Math.toDegrees(m.pitch) * -10));
                w.writeShort((short) Math.toDegrees(m.yaw));
                queue(FcCommon.DD_MAVLINK_ATTITUDE, w);
            }
            case msg_battery_status.MAVLINK_MSG_ID_BATTERY_STATUS -> {
                msg_battery_status m = new msg_battery_status(p);
                DataWriter w = new DataWriter(true);
                w.writeShort(m.current_battery);
                w.writeInt(m.current_consumed);
                w.writeByte(m.battery_remaining);
                w.writeInt((int) m.fault_bitmask);
                queue(FcCommon.DD_MAVLINK_BATTERY_STATUS, w);
            }
            case msg_sys_status.MAVLINK_MSG_ID_SYS_STATUS -> {
                msg_sys_status m = new msg_sys_status(p);
                if (m.voltage_battery != 0xFFFF) cellsDetected = Math.max(cellsDetected, Math.round(m.voltage_battery / 4100f));
                DataWriter w = new DataWriter(true);
                w.writeByte((byte) cellsDetected);
                w.writeShort((short) m.voltage_battery);
                w.writeByte(m.battery_remaining);
                queue(FcCommon.DD_MAVLINK_SYS_STATUS, w);
            }
            case msg_statustext.MAVLINK_MSG_ID_STATUSTEXT -> {
                msg_statustext m = new msg_statustext(p);
                String t = m.getText();
                if (t == null || t.contains("No ap_message for mavlink")) break;
                DataWriter w = new DataWriter(true);
                w.writeByte((byte) m.severity);
                w.writeUTF(t.trim());
                queue(FcCommon.DD_MAVLINK_STATUS_TEXT, w);
            }
            case msg_gps_raw_int.MAVLINK_MSG_ID_GPS_RAW_INT -> {
                msg_gps_raw_int m = new msg_gps_raw_int(p);
                fix3d = m.fix_type >= 3;
                DataWriter w = new DataWriter(true);
                w.writeByte((byte) m.fix_type);
                w.writeShort((short) m.vel);
                w.writeByte((byte) m.satellites_visible);
                queue(FcCommon.DD_MAVLINK_GPS_RAW_INT, w);
            }
            case msg_global_position_int.MAVLINK_MSG_ID_GLOBAL_POSITION_INT -> {
                msg_global_position_int m = new msg_global_position_int(p);
                velN = m.vx / 100.0;
                velE = m.vy / 100.0;
                velAt = now;
                double la = m.lat / 1e7, lo = m.lon / 1e7;
                boolean placed = fix3d && (m.lat != 0 || m.lon != 0);
                if (placed) {
                    if (fc.armed() && !Double.isNaN(lastLat)) {
                        double d = distanceM(lastLat, lastLon, la, lo);
                        if (d > 0.2 && d < 100) travelledM += d;
                    }
                    lastLat = la;
                    lastLon = lo;
                    lat = la;
                    lon = lo;
                    positionAt = now;
                }
                int home = 0, dir = 0;
                if (placed && !Double.isNaN(homeLat)) {
                    home = (int) Math.round(distanceM(la, lo, homeLat, homeLon));
                    dir = (int) Math.round(bearingDeg(la, lo, homeLat, homeLon));
                }
                DataWriter w = new DataWriter(true);
                w.writeInt(m.lat);
                w.writeInt(m.lon);
                w.writeInt(m.relative_alt);
                w.writeShort(m.vz);
                w.writeInt((int) Math.round(travelledM));
                w.writeInt(home);
                w.writeShort((short) dir);
                queue(FcCommon.DD_MAVLINK_GLOBAL_POSITION_INT, w);
            }
            case msg_home_position.MAVLINK_MSG_ID_HOME_POSITION -> {
                msg_home_position m = new msg_home_position(p);
                homeLat = m.latitude / 1e7;
                homeLon = m.longitude / 1e7;
                DataWriter w = new DataWriter(true);
                w.writeInt(m.latitude);
                w.writeInt(m.longitude);
                queue(FcCommon.DD_MAVLINK_HOME_POSITION, w);
            }
            case msg_system_time.MAVLINK_MSG_ID_SYSTEM_TIME -> {
                msg_system_time m = new msg_system_time(p);
                long armedFor = armedSinceMs == 0 ? 0 : System.currentTimeMillis() - armedSinceMs;
                DataWriter w = new DataWriter(true);
                w.writeInt((int) m.time_boot_ms);
                w.writeInt((int) armedFor); // driving time: armed time (a rover has no "in the air")
                w.writeInt((int) armedFor);
                queue(FcCommon.DD_MAVLINK_SYSTEM_TIME, w);
            }
            case msg_rc_channels.MAVLINK_MSG_ID_RC_CHANNELS -> {
                DataWriter w = new DataWriter(true);
                w.writeByte((byte) new msg_rc_channels(p).rssi);
                queue(FcCommon.DD_MAVLINK_RC_CHANNELS, w);
            }
            case msg_vfr_hud.MAVLINK_MSG_ID_VFR_HUD -> {
                DataWriter w = new DataWriter(true);
                w.writeByte((byte) new msg_vfr_hud(p).throttle);
                queue(FcCommon.DD_MAVLINK_VFR_HUD, w);
            }
            default -> {
            }
        }
    }

    /**
     * The records queued since the last call, in TelemetryData packets' payloads of at most {@link #MAX_BYTES} each, and
     * the app version record once a second (with the Pixhawk known).
     */
    public List<byte[]> drain() {
        long now = FcLink.now();
        if (now - versionAt >= 1000 && fc.fcInfo() != null) {
            versionAt = now;
            byte[] v = version.getBytes(StandardCharsets.UTF_8);
            byte[] r = new byte[4 + v.length];
            r[0] = (byte) (PHONE_APP_VERSION >> 8);
            r[1] = (byte) PHONE_APP_VERSION;
            r[2] = (byte) (v.length >> 8);
            r[3] = (byte) v.length;
            System.arraycopy(v, 0, r, 4, v.length);
            synchronized (queue) {
                queue.add(r);
            }
        }
        List<byte[]> out = new ArrayList<>();
        synchronized (queue) {
            ByteArrayOutputStream cur = new ByteArrayOutputStream();
            for (byte[] r : queue) {
                if (cur.size() > 0 && cur.size() + r.length > MAX_BYTES) {
                    out.add(cur.toByteArray());
                    cur.reset();
                }
                cur.write(r, 0, r.length);
            }
            if (cur.size() > 0) out.add(cur.toByteArray());
            queue.clear();
        }
        return out;
    }

    static double distanceM(double lat1, double lon1, double lat2, double lon2) {
        double r = 6_371_000, p1 = Math.toRadians(lat1), p2 = Math.toRadians(lat2);
        double dp = p2 - p1, dl = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return 2 * r * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    static double bearingDeg(double lat1, double lon1, double lat2, double lon2) {
        double p1 = Math.toRadians(lat1), p2 = Math.toRadians(lat2), dl = Math.toRadians(lon2 - lon1);
        double y = Math.sin(dl) * Math.cos(p2), x = Math.cos(p1) * Math.sin(p2) - Math.sin(p1) * Math.cos(p2) * Math.cos(dl);
        return (Math.toDegrees(Math.atan2(y, x)) + 360) % 360;
    }
}
