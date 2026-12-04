package de.droiddrone.pc.fleet;

import de.droiddrone.common.UdpCommon;
import de.droiddrone.pc.ArmSwitch;
import de.droiddrone.pc.ArmWhy;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.RcMapper;
import de.droiddrone.pc.RcSession;
import de.droiddrone.testing.Wire;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;

import static de.droiddrone.testing.Waits.waitFor;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25 (test day, AG-LINK): the pilot's sticks end to end - the radio's state into the app's own RcSession (its
 * gate: throttle low, ARM off, READING FC, the armed latch, the loss watch), the real ControlLink, a stretch of network
 * that loses, reorders, doubles or cuts, and a virtual drone's phone and Betaflight (VirtualDrone, FlightModel) that arm
 * and fail safe by Betaflight's rules. The unit tests (RcSessionTest, RcSessionArmLatchTest) feed the session made-up
 * telemetry; here the drone's own word comes back over the link, late or not at all, as it does in the field. Real time,
 * loopback only. ArmWhy is fed what the window feeds it, to check the ARM reason line for each case.
 */
class PilotSticksEndToEndTest {
    /** Betaflight's ARM on AUX1 (the frame's index 4), 1700 - 2100: the virtual drone's own setup (FlightModel.Setup). */
    static final ArmSwitch ARM = new ArmSwitch(4, List.of(new int[]{1700, 2100}));
    static final int OFF = 1000, ON = 1900, LOW = 1000;

    private final List<String> log = new CopyOnWriteArrayList<>();
    private final RcMapper mapper = new RcMapper(new String[]{"axis0", "axis1", "axis2", "axis3", "axis4"});
    private VirtualDrone drone;
    private Wire wire;
    private ControlLink link;
    private RcSession session;
    /** The radio as the pilot holds it, in us; radioThere false: unplugged (the joystick gone). */
    private volatile int roll = 1500, throttle = LOW, arm = OFF;
    private volatile boolean radioThere = true;
    private volatile boolean sending;
    private Thread sticks;
    private long droneStartedAt;

    @AfterEach
    void tearDown() throws InterruptedException {
        stopSticks();
        if (link != null) link.close();
        if (drone != null) drone.stop();
        if (wire != null) wire.close();
    }

    private void startDrone(FlightModel.Procedure procedure) throws Exception {
        FlightModel.Setup setup = new FlightModel.Setup();
        setup.procedure = procedure;
        droneStartedAt = System.currentTimeMillis();
        drone = new VirtualDrone(0, "MobileZulu", config().getKey(), InetAddress.getLoopbackAddress(), Fleet.DEFAULT_LAT,
                Fleet.DEFAULT_LON, 0, setup, log::add);
        drone.ownTimeKept(); // its failsafe's timing is what is tested
        drone.start(0);
        drone.link().setBaseMs(0); // the wire is the network here
        drone.setOwnIdleSticks(true); // as the phone app since pc.54
        wire = new Wire(InetAddress.getLoopbackAddress(), drone.port());
    }

    private static PcConfig config() throws Exception {
        PcConfig config = PcConfig.defaults();
        config.set("cameraWidth", "320");
        config.set("cameraHeight", "180");
        config.set(ControlLink.VIDEO_MODE_KEY, "NORMAL");
        return config;
    }

    /** The PC app opens its link and its stick session (PILOT UAV), the radio's input loop at 50 a second. */
    private void connect() throws Exception {
        link = new ControlLink(config(), InetAddress.getLoopbackAddress(), wire.port(), 0);
        link.start();
        session = new RcSession(link, mapper, l -> log.add("PC: " + l), ARM);
        RcSession s = session;
        sending = true;
        sticks = new Thread(() -> {
            while (sending) {
                s.onInput(radioThere ? radio() : null);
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

    private Joystick.State radio() {
        return new Joystick.State(new float[]{axis(roll), 0, 0, axis(throttle), axis(arm)}, new boolean[0]);
    }

    private static float axis(int us) {
        return (us - 1000) / 500f - 1f;
    }

    private void stopSticks() throws InterruptedException {
        sending = false;
        if (sticks != null) {
            sticks.interrupt();
            sticks.join(1000);
        }
    }

    /** The PC app dies (killed, the PC's power): no Disconnect reaches the phone, no more sticks. */
    private void pcAppDies() throws Exception {
        wire.rule((toPhone, d, len) -> Wire.Rule.LOST);
        stopSticks();
        link.close();
        link = null;
        wire.clear();
    }

    /** Past the boot grace, sticks at the drone: the switch on arms it (off and on again after a gap in the sticks). */
    private void armByTheSwitch() throws Exception {
        waitFor(() -> session.isRcEnabled(), 8000, "the sticks live, ARM off and the throttle low", log);
        Thread.sleep(Math.max(0, FlightModel.BOOT_GRACE_MS + 700 - (System.currentTimeMillis() - droneStartedAt)));
        for (int tries = 0; tries < 4 && !drone.fc.isArmed(); tries++) {
            arm = OFF;
            Thread.sleep(700);
            arm = ON;
            if (de.droiddrone.testing.Waits.until(() -> drone.fc.isArmed(), 2000)) break;
            log.add("TEST: not armed at the switch (a gap in the sticks just then); off and on again");
        }
        waitFor(() -> drone.fc.isArmed(), 1000, "armed by the switch", log);
    }

    private void takeOff() throws Exception {
        throttle = 1700;
        waitFor(() -> drone.fc.altitudeM() > 8, 8000, "in the air", log);
        throttle = 1450;
    }

    private boolean said(String part) {
        return log.stream().anyMatch(l -> l.contains(part));
    }

    /** What the window's ArmWhy would log now, fed as MainWindow feeds it (Betaflight's reasons left out). */
    private String armWhyNow(ArmWhy why, long now) {
        var st = link.getTelemetry().getStatus();
        boolean fresh = st != null && MonoClock.ms() - st.receivedAt() < 2000;
        String waiting = session.waitingFor();
        return why.check(arm == ON, waiting, fresh, fresh && st.armed(), List.of(), now);
    }

    /**
     * The pilot's rule at connect: nothing goes out with ARM on or the throttle up; READING FC first, then why it waits.
     * The drone arms only from ARM off, throttle low, then ARM on - and the reason line says what to do meanwhile.
     */
    @Test
    void armOnOrThrottleUpAtConnectIsHeldAndTheDroneArmsOnlyByTheRule() throws Exception {
        startDrone(FlightModel.Procedure.DROP);
        arm = ON;
        throttle = 1500;
        connect();
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "the link READY", log);
        waitFor(() -> "THROTTLE DOWN, ARM OFF".equals(session.waitingFor()), 8000, "THROTTLE DOWN, ARM OFF once the FC said DISARMED", log);
        ArmWhy why = new ArmWhy();
        String line = null;
        long t0 = MonoClock.ms();
        for (long t = t0; t <= t0 + ArmWhy.AFTER_MS; t += 500) {
            String l = armWhyNow(why, t);
            if (l != null) line = l;
        }
        assertEquals("ARM is on, not armed: the sticks are off - THROTTLE DOWN, ARM OFF.", line);
        throttle = LOW;
        waitFor(() -> "ARM SWITCH OFF".equals(session.waitingFor()), 2000, "ARM SWITCH OFF with the throttle down", log);
        Thread.sleep(Math.max(1500, FlightModel.BOOT_GRACE_MS + 700 - (System.currentTimeMillis() - droneStartedAt)));
        assertFalse(session.isRcEnabled());
        assertFalse(drone.fc.isArmed(), "never armed by a switch that was on at connect");
        assertEquals(0, wire.toPhone(UdpCommon.RcFrame), "not one stick frame went out");
        assertEquals("ARM is on, not armed: the sticks are off - ARM SWITCH OFF.", armWhyNow(why, t0 + 10_000));

        arm = OFF;
        waitFor(() -> session.isRcEnabled(), 2000, "the sticks live at ARM off", log);
        assertTrue(said("Throttle low, arm switch off - RC output enabled."));
        assertFalse(drone.fc.isArmed());
        armByTheSwitch();
        assertEquals(1, drone.fc.arms());
        waitFor(() -> link.getTelemetry().isArmedNow(MonoClock.ms(), RcSession.FC_ARMED_FRESH_MS), 3000, "ARMED at the PC", log);
        assertNull(armWhyNow(why, t0 + 20_000), "armed: nothing to say");
    }

    /**
     * The PC app dies in flight and is started again (the 'may be flying' case): its link knows nothing of the drone.
     * The sticks wait for the flight controller's word (READING FC) - never "throttle down, arm off" to a drone in the
     * air -, then go live as they are with the drone armed. The radio's ARM found off by then (the pilot moved it, or
     * a radio switched on anew): ARM is kept on, the drone stays armed, and the OSD says so until ARM is turned on.
     */
    @Test
    void thePcAppStartedAgainInFlightKeepsTheDroneArmedWithArmOff() throws Exception {
        startDrone(FlightModel.Procedure.GPS_RESCUE);
        connect();
        armByTheSwitch();
        takeOff();

        pcAppDies();
        waitFor(() -> drone.fc.failsafe() == FlightModel.Failsafe.RESCUE, 4000, "no sticks: Betaflight's GPS rescue", log);
        arm = OFF; // the radio: ARM found off as the app is back
        roll = 1500;
        connect();
        boolean reading = false;
        long end = System.currentTimeMillis() + 10_000;
        while (!session.isRcEnabled() && System.currentTimeMillis() < end) {
            if ("READING FC".equals(session.waitingFor())) reading = true;
            assertTrue(drone.fc.isArmed(), "armed while the app reads the FC");
            Thread.sleep(5);
        }
        assertTrue(session.isRcEnabled(), "the sticks live on the armed drone\n" + String.join("\n", log));
        assertTrue(reading || link.getTelemetry().isArmedNow(MonoClock.ms(), RcSession.FC_ARMED_FRESH_MS), "READING FC until its word came");
        assertEquals(RcSession.ARM_LATCH, session.osdWhy(), "the OSD says ARM is kept on");
        assertNotNull(session.lastResumeBanner());
        // 2026-11-27 B12 (Q-99 demo): the app started again connects anew - no link of its came back, so no LINK BACK
        assertEquals(RcSession.ARMED_START_BANNER, session.lastResumeBanner().text());
        roll = 1900; // the pilot's stick ends the rescue
        waitFor(() -> drone.fc.failsafe() == FlightModel.Failsafe.NONE, 4000, "the rescue ends at the pilot's stick", log);
        Thread.sleep(1000);
        assertTrue(drone.fc.isArmed(), "kept armed with the radio's ARM off\n" + String.join("\n", log));
        assertEquals(1, drone.fc.arms(), "armed all along, never disarmed and armed again");
        roll = 1500;

        arm = ON;
        waitFor(() -> said("ARM on: the switch is yours again."), 2000, "the switch the pilot's again", log);
        assertNull(session.osdWhy());
        assertTrue(drone.fc.isArmed());
        arm = OFF; // from now on ARM OFF is the pilot's: it disarms (Betaflight, in the air: a drop - the pilot's call)
        waitFor(() -> !drone.fc.isArmed(), 2000, "ARM off disarms once the switch is the pilot's", log);
    }

    /**
     * The same restart with the radio's ARM on as it was: live at once on the FC's ARMED, no latch, armed all along.
     */
    @Test
    void thePcAppStartedAgainInFlightWithArmOnPassesTheSticksAsTheyAre() throws Exception {
        startDrone(FlightModel.Procedure.GPS_RESCUE);
        connect();
        armByTheSwitch();
        takeOff();

        pcAppDies();
        waitFor(() -> drone.fc.failsafe() == FlightModel.Failsafe.RESCUE, 4000, "no sticks: Betaflight's GPS rescue", log);
        connect();
        waitFor(() -> session.isRcEnabled(), 10_000, "the sticks live on the armed drone", log);
        assertNull(session.osdWhy(), "nothing held, nothing latched");
        roll = 1900;
        waitFor(() -> drone.fc.failsafe() == FlightModel.Failsafe.NONE, 4000, "the rescue ends at the pilot's stick", log);
        assertTrue(drone.fc.isArmed());
        assertEquals(1, drone.fc.arms());
    }

    /**
     * A bad link in flight - loss, reordering, doubled packets, telemetry gone one way - never disarms the drone, never
     * stops the sticks and never starts the arm rule again.
     */
    @Test
    void aBadLinkInFlightNeitherStopsTheSticksNorDisarms() throws Exception {
        startDrone(FlightModel.Procedure.DROP);
        connect();
        armByTheSwitch();
        takeOff();
        int enabledSaid = count("RC output enabled");
        Random r = new Random(7);
        record Stretch(String what, Wire.Rule rule) {}
        List<Stretch> stretches = List.of(
                new Stretch("15 % loss both ways", (toPhone, d, len) -> r.nextInt(100) < 15 ? Wire.Rule.LOST : 0),
                new Stretch("reordered (0 - 60 ms)", (toPhone, d, len) -> r.nextInt(60)),
                new Stretch("every packet twice", (toPhone, d, len) -> Wire.Rule.TWICE),
                new Stretch("telemetry gone one way for 3 s", (toPhone, d, len) -> toPhone ? 0 : Wire.Rule.LOST));
        for (Stretch s : stretches) {
            log.add("TEST: " + s.what());
            wire.rule(s.rule());
            long end = System.currentTimeMillis() + 3000;
            while (System.currentTimeMillis() < end) {
                assertTrue(drone.fc.isArmed(), s.what() + ": armed\n" + String.join("\n", log));
                assertTrue(session.isRcEnabled(), s.what() + ": the sticks go on\n" + String.join("\n", log));
                Thread.sleep(20);
            }
            wire.clear();
            waitFor(() -> link.getState() == ControlLink.State.READY, 8000, "the link READY after " + s.what(), log);
        }
        assertEquals(1, drone.fc.arms());
        assertEquals(FlightModel.Failsafe.NONE, drone.fc.failsafe());
        assertEquals(enabledSaid, count("RC output enabled"), "the start rule never came back");
        assertFalse(said("FC disarmed"));
    }

    /**
     * A long cut: Betaflight drops the drone (disarmed). The link back with the radio's ARM still on must not arm it:
     * the sticks stop on the FC's DISARMED, the reason line says ARM off, and only ARM off and on arms it again.
     */
    @Test
    void aLongCutThatDisarmedNeverArmsItAgainByTheSwitchLeftOn() throws Exception {
        startDrone(FlightModel.Procedure.DROP);
        connect();
        armByTheSwitch();
        wire.rule((toPhone, d, len) -> Wire.Rule.LOST);
        waitFor(() -> !drone.fc.isArmed(), 4000, "the failsafe disarms", log);
        assertEquals("failsafe (drop)", drone.fc.lastDisarm());
        Thread.sleep(4000); // the link is given up meanwhile on both sides
        wire.clear();
        waitFor(() -> link.getState() == ControlLink.State.READY, 8000, "the link back", log);
        waitFor(() -> "ARM SWITCH OFF".equals(session.waitingFor()), 6000, "the sticks wait for ARM off", log);
        Thread.sleep(1500);
        assertFalse(drone.fc.isArmed(), "not armed by the switch left on\n" + String.join("\n", log));
        ArmWhy why = new ArmWhy();
        long t = MonoClock.ms();
        armWhyNow(why, t);
        assertEquals("ARM is on, not armed: the sticks are off - ARM SWITCH OFF.", armWhyNow(why, t + ArmWhy.AFTER_MS));
        arm = OFF;
        waitFor(() -> session.isRcEnabled(), 2000, "live at ARM off", log);
        armByTheSwitch();
        assertEquals(2, drone.fc.arms());
    }

    /**
     * One way dead, the PC's way to the phone: the phone hears no sticks and Betaflight drops the drone, while its
     * telemetry still comes. The PC reads DISARMED and stops the sticks (ARM still on), so the way back never arms it.
     */
    @Test
    void aOneWayCutToThePhoneThatDisarmedNeverArmsItAgain() throws Exception {
        startDrone(FlightModel.Procedure.DROP);
        connect();
        armByTheSwitch();
        wire.rule((toPhone, d, len) -> toPhone ? Wire.Rule.LOST : 0);
        waitFor(() -> !drone.fc.isArmed(), 4000, "the failsafe disarms", log);
        waitFor(() -> !session.isRcEnabled(), 6000, "the PC stops the sticks on the FC's DISARMED", log);
        // the stop comes first, its line a moment later (GitHub's run of 4 Dec read the log in between): wait for the line
        waitFor(() -> said("FC disarmed - ARM off to fly again."), 2000, "the PC says why it stopped", log);
        wire.clear();
        waitFor(() -> link.getState() == ControlLink.State.READY, 8000, "the link back", log);
        Thread.sleep(2000);
        assertFalse(drone.fc.isArmed(), "not armed by the way back\n" + String.join("\n", log));
        assertEquals("ARM SWITCH OFF", session.waitingFor());
        arm = OFF;
        armByTheSwitch();
        assertEquals(2, drone.fc.arms());
    }

    /**
     * ARM off on the ground on a link that reorders and doubles the stick frames: a late frame from before, ARM still on,
     * must never reach Betaflight after the OFF (it would be an off-to-on: armed again).
     */
    @Test
    void lateAndDoubledStickFramesNeverArmItAgainAfterArmOff() throws Exception {
        startDrone(FlightModel.Procedure.DROP);
        connect();
        armByTheSwitch();
        Random r = new Random(11);
        wire.rule((toPhone, d, len) -> toPhone && len > 0 && d[0] == UdpCommon.RcFrame
                ? (r.nextBoolean() ? Wire.Rule.TWICE : r.nextInt(80)) : 0);
        Thread.sleep(1000);
        assertTrue(drone.fc.isArmed());
        arm = OFF;
        waitFor(() -> !drone.fc.isArmed(), 2000, "disarmed by ARM off", log);
        long end = System.currentTimeMillis() + 2000;
        while (System.currentTimeMillis() < end) {
            assertFalse(drone.fc.isArmed(), "armed again by a late frame\n" + String.join("\n", log));
            Thread.sleep(5);
        }
        assertEquals(1, drone.fc.arms());
    }

    /** The phone app restarts in flight (GPS rescue meanwhile): the PC's sticks never stop, the drone stays armed. */
    @Test
    void thePhoneAppStartedAgainInFlightKeepsTheSticksAndTheDroneArmed() throws Exception {
        startDrone(FlightModel.Procedure.GPS_RESCUE);
        connect();
        armByTheSwitch();
        takeOff();
        drone.restartApp();
        waitFor(() -> said("drone app back"), 6000, "the phone app back", log);
        long end = System.currentTimeMillis() + 2000;
        while (System.currentTimeMillis() < end) {
            assertTrue(session.isRcEnabled(), "the sticks go on through the restart\n" + String.join("\n", log));
            Thread.sleep(20);
        }
        waitFor(() -> link.getState() == ControlLink.State.READY, 8000, "the link back", log);
        roll = 1900;
        waitFor(() -> drone.fc.failsafe() == FlightModel.Failsafe.NONE, 4000, "the pilot's again", log);
        assertTrue(drone.fc.isArmed());
        assertEquals(1, drone.fc.arms());
        assertFalse(said("FC disarmed"));
    }

    /**
     * The radio unplugged in flight. Back within 2 s (a USB blip): live at once. Unplugged longer on a drone Betaflight
     * dropped: back with ARM on, it waits for ARM off - the drone is not armed again by the switch left on.
     */
    @Test
    void anUnpluggedRadioResumesAfterABlipAndNeverReArmsAfterADrop() throws Exception {
        startDrone(FlightModel.Procedure.DROP);
        connect();
        armByTheSwitch();
        radioThere = false;
        Thread.sleep(500);
        radioThere = true;
        waitFor(() -> said("Joystick back after"), 2000, "a blip resumes at once", log);
        assertTrue(drone.fc.isArmed(), "a 0.5 s blip is inside Betaflight's failsafe delay");
        radioThere = false;
        waitFor(() -> !drone.fc.isArmed(), 4000, "Betaflight drops it", log);
        Thread.sleep(500);
        radioThere = true;
        waitFor(() -> "ARM SWITCH OFF".equals(session.waitingFor()), 4000, "ARM SWITCH OFF", log);
        Thread.sleep(1000);
        assertFalse(drone.fc.isArmed());
        assertEquals(1, drone.fc.arms());
    }

    /**
     * A radio that hangs while it still reports itself: with the limit set, the sticks stop after it while armed and the
     * failsafe flies the rescue; the radio moving again gives them back, the drone armed all along.
     */
    @Test
    void aFrozenRadioHandsTheDroneToItsFailsafeAndBack() throws Exception {
        startDrone(FlightModel.Procedure.GPS_RESCUE);
        connect();
        session.setFrozenStopMs(1500);
        armByTheSwitch();
        takeOff();
        waitFor(() -> session.isFrozenStopped(), 4000, "RADIO FROZEN", log);
        waitFor(() -> drone.fc.failsafe() == FlightModel.Failsafe.RESCUE, 4000, "the rescue", log);
        roll = 1900;
        waitFor(() -> !session.isFrozenStopped(), 1000, "sticks back as the radio moves", log);
        waitFor(() -> drone.fc.failsafe() == FlightModel.Failsafe.NONE, 4000, "the pilot's again", log);
        assertTrue(drone.fc.isArmed());
        assertEquals(1, drone.fc.arms());
    }

    private int count(String part) {
        return (int) log.stream().filter(l -> l.contains(part)).count();
    }
}
