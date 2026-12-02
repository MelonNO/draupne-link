package de.droiddrone.rover.pi;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.Parser;
import com.MAVLink.common.msg_global_position_int;
import com.MAVLink.common.msg_gps_raw_int;
import com.MAVLink.common.msg_mission_ack;
import com.MAVLink.common.msg_mission_count;
import com.MAVLink.common.msg_mission_item_int;
import com.MAVLink.common.msg_mission_request_int;
import com.MAVLink.common.msg_mission_request_list;
import de.droiddrone.pc.setup.ardu.MavSession;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A FakeArduRover that also keeps a route (MAVLink's mission protocol, as ArduRover answers it: it asks for each item,
 * acknowledges, answers a read-back) and, when told, has a GPS fix and a position.
 */
final class MissionFakeWire implements MavSession.Wire {
    final FakeArduRover rover;
    private final Parser parser = new Parser();
    /** The route as the fake Pixhawk holds it. */
    final List<msg_mission_item_int> route = new CopyOnWriteArrayList<>();
    private volatile int expected;
    volatile boolean gps;
    /** Every PARAM_SET from the Pi, "NAME=value", in order. */
    final List<String> paramSets = new CopyOnWriteArrayList<>();
    private final Thread gpsThread;

    MissionFakeWire(FakeArduRover rover) {
        this.rover = rover;
        rover.params.putIfAbsent("WP_SPEED", 2.0f); // ArduRover 4.7.3's defaults
        rover.params.putIfAbsent("RTL_SPEED", 0f);
        rover.params.putIfAbsent("SPEED_MAX", 0f);
        rover.params.putIfAbsent("CRUISE_SPEED", 2f);
        rover.params.putIfAbsent("CRUISE_THROTTLE", 50f); // SPEED's top speed 4 m/s
        rover.params.putIfAbsent("RC2_MIN", 1000f); // the throttle channel's range (SPEED reads it)
        rover.params.putIfAbsent("RC2_MAX", 2000f);
        rover.params.putIfAbsent("RC2_TRIM", 1500f);
        rover.params.putIfAbsent("RC2_DZ", 0f);
        gpsThread = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                if (gps) {
                    rover.out(new msg_gps_raw_int(0L, 600_000_000, 100_000_000, 10_000, 100, 100, 0, 0, (short) 3, (short) 12, 0, 0L, 0L, 0L, 0L, 0,
                            FakeArduRover.SYSID, 1, true).pack());
                    rover.out(new msg_global_position_int(0, 600_000_000, 100_000_000, 10_000, 0, (short) 0, (short) 0, (short) 0, 9000,
                            FakeArduRover.SYSID, 1, true).pack());
                }
                try {
                    Thread.sleep(150);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "fakeGps");
        gpsThread.setDaemon(true);
        gpsThread.start();
    }

    /** DO_REPOSITION as ArduRover 4.7.3 answers it (builder I, SITL): COMMAND_LONG unsupported; COMMAND_INT enters GUIDED, then FAILED with a positive speed. */
    final List<com.MAVLink.common.msg_command_int> repositions = new CopyOnWriteArrayList<>();

    @Override
    public void write(byte[] data) throws java.io.IOException {
        // DO_REPOSITION is answered here, as the real one does, not by the plain fake (which accepts any COMMAND_LONG)
        java.io.ByteArrayOutputStream rest = new java.io.ByteArrayOutputStream();
        Parser one = new Parser();
        int start = 0;
        for (int i = 0; i < data.length; i++) {
            MAVLinkPacket q = one.mavlink_parse_char(data[i] & 0xff);
            if (q == null) continue;
            q = MavSession.pad(q);
            boolean repo = q.msgid == com.MAVLink.common.msg_command_long.MAVLINK_MSG_ID_COMMAND_LONG
                    && new com.MAVLink.common.msg_command_long(q).command == 192;
            if (!repo) rest.write(data, start, i + 1 - start);
            else {
                rover.fromPi.add(q);
                rover.fromPiAt.add(new long[]{FcLink.now()});
                rover.out(new com.MAVLink.common.msg_command_ack(192, (short) 3, (short) 0, 0, (short) 255, (short) 1, FakeArduRover.SYSID, 1, true).pack());
            }
            start = i + 1;
        }
        if (start < data.length) rest.write(data, start, data.length - start);
        byte[] forward = rest.toByteArray();
        if (forward.length > 0) rover.write(forward);
        for (byte b : data) {
            MAVLinkPacket p = parser.mavlink_parse_char(b & 0xff);
            if (p == null) continue;
            p = MavSession.pad(p);
            if (p.msgid == com.MAVLink.common.msg_command_int.MAVLINK_MSG_ID_COMMAND_INT) {
                com.MAVLink.common.msg_command_int c = new com.MAVLink.common.msg_command_int(p);
                if (c.command == 192) {
                    repositions.add(c);
                    rover.mode = 15; // it enters GUIDED first
                    rover.heartbeat();
                    int result = c.param1 > 0 ? 4 : 0; // then a positive speed: FAILED
                    rover.out(new com.MAVLink.common.msg_command_ack(192, (short) result, (short) 0, 0, (short) 255, (short) 1, FakeArduRover.SYSID, 1, true).pack());
                }
                continue;
            }
            switch (p.msgid) {
                case com.MAVLink.common.msg_param_set.MAVLINK_MSG_ID_PARAM_SET -> { // as ArduPilot: kept, answered with its PARAM_VALUE
                    com.MAVLink.common.msg_param_set ps = new com.MAVLink.common.msg_param_set(p);
                    String id = ps.getParam_Id().trim();
                    paramSets.add(id + "=" + ps.param_value);
                    rover.params.put(id, ps.param_value);
                    byte[] name = new byte[16];
                    byte[] nb = id.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
                    System.arraycopy(nb, 0, name, 0, nb.length);
                    rover.out(new com.MAVLink.common.msg_param_value(ps.param_value, rover.params.size(), 0, name, (short) 9,
                            FakeArduRover.SYSID, 1, true).pack());
                }
                case msg_mission_count.MAVLINK_MSG_ID_MISSION_COUNT -> {
                    msg_mission_count c = new msg_mission_count(p);
                    route.clear();
                    expected = c.count;
                    request(0);
                }
                case msg_mission_item_int.MAVLINK_MSG_ID_MISSION_ITEM_INT -> {
                    msg_mission_item_int m = new msg_mission_item_int(p);
                    if (m.seq != route.size()) continue;
                    route.add(m);
                    if (route.size() < expected) request(route.size());
                    else rover.out(new msg_mission_ack((short) 255, (short) 1, (short) 0, (short) 0, 0L, FakeArduRover.SYSID, 1, true).pack());
                }
                case msg_mission_request_list.MAVLINK_MSG_ID_MISSION_REQUEST_LIST ->
                        rover.out(new msg_mission_count(route.size(), (short) 255, (short) 1, (short) 0, 0L, FakeArduRover.SYSID, 1, true).pack());
                case msg_mission_request_int.MAVLINK_MSG_ID_MISSION_REQUEST_INT -> {
                    int seq = new msg_mission_request_int(p).seq;
                    if (seq < route.size()) {
                        msg_mission_item_int m = route.get(seq);
                        m.target_system = 255;
                        m.target_component = 1;
                        m.sysid = FakeArduRover.SYSID;
                        m.compid = 1;
                        m.isMavlink2 = true;
                        rover.out(m.pack());
                    }
                }
                default -> {
                }
            }
        }
    }

    private void request(int seq) {
        rover.out(new msg_mission_request_int(seq, (short) 255, (short) 1, (short) 0, FakeArduRover.SYSID, 1, true).pack());
    }

    @Override
    public int read(byte[] buf, int timeoutMs) throws java.io.IOException {
        return rover.read(buf, timeoutMs);
    }

    @Override
    public void close() {
        gpsThread.interrupt();
        rover.close();
    }
}
