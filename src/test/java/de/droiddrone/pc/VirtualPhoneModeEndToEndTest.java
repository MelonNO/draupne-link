package de.droiddrone.pc;

import de.droiddrone.common.FcCommand;
import de.droiddrone.common.MissionBlock;
import de.droiddrone.common.MissionItem;
import de.droiddrone.common.MissionUpload;
import de.droiddrone.pc.air.virt.VirtualCopter;
import de.droiddrone.pc.air.virt.VirtualFleetPhone;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static de.droiddrone.testing.Waits.waitFor;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25 (test day, AG-REC): the tour's and DEMO's virtual drones (VirtualFleetPhone) in a pilot's session. Their
 * telemetry said LOITER (AUTO on a route) whatever the copter flew: the OSD showed the wrong mode, a GUIDED take-over
 * never went to POS HOLD (GuidedHandBack never saw GUIDED), and GPS RESCUE looked refused (RTL never showed). Now the
 * session says the copter's own mode, as the tunnel's heartbeat does - and the modes the window's buttons and the
 * radio ask are flown as ArduPilot flies them (LOITER, POS HOLD, LAND, PAUSE / CONTINUE on a route), so what it says
 * stays true. End to end: the real ControlLink and RcSession on loopback; places made up.
 */
class VirtualPhoneModeEndToEndTest {
    static final double LAT = 60.0, LON = 10.0, GROUND = 0;
    /** The radio's frame: roll, pitch, yaw, throttle, ARM (AUX1), PREARM (AUX2), GPS RESCUE (AUX3), the mode switch (AUX4). */
    static final int ARM = 4, PREARM = 5, RESCUE = 6, MODE_SWITCH = 7;
    static final int OFF = 1000, ON = 2000;

    private final List<String> log = new CopyOnWriteArrayList<>();
    private VirtualFleetPhone phone;
    private ControlLink link;
    private RcSession session;
    private volatile int rescue = OFF;
    private volatile boolean sending;
    private Thread sticks;

    @AfterEach
    void tearDown() throws InterruptedException {
        sending = false;
        if (sticks != null) sticks.join(1000);
        if (link != null) link.close();
        if (phone != null) phone.close();
    }

    /** A virtual drone 60 m up, in GUIDED (a follower taken over, an AUTOLAUNCH at its floor), and the pilot's link to it. */
    private void connectToOneInGuided() throws Exception {
        PcConfig config = PcConfig.defaults();
        phone = new VirtualFleetPhone("Virt", LAT, LON, GROUND, 0, 0, 60, config.getKey());
        synchronized (phone.copter) {
            phone.copter.climbTo(60);
        }
        assertEquals(VirtualCopter.Mode.GUIDED, phone.copter.mode());
        link = new ControlLink(config, InetAddress.getLoopbackAddress(), phone.address().getPort(), 0);
        link.setEvents(l -> log.add("LINK: " + l));
        link.start();
        waitFor(() -> link.isConnected() && fresh() != null && link.getFcInfo() != null
                && link.getTelemetry().getPhonePcBuild() >= ControlLink.FC_COMMAND_MIN_PC_BUILD, 15_000, "the session up, its telemetry in", log);
    }

    /** The FC's status if fresh (as the window takes it), else null. */
    private FcTelemetry.Status fresh() {
        FcTelemetry.Status st = link.getTelemetry().getStatus();
        return st != null && MonoClock.ms() - st.receivedAt() < 2000 ? st : null;
    }

    /** The mode the OSD shows now (fresh telemetry), -1: none. */
    private int modeShown() {
        return fresh() == null ? -1 : link.getTelemetry().getArduMode();
    }

    private void waitForMode(int mode, String what) throws InterruptedException {
        waitFor(() -> modeShown() == mode, 5000, what + ": " + ArduModes.name(mode, 2) + " shown (it shows "
                + ArduModes.name(modeShown(), 2) + ", the copter flies " + phone.copter.mode() + ")", log);
    }

    @Test
    void theSessionShowsTheModeTheCopterFlies() throws Exception {
        connectToOneInGuided();
        waitForMode(ArduModes.GUIDED, "in GUIDED");
        assertEquals("GUIDED", fresh().fcMode(), "the OSD's word");
        assertTrue(fresh().armed(), "in the air: armed");
        link.sendFcCommand(FcCommand.mode(ArduModes.RTL));
        waitForMode(ArduModes.RTL, "RTL asked");
        assertEquals(VirtualCopter.Mode.RTL, phone.copter.mode());
        link.sendFcCommand(FcCommand.mode(ArduModes.POSHOLD)); // the pilot takes it back from RTL
        waitForMode(ArduModes.POSHOLD, "POS HOLD after RTL");
        assertEquals(VirtualCopter.Mode.LOITER, phone.copter.mode(), "holding where it is");
        link.sendFcCommand(FcCommand.mode(ArduModes.LOITER)); // the mode bar's LOITER while it holds
        waitForMode(ArduModes.LOITER, "LOITER after POS HOLD");
        link.sendFcCommand(FcCommand.mode(ArduModes.LAND)); // the mode bar's LAND
        waitForMode(ArduModes.LAND, "LAND");
        assertEquals(VirtualCopter.Mode.LAND, phone.copter.mode());
    }

    /** One window refresh's step of the take-over rule, as MainWindow.guidedToPosHold does it. */
    private GuidedHandBack.Act guidedStep(GuidedHandBack g) {
        long now = MonoClock.ms();
        FcTelemetry.Status st = fresh();
        boolean armed = link.getTelemetry().fromArduPilot() && st != null && st.armed();
        GuidedHandBack.Act a = g.step(armed, link.getTelemetry().getArduMode(), false, now);
        if (a == GuidedHandBack.Act.SEND) link.sendFcCommand(FcCommand.mode(ArduModes.POSHOLD));
        return a;
    }

    /** A virtual drone in GUIDED taken over goes to POS HOLD, and the sticks fly it - as a real one does. */
    @Test
    void aVirtualDroneTakenOverInGuidedGoesToPosHold() throws Exception {
        connectToOneInGuided();
        GuidedHandBack g = new GuidedHandBack();
        GuidedHandBack.Act last = GuidedHandBack.Act.NONE;
        boolean sent = false;
        long end = System.currentTimeMillis() + 10_000;
        while (last != GuidedHandBack.Act.TAKEN && last != GuidedHandBack.Act.FAILED && System.currentTimeMillis() < end) {
            GuidedHandBack.Act a = guidedStep(g);
            if (a == GuidedHandBack.Act.SEND) sent = true;
            if (a != GuidedHandBack.Act.NONE) last = a;
            Thread.sleep(100);
        }
        assertTrue(sent, "POS HOLD asked: the drone was seen in GUIDED\n" + String.join("\n", log));
        assertEquals(GuidedHandBack.Act.TAKEN, last, String.join("\n", log));
        assertEquals(ArduModes.POSHOLD, phone.modeAsked);
        assertEquals(VirtualCopter.Mode.LOITER, phone.copter.mode());
        assertNull(g.why(), "no STUCK IN GUIDED");
    }

    private static float axis(int us) {
        return (us - 1000) / 500f - 1f;
    }

    /** The radio at 50 frames a second, its session wired as MainWindow wires an ArduPilot drone's GPS RESCUE. */
    private void radio() {
        RcMapper mapper = new RcMapper(new String[]{"axis0", "axis1", "axis2", "axis3", "axis4", "axis5", "axis6", "axis7"});
        RcSession s = new RcSession(link, mapper, l -> log.add("PC: " + l), (ArmSwitch) null);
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
                s.onInput(new Joystick.State(new float[]{0, 0, 0, axis(1500), axis(ON), axis(ON), axis(rescue), axis(ON)}, new boolean[0]));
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

    /**
     * GPS RESCUE on a virtual drone: RTL shows, the drone comes home; off: LOITER shows - taken over in the air, its mode
     * is kept (Q-4) and the switch never moved (Q-36, 2026-11-25: was the mode switch's POS HOLD).
     */
    @Test
    void gpsRescueOnAVirtualDroneShowsRtlAndOffLoiterWhileItsModeIsKept() throws Exception {
        connectToOneInGuided();
        synchronized (phone.copter) {
            phone.copter.apply(de.droiddrone.common.group.FleetIntent.guided(LAT + 0.003, LON, 60, Double.NaN, 15), LAT, LON); // away from home
        }
        radio();
        waitFor(() -> session.isRcEnabled(), 10_000, "the sticks live", log);
        Thread.sleep(300);
        rescue = ON;
        waitFor(() -> log.contains("PC: GPS RESCUE on: RTL."), 3000, "the switch taken", log);
        waitForMode(ArduModes.RTL, "GPS RESCUE on");
        assertEquals(VirtualCopter.Mode.RTL, phone.copter.mode(), "flying home");
        rescue = OFF;
        waitFor(() -> log.contains("PC: GPS RESCUE off: LOITER (mode kept)."), 3000, "the switch taken", log);
        waitForMode(ArduModes.LOITER, "GPS RESCUE off");
        assertEquals(VirtualCopter.Mode.LOITER, phone.copter.mode(), "the sticks' hold, not RTL any more");
    }

    /**
     * The mode bar on a route: GO flies it in AUTO, PAUSE holds in LOITER where it is (as the phone asks ArduPilot),
     * GO again goes on in AUTO - the bar's own rule (CONTINUE after a PAUSE) needs LOITER to show.
     */
    @Test
    void aRoutePausedHoldsInLoiterAndGoesOnInAuto() throws Exception {
        connectToOneInGuided();
        List<MissionItem> items = List.of(
                MissionItem.at(0, MissionItem.NAV_WAYPOINT, LAT, LON, 60), // home's slot: item 0 isn't flown, as ArduPilot's
                MissionItem.at(1, MissionItem.NAV_WAYPOINT, LAT + 0.004, LON, 60),
                MissionItem.at(2, MissionItem.NAV_WAYPOINT, LAT + 0.004, LON + 0.004, 60));
        for (byte[] packet : MissionBlock.packets(7, MissionUpload.TYPE_MISSION, items)) assertTrue(link.sendMissionBlock(packet));
        waitFor(() -> phone.sessionBlocks().size() == 1, 5000, "the route on the drone", log);
        link.sendFcCommand(FcCommand.simple(FcCommand.MISSION_START));
        waitForMode(ArduModes.AUTO, "GO");
        link.sendFcCommand(FcCommand.simple(FcCommand.PAUSE));
        waitForMode(ArduModes.LOITER, "PAUSE");
        assertEquals(VirtualCopter.Mode.LOITER, phone.copter.mode(), "held where it is, not on to the waypoint");
        link.sendFcCommand(FcCommand.simple(FcCommand.CONTINUE));
        waitForMode(ArduModes.AUTO, "CONTINUE");
        assertTrue(phone.flyingRoute());
    }
}
