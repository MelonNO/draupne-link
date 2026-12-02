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
    private final Thread gpsThread;

    MissionFakeWire(FakeArduRover rover) {
        this.rover = rover;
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

    @Override
    public void write(byte[] data) throws java.io.IOException {
        rover.write(data);
        for (byte b : data) {
            MAVLinkPacket p = parser.mavlink_parse_char(b & 0xff);
            if (p == null) continue;
            p = MavSession.pad(p);
            switch (p.msgid) {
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
