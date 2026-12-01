package de.droiddrone.pc.gui;

import de.droiddrone.common.FleetCmd;
import de.droiddrone.common.FleetStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25, the fleet code review's findings on FleetOps that need no flying drones: a fake phone socket at most,
 * which answers nothing unless the test says so. Names made up.
 */
class FleetReviewFixesTest {
    private final List<String> log = new CopyOnWriteArrayList<>();
    private final List<String> woken = new CopyOnWriteArrayList<>();
    private volatile String flown = "MobileLima";
    private volatile boolean armed = true;
    private volatile double[] known;
    /** 2026-11-26: the phones resting (F-209), a drone flown whose FC isn't known yet (F-197), drones in the air (F-208). */
    private volatile boolean resting, notKnownYet;
    private volatile List<FleetOps.Airborne> air = List.of();
    private final Set<String> lowBattery = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private FleetOps ops;
    private DatagramSocket phone;
    private InetSocketAddress phoneAt;

    @AfterEach
    void close() {
        if (ops != null) ops.close();
        if (phone != null) phone.close();
    }

    private FleetOps ops(boolean reachable) throws Exception {
        if (reachable) {
            phone = new DatagramSocket(0, InetAddress.getLoopbackAddress());
            phone.setSoTimeout(3000);
            phoneAt = new InetSocketAddress(InetAddress.getLoopbackAddress(), phone.getLocalPort());
        }
        ops = new FleetOps(new FleetOps.Host() {
            public String flownPhone() {
                return flown;
            }

            public InetSocketAddress addressOf(String p) {
                return phoneAt;
            }

            public String key() {
                return "DD";
            }

            public void log(String line) {
                log.add(line);
            }

            public void alert(String text) {
                log.add("! " + text);
            }

            public void flyNow(String p) {
            }

            public boolean flownArmed() {
                return armed;
            }

            public String holdAbove(double heightM) {
                return null;
            }

            public boolean confirm(String question) {
                return true;
            }

            public void wake(String p) {
                woken.add(p);
            }

            public double[] knownPlace(String p) {
                return known;
            }

            public long checkInWaitMs(String p) {
                return 60_000; // asleep: it listens at its next check-in, in a minute
            }

            public de.droiddrone.pc.route.TerrainSource terrain() {
                return (la, lo) -> 100; // flat ground, where the fake phone's drone stands
            }

            public boolean resting(String p) {
                return resting;
            }

            public boolean flownNotKnownYet() {
                return notKnownYet;
            }

            public List<FleetOps.Airborne> airborne() {
                return air;
            }

            public boolean lowBattery(String p) {
                return lowBattery.contains(p);
            }

            public double[] flownPosition() {
                return flown == null ? null : new double[]{60.0, 10.0};
            }
        });
        return ops;
    }

    private void refresh(long at) throws Exception {
        javax.swing.SwingUtilities.invokeAndWait(() -> ops.refreshOsd(null, at));
    }

    /**
     * R4: DISCARD LEAD without a group, armed - the drone holds above the floor and waits for the next drone flown to
     * lead it. Before, the OSD's next refresh (250 ms) found it still flown here ("flown again itself") and forgot it.
     * It waits on while the pilot still flies it; it waits no more once flown again after another drone.
     */
    @Test
    void aDroneDiscardedWithoutAGroupWaitsWhileThePilotStillFliesIt() throws Exception {
        ops(false);
        ops.discardWithoutGroup();
        long end = System.currentTimeMillis() + 3000;
        while (ops.waiting().isEmpty() && System.currentTimeMillis() < end) {
            javax.swing.SwingUtilities.invokeAndWait(() -> { });
            Thread.sleep(20);
        }
        assertEquals(Set.of("MobileLima"), ops.waiting());
        long t = de.droiddrone.pc.MonoClock.ms();
        refresh(t + 1000);
        refresh(t + 2000);
        assertEquals(Set.of("MobileLima"), ops.waiting(), "still flown here, as at the discard: it waits on " + log);
        flown = "MobileMike"; // another one: it leads (no address here: the start says why, the drone waits on)
        refresh(t + 3000);
        assertTrue(log.stream().anyMatch(s -> s.contains("MobileMike leads MobileLima")), log.toString());
        assertEquals(Set.of("MobileLima"), ops.waiting());
        flown = "MobileLima"; // flown again itself, after another: it waits no more
        refresh(t + 4000);
        assertEquals(Set.of(), ops.waiting());
    }

    /** R4 on the ground: the reserve DISCARD LEAD left there is not forgotten while the pilot is still on it. */
    @Test
    void aDroneDiscardedOnTheGroundStaysAReserveWhileThePilotStillFliesIt() throws Exception {
        ops(true);
        armed = false;
        ops.discardWithoutGroup();
        assertEquals(Set.of("MobileLima"), ops.waitingOnGround(), log.toString());
        long t = de.droiddrone.pc.MonoClock.ms();
        refresh(t + 1000);
        assertEquals(Set.of("MobileLima"), ops.waitingOnGround(), "still flown here: it waits on " + log);
        flown = "MobileMike";
        refresh(t + 2000); // not armed yet: nobody called
        assertEquals(Set.of("MobileLima"), ops.waitingOnGround());
        flown = "MobileLima";
        refresh(t + 3000);
        assertEquals(Set.of(), ops.waitingOnGround(), "flown again itself after another: it waits no more");
    }

    /**
     * R12: AUTOLAUNCH on a sleeping drone not heard since this PC started - its place known from its name reply only.
     * Before, CALL RESERVE's list took that place but AUTOLAUNCH did not: "its place isn't known".
     */
    @Test
    void autolaunchTakesTheKnownPlaceOfASleeper() throws Exception {
        ops(true);
        known = new double[]{60.0, 10.0};
        javax.swing.SwingUtilities.invokeAndWait(() -> ops.autolaunch("Sleeper"));
        assertTrue(ops.isMarked("Sleeper"), log.toString());
        assertTrue(log.stream().noneMatch(s -> s.contains("place isn't known")), log.toString());
        assertTrue(log.stream().anyMatch(s -> s.startsWith("AUTOLAUNCH: Sleeper - up to")), log.toString());
        assertTrue(woken.contains("Sleeper"), "woken for its launch: " + woken);
    }

    /** R12: waiting for a sleeper's first report it is woken - a TRACK alone never reaches a phone asleep. */
    @Test
    void autolaunchWakesASleeperItWaitsFor() throws Exception {
        ops(true);
        known = null;
        javax.swing.SwingUtilities.invokeAndWait(() -> ops.autolaunch("Sleeper"));
        assertTrue(log.stream().anyMatch(s -> s.contains("waiting for its first report")), log.toString());
        assertTrue(woken.contains("Sleeper"), "woken: " + woken + " " + log);
    }

    /**
     * R14: a mark is dropped for want of a fix only on a report that came after it - not on an old one (a sleeper's
     * last report, maybe hours old, from before its fix). Before, such a mark its phone may well take was dropped here
     * ("has no GPS fix - not marked") and nothing told its phone.
     */
    @Test
    void anOldReportWithoutAFixDropsNoFreshMark() throws Exception {
        ops(true);
        ops.linkForTests();
        ops.markForTests("Sleeper", 7, Double.NaN, Double.NaN);
        javax.swing.SwingUtilities.invokeAndWait(ops::tickReserves); // the mark goes: the fake phone learns the PC
        InetSocketAddress pc = learn();
        FleetStatus st = new FleetStatus();
        st.lat = 60.0;
        st.lon = 10.0;
        st.battery = 80;
        st.flags = FleetStatus.LANDED; // no GNSS (then)
        byte[] d = st.encode();
        phone.send(new DatagramPacket(d, d.length, pc.getAddress(), pc.getPort()));
        long until = System.currentTimeMillis() + 3000;
        while (ops.statusForTests("Sleeper") == null && System.currentTimeMillis() < until) Thread.sleep(20);
        assertNotNull(ops.statusForTests("Sleeper"));
        Thread.sleep(FleetOps.MARK_ANSWER_MS + 700); // it goes to sleep: its last report grows old
        ops.markForTests("Sleeper", 8, Double.NaN, Double.NaN); // marked again now
        javax.swing.SwingUtilities.invokeAndWait(ops::tickReserves);
        assertTrue(ops.isMarked("Sleeper"), "an old report says nothing of its fix now: " + log);
        assertTrue(log.stream().noneMatch(s -> s.contains("has no GPS fix")), log.toString());
    }

    /**
     * R5: a reserve marked while its phone slept, then called: the launch order waits for the mark's answer once the
     * phone is awake. Before, it went on the first fresh report - before the mark, sent again only every few seconds,
     * had reached the phone: MARK GONE, and the next reserve was called in its place.
     */
    @Test
    void aSleepersLaunchWaitsForItsMarkOnceItIsAwake() throws Exception {
        ops(true);
        ops.linkForTests();
        ops.markForTests("Sleeper", 7, 60.0, 10.0); // marked while asleep: its place known, the mark not heard
        Sleeper s = new Sleeper();
        Thread t = new Thread(s::run, "fakeSleeper");
        t.setDaemon(true);
        t.start();
        javax.swing.SwingUtilities.invokeAndWait(() -> ops.autolaunch("Sleeper"));
        long end = System.currentTimeMillis() + 2000;
        while (System.currentTimeMillis() < end) { // asleep: nothing heard
            javax.swing.SwingUtilities.invokeAndWait(ops::tickReserves);
            Thread.sleep(100);
        }
        s.wakeAfterMark = true; // its check-in: awake just after a mark went by unheard
        end = System.currentTimeMillis() + 20_000;
        while (s.launchHeard == 0 && System.currentTimeMillis() < end) {
            javax.swing.SwingUtilities.invokeAndWait(ops::tickReserves);
            Thread.sleep(100);
        }
        assertTrue(s.awake, "woke " + log);
        assertTrue(s.launchHeard > 0, "the launch order came: " + log);
        assertTrue(s.markAtLaunch, "its mark first, its launch after: " + log);
    }

    /** A sleeping phone, as the fleet role answers: asleep it hears nothing; awake it reports, takes its mark (and says so). */
    private final class Sleeper {
        volatile boolean wakeAfterMark, awake, markAtLaunch;
        volatile int launchHeard, rallyBlock, rtlDm = -1, markId;

        void run() {
            byte[] buf = new byte[1500];
            while (!phone.isClosed()) {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    phone.receive(p);
                } catch (java.io.IOException e) {
                    continue;
                }
                FleetCmd c = FleetCmd.read(p.getData(), p.getLength());
                if (c == null) continue;
                InetSocketAddress pc = new InetSocketAddress(p.getAddress(), p.getPort());
                if (!awake) {
                    if (wakeAfterMark && c.inner() == FleetCmd.MARK) awake = true; // that one went by: asleep still
                    continue;
                }
                switch (c.inner()) {
                    case de.droiddrone.common.MissionBlock.PACKET -> {
                        de.droiddrone.common.MissionBlock.Part part = de.droiddrone.common.MissionBlock.readPart(c.data, c.at + 1, c.length - 1);
                        if (part != null) rallyBlock = part.blockId;
                    }
                    case FleetCmd.RETURN -> rtlDm = (int) Math.round(FleetCmd.readReturnHeight(c) * 10);
                    case FleetCmd.MARK -> {
                        byte[] d = c.data;
                        int a = c.at;
                        markId = (d[a + 1] & 0xff) << 24 | (d[a + 2] & 0xff) << 16 | (d[a + 3] & 0xff) << 8 | (d[a + 4] & 0xff);
                        de.droiddrone.common.launch.LaunchWire.Status st = new de.droiddrone.common.launch.LaunchWire.Status();
                        st.callId = 0;
                        st.markId = markId;
                        st.markValid = markId != 0;
                        send(status(st), pc);
                    }
                    case FleetCmd.LAUNCH -> {
                        de.droiddrone.common.launch.LaunchWire.Order o = de.droiddrone.common.launch.LaunchWire.decodeOrder(c.data, c.at + 1, c.length - 1);
                        if (o == null || o.kind != de.droiddrone.common.launch.LaunchWire.KIND_LAUNCH) break;
                        if (launchHeard++ == 0) markAtLaunch = markId == o.markId;
                        de.droiddrone.common.launch.LaunchWire.Status st = new de.droiddrone.common.launch.LaunchWire.Status();
                        st.callId = o.callId;
                        st.markId = o.markId;
                        st.state = markAtLaunch ? de.droiddrone.common.launch.LaunchSequence.CALLED : de.droiddrone.common.launch.LaunchSequence.NOT_LAUNCHED;
                        st.reason = markAtLaunch ? 0 : de.droiddrone.common.launch.LaunchSequence.WRONG_MARK;
                        send(status(st), pc);
                    }
                    default -> {
                    }
                }
                FleetStatus r = new FleetStatus(); // every command answered with a report, as a phone tracked
                r.lat = 60.0;
                r.lon = 10.0;
                r.altAmsl = 100;
                r.homeAmsl = 100;
                r.battery = 80;
                r.flags = FleetStatus.GNSS | FleetStatus.LANDED;
                r.routeBlock = rallyBlock;
                r.routeState = rallyBlock != 0 ? de.droiddrone.common.MissionUpload.DONE : 0;
                r.rtlAltDm = rtlDm;
                send(r.encode(), pc);
            }
        }

        private byte[] status(de.droiddrone.common.launch.LaunchWire.Status st) {
            byte[] e = de.droiddrone.common.launch.LaunchWire.encode(st);
            byte[] out = new byte[1 + e.length];
            out[0] = FleetCmd.LAUNCH_STATUS;
            System.arraycopy(e, 0, out, 1, e.length);
            return out;
        }

        private void send(byte[] d, InetSocketAddress to) {
            try {
                phone.send(new DatagramPacket(d, d.length, to.getAddress(), to.getPort()));
            } catch (java.io.IOException ignored) {
            }
        }
    }

    /**
     * G6 (review 2026-11-25): GUIDED POINT for a drone picked in FLEET went once and was logged "goes there" - its phone
     * drops the point without a word (piloted, no GNSS, another PC its commander). Now it goes again once a second until
     * the drone's report says GUIDED, 5 s at most, then the pilot is told it was not taken. And it is checked again
     * after the height question: a drone piloted meanwhile gets nothing.
     */
    @Test
    void aGuidedPointForAFleetDroneGoesUntilItsReportSaysGuided() throws Exception {
        ops(true);
        ops.linkForTests();
        ops.markForTests("Oscar", 9, 60.0, 10.0);
        javax.swing.SwingUtilities.invokeAndWait(ops::tickReserves); // the mark goes: the fake phone learns the PC
        InetSocketAddress pc = learn();
        report(pc, de.droiddrone.pc.ArduModes.LOITER, FleetStatus.ARMED | FleetStatus.GNSS);
        de.droiddrone.testing.Waits.waitFor(() -> ops.guidable("Oscar"), 3000, "never came");
        clears(); // what went before
        long t = de.droiddrone.pc.MonoClock.ms();
        String[] why = {"-"};
        javax.swing.SwingUtilities.invokeAndWait(() -> why[0] = ops.guidedFor("Oscar", 60.001, 10.001, 40));
        assertNull(why[0], "sent");
        for (int s = 1; s <= 6; s++) {
            long at = t + s * 1000L;
            javax.swing.SwingUtilities.invokeAndWait(() -> ops.tickGuided(at)); // its phone answers nothing
        }
        int sent = clears();
        assertTrue(sent >= 4 && sent <= 6, "sent again once a second: " + sent);
        assertTrue(log.stream().anyMatch(l -> l.contains("Oscar") && l.contains("didn't take")), log.toString());
        assertTrue(log.stream().noneMatch(l -> l.contains("goes there")), log.toString());

        // taken: its report says GUIDED - said once, and nothing more goes
        log.clear();
        javax.swing.SwingUtilities.invokeAndWait(() -> why[0] = ops.guidedFor("Oscar", 60.001, 10.001, 40));
        assertNull(why[0]);
        report(pc, de.droiddrone.pc.ArduModes.GUIDED, FleetStatus.ARMED | FleetStatus.GNSS);
        de.droiddrone.testing.Waits.waitFor(() -> ops.statusForTests("Oscar").mode == de.droiddrone.pc.ArduModes.GUIDED, 3000, "never came");
        clears();
        javax.swing.SwingUtilities.invokeAndWait(() -> ops.tickGuided(de.droiddrone.pc.MonoClock.ms() + 1000));
        javax.swing.SwingUtilities.invokeAndWait(() -> ops.tickGuided(de.droiddrone.pc.MonoClock.ms() + 2000));
        assertEquals(1, log.stream().filter(l -> l.contains("Oscar goes there at 40 m")).count(), log.toString());
        assertEquals(0, clears(), "taken: not sent again");
        assertTrue(log.stream().noneMatch(l -> l.contains("didn't take")), log.toString());

        // piloted while the height was asked: not sent at all
        report(pc, de.droiddrone.pc.ArduModes.LOITER, FleetStatus.ARMED | FleetStatus.GNSS | FleetStatus.PILOTED);
        de.droiddrone.testing.Waits.waitFor(() -> !ops.guidable("Oscar"), 3000, "never came");
        javax.swing.SwingUtilities.invokeAndWait(() -> why[0] = ops.guidedFor("Oscar", 60.001, 10.001, 40));
        assertNotNull(why[0], "refused");
        assertEquals(0, clears());
    }

    // ------------------------------------------------------------------ 2026-11-26, the pilot's SITL session

    /**
     * F-209: MobileOscar, overwatching, was marked and its phone took the mark at once; called and woken, its first
     * report came before its fix - and the PC dropped the mark ("has no GPS fix - not marked"), its launch order never
     * went. Its phone's own answer rules: the mark stays.
     */
    @Test
    void aMarkItsPhoneTookStaysOnItsFirstReportWithoutAFix() throws Exception {
        ops(true);
        ops.linkForTests();
        assertNull(markForScenario("MobileOscar"), log.toString());
        InetSocketAddress pc = learn(); // the MARK came
        markAnswer(pc, ops.markIdForTests("MobileOscar"), true, 0);
        de.droiddrone.testing.Waits.waitFor(() -> log.stream().anyMatch(l -> l.contains("MobileOscar's phone took it")), 3000, "the answer came");
        reportNoFix(pc); // woken for its call: its first report, before its fix
        de.droiddrone.testing.Waits.waitFor(() -> ops.statusForTests("MobileOscar") != null, 3000, "its report came");
        javax.swing.SwingUtilities.invokeAndWait(ops::tickReserves);
        assertTrue(ops.isMarked("MobileOscar"), "its phone took it: " + log);
        assertTrue(log.stream().noneMatch(s -> s.contains("has no GPS fix")), log.toString());
    }

    /** F-209: marked while resting (overwatch), no answer yet - its first report after waking drops no mark. */
    @Test
    void aMarkOfARestingDroneStaysOnItsFirstReportWithoutAFix() throws Exception {
        resting = true;
        ops(true);
        ops.linkForTests();
        assertNull(markForScenario("MobileOscar"), log.toString());
        InetSocketAddress pc = learn();
        reportNoFix(pc);
        de.droiddrone.testing.Waits.waitFor(() -> ops.statusForTests("MobileOscar") != null, 3000, "its report came");
        javax.swing.SwingUtilities.invokeAndWait(ops::tickReserves);
        assertTrue(ops.isMarked("MobileOscar"), "woken: no refusal of its phone's - " + log);
        assertTrue(log.stream().noneMatch(s -> s.contains("has no GPS fix")), log.toString());
    }

    /**
     * F-210: the BTR scenario's setup marked the drones it sent home every 16 s while they flew ("! SAFE TO AUTOLAUNCH:
     * Not known landed ..." with sound, naming none), and one its phone refused again and again ("! SAFE TO AUTOLAUNCH
     * off: MobileOscar moved." every 16 s). Flying: nothing said, why returned; landed: marked; its phone's same refusal
     * said once.
     */
    @Test
    void theScenariosMarksWaitQuietlyForAFlyingDroneAndSayItsPhonesRefusalOnce() throws Exception {
        ops(true);
        ops.linkForTests();
        ops.markForTests("MobileMike", 7, Double.NaN, Double.NaN);
        javax.swing.SwingUtilities.invokeAndWait(ops::tickReserves); // the mark goes: the fake phone learns the PC
        InetSocketAddress pc = learn();
        report(pc, de.droiddrone.pc.ArduModes.RTL, FleetStatus.ARMED | FleetStatus.GNSS); // flying home
        de.droiddrone.testing.Waits.waitFor(() -> ops.statusForTests("MobileMike") != null, 3000, "its report came");
        markAnswer(pc, 7, false, de.droiddrone.common.launch.LaunchSequence.MARK_ARMED);
        de.droiddrone.testing.Waits.waitFor(() -> !ops.isMarked("MobileMike"), 3000, "its phone refused the old one");
        log.clear();
        assertEquals(de.droiddrone.pc.launch.MarkRules.NOT_LANDED, markForScenario("MobileMike"));
        assertEquals(de.droiddrone.pc.launch.MarkRules.NOT_LANDED, markForScenario("MobileMike"));
        assertFalse(ops.isMarked("MobileMike"));
        assertEquals(List.of(), log, "flying: waited for quietly");

        report(pc, de.droiddrone.pc.ArduModes.RTL, FleetStatus.LANDED | FleetStatus.GNSS); // landed, disarmed
        de.droiddrone.testing.Waits.waitFor(() -> !ops.statusForTests("MobileMike").has(FleetStatus.ARMED), 3000, "landed");
        for (int i = 0; i < 2; i++) { // marked, refused by its phone (MOVED) - twice
            assertNull(markForScenario("MobileMike"), log.toString());
            assertTrue(ops.isMarked("MobileMike"));
            markAnswer(pc, ops.markIdForTests("MobileMike"), false, de.droiddrone.common.launch.PreArmCheck.MOVED);
            de.droiddrone.testing.Waits.waitFor(() -> !ops.isMarked("MobileMike"), 3000, "refused");
        }
        assertEquals(1, log.stream().filter(l -> l.equals("! SAFE TO AUTOLAUNCH off: MobileMike moved.")).count(), log.toString());
        assertEquals(1, log.stream().filter(l -> l.startsWith("SAFE TO AUTOLAUNCH: MobileMike marked")).count(), log.toString());
        assertEquals("MOVED", ops.markRefusedBy("MobileMike"));
    }

    /** F-208: "NO RESERVE: none marked." while a drone flew alone - why that one isn't called, in the same line. */
    @Test
    void callReserveSaysWhyADroneAloneInTheAirIsNotCalled() throws Exception {
        ops(false);
        air = List.of(new FleetOps.Airborne("MobileOscar", 60.001, 10.0));
        lowBattery.add("MobileOscar");
        javax.swing.SwingUtilities.invokeAndWait(() -> ops.callReserves(1));
        assertTrue(log.contains("! NO RESERVE: none marked. MobileOscar in the air: battery low."), log.toString());
    }

    /** F-197: DISCARD LEAD right after PILOT UAV, the drone's FC not identified yet - said so, not "no ArduPilot drone". */
    @Test
    void discardLeadBeforeTheDroneIsKnownSaysPressAgain() throws Exception {
        ops(false);
        flown = null;
        notKnownYet = true;
        javax.swing.SwingUtilities.invokeAndWait(ops::discardWithoutGroup);
        assertEquals(List.of("! DISCARD LEAD: the drone isn't known yet - press again."), log);
        log.clear();
        notKnownYet = false;
        javax.swing.SwingUtilities.invokeAndWait(ops::discardWithoutGroup);
        assertEquals(List.of("! DISCARD LEAD: no follower group, and no ArduPilot drone flown here."), log);
    }

    /** F-200: the drone's own fleet report says whether it is down, for the disconnect's words. */
    @Test
    void theDronesOwnReportSaysWhetherItIsDown() throws Exception {
        ops(true);
        ops.linkForTests();
        assertNull(ops.reportsDown("MobileKilo"), "no report: not known");
        ops.markForTests("MobileKilo", 7, Double.NaN, Double.NaN);
        javax.swing.SwingUtilities.invokeAndWait(ops::tickReserves);
        InetSocketAddress pc = learn();
        report(pc, de.droiddrone.pc.ArduModes.LOITER, FleetStatus.LANDED | FleetStatus.GNSS);
        de.droiddrone.testing.Waits.waitFor(() -> ops.reportsDown("MobileKilo") != null, 3000, "its report came");
        assertEquals(Boolean.TRUE, ops.reportsDown("MobileKilo"));
        report(pc, de.droiddrone.pc.ArduModes.LOITER, FleetStatus.ARMED | FleetStatus.GNSS);
        de.droiddrone.testing.Waits.waitFor(() -> Boolean.FALSE.equals(ops.reportsDown("MobileKilo")), 3000, "armed in the air");
    }

    private String markForScenario(String phone) throws Exception {
        String[] no = {"-"};
        javax.swing.SwingUtilities.invokeAndWait(() -> no[0] = ops.markForScenario(phone));
        return no[0];
    }

    /** The fake phone's answer to a MARK: taken, or refused for this reason. */
    private void markAnswer(InetSocketAddress pc, int markId, boolean valid, int reason) throws java.io.IOException {
        de.droiddrone.common.launch.LaunchWire.Status st = new de.droiddrone.common.launch.LaunchWire.Status();
        st.callId = 0;
        st.markId = markId;
        st.markValid = valid;
        st.reason = reason;
        byte[] e = de.droiddrone.common.launch.LaunchWire.encode(st);
        byte[] d = new byte[1 + e.length];
        d[0] = FleetCmd.LAUNCH_STATUS;
        System.arraycopy(e, 0, d, 1, e.length);
        phone.send(new DatagramPacket(d, d.length, pc.getAddress(), pc.getPort()));
    }

    /** The fake phone's first report just after waking: landed, disarmed, no fix yet, no mark said. */
    private void reportNoFix(InetSocketAddress pc) throws java.io.IOException {
        FleetStatus r = new FleetStatus();
        r.lat = 60.0;
        r.lon = 10.0;
        r.altAmsl = 100;
        r.homeAmsl = 100;
        r.battery = 80;
        r.flags = FleetStatus.LANDED;
        byte[] d = r.encode();
        phone.send(new DatagramPacket(d, d.length, pc.getAddress(), pc.getPort()));
    }

    /** The fake phone's report: armed over its home at 100 m, in this ArduPilot mode. */
    private void report(InetSocketAddress pc, int mode, int flags) throws java.io.IOException {
        FleetStatus r = new FleetStatus();
        r.lat = 60.0;
        r.lon = 10.0;
        r.altAmsl = 140;
        r.homeAmsl = 100;
        r.battery = 80;
        r.flags = flags;
        r.mode = mode;
        byte[] d = r.encode();
        phone.send(new DatagramPacket(d, d.length, pc.getAddress(), pc.getPort()));
    }

    /** The guided points (CLEAR) the fake phone heard since the last call. */
    private int clears() throws Exception {
        byte[] buf = new byte[1500];
        int n = 0;
        phone.setSoTimeout(300);
        try {
            while (true) {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                phone.receive(p);
                FleetCmd c = FleetCmd.read(p.getData(), p.getLength());
                if (c != null && c.inner() == FleetCmd.CLEAR) n++;
            }
        } catch (java.net.SocketTimeoutException done) {
            return n;
        } finally {
            phone.setSoTimeout(3000);
        }
    }

    /** The PC's address from the first fleet command the fake phone hears. */
    private InetSocketAddress learn() throws Exception {
        byte[] buf = new byte[1500];
        while (true) {
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            phone.receive(p);
            if (FleetCmd.read(p.getData(), p.getLength()) != null) return new InetSocketAddress(p.getAddress(), p.getPort());
        }
    }
}
