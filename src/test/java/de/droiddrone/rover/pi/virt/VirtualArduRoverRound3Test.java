package de.droiddrone.rover.pi.virt;

import static org.junit.jupiter.api.Assertions.*;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_command_ack;
import com.MAVLink.common.msg_command_int;
import com.MAVLink.common.msg_param_set;
import de.droiddrone.rover.RoverRules;

import org.junit.jupiter.api.Test;

/**
 * What the Pi core asks since round 3, answered as ArduRover 4.7.3 does (docs/rover/SITL-FINDINGS.md, round 3):
 * DO_REPOSITION (COMMAND_LONG unsupported; COMMAND_INT: GUIDED, then FAILED with a speed, ACCEPTED with -1),
 * DO_CHANGE_SPEED refused in HOLD and before GUIDED's first target, the drive-back script's wait.
 */
class VirtualArduRoverRound3Test {
    final VirtualArduRoverTest h = new VirtualArduRoverTest();

    int commandInt(int cmd, float p1, double lat, double lon) {
        h.drain();
        int before = h.out.size();
        msg_command_int c = new msg_command_int();
        c.command = cmd;
        c.param1 = p1;
        c.x = (int) Math.round(lat * 1e7);
        c.y = (int) Math.round(lon * 1e7);
        c.frame = 6;
        c.target_system = 1;
        c.target_component = 1;
        h.send(c, 255);
        h.drain();
        for (int i = before; i < h.out.size(); i++) {
            MAVLinkPacket p = h.out.get(i);
            if (p.msgid == msg_command_ack.MAVLINK_MSG_ID_COMMAND_ACK && new msg_command_ack(p).command == cmd) return new msg_command_ack(p).result;
        }
        return -1;
    }

    @Test
    void doRepositionAnsweredAsArduRover473() {
        h.armedManual();
        VirtualArduRover.Snapshot a = h.s();
        double lat = a.lat() + 15 / 111_320.0;
        assertEquals(3, h.command(192, -1, 0, 0, 0, (float) lat, (float) a.lon(), 0), "COMMAND_LONG: UNSUPPORTED");
        assertEquals(4, commandInt(192, 2.0f, lat, a.lon()), "a speed: FAILED ...");
        assertEquals(RoverRules.MODE_GUIDED, h.s().mode(), "... after entering GUIDED");
        assertEquals(4, h.command(178, 1, 1.5f, -1, 0, 0, 0, 0), "DO_CHANGE_SPEED before GUIDED's first target: FAILED");
        assertEquals(0, commandInt(192, -1, lat, a.lon()), "-1: ACCEPTED");
        assertEquals(0, h.command(178, 1, 1.5f, -1, 0, 0, 0, 0), "a speed after the first target: taken");
        h.run(20_000, new int[]{1500, 1500});
        double dn = (h.s().lat() - a.lat()) * 111_320;
        assertEquals(15, dn, 2.5, "driven there");
        assertEquals(0, h.mode(RoverRules.MODE_HOLD));
        assertEquals(4, h.command(178, 1, 1.5f, -1, 0, 0, 0, 0), "in HOLD: FAILED");
    }

    @Test
    void pitchAndRollFollowTheHillsAndCanBeSet() {
        VirtualArduRover.Options o = new VirtualArduRover.Options();
        o.hillM = 2.5;
        h.up(o);
        h.run(4000, new int[]{1500, 1500});
        assertEquals(0, h.mode(RoverRules.MODE_MANUAL));
        assertEquals(0, h.arm());
        double minP = 99, maxP = -99, minR = 99, maxR = -99;
        for (int i = 0; i < 60; i++) {
            h.run(250, new int[]{1650, 1750});
            double[] pr = h.fc.pitchRollDeg();
            minP = Math.min(minP, pr[0]);
            maxP = Math.max(maxP, pr[0]);
            minR = Math.min(minR, pr[1]);
            maxR = Math.max(maxR, pr[1]);
        }
        assertTrue(maxP - minP > 6 && maxP < 20 && minP > -20, "pitch moves with the hills: " + minP + " .. " + maxP);
        assertTrue(maxR - minR > 4 && maxR < 20 && minR > -20, "roll too: " + minR + " .. " + maxR);
        VirtualArduRoverTest flat = new VirtualArduRoverTest();
        flat.up();
        flat.fc.setTilt(8, -4);
        flat.run(1500);
        com.MAVLink.common.msg_attitude a = null;
        for (MAVLinkPacket p : flat.out) if (p.msgid == com.MAVLink.common.msg_attitude.MAVLINK_MSG_ID_ATTITUDE) a = new com.MAVLink.common.msg_attitude(p);
        assertNotNull(a);
        assertEquals(8, Math.toDegrees(a.pitch), 0.01, "ATTITUDE: nose up 8");
        assertEquals(-4, Math.toDegrees(a.roll), 0.01, "left side down 4");
    }

    @Test
    void theDriveBackScriptWaitsThenSmartRtlWhenThePiIsGone() {
        h.armedManual();
        h.run(3000, new int[]{1500, 1700}); // a path to drive back along
        msg_param_set ps = new msg_param_set();
        ps.setParam_Id("DRV_WAIT");
        ps.param_value = 4;
        ps.target_system = 1;
        h.send(ps, 255);
        h.run(500, new int[]{1500, 1500});
        assertEquals(4f, h.fc.paramNow("DRV_WAIT"));
        long cut = h.now;
        long smartAt = 0;
        while (h.now - cut < 12_000 && smartAt == 0) {
            h.run(100);
            if (h.s().mode() == RoverRules.MODE_SMART_RTL) smartAt = h.now - cut;
        }
        assertTrue(h.fc.texts().stream().anyMatch(t -> t.startsWith("DRAUPNE: Pi gone: holding")), String.valueOf(h.fc.texts()));
        // HOLD at ~1.5 s (the RC failsafe), the Pi counted gone at 3 s (no ground station), then the 4 s wait
        assertTrue(smartAt > 6500 && smartAt < 8500, "SMART_RTL after " + smartAt + " ms");
    }
}
