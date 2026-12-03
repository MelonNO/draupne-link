package de.droiddrone.rover.pi.boot;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_param_request_read;
import com.MAVLink.common.msg_param_set;
import com.MAVLink.common.msg_param_value;
import de.droiddrone.rover.RoverBootWire;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.FcPort;
import de.droiddrone.testing.Waits;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 11 (the pilot: "add a setting in under the rover menu that reveres the steering direction"): ROVER_SET 178, run
 * by the Pi itself on a made-up ArduRover - SERVOn_REVERSED of the output whose SERVOn_FUNCTION is ground steering (26),
 * found by its function (not output 1), written and read back; refused while armed (also armed meanwhile), without a
 * Pixhawk, while LEVEL or COMPASS runs (and they while it runs), with no or two steering outputs; a Pixhawk that does not
 * answer ends it as TIMEOUT, one that keeps its value as NOT_TAKEN. The state says what the Pixhawk says, never a guess.
 */
class BootSteeringTest {
    final MadeUpBoard board = new MadeUpBoard();
    final ExecutorService slow = Executors.newSingleThreadExecutor();
    final List<String> log = new CopyOnWriteArrayList<>();
    BootPart part;

    /** Outputs 1 - 16 with these functions (the rest 0), each SERVOn_REVERSED 0. */
    void outputs(int... functions) {
        for (int n = 1; n <= 16; n++) {
            board.params.put("SERVO" + n + "_FUNCTION", (float) (n <= functions.length ? functions[n - 1] : 0));
            board.params.put("SERVO" + n + "_REVERSED", 0f);
        }
    }

    BootPart part(FcPort fc) {
        part = new BootPart(300, 3000);
        part.start(new BootLevelTest.Host(fc, slow, log));
        return part;
    }

    BootPart part() {
        return part(board);
    }

    @AfterEach
    void stop() {
        if (part != null) part.close();
        slow.shutdownNow();
    }

    RoverBootWire.Boot boot() {
        return BootLevelTest.boot(part);
    }

    /** The request asked last ended (count moved past {@code count} and nothing runs). */
    void ended(int count) throws InterruptedException {
        Waits.waitFor(() -> boot().count() > count && boot().running() == RoverBootWire.JOB_NONE, 15_000, "the request ended");
    }

    List<String> written() {
        return board.paramsSet.stream().filter(s -> s.contains("_REVERSED")).toList();
    }

    @Test
    void reversed_writtenToTheSteeringOutput_andReadBack_thenNormalAgain() throws Exception {
        outputs(26, 70);
        part();
        assertEquals(RoverBootWire.STEERING_NORMAL, boot().steering(), "the Pixhawk's word before: normal");
        assertEquals(1, boot().steeringOutput());
        assertEquals(RoverWire.RESULT_WORKING, part.set(RoverBootWire.SET_STEERING_REVERSED, 1, 0));
        ended(0);
        assertEquals(List.of("SERVO1_REVERSED 1.0"), written(), "the steering output's SERVOn_REVERSED, once");
        assertEquals(1f, board.params.get("SERVO1_REVERSED"));
        RoverBootWire.Boot b = boot();
        assertEquals(RoverBootWire.RESULT_DONE, b.steeringResult());
        assertEquals(RoverBootWire.STEERING_REVERSED, b.steering(), "as read back");
        assertEquals(1, b.steeringOutput());
        assertTrue(log.stream().anyMatch(l -> l.contains("STEERING")), "logged: " + log);

        assertEquals(RoverWire.RESULT_WORKING, part.set(RoverBootWire.SET_STEERING_REVERSED, 0, 0));
        ended(1);
        assertEquals(0f, board.params.get("SERVO1_REVERSED"));
        assertEquals(RoverBootWire.STEERING_NORMAL, boot().steering());
        assertEquals(RoverBootWire.RESULT_DONE, boot().steeringResult());
        assertTrue(board.commands.isEmpty(), "no command at all: nothing arms, nothing moves");
    }

    @Test
    void steeringOnOutput3_thatOutputIsWritten_noOtherOne() throws Exception {
        outputs(70, 0, 26, 94);
        part();
        assertEquals(3, boot().steeringOutput());
        part.set(RoverBootWire.SET_STEERING_REVERSED, 1, 0);
        ended(0);
        assertEquals(List.of("SERVO3_REVERSED 1.0"), written());
        assertEquals(0f, board.params.get("SERVO1_REVERSED"), "output 1 (the throttle here) untouched");
        assertEquals(RoverBootWire.STEERING_REVERSED, boot().steering());
        assertEquals(3, boot().steeringOutput());
    }

    @Test
    void noSteeringOutput_saidAndNothingWritten() throws Exception {
        outputs(70, 0, 0);
        part();
        assertEquals(RoverBootWire.STEERING_NONE, boot().steering());
        part.set(RoverBootWire.SET_STEERING_REVERSED, 1, 0);
        ended(0);
        assertEquals(RoverBootWire.RESULT_NO_STEERING, boot().steeringResult());
        assertTrue(written().isEmpty(), "nothing written: " + written());
    }

    @Test
    void twoSteeringOutputs_refusedWithBoth_nothingWritten() throws Exception {
        outputs(26, 70, 0, 26);
        part();
        part.set(RoverBootWire.SET_STEERING_REVERSED, 1, 0);
        ended(0);
        assertEquals(RoverBootWire.RESULT_FAILED, boot().steeringResult());
        assertTrue(boot().said().contains("1") && boot().said().contains("4"), "both outputs named: " + boot().said());
        assertTrue(written().isEmpty(), "nothing written: " + written());
    }

    @Test
    void armed_refusedAtOnce_nothingWritten() throws Exception {
        outputs(26, 70);
        board.armed = true;
        part();
        assertEquals(RoverWire.RESULT_REFUSED_ARMED, part.set(RoverBootWire.SET_STEERING_REVERSED, 1, 0));
        Thread.sleep(300);
        assertEquals(RoverBootWire.RESULT_REFUSED_ARMED, boot().steeringResult());
        assertEquals(1, boot().count(), "counted, so the PC sees its answer");
        assertTrue(written().isEmpty());
    }

    @Test
    void armedMeanwhile_refused_nothingWritten() throws Exception {
        outputs(26, 70);
        FcPort armsOnRead = new Wrapped(board) {
            @Override
            public boolean send(MAVLinkPacket p) {
                if (p.msgid == msg_param_request_read.MAVLINK_MSG_ID_PARAM_REQUEST_READ
                        && new msg_param_request_read(p).getParam_Id().trim().endsWith("_FUNCTION")) board.armed = true;
                return board.send(p);
            }
        };
        part(armsOnRead);
        assertEquals(RoverWire.RESULT_WORKING, part.set(RoverBootWire.SET_STEERING_REVERSED, 1, 0));
        ended(0);
        assertEquals(RoverBootWire.RESULT_REFUSED_ARMED, boot().steeringResult());
        assertTrue(written().isEmpty(), "armed before the write: nothing written " + written());
    }

    @Test
    void noPixhawk_refused() throws Exception {
        outputs(26, 70);
        board.alive = false;
        part();
        assertEquals(RoverWire.RESULT_NO_FC, part.set(RoverBootWire.SET_STEERING_REVERSED, 1, 0));
        assertEquals(RoverBootWire.RESULT_NO_FC, boot().steeringResult());
        assertTrue(written().isEmpty());
    }

    @Test
    void badValue_refused_notCounted() {
        outputs(26, 70);
        part();
        assertEquals(RoverWire.RESULT_BAD_VALUE, part.set(RoverBootWire.SET_STEERING_REVERSED, 2, 0));
        assertEquals(RoverWire.RESULT_BAD_VALUE, part.set(RoverBootWire.SET_STEERING_REVERSED, -1, 0));
        assertEquals(0, boot().count());
    }

    @Test
    void whileLevelling_refused_andLevelWhileItRuns() throws Exception {
        outputs(26, 70);
        part();
        board.stream();
        board.hold = new java.util.concurrent.CountDownLatch(1);
        assertEquals(RoverWire.RESULT_WORKING, part.set(RoverBootWire.SET_LEVEL, 0, 0));
        Waits.waitFor(() -> boot().running() == RoverBootWire.JOB_LEVEL, 3000, "levelling");
        assertEquals(RoverWire.RESULT_REFUSED_MODE, part.set(RoverBootWire.SET_STEERING_REVERSED, 1, 0), "one at a time");
        board.hold.countDown();
        board.hold = null;
        ended(0);
        assertTrue(written().isEmpty());

        board.answer = false; // the steering's reads wait for their time: it runs meanwhile
        int c = boot().count();
        assertEquals(RoverWire.RESULT_WORKING, part.set(RoverBootWire.SET_STEERING_REVERSED, 1, 0));
        Waits.waitFor(() -> boot().running() == RoverBootWire.JOB_STEERING, 3000, "the steering's request runs");
        assertEquals(RoverWire.RESULT_REFUSED_MODE, part.set(RoverBootWire.SET_LEVEL, 0, 0), "LEVEL waits for it");
        assertEquals(RoverWire.RESULT_REFUSED_MODE, part.set(RoverBootWire.SET_COMPASS, 900, 0), "COMPASS waits for it");
        assertEquals(RoverWire.RESULT_REFUSED_MODE, part.set(RoverBootWire.SET_STEERING_REVERSED, 0, 0), "a second one waits too");
        ended(c);
        assertEquals(RoverBootWire.RESULT_TIMEOUT, boot().steeringResult(), "a Pixhawk that does not answer");
        assertTrue(written().isEmpty(), "its outputs not read: nothing written " + written());
    }

    @Test
    void theWritesAnswerLost_theReadBackSaysIt() throws Exception {
        outputs(26, 70);
        FcPort losesTheEcho = new Wrapped(board) {
            @Override
            public boolean send(MAVLinkPacket p) {
                if (p.msgid == msg_param_set.MAVLINK_MSG_ID_PARAM_SET) {
                    msg_param_set s = new msg_param_set(p);
                    board.params.put(s.getParam_Id().trim(), s.param_value); // taken, its PARAM_VALUE lost
                    return true;
                }
                return board.send(p);
            }
        };
        part(losesTheEcho);
        part.set(RoverBootWire.SET_STEERING_REVERSED, 1, 0);
        ended(0);
        assertEquals(RoverBootWire.RESULT_DONE, boot().steeringResult(), "read back: taken");
        assertEquals(RoverBootWire.STEERING_REVERSED, boot().steering());
    }

    @Test
    void aLateOldAnswerAsTheWriteGoes_theReadBackDecides() throws Exception {
        outputs(26, 70);
        FcPort lateOld = new Wrapped(board) {
            @Override
            public boolean send(MAVLinkPacket p) {
                if (p.msgid == msg_param_set.MAVLINK_MSG_ID_PARAM_SET) {
                    msg_param_set s = new msg_param_set(p);
                    String name = s.getParam_Id().trim();
                    float old = board.params.get(name);
                    board.params.put(name, s.param_value); // taken, its own answer lost ...
                    board.emit(value(name, old)); // ... and an earlier read's late answer, the old value, comes now
                    return true;
                }
                if (p.msgid == msg_param_request_read.MAVLINK_MSG_ID_PARAM_REQUEST_READ
                        && new msg_param_request_read(p).getParam_Id().trim().equals("SERVO1_REVERSED")) {
                    Thread t = new Thread(() -> { // the read-back answered over the wire: a little later, what the Pixhawk keeps
                        try {
                            Thread.sleep(50);
                        } catch (InterruptedException e) {
                            return;
                        }
                        board.emit(value("SERVO1_REVERSED", board.params.get("SERVO1_REVERSED")));
                    });
                    t.setDaemon(true);
                    t.start();
                    return true;
                }
                return board.send(p);
            }
        };
        part(lateOld);
        assertEquals(RoverBootWire.STEERING_NORMAL, boot().steering());
        part.set(RoverBootWire.SET_STEERING_REVERSED, 1, 0);
        ended(0);
        assertEquals(RoverBootWire.RESULT_DONE, boot().steeringResult(), "the read-back after the write says 1: " + boot());
        assertEquals(RoverBootWire.STEERING_REVERSED, boot().steering());
    }

    @Test
    void writeAndReadBackLost_timeout_thenAsking_untilThePixhawkSaysIt() throws Exception {
        outputs(26, 70);
        boolean[] deaf = {true};
        FcPort deafToIt = new Wrapped(board) {
            @Override
            public boolean send(MAVLinkPacket p) {
                if (deaf[0] && p.msgid == msg_param_set.MAVLINK_MSG_ID_PARAM_SET) {
                    msg_param_set s = new msg_param_set(p);
                    board.params.put(s.getParam_Id().trim(), s.param_value); // taken, nothing heard back
                    return true;
                }
                if (deaf[0] && p.msgid == msg_param_request_read.MAVLINK_MSG_ID_PARAM_REQUEST_READ
                        && new msg_param_request_read(p).getParam_Id().trim().equals("SERVO1_REVERSED")) return true;
                return board.send(p);
            }
        };
        part(deafToIt);
        assertEquals(RoverBootWire.STEERING_NORMAL, boot().steering(), "before: normal");
        part.set(RoverBootWire.SET_STEERING_REVERSED, 1, 0);
        ended(0);
        assertEquals(RoverBootWire.RESULT_TIMEOUT, boot().steeringResult());
        assertEquals(RoverBootWire.STEERING_ASKING, boot().steering(), "not the old word: asking");
        deaf[0] = false;
        Waits.waitFor(() -> boot().steering() == RoverBootWire.STEERING_REVERSED, 5000, "asked again: the Pixhawk's word");
    }

    @Test
    void thePixhawkKeepsItsValue_notTaken_andTheStateSaysItsWord() throws Exception {
        outputs(26, 70);
        FcPort keeps = new Wrapped(board) {
            @Override
            public boolean send(MAVLinkPacket p) {
                if (p.msgid == msg_param_set.MAVLINK_MSG_ID_PARAM_SET && new msg_param_set(p).getParam_Id().trim().equals("SERVO1_REVERSED")) {
                    board.emit(value("SERVO1_REVERSED", board.params.get("SERVO1_REVERSED"))); // answered with the old value
                    return true;
                }
                return board.send(p);
            }
        };
        part(keeps);
        part.set(RoverBootWire.SET_STEERING_REVERSED, 1, 0);
        ended(0);
        assertEquals(RoverBootWire.RESULT_NOT_TAKEN, boot().steeringResult());
        assertEquals(RoverBootWire.STEERING_NORMAL, boot().steering(), "what the Pixhawk says: still normal");
    }

    @Test
    void notYetRead_asking_neverAGuess() {
        part(); // no SERVOn_FUNCTION known
        assertEquals(RoverBootWire.STEERING_ASKING, boot().steering());
        assertEquals(0, boot().steeringOutput());
        outputs(26);
        board.params.remove("SERVO1_REVERSED");
        assertEquals(RoverBootWire.STEERING_ASKING, boot().steering(), "the output known, its direction not yet");
        board.params.put("SERVO1_REVERSED", 1f);
        assertEquals(RoverBootWire.STEERING_REVERSED, boot().steering());
    }

    static MAVLinkPacket value(String name, float v) {
        byte[] id = new byte[16];
        byte[] b = name.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(b, 0, id, 0, b.length);
        return new msg_param_value(v, 1, 0, id, (short) 9, 1, 1, true).pack();
    }

    /** The made-up board with one thing changed by the test. */
    abstract static class Wrapped implements FcPort {
        final MadeUpBoard board;

        Wrapped(MadeUpBoard board) {
            this.board = board;
        }

        public boolean alive() {
            return board.alive();
        }

        public int fcSysId() {
            return board.fcSysId();
        }

        public boolean armed() {
            return board.armed();
        }

        public boolean disarmedKnown() {
            return board.disarmedKnown();
        }

        public int mode() {
            return board.mode();
        }

        public double groundSpeedMs() {
            return board.groundSpeedMs();
        }

        public int servoUs(int output) {
            return board.servoUs(output);
        }

        public Float param(String name) {
            return board.param(name);
        }

        private final java.util.Set<String> asked = java.util.concurrent.ConcurrentHashMap.newKeySet();

        /** As FcLink: asked once (the made-up board answers every call). */
        public void requestParam(String name) {
            if (asked.add(name)) board.requestParam(name);
        }

        public int command(int command, float p1, float p2, float p3, float p4, float p5, float p6, float p7, long timeoutMs) throws InterruptedException {
            return board.command(command, p1, p2, p3, p4, p5, p6, p7, timeoutMs);
        }

        public boolean commandNoWait(int command, float p1, float p2, float p3, float p4, float p5, float p6, float p7) {
            return board.commandNoWait(command, p1, p2, p3, p4, p5, p6, p7);
        }

        public void onMessage(int msgId, Consumer<MAVLinkPacket> listener) {
            board.onMessage(msgId, listener);
        }

        public void removeListener(int msgId, Consumer<MAVLinkPacket> listener) {
            board.removeListener(msgId, listener);
        }
    }
}
