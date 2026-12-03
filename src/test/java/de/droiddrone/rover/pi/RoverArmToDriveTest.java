package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import com.MAVLink.common.msg_command_long;
import de.droiddrone.common.UdpCommon;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.testing.Waits;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Round 11 (G1, the pilot: "GO arms and drives"): ROVER_SET SET_ARM_TO_DRIVE - GO HERE approved on a disarmed rover - arms
 * it on the Pi, plain (never forced), only by the arming rule and only for a drive GUIDED would take; never with a
 * trigger held or the steering off centre, never from a watcher's or another PC's packets, once per approval, never
 * for an old approval, and a DISARM always wins. Each refusal here is followed by a control that does arm, so every
 * test failed before the item existed. On the made-up Pixhawk (FakeArduRover), loopback only.
 */
class RoverArmToDriveTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    @TempDir
    Path state;
    private FakeArduRover rover;
    private MissionFakeWire wire;
    private RoverPi pi;
    private RawPc pc;
    private RawPc other;
    /** The next stick frame's number (what the PC's stamp is). */
    private int seq = 7;
    private int setSeq = 3000;

    @AfterEach
    void down() {
        if (other != null) other.close();
        if (pc != null) pc.close();
        if (pi != null) pi.close();
        if (wire != null) wire.close();
    }

    private void start(boolean hello) throws Exception {
        rover = new FakeArduRover();
        rover.mode = RoverRules.MODE_HOLD;
        wire = new MissionFakeWire(rover);
        wire.gps = true;
        RoverPi.Options o = new RoverPi.Options();
        o.bind = LOOP;
        o.allowAnyNetwork = true;
        o.port = 0;
        o.key = "k";
        o.stateDir = state;
        o.outputs = null;
        pi = new RoverPi(o, wire).start();
        Waits.waitFor(() -> pi.fcLink().disarmedKnown() && pi.positionOk() && pi.speedOnPixhawk(), 8000, "disarmed, a position, the limit");
        pc = new RawPc(new InetSocketAddress(LOOP, pi.link().localPort()), LOOP, "k");
        long end = FcLink.now() + 5000;
        while (!(hello ? pi.link().roverAware() : pi.link().inSession()) && FcLink.now() < end) {
            if (!pi.link().inSession()) pc.connect();
            Thread.sleep(60);
            if (hello) pc.hello(RoverWire.VERSION);
            Thread.sleep(60);
        }
        assertTrue(hello ? pi.link().roverAware() : pi.link().inSession(), "the session is up");
    }

    /** Today's numbered stick frame: steering, throttle, the ARM switch (index 4) - [24][count][u16 ...][seq][sentMs][0]. */
    private void frame(int steer, int throttle, int arm) throws Exception {
        int[] ch = {steer, 1500, 1500, throttle, arm, 1500, 1500, 1500};
        byte[] d = new byte[2 + 2 * ch.length + 5];
        d[0] = UdpCommon.RcFrame;
        d[1] = (byte) ch.length;
        for (int i = 0; i < ch.length; i++) {
            d[2 + 2 * i] = (byte) (ch[i] >> 8);
            d[3 + 2 * i] = (byte) ch[i];
        }
        int at = 2 + 2 * ch.length;
        int s = seq & 0xFFFF;
        seq++;
        int ms = (int) FcLink.now();
        d[at] = (byte) (s >> 8);
        d[at + 1] = (byte) s;
        d[at + 2] = (byte) (ms >> 8);
        d[at + 3] = (byte) ms;
        d[at + 4] = 0;
        pc.raw(d);
    }

    /** Frames every 20 ms for this long. */
    private void drive(long ms, int steer, int throttle, int arm) throws Exception {
        long end = FcLink.now() + ms;
        do {
            frame(steer, throttle, arm);
            Thread.sleep(20);
        } while (FcLink.now() < end);
    }

    private void rest(long ms) throws Exception {
        drive(ms, 1500, 1500, 1000);
    }

    /** SET_ARM_TO_DRIVE with this stamp; frames at (steer, throttle, ARM off) go on until the answer: the result. */
    private int armToDrive(int stamp, int steer, int throttle) throws Exception {
        int s = setSeq++;
        pc.set(s, RoverWire.SET_ARM_TO_DRIVE, stamp);
        return answer(s, steer, throttle);
    }

    private int answer(int s, int steer, int throttle) throws Exception {
        long end = FcLink.now() + 8000;
        while (FcLink.now() < end) {
            drive(60, steer, throttle, 1000);
            RoverWire.State st = pc.last();
            if (st != null && st.lastSetSeq == s && st.lastSetResult != RoverWire.RESULT_WORKING && st.lastSetResult != RoverWire.RESULT_NONE) {
                return st.lastSetResult;
            }
        }
        return RoverWire.RESULT_NONE;
    }

    private List<msg_command_long> arms() {
        return rover.commands(400).stream().filter(c -> c.param1 == 1f).toList();
    }

    @Test
    void armsWithTheSticksAtRestPlainAndStaysOutOfSelfDriving() throws Exception {
        start(true);
        rest(600);
        assertEquals(RoverWire.RESULT_DONE, armToDrive(seq, 1500, 1500));
        assertTrue(rover.armed, "armed by the approval");
        assertEquals(1, arms().size(), "one arm command");
        for (msg_command_long c : rover.commands(400)) assertEquals(0f, c.param2, "never forced (param2 21196)");
        rest(800);
        assertFalse(RoverRules.isSelfDriving(rover.mode), "the arm itself asks no self-driving mode: " + RoverRules.modeName(rover.mode));
        assertNull(pi.modeRefused(RoverRules.MODE_GUIDED), "the drive may follow now");
    }

    @Test
    void neverWithATriggerHeldOrTheSteeringOffCentre() throws Exception {
        start(true);
        drive(600, 1500, 1560, 1000); // a lightly held trigger: inside the old 50 us band, a real throttle
        assertEquals(RoverWire.RESULT_REFUSED_MODE, armToDrive(seq, 1500, 1560));
        drive(400, 1500, 1440, 1000); // the brake (reverse)
        assertEquals(RoverWire.RESULT_REFUSED_MODE, armToDrive(seq, 1500, 1440));
        drive(400, 1600, 1500, 1000); // steering off centre
        assertEquals(RoverWire.RESULT_REFUSED_MODE, armToDrive(seq, 1600, 1500));
        assertTrue(arms().isEmpty(), "nothing armed");
        assertFalse(rover.armed);
        rest(600); // the control: at rest it arms
        assertEquals(RoverWire.RESULT_DONE, armToDrive(seq, 1500, 1500));
        assertTrue(rover.armed);
    }

    @Test
    void neverFromAWatcherNorFromAnotherPc() throws Exception {
        start(false); // a session that never said hello: a watcher
        rest(600);
        int s = setSeq++;
        pc.set(s, RoverWire.SET_ARM_TO_DRIVE, seq);
        rest(800);
        assertTrue(arms().isEmpty(), "a watcher's SET arms nothing");
        // another PC outside the session (a spectator, an observer): its raw packet
        other = new RawPc(new InetSocketAddress(LOOP, pi.link().localPort()), LOOP, "k");
        other.set(setSeq++, RoverWire.SET_ARM_TO_DRIVE, seq);
        rest(800);
        assertTrue(arms().isEmpty(), "another PC's SET arms nothing");
        assertFalse(rover.armed);
        // the control: the same session says hello - the pilot's own SET arms
        long end = FcLink.now() + 3000;
        while (!pi.link().roverAware() && FcLink.now() < end) {
            pc.hello(RoverWire.VERSION);
            rest(100);
        }
        rest(600);
        assertEquals(RoverWire.RESULT_DONE, armToDrive(seq, 1500, 1500));
        assertTrue(rover.armed);
    }

    @Test
    void oneApprovalArmsOnceAndADisarmWins() throws Exception {
        start(true);
        rest(600);
        int stamp = seq;
        int s = setSeq++;
        pc.set(s, RoverWire.SET_ARM_TO_DRIVE, stamp);
        pc.set(s, RoverWire.SET_ARM_TO_DRIVE, stamp); // the PC repeats it until answered
        assertEquals(RoverWire.RESULT_DONE, answer(s, 1500, 1500));
        assertEquals(1, arms().size());
        // the pilot's DISARM (Menu held) - always taken
        int d = setSeq++;
        pc.set(d, RoverWire.SET_DISARM, 1);
        assertEquals(RoverWire.RESULT_DONE, answer(d, 1500, 1500));
        assertFalse(rover.armed, "DISARM wins");
        // the same packet late, and the same approval under a new number (a request sent again): nothing arms
        pc.set(s, RoverWire.SET_ARM_TO_DRIVE, stamp);
        rest(500);
        assertEquals(RoverWire.RESULT_BAD_VALUE, armToDrive(stamp, 1500, 1500), "one approval, one arming");
        rest(1000);
        assertFalse(rover.armed, "still disarmed");
        assertEquals(1, arms().size(), "never armed again");
        // the control: a new approval arms
        assertEquals(RoverWire.RESULT_DONE, armToDrive(seq, 1500, 1500));
        assertTrue(rover.armed);
    }

    @Test
    void theApprovalExpires() throws Exception {
        start(true);
        int old = seq;
        rest(200);
        drive(3000, 1500, 1500, 1000); // > 100 frames since the approval's
        assertTrue(seq - old > RoverPi.ARM_APPROVAL_FRAMES, "frames since: " + (seq - old));
        assertEquals(RoverWire.RESULT_BAD_VALUE, armToDrive(old, 1500, 1500), "an approval 100 frames old");
        assertEquals(RoverWire.RESULT_BAD_VALUE, armToDrive((seq + 500) & 0xFFFF, 1500, 1500), "an approval from no frame yet sent");
        assertTrue(arms().isEmpty());
        assertEquals(RoverWire.RESULT_DONE, armToDrive(seq, 1500, 1500), "the control: a fresh approval");
        assertTrue(rover.armed);
    }

    @Test
    void notWhileTheArmSwitchIsOnAndTheLowArmChannelNeverDisarmsIt() throws Exception {
        start(true);
        drive(600, 1500, 1500, 2000); // the ARM switch on (a Menu ARM on its way): not this approval's to arm
        int s = setSeq++;
        pc.set(s, RoverWire.SET_ARM_TO_DRIVE, seq);
        assertEquals(RoverWire.RESULT_REFUSED_MODE, answerWithArm(s));
        rest(600); // the switch off while disarmed: no edge anything is done for
        assertTrue(arms().isEmpty());
        assertEquals(RoverWire.RESULT_DONE, armToDrive(seq, 1500, 1500), "the control: the switch off - armed");
        rest(2000); // the PC's ARM channel stays low: no edge, the Pi never disarms by it
        assertTrue(rover.armed, "still armed with the ARM channel low");
        assertTrue(rover.commands(400).stream().noneMatch(c -> c.param1 == 0f), "no disarm sent");
    }

    private int answerWithArm(int s) throws Exception {
        long end = FcLink.now() + 8000;
        while (FcLink.now() < end) {
            drive(60, 1500, 1500, 2000);
            RoverWire.State st = pc.last();
            if (st != null && st.lastSetSeq == s && st.lastSetResult != RoverWire.RESULT_WORKING && st.lastSetResult != RoverWire.RESULT_NONE) {
                return st.lastSetResult;
            }
        }
        return RoverWire.RESULT_NONE;
    }

    @Test
    void thePixhawkSaysNoNeverForced() throws Exception {
        start(true);
        rover.armResult = 4; // FAILED: its own checks ("Arm: ..." goes to the PC as its text)
        rest(600);
        assertEquals(RoverWire.RESULT_DID_NOT_MOVE, armToDrive(seq, 1500, 1500));
        assertFalse(rover.armed);
        assertFalse(arms().isEmpty(), "asked");
        for (msg_command_long c : rover.commands(400)) assertEquals(0f, c.param2, "never forced");
        rover.armResult = 0;
        assertEquals(RoverWire.RESULT_DONE, armToDrive(seq, 1500, 1500), "the control: a new approval, the Pixhawk takes it");
    }

    @Test
    void neverForADriveGuidedWouldRefuse() throws Exception {
        start(true);
        wire.gps = false; // no position: GUIDED would be refused - so no arming for it
        Waits.waitFor(() -> !pi.positionOk(), 8000, "the position gone");
        rest(600);
        assertEquals(RoverWire.RESULT_REFUSED_MODE, armToDrive(seq, 1500, 1500));
        assertTrue(arms().isEmpty());
        wire.gps = true;
        Waits.waitFor(() -> pi.positionOk(), 8000, "the position back");
        assertEquals(RoverWire.RESULT_DONE, armToDrive(seq, 1500, 1500), "the control");
    }
}
