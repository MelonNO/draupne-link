package de.droiddrone.pc;

import de.droiddrone.common.DataReader;
import de.droiddrone.common.DataWriter;
import de.droiddrone.common.FcCommand;
import de.droiddrone.common.FcCommon;
import de.droiddrone.common.FcInfo;
import de.droiddrone.common.ReceiverBuffer;
import de.droiddrone.common.SavedPacket;
import de.droiddrone.common.SettingsCommon;
import de.droiddrone.common.TelemetryData;
import de.droiddrone.common.TelemetryRecords;
import de.droiddrone.common.UdpCommon;
import de.droiddrone.common.UdpPacketData;
import de.droiddrone.common.UdpSender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static de.droiddrone.testing.Waits.waitFor;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25 (test day, AG-LINK): an ArduPilot drone's safety rules end to end - the radio into the app's own RcSession
 * (the ARM gate with PREARM and the throttle, the armed latch, GPS RESCUE confirmed until the mode shows), the real
 * ControlLink, and a made-up phone in front of a made-up ArduPilot ({@link Ardu}): its heartbeat's mode and armed word
 * once a second as the phone forwards them, the pilot's mode commands (FcCommand) taken or lost, and the ARM switch
 * judged as the pilot's SITL showed it (2026-11-24: ARM low to an armed drone disarms it, in the air too). The take-over
 * in GUIDED is stepped as MainWindow.guidedToPosHold steps GuidedHandBack. Real time, loopback only.
 */
class ArduPilotSticksEndToEndTest {
    /** The radio's frame: roll, pitch, yaw, throttle, ARM (AUX1), PREARM (AUX2), GPS RESCUE (AUX3), the mode switch (AUX4). */
    static final int ARM = 4, PREARM = 5, RESCUE = 6, MODE_SWITCH = 7;
    static final int OFF = 1000, ON = 2000, LOW = 1000;

    private final List<String> log = new CopyOnWriteArrayList<>();
    private final RcMapper mapper = new RcMapper(new String[]{"axis0", "axis1", "axis2", "axis3", "axis4", "axis5", "axis6", "axis7"});
    private Ardu ardu;
    private ControlLink link;
    private RcSession session;
    private volatile int throttle = LOW, arm = OFF, prearm = ON, rescue = OFF, modeSwitch = ON;
    private volatile boolean sending;
    private Thread sticks;
    /** The next connect is a hand-over's (ControlLink.handOver). */
    private boolean handOver;

    @AfterEach
    void tearDown() throws InterruptedException {
        sending = false;
        if (sticks != null) sticks.join(1000);
        if (link != null) link.close();
        if (ardu != null) ardu.close();
    }

    /** PILOT UAV: the link, its session wired as MainWindow wires an ArduPilot drone's, the radio at 50 frames a second. */
    private void connect() throws Exception {
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), ardu.port(), 0);
        link.setEvents(l -> log.add("LINK: " + l));
        if (handOver) link.handOver();
        link.start();
        RcSession s = new RcSession(link, mapper, l -> log.add("PC: " + l), (ArmSwitch) null); // no Betaflight ARM switch
        ControlLink gated = link;
        s.setModeSwitchIndex(MODE_SWITCH);
        s.setModeCommand(mode -> gated.sendFcCommand(FcCommand.mode(mode))); // as MainWindow (F-215)
        s.setArduRescue(RESCUE, MODE_SWITCH, mode -> gated.sendFcCommand(FcCommand.mode(mode))); // as MainWindow: once per flip
        s.setArduArmGate(ARM, PREARM, () -> {
            FcTelemetry.Status st = gated.getTelemetry().getStatus();
            return gated.getTelemetry().fromArduPilot() || st != null && st.isArduPilot();
        });
        session = s;
        sending = true;
        sticks = new Thread(() -> {
            while (sending) {
                s.onInput(new Joystick.State(new float[]{0, 0, 0, axis(throttle), axis(arm), axis(prearm), axis(rescue), axis(modeSwitch)},
                        new boolean[0]));
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "testRadio");
        sticks.setDaemon(true);
        sticks.start();
    }

    private static float axis(int us) {
        return (us - 1000) / 500f - 1f;
    }

    private boolean said(String part) {
        return log.stream().anyMatch(l -> l.contains(part));
    }

    /** What the window's ArmWhy says now, fed as MainWindow.refreshLostDrone feeds it. */
    private String armWhy(ArmWhy why, long now) {
        FcTelemetry.Status st = link.getTelemetry().getStatus();
        boolean fresh = st != null && MonoClock.ms() - st.receivedAt() < 2000;
        String held = session.armHeldWhy();
        return why.check(session.isArmSwitchOn() || session.isArduArmSwitchOn(), held != null ? held : session.waitingFor(), fresh,
                fresh && st.armed(), List.of(), st != null && st.isArduPilot() ? "ArduPilot" : "Betaflight", now);
    }

    /** ArmWhy's line once the reason has lasted (the window asks it once a second). */
    private String armWhyLine() {
        ArmWhy why = new ArmWhy();
        long t = MonoClock.ms();
        armWhy(why, t);
        return armWhy(why, t + ArmWhy.AFTER_MS);
    }

    private void holdFor(long ms, String what) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            assertFalse(ardu.armed, what + "\n" + String.join("\n", log));
            Thread.sleep(10);
        }
    }

    /**
     * ARM only from off, with PREARM on and the throttle at the bottom: ARM on at connect is held until seen off, ARM
     * without PREARM and ARM with the throttle up are held - each with its reason line and none ever reaching ArduPilot.
     */
    @Test
    void armReachesArduPilotOnlyFromOffWithPrearmOnAndTheThrottleDown() throws Exception {
        ardu = new Ardu(false, ArduModes.POSHOLD);
        arm = ON; // on at connect
        connect();
        waitFor(() -> session.isRcEnabled(), 10_000, "the sticks live once ArduPilot said DISARMED", log);
        waitFor(() -> RcSession.ARM_HELD_SWITCH.equals(session.armHeldWhy()), 2000, "ARM on from the start: held", log);
        holdFor(1500, "never armed by a switch on at connect");
        assertEquals("ARM is on, not armed: held - " + RcSession.ARM_HELD_SWITCH + ".", armWhyLine());

        arm = OFF;
        prearm = OFF;
        Thread.sleep(300);
        arm = ON;
        waitFor(() -> RcSession.ARM_HELD_PREARM.equals(session.armHeldWhy()), 2000, "ARM without PREARM: held", log);
        holdFor(1500, "never armed without PREARM");
        assertEquals("ARM is on, not armed: held - " + RcSession.ARM_HELD_PREARM + ".", armWhyLine());

        arm = OFF;
        prearm = ON;
        throttle = 1500;
        Thread.sleep(300);
        arm = ON;
        waitFor(() -> RcSession.ARM_HELD.equals(session.armHeldWhy()), 2000, "ARM with the throttle up: held", log);
        holdFor(1500, "never armed with the throttle up");
        assertEquals("ARM is on, not armed: held - " + RcSession.ARM_HELD + ".", armWhyLine());
        throttle = LOW; // the throttle down alone arms nothing: ARM must go off first
        holdFor(1000, "the throttle down alone arms nothing");

        arm = OFF;
        Thread.sleep(300);
        arm = ON;
        waitFor(() -> ardu.armed, 2000, "armed: off, PREARM on, throttle down, on", log);
        assertNull(session.armHeldWhy());
        assertEquals(1, ardu.arms.get());
        assertEquals(0, ardu.disarmsByTheSwitch.get());
    }

    /**
     * 2026-12-01 F-247 (the SITL lab, lab-arming): the phone says the FC's state late (an app before pc.66: only once it
     * has read the FC's whole config) and the radio's ARM is on at PILOT UAV. Before, the sticks gave up waiting after
     * RcSession.FC_READ_WAIT_MS and went live on the throttle alone, ARM on - ArduPilot armed on the first frames and
     * stayed armed. Now nothing reaches it before its state is known (READING FC), and then ARM is held OFF with the words
     * of F-082; off and on again, it arms.
     */
    @Test
    void armOnAtConnectNeverReachesADroneWhoseStateIsLate() throws Exception {
        ardu = new Ardu(false, ArduModes.POSHOLD);
        ardu.stateAfterMs = RcSession.FC_READ_WAIT_MS + 2500;
        arm = ON; // on at connect, PREARM on, the throttle at the bottom
        long start = System.currentTimeMillis();
        connect();
        long end = start + ardu.stateAfterMs + 3000;
        String readingLine = null;
        while (!ardu.stateSent && System.currentTimeMillis() < end) {
            assertFalse(ardu.armed, "armed before its state was known\n" + String.join("\n", log));
            assertEquals(0, ardu.armOnBeforeState.get(), "ARM on sent before the state was known\n" + String.join("\n", log));
            boolean live = session.isRcEnabled(); // read first: live, the state must have gone out before
            assertFalse(live && !ardu.stateSent, "live before the state was known\n" + String.join("\n", log));
            // what the pilot is told, past the old give-up
            if (readingLine == null && System.currentTimeMillis() - start > RcSession.FC_READ_WAIT_MS + 1000) readingLine = armWhyLine();
            Thread.sleep(10);
        }
        assertTrue(ardu.stateSent, "the state went out");
        assertEquals(0, ardu.framesBeforeState.get(), "no sticks at all before the state");
        assertEquals("ARM is on, not armed: the sticks are off - READING FC.", readingLine);

        waitFor(() -> session.isRcEnabled(), 5000, "the sticks live once ArduPilot said DISARMED", log);
        waitFor(() -> RcSession.ARM_HELD_SWITCH.equals(session.armHeldWhy()), 2000, "on from the start: held", log);
        holdFor(1500, "never armed by a switch on at connect");
        assertTrue(said("ARM refused: the ARM switch was already on. ARM off, then ARM."), String.join("\n", log));
        assertEquals("ARM is on, not armed: held - " + RcSession.ARM_HELD_SWITCH + ".", armWhyLine());

        arm = OFF;
        Thread.sleep(300);
        arm = ON;
        waitFor(() -> ardu.armed, 2000, "armed: off, then on, PREARM on, the throttle down", log);
        assertEquals(1, ardu.arms.get());
    }

    /**
     * F-247: a drone in the air taken over (the app started again) with the radio's ARM on and its state late - no sticks
     * until its word (they went live after RcSession.FC_READ_WAIT_MS before, the throttle at the bottom), then live at
     * once with ARM on as the radio has it: never held, never disarmed.
     */
    @Test
    void anArmedDroneWhoseStateIsLateIsTakenOverWithArmKept() throws Exception {
        ardu = new Ardu(true, ArduModes.POSHOLD);
        ardu.stateAfterMs = RcSession.FC_READ_WAIT_MS + 2500;
        arm = ON;
        throttle = LOW; // a stick left down (POS HOLD descends): the old give-up took it
        connect();
        long end = System.currentTimeMillis() + ardu.stateAfterMs + 3000;
        while (!ardu.stateSent && System.currentTimeMillis() < end) {
            assertTrue(ardu.armed, "disarmed before its state was known\n" + String.join("\n", log));
            Thread.sleep(10);
        }
        assertTrue(ardu.stateSent);
        assertEquals(0, ardu.framesBeforeState.get(), "no sticks before its state\n" + String.join("\n", log));
        waitFor(() -> session.isRcEnabled(), 5000, "the sticks live on its word ARMED", log);
        long until = System.currentTimeMillis() + 2000;
        while (System.currentTimeMillis() < until) {
            assertTrue(ardu.armed, "kept armed\n" + String.join("\n", log));
            assertNull(session.armHeldWhy(), "never held");
            Thread.sleep(10);
        }
        assertEquals(0, ardu.disarmsByTheSwitch.get());
        assertTrue(ardu.framesTaken.get() > 50, "the sticks reach it");
        assertFalse(log.stream().anyMatch(l -> l.contains("ARM refused")), String.join("\n", log));
        assertTrue(said("FC armed - sticks live."), String.join("\n", log));
    }

    /**
     * F-247: Betaflight's path as it was - its FcInfo says Betaflight, no Betaflight ARM switch is known here, its state
     * never comes: after RcSession.FC_READ_WAIT_MS the sticks go live on the throttle alone, ARM as the radio has it
     * (Betaflight's own rules judge an ARM: an RX back with ARM on stays disarmed until ARM is seen off).
     */
    @Test
    void aBetaflightDronesSticksStillGoLiveAfterTheWait() throws Exception {
        ardu = new Ardu(false, ArduModes.POSHOLD);
        ardu.variant = FcInfo.FC_VARIANT_BETAFLIGHT;
        ardu.stateAfterMs = 60_000; // never in this test
        arm = ON;
        connect();
        waitFor(() -> link.getFcInfo() != null, 5000, "its FcInfo", log);
        waitFor(() -> session.isRcEnabled(), RcSession.FC_READ_WAIT_MS + 5000, "live after the wait", log);
        assertTrue(said("Throttle low - RC output enabled."), String.join("\n", log));
        Thread.sleep(200);
        assertEquals(ON, session.lastSent()[ARM], "ARM as the radio has it");
        assertNull(session.armHeldWhy());
    }

    /**
     * A drone in the air taken over (the app started again, or another PC's) with the radio's ARM off: never disarmed -
     * READING FC first, then the sticks live with ARM kept on and the OSD saying so, until the pilot turns ARM on.
     */
    @Test
    void anArmedDroneTakenOverWithArmOffStaysArmed() throws Exception {
        ardu = new Ardu(true, ArduModes.POSHOLD);
        arm = OFF;
        throttle = 1500;
        connect();
        waitFor(() -> session.isRcEnabled(), 10_000, "the sticks live on the armed drone", log);
        assertEquals(RcSession.ARM_LATCH, session.osdWhy());
        Thread.sleep(2000);
        assertTrue(ardu.armed, "kept armed\n" + String.join("\n", log));
        assertEquals(0, ardu.disarmsByTheSwitch.get());
        assertTrue(ardu.framesTaken.get() > 50, "the sticks reach it all the while");
        arm = ON;
        waitFor(() -> session.osdWhy() == null, 2000, "the switch the pilot's again", log);
        Thread.sleep(500);
        assertTrue(ardu.armed);
    }

    /**
     * DISCARD LEAD's new lead (the hand-over's fast connect, the group's word that it flies) with the radio's ARM off -
     * the pilot flew the old lead with ARM kept on. Its own telemetry decides, as with a Betaflight switch: never a frame
     * with ARM off to it, then ARM kept on.
     */
    @Test
    void theGroupsNewLeadIsNeverSentArmOffOnTheHandOver() throws Exception {
        ardu = new Ardu(true, ArduModes.GUIDED);
        arm = OFF;
        throttle = 1500;
        handOver = true;
        connect();
        session.handedOver(); // as MainWindow.handOverTo, right after its connect()
        long end = System.currentTimeMillis() + 4000;
        while (System.currentTimeMillis() < end) {
            assertTrue(ardu.armed, "disarmed by the hand-over's first frames\n" + String.join("\n", log));
            Thread.sleep(10);
        }
        assertEquals(0, ardu.disarmsByTheSwitch.get());
        waitFor(() -> session.isRcEnabled(), 4000, "the sticks live on its own word", log);
        assertEquals(RcSession.ARM_LATCH, session.osdWhy());
        assertTrue(ardu.framesTaken.get() > 0);
        Thread.sleep(500);
        assertTrue(ardu.armed);
    }

    /**
     * Q-4 (2026-11-25, the pilot): a drone loitering, taken over with the mode switch at ACRO - ArduPilot took the switch
     * at the first frames and the drone went manual at once. Its mode is kept until the pilot moves the switch.
     */
    @Test
    void aDroneTakenOverInTheAirKeepsItsModeUntilTheModeSwitchMoves() throws Exception {
        ardu = new Ardu(true, ArduModes.LOITER);
        arm = ON;
        throttle = 1500;
        modeSwitch = OFF; // ACRO's band
        connect();
        waitFor(() -> session.isRcEnabled(), 10_000, "the sticks live on the armed drone", log);
        long end = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < end) {
            assertEquals(ArduModes.LOITER, ardu.mode, "LOITER kept, not ACRO\n" + String.join("\n", log));
            Thread.sleep(10);
        }
        waitFor(() -> RcSession.MODE_KEPT.equals(session.modeKeptWhy()), 2000, "MODE KEPT on the OSD", log);
        // 2026-12-01 (Q-94, the pilot: "any position - once it has stood still ~0.4 s"): the switch to the middle and left
        // there - kept while it is on its way (F-215), then STABILIZE once it has stood RcSession.MODE_SETTLE_MS, by
        // command too. Before, STABILIZE never ended the hold: only POS HOLD or LOITER did
        modeSwitch = 1500;
        long movedAt = System.currentTimeMillis();
        while (System.currentTimeMillis() - movedAt < RcSession.MODE_SETTLE_MS / 2) {
            assertEquals(ArduModes.LOITER, ardu.mode, "not before it stood\n" + String.join("\n", log));
            Thread.sleep(10);
        }
        waitFor(() -> ardu.mode == ArduModes.STABILIZE, 3000, "the switch's STABILIZE once it stood", log);
        assertNull(session.modeKeptWhy());
        assertTrue(said("Mode switch at STABILIZE: the mode is the switch's again."), String.join("\n", log));
        modeSwitch = ON; // POS HOLD on purpose, the hold over: the switch's own
        waitFor(() -> ardu.mode == ArduModes.POSHOLD, 3000, "the switch's POS HOLD once it stood", log);
        assertTrue(ardu.armed);
    }

    /** One window refresh's step of the take-over rule, as MainWindow.guidedToPosHold does it. */
    private GuidedHandBack.Act guidedStep(GuidedHandBack g) {
        long now = MonoClock.ms();
        FcTelemetry t = link.getTelemetry();
        FcTelemetry.Status st = t.getStatus();
        boolean armed = t.fromArduPilot() && st != null && now - st.receivedAt() < 2000 && st.armed();
        GuidedHandBack.Act a = g.step(armed, t.getArduMode(), false, now);
        if (a == GuidedHandBack.Act.SEND) link.sendFcCommand(FcCommand.mode(ArduModes.POSHOLD));
        return a;
    }

    /**
     * A drone in the air in GUIDED taken over: POS HOLD asked - again while it doesn't show (the first lost) - until it
     * does, so the sticks fly it. ArduPilot refusing: given up after 5 s, the OSD says STUCK IN GUIDED.
     */
    @Test
    void aDroneTakenOverInGuidedGoesToPosHoldOrSaysItIsStuck() throws Exception {
        ardu = new Ardu(true, ArduModes.GUIDED);
        ardu.dropModeCommands.set(2);
        arm = ON;
        throttle = 1500;
        connect();
        GuidedHandBack g = new GuidedHandBack();
        GuidedHandBack.Act last = GuidedHandBack.Act.NONE;
        long end = System.currentTimeMillis() + 10_000;
        while (last != GuidedHandBack.Act.TAKEN && last != GuidedHandBack.Act.FAILED && System.currentTimeMillis() < end) {
            GuidedHandBack.Act a = guidedStep(g);
            if (a != GuidedHandBack.Act.NONE) last = a;
            Thread.sleep(100);
        }
        assertEquals(GuidedHandBack.Act.TAKEN, last, String.join("\n", log));
        assertEquals(ArduModes.POSHOLD, ardu.mode);
        assertTrue(ardu.modeCommands.get() >= 3, "asked again after the lost one");
        assertNull(g.why());
        link.close();
        sending = false;
        sticks.join(1000);
        ardu.close();

        ardu = new Ardu(true, ArduModes.GUIDED);
        ardu.refuseModes = true;
        connect();
        g = new GuidedHandBack();
        last = GuidedHandBack.Act.NONE;
        end = System.currentTimeMillis() + 12_000;
        while (last != GuidedHandBack.Act.TAKEN && last != GuidedHandBack.Act.FAILED && System.currentTimeMillis() < end) {
            GuidedHandBack.Act a = guidedStep(g);
            if (a != GuidedHandBack.Act.NONE) last = a;
            Thread.sleep(100);
        }
        assertEquals(GuidedHandBack.Act.FAILED, last);
        assertEquals(GuidedHandBack.STUCK, g.why());
        assertTrue(ardu.armed);
    }

    /**
     * A made-up DRAUPNE Flight in front of a made-up ArduPilot Copter: the pilot's session (a keyed Connect, the Config,
     * FcInfo, pings), the heartbeat's mode and armed word once a second (as the phone forwards it, DD_MAVLINK_MODE) with
     * the phone app's version (pc.65-fleet: FcCommand taken), FcCommand MODE, and the stick frames' ARM channel.
     */
    static final class Ardu implements AutoCloseable {
        static final FcInfo ARDUCOPTER = new FcInfo(FcInfo.FC_VARIANT_ARDUPILOT, 4, 6, 0, 0, 0, 3, 2);
        static final String APP_VERSION = "2.3.0-pc.65-fleet";
        final DatagramSocket socket;
        final UdpSender sender;
        volatile ReceiverBuffer session;
        volatile boolean open = true;
        volatile boolean armed;
        volatile int mode;
        /** Mode commands not taken: refused (ArduPilot says no), or the next this many lost on the way. */
        volatile boolean refuseModes;
        final AtomicInteger dropModeCommands = new AtomicInteger(), modeCommands = new AtomicInteger();
        final AtomicInteger arms = new AtomicInteger(), disarmsByTheSwitch = new AtomicInteger(), framesTaken = new AtomicInteger();
        /** The ARM switch as ArduPilot last had it, and when the last frame came (0: none yet). */
        private boolean armWas;
        /** The mode switch's band as ArduPilot last read it (-1: none yet), and the modes it set. */
        private int modeBand = -1;
        final AtomicInteger modesBySwitch = new AtomicInteger();
        private long lastFrameAt;
        /**
         * 2026-12-01 F-247: the heartbeat's mode and armed word goes out only this long after the session began (a phone
         * app before pc.66: only once it has read the FC's whole config, about 4.6 s after detection; 0: at once). The
         * stick frames reach the FC from the start all the same. Whether one has gone out, and the frames (and those with
         * ARM on) that came before it.
         */
        volatile long stateAfterMs;
        volatile boolean stateSent;
        private volatile long connectedAt;
        final AtomicInteger framesBeforeState = new AtomicInteger(), armOnBeforeState = new AtomicInteger();
        /** F-247: what the phone's FcInfo says the FC is (ArduPilot; Betaflight to see that its path is unchanged). */
        volatile int variant = FcInfo.FC_VARIANT_ARDUPILOT;

        Ardu(boolean armed, int mode) throws IOException {
            this.armed = armed;
            this.mode = mode;
            socket = new DatagramSocket(0, InetAddress.getLoopbackAddress());
            sender = new UdpSender(socket);
            session = new ReceiverBuffer(sender, true, PcConfig.defaults().getKey(), null);
            thread(this::receive, "arduPhoneReceive");
            thread(this::sessionRun, "arduPhoneSession");
            thread(this::heartbeats, "arduPhoneHeartbeat");
        }

        private static void thread(Runnable r, String name) {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            t.start();
        }

        int port() {
            return socket.getLocalPort();
        }

        private void receive() {
            byte[] buf = new byte[4096];
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            while (open) {
                try {
                    p.setLength(buf.length);
                    socket.receive(p);
                    int len = p.getLength();
                    if (len < 1) continue;
                    byte[] d = java.util.Arrays.copyOf(buf, len);
                    if (d[0] == UdpCommon.RcFrame) {
                        if (session.isConnected()) frame(d);
                        continue;
                    }
                    if (d[0] == UdpCommon.Connect && session.isConnected()) { // the pilot's re-Connect: a new session
                        ReceiverBuffer old = session;
                        session = new ReceiverBuffer(sender, true, PcConfig.defaults().getKey(), null);
                        old.close();
                    }
                    session.addPacket(new DatagramPacket(d, len, p.getAddress(), p.getPort()));
                } catch (IOException | RuntimeException e) {
                    if (!open) return;
                }
            }
        }

        /**
         * A stick frame: ArduPilot's ARM switch (AUX1). As the pilot's SITL showed: low to an armed drone disarms it, high
         * to a disarmed one arms it - also with the first frames after none for half a second (the switch is then
         * judged against what the drone is).
         */
        private synchronized void frame(byte[] d) {
            int count = d[1] & 0xff;
            if (count <= ARM) return;
            int at = 2 + 2 * ARM;
            boolean on = ((d[at] & 0xff) << 8 | (d[at + 1] & 0xff)) > 1200;
            if (!stateSent) { // F-247: a frame before the PC could know the FC's state
                framesBeforeState.incrementAndGet();
                if (on) armOnBeforeState.incrementAndGet();
            }
            long now = System.currentTimeMillis();
            if (lastFrameAt == 0 || now - lastFrameAt > 500) armWas = armed;
            lastFrameAt = now;
            framesTaken.incrementAndGet();
            if (on && !armWas && !armed) {
                armed = true;
                arms.incrementAndGet();
            } else if (!on && armWas && armed) {
                armed = false;
                disarmsByTheSwitch.incrementAndGet();
            }
            armWas = on;
            // the mode switch (FLTMODE_CH) as ArduPilot reads it: a valid position other than the one it had sets that
            // band's mode - the first valid one too (ArduPilot's switch reset when the sticks come); "ignore" (UINT16_MAX)
            // or nothing changes nothing
            if (count > MODE_SWITCH) {
                int m = 2 + 2 * MODE_SWITCH;
                int pwm = (d[m] & 0xff) << 8 | (d[m + 1] & 0xff);
                if (pwm > 900 && pwm < 2200) {
                    int band = RcSession.modeBand(pwm);
                    if (band != modeBand) {
                        modeBand = band;
                        mode = de.droiddrone.pc.setup.ardu.ArduPlan.DEFAULT_MODES[band];
                        modesBySwitch.incrementAndGet();
                    }
                }
            }
        }

        private void sessionRun() {
            while (open) {
                try {
                    ReceiverBuffer b = session;
                    SavedPacket packet;
                    while ((packet = b.getNextPacket()) != null) data(packet.data);
                    b.processTimer();
                    Thread.sleep(2);
                } catch (InterruptedException e) {
                    return;
                } catch (RuntimeException ignored) {
                    // the next packet
                }
            }
        }

        private void data(byte[] data) {
            DataReader r = new DataReader(data, true);
            byte name = r.readByte();
            if (UdpCommon.isPacketNumbered(name)) r.readShort();
            try {
                switch (name) {
                    case UdpCommon.Ping -> {
                        boolean toEndPoint = r.readBoolean();
                        long time = r.readLong();
                        byte target = r.getRemaining() > 0 ? r.readByte() : -1;
                        sender.sendPong(toEndPoint, time, target);
                    }
                    case UdpCommon.Config -> sender.sendPacket(new UdpPacketData(r.readShort() == SettingsCommon.versionCompatibleCode
                            ? UdpCommon.ConfigReceived : UdpCommon.VersionMismatch).getData());
                    case UdpCommon.FcInfo -> {
                        UdpPacketData p = new UdpPacketData(UdpCommon.FcInfo);
                        for (int b : new int[]{variant, 4, 6, 0, 0, 0, 3, 2}) p.daos.writeByte(b); // F-247: the kind settable
                        sender.sendPacket(p.getData());
                    }
                    case FcCommand.PACKET -> {
                        byte[] c = new byte[1 + r.getRemaining()];
                        c[0] = name;
                        r.read(c, 1, c.length - 1);
                        FcCommand k = FcCommand.read(c, c.length);
                        if (k == null || k.kind != FcCommand.MODE) return;
                        modeCommands.incrementAndGet();
                        if (dropModeCommands.getAndUpdate(n -> Math.max(0, n - 1)) > 0 || refuseModes) return;
                        mode = k.mode;
                    }
                    default -> {
                    }
                }
            } catch (IOException | RuntimeException ignored) {
                // the next one
            }
        }

        /** Once a second in a session: the heartbeat's mode and armed word, and the app's version, as the phone sends them. */
        private void heartbeats() {
            while (open) {
                try {
                    if (session.isConnected()) {
                        UdpPacketData p = new UdpPacketData(UdpCommon.TelemetryData);
                        long now = System.currentTimeMillis();
                        if (connectedAt == 0) connectedAt = now;
                        if (now - connectedAt >= stateAfterMs) { // F-247: a phone app before pc.66 says it late
                            DataWriter w = new DataWriter(true);
                            w.writeInt(mode);
                            w.writeBoolean(armed);
                            TelemetryRecords.write(new TelemetryData(FcCommon.DD_MAVLINK_MODE, w.getData()), ARDUCOPTER, p.daos);
                            stateSent = true;
                        }
                        byte[] v = APP_VERSION.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                        p.daos.writeShort(0x40F1); // FcTelemetry.PHONE_APP_VERSION
                        p.daos.writeShort(v.length);
                        p.daos.write(v);
                        sender.sendPacket(p.getData());
                    }
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    return;
                } catch (IOException | RuntimeException ignored) {
                    // the next heartbeat
                }
            }
        }

        @Override
        public void close() {
            open = false;
            sender.close();
            session.close();
            socket.close();
        }
    }
}
