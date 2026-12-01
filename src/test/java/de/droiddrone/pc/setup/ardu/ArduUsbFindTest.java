package de.droiddrone.pc.setup.ardu;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_param_request_list;
import com.MAVLink.common.msg_param_request_read;
import com.MAVLink.common.msg_param_value;
import de.droiddrone.pc.setup.BetaflightUsb;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-26 (the lab's A1, SITL on the bench's USB): ArduUsb.find hands out a session that has heard the board's
 * heartbeat itself. The one it listened for went to the sniffer, and the session's system id was not known yet: FIND
 * said "system id -1", and the parameter list asked at once after RESTART BOARD went to system 1 - a board that SETTINGS
 * had made system 2 ignored it ("Restart: parameters: 280 of 1382 read" in 30 s, by the by-index asks alone). A made-up
 * board here: its heartbeat once a second, as a real one, and like ArduPilot it answers only what is asked of its own
 * system id. Names and numbers made up.
 */
class ArduUsbFindTest {
    static final int SYSID = 2, PARAMS = 300;

    /** The board: system 2, a heartbeat now and then once a second, PARAMS parameters, deaf to other systems. */
    private MavSessionEdgeTest.TestWire board;
    private Thread beat;
    private volatile boolean on = true;

    @BeforeEach
    void plugIn() {
        board = new MavSessionEdgeTest.TestWire();
        board.onWritten = p -> {
            MAVLinkPacket q = MavSession.pad(p);
            if (q.msgid == msg_param_request_list.MAVLINK_MSG_ID_PARAM_REQUEST_LIST) {
                if (!ours(new msg_param_request_list(q).target_system)) return; // as ArduPilot: another system's
                for (int i = 0; i < PARAMS; i++) board.feed(value(i));
            } else if (q.msgid == msg_param_request_read.MAVLINK_MSG_ID_PARAM_REQUEST_READ) {
                msg_param_request_read r = new msg_param_request_read(q);
                if (ours(r.target_system) && r.param_index >= 0 && r.param_index < PARAMS) board.feed(value(r.param_index));
            }
        };
        beat = new Thread(() -> {
            while (on) {
                board.feed(MavSessionEdgeTest.heartbeat(2, 3, 1, 0, SYSID, 1)); // a quad, ArduPilot, disarmed
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "arduUsbFindTestBeat");
        beat.setDaemon(true);
        beat.start();
        BetaflightUsb.use(new BetaflightUsb.Usb() {
            public List<BetaflightUsb.Port> ports() {
                return List.of(new BetaflightUsb.Port("COMFAKE1", "ArduPilot (made up)"));
            }

            public BetaflightUsb.Wire open(BetaflightUsb.Port port) throws java.io.IOException {
                throw new java.io.IOException("no Betaflight here");
            }
        });
        ArduUsb.use(p -> board);
    }

    @AfterEach
    void unplug() {
        on = false;
        beat.interrupt();
        ArduUsb.use(null);
        BetaflightUsb.use(null);
    }

    private static boolean ours(int targetSystem) {
        return targetSystem == 0 || targetSystem == SYSID;
    }

    private static MAVLinkPacket value(int i) {
        return new msg_param_value(i * 0.5f, PARAMS, i, MavSession.id16("P_" + i), (short) 9, SYSID, 1, true).pack();
    }

    /** FIND's line: "ArduPilot on COMFAKE1, system id 2" - it said -1. */
    @Test
    void theFoundBoardsSessionKnowsItsSystemId() throws Exception {
        ArduUsb.Found f = ArduUsb.find();
        assertNotNull(f, "the board found");
        try {
            assertEquals(SYSID, f.session().fcSysId(), "the board's own system id, as soon as it is handed out");
        } finally {
            f.session().close();
        }
    }

    /** RESTART BOARD's read at once after the board is found again: the whole list, asked of the board's own system. */
    @Test
    void theListAskedAtOnceAfterFindingItComesWhole() throws Exception {
        ArduUsb.Found f = ArduUsb.find();
        assertNotNull(f, "the board found");
        try {
            Map<String, Float> all = f.session().readAllParams(3000);
            assertEquals(PARAMS, all.size());
            assertEquals(149.5f, all.get("P_299"));
        } finally {
            f.session().close();
        }
    }
}
