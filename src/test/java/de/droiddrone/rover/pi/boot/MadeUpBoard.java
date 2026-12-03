package de.droiddrone.rover.pi.boot;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_gps_raw_int;
import com.MAVLink.common.msg_param_request_read;
import com.MAVLink.common.msg_param_set;
import com.MAVLink.common.msg_param_value;
import com.MAVLink.common.msg_statustext;
import com.MAVLink.common.msg_sys_status;
import de.droiddrone.rover.pi.FcPort;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.function.Consumer;

/**
 * A made-up ArduRover 4.7 at the Pi's FcPort, answering the boot part's commands as the simulator did (SITL-FINDINGS,
 * compass 4. and 5., and the factory board): PREFLIGHT_CALIBRATION refused while armed, param5 = 4 (the simple
 * accelerometer calibration) stores accelerometer offsets, param5 = 2 (level) the trim; FIXED_MAG_CAL_YAW refused while
 * armed, FAILED with "Mag: no position available" without a position, ACCEPTED but nothing changed with COMPASS_USE 0,
 * else the offsets stored; RUN_PREARM_CHECKS says each failing check as "PreArm: ..." text.
 */
final class MadeUpBoard implements FcPort {
    volatile boolean alive = true, armed, gpsFix = true, answer = true;
    /** After an accelerometer calibration this many pre-arm checks say "Accels inconsistent" (the simulator: one, ~3 s). */
    volatile int inconsistentAfterCal;
    private volatile int inconsistentLeft;
    /** PARAM_SET of COMPASS_USE answered with the value it had (not taken). */
    volatile boolean refuseCompassUse;
    /** FIXED_MAG_CAL_YAW stores offsets (false: taken, nothing changed - as with a compass it does not use). */
    volatile boolean calibrates = true;
    /** The next PREFLIGHT_CALIBRATION / FIXED_MAG_CAL_YAW answers this when set (else as ArduRover would). */
    volatile Integer forceResult;
    /** Each command waits for this before it answers (null: at once). */
    volatile CountDownLatch hold;
    final Map<String, Float> params = new ConcurrentHashMap<>(Map.of("INS_ACCOFFS_X", 0f, "INS_ACCOFFS_Y", 0f, "INS_ACCOFFS_Z", 0f,
            "AHRS_TRIM_X", 0f, "AHRS_TRIM_Y", 0f, "COMPASS_USE", 0f, "COMPASS_OFS_X", 0f, "COMPASS_OFS_Y", 0f, "COMPASS_OFS_Z", 0f));
    /** Each command as sent: {command, p1 .. p7}. */
    final List<float[]> commands = new CopyOnWriteArrayList<>();
    final List<String> paramsSet = new CopyOnWriteArrayList<>();
    private final Map<Integer, List<Consumer<MAVLinkPacket>>> listeners = new ConcurrentHashMap<>();

    void say(int severity, String text) {
        byte[] t = new byte[50];
        byte[] b = text.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(b, 0, t, 0, Math.min(50, b.length));
        emit(new msg_statustext((short) severity, t, 0, (short) 0, 1, 1, true).pack());
    }

    void emit(MAVLinkPacket p) {
        for (Consumer<MAVLinkPacket> l : listeners.getOrDefault(p.msgid, List.of())) l.accept(p);
    }

    /** The GPS and the pre-arm bit as the Pixhawk streams them. */
    void stream() {
        emit(new msg_gps_raw_int(0, 0, 0, 0, 65535, 65535, 0, 65535, (short) (gpsFix ? 3 : 1), (short) 10, 0, 0, 0, 0, 0, 0, 1, 1, true).pack());
        long health = preArmFailures().isEmpty() ? 0x10000000L : 0;
        emit(new msg_sys_status(0, 0, health, 0, 12400, (short) -1, 0, 0, 0, 0, 0, 0, (byte) 80, 0, 0, 0, 1, 1, true).pack());
    }

    boolean accelCalibrated() {
        return params.get("INS_ACCOFFS_X") != 0 || params.get("INS_ACCOFFS_Y") != 0 || params.get("INS_ACCOFFS_Z") != 0;
    }

    boolean compassCalibrated() {
        return params.get("COMPASS_OFS_X") != 0 || params.get("COMPASS_OFS_Y") != 0 || params.get("COMPASS_OFS_Z") != 0;
    }

    List<String> preArmFailures() {
        List<String> f = new java.util.ArrayList<>();
        if (!accelCalibrated()) f.add("3D Accel calibration needed");
        if (params.get("COMPASS_USE") == 1 && !compassCalibrated()) f.add("Compass not calibrated");
        return f;
    }

    private void paramValue(String name) {
        Float v = params.get(name);
        if (v == null) return;
        byte[] id = new byte[16];
        byte[] b = name.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(b, 0, id, 0, b.length);
        emit(new msg_param_value(v, params.size(), 0, id, (short) 9, 1, 1, true).pack());
    }

    @Override
    public boolean alive() {
        return alive;
    }

    @Override
    public int fcSysId() {
        return 1;
    }

    @Override
    public boolean armed() {
        return armed;
    }

    @Override
    public boolean disarmedKnown() {
        return alive && !armed;
    }

    @Override
    public int mode() {
        return 0;
    }

    @Override
    public double groundSpeedMs() {
        return 0;
    }

    @Override
    public int servoUs(int output) {
        return 0;
    }

    @Override
    public Float param(String name) {
        return params.get(name);
    }

    @Override
    public void requestParam(String name) {
        if (answer) paramValue(name);
    }

    @Override
    public boolean send(MAVLinkPacket p) {
        if (!alive) return false;
        if (p.msgid == msg_param_set.MAVLINK_MSG_ID_PARAM_SET) {
            msg_param_set s = new msg_param_set(p);
            String name = s.getParam_Id().trim();
            paramsSet.add(name + " " + s.param_value);
            boolean refused = refuseCompassUse && name.equals("COMPASS_USE") && s.param_value == 1f;
            if (params.containsKey(name) && !refused) params.put(name, s.param_value);
            if (answer) paramValue(name);
        } else if (p.msgid == msg_param_request_read.MAVLINK_MSG_ID_PARAM_REQUEST_READ) {
            if (answer) paramValue(new msg_param_request_read(p).getParam_Id().trim());
        }
        return true;
    }

    @Override
    public int command(int command, float p1, float p2, float p3, float p4, float p5, float p6, float p7, long timeoutMs) throws InterruptedException {
        if (!alive) return RESULT_NO_FC;
        commands.add(new float[]{command, p1, p2, p3, p4, p5, p6, p7});
        CountDownLatch h = hold;
        if (h != null) h.await();
        if (!answer) return RESULT_TIMEOUT;
        switch (command) {
            case 241 -> {
                if (forceResult != null) return forceResult;
                if (armed) return RESULT_FAILED;
                if (Math.round(p5) == 4) {
                    inconsistentLeft = inconsistentAfterCal;
                    params.put("INS_ACCOFFS_X", 0.012f);
                    params.put("INS_ACCOFFS_Y", -0.034f);
                    params.put("INS_ACCOFFS_Z", 0.21f);
                    say(6, "Initialising ArduPilot");
                    return RESULT_ACCEPTED;
                }
                if (Math.round(p5) == 2) {
                    params.put("AHRS_TRIM_X", 0.004f);
                    params.put("AHRS_TRIM_Y", -0.002f);
                    return RESULT_ACCEPTED;
                }
                return RESULT_UNSUPPORTED;
            }
            case 42006 -> {
                if (forceResult != null) return forceResult;
                if (armed) return RESULT_FAILED;
                if (!gpsFix && p3 == 0 && p4 == 0) {
                    say(3, "Mag: no position available");
                    return RESULT_FAILED;
                }
                if (params.get("COMPASS_USE") == 0 || !calibrates) return RESULT_ACCEPTED; // ArduRover: taken, nothing changed (m11)
                params.put("COMPASS_OFS_X", 4.8f);
                params.put("COMPASS_OFS_Y", 13.3f);
                params.put("COMPASS_OFS_Z", -18f);
                return RESULT_ACCEPTED;
            }
            case 401 -> {
                if (inconsistentLeft > 0) {
                    inconsistentLeft--;
                    say(2, "PreArm: Accels inconsistent");
                }
                for (String f : preArmFailures()) say(2, "PreArm: " + f);
                return RESULT_ACCEPTED;
            }
            default -> {
                return RESULT_UNSUPPORTED;
            }
        }
    }

    @Override
    public boolean commandNoWait(int command, float p1, float p2, float p3, float p4, float p5, float p6, float p7) {
        commands.add(new float[]{command, p1, p2, p3, p4, p5, p6, p7});
        return alive;
    }

    @Override
    public void onMessage(int msgId, Consumer<MAVLinkPacket> listener) {
        listeners.computeIfAbsent(msgId, k -> new CopyOnWriteArrayList<>()).add(listener);
    }

    @Override
    public void removeListener(int msgId, Consumer<MAVLinkPacket> listener) {
        List<Consumer<MAVLinkPacket>> l = listeners.get(msgId);
        if (l != null) l.remove(listener);
    }

    List<float[]> commands(int command) {
        return commands.stream().filter(c -> Math.round(c[0]) == command).toList();
    }
}
