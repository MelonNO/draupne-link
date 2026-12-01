package de.droiddrone.common;

import de.droiddrone.common.group.FcOwnStop;
import de.droiddrone.common.group.GroupOrder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25 (test day, AG-PHONE): the phone's own fleet role, link-loss thread and autolaunch - the real
 * FleetRole.java, ArduLinkLoss.java and LaunchRunner.java of DRAUPNE Flight, compiled here at the phone's Java 11 with
 * small stand-ins for what they talk to (Udp, Mavlink as a simple FC, PowerMode, Android's clock, log, preferences,
 * sensors and tone). The tests drive them as the phone's threads do: fleet commands on the receive thread (one reused
 * buffer, as Udp's), the 10 Hz ArduPilot tick, a pilot session's packets and stick frames - and read what the phone
 * told its flight controller (modes, GUIDED targets, sticks, arm, take-off, motors off) and its commander.
 * <p>
 * The flows under test: a drone the pilot flew, then a follower in a group, then let go by the group - DISBAND, or the
 * hand-over (DISCARD LEAD / a lead taken over: DISBAND, LEAD, the pilot's Connect); the link lost on the way home; a
 * reserve marked, called, climbing; the marks it refuses; ArduPilot's own way home under a follower (Q-62); a reserve let
 * go on its way (Q-63). When the phone's files change what they use of the
 * stand-ins, the stand-ins below change with them (the compile says what is missing).
 */
class PhoneFleetRoleSourceTest {
    static final String PC = "127.0.0.1", KEY = "k";
    static final int MODE_LOITER = 5, MODE_RTL = 6, MODE_SMART_RTL = 21;

    @TempDir
    static Path tmp;
    static Path classes;

    private static Path root() {
        // the project's root: the tests run in build/test-work
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.exists(root.resolve("settings.gradle"))) root = root.getParent();
        return root;
    }

    @BeforeAll
    static void compileThePhonesFiles() throws Exception {
        Path root = root();
        Path src = tmp.resolve("src");
        Path flight = Files.createDirectories(src.resolve("de/droiddrone/flight"));
        classes = Files.createDirectories(tmp.resolve("classes"));
        Path empty = Files.createDirectories(tmp.resolve("empty"));
        Path phone = root.resolve("flight-app/overlay/Flight/src/main/java/de/droiddrone/flight");
        List<Path> files = new ArrayList<>();
        for (String f : List.of("FleetRole.java", "ArduLinkLoss.java", "LaunchRunner.java")) { // the phone's own, as they are
            Files.copy(phone.resolve(f), flight.resolve(f));
            files.add(flight.resolve(f));
        }
        for (java.util.Map.Entry<String, String> s : STANDINS.entrySet()) {
            Path p = src.resolve(s.getKey());
            Files.createDirectories(p.getParent());
            files.add(write(p, s.getValue()));
        }
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        assertNotNull(javac, "the tests run on a JDK");
        String sourcePath = src + java.io.File.pathSeparator + root.resolve("flight-app/overlay/Common/src/main/java")
                + java.io.File.pathSeparator + root.resolve("upstream/Common/src/main/java");
        List<String> args = new ArrayList<>(List.of("--release", "11", "-encoding", "UTF-8", "-proc:none", "-nowarn",
                "-d", classes.toString(), "-cp", empty.toString(), "-sourcepath", sourcePath));
        for (Path p : files) args.add(p.toString());
        ByteArrayOutputStream said = new ByteArrayOutputStream();
        int exit = javac.run(null, said, said, args.toArray(new String[0]));
        assertEquals(0, exit, "the phone's FleetRole, ArduLinkLoss and LaunchRunner compile at Java 11: " + said);
    }

    private static Path write(Path file, String text) throws Exception {
        Files.writeString(file, text, StandardCharsets.UTF_8);
        return file;
    }

    /** One phone: a fresh load of the compiled files (their statics - Udp.fleet - its own). */
    static final class Phone {
        final URLClassLoader loader;
        final Class<?> h;
        long now;
        int seq = 1;

        Phone() throws Exception {
            loader = new URLClassLoader(new URL[]{classes.toUri().toURL()}, ClassLoader.getPlatformClassLoader());
            h = loader.loadClass("de.droiddrone.flight.Harness");
            call("start");
        }

        Object call(String name, Object... args) throws Exception {
            for (Method m : h.getMethods()) {
                if (m.getName().equals(name) && m.getParameterCount() == args.length) return m.invoke(null, args);
            }
            throw new NoSuchMethodException(name);
        }

        void at(long t) throws Exception {
            now = t;
            call("at", t);
        }

        void tick() throws Exception {
            call("tick");
        }

        void pilotPacket(int port) throws Exception {
            call("pilotPacket", PC, port);
        }

        boolean command(byte[] inner, int port) throws Exception {
            return (Boolean) call("command", FleetCmd.wrap(KEY, inner), PC, port);
        }

        boolean follower() throws Exception {
            return (Boolean) call("follower");
        }

        boolean mayLead() throws Exception {
            return (Boolean) call("mayLead", PC);
        }

        void sessionDown() throws Exception {
            call("sessionDown");
        }

        @SuppressWarnings("unchecked")
        List<String> fc() throws Exception {
            return new ArrayList<>((List<String>) call("fc"));
        }

        /** The group's orders' flags (Q-28: GroupOrder.FLAG_BOTTOM_ROW for one in the bottom row). */
        int orderFlags = GroupOrder.FLAG_LEAD_KNOWN;

        /** The group's order: its cell 30 m east of a centre 200 m north of the drone, the lead beside it. */
        byte[] group() {
            double lat = 59.9 + 200 / 111_320.0, lon = 10.7;
            GroupOrder o = new GroupOrder(orderFlags, seq++, lat, lon, 0, 0, 30, 0, 150, 120, 10,
                    lat, lon - 0.0005, 150, 0, 0);
            return FleetCmd.group(o.encode());
        }

        /** Its FC's mode now (the stand-in's). */
        int fcMode() throws Exception {
            return (Integer) call("fcMode");
        }

        /** The reports (FleetStatus) it sent its commander from one time until before another (sent by tickStamped). */
        @SuppressWarnings("unchecked")
        List<FleetStatus> reportsBetween(long from, long to) throws Exception {
            List<FleetStatus> out = new ArrayList<>();
            for (byte[] b : new ArrayList<>((List<byte[]>) call("reports"))) {
                FleetStatus s = FleetStatus.decode(b, b.length);
                long at = reportAt.getOrDefault(b, -1L);
                if (s != null && at >= from && at < to) out.add(s);
            }
            return out;
        }

        /** When each report went (the test's clock), by its bytes. */
        final java.util.IdentityHashMap<byte[], Long> reportAt = new java.util.IdentityHashMap<>();

        /** One tick, the reports it sent stamped with the time. */
        @SuppressWarnings("unchecked")
        void tickStamped() throws Exception {
            tick();
            for (byte[] b : (List<byte[]>) call("reports")) reportAt.putIfAbsent(b, now);
        }

        /**
         * The pilot flies the drone for a second, switches to another drone (its session here times out 4 s later), and
         * a minute later this drone is a follower in a group (orders five times a second from the PC's fleet socket).
         */
        void flownThenFollower() throws Exception {
            for (long t = 1000; t <= 2000; t += 50) {
                at(t);
                pilotPacket(5000);
                if (t % 100 == 0) tick();
            }
            for (long t = 2100; t < 6000; t += 100) {
                at(t);
                tick();
            }
            sessionDown();
            for (long t = 6000; t < 66_000; t += 100) {
                at(t);
                if (t % 200 == 0) assertTrue(command(group(), 6000), "the group's order taken at " + t);
                tick();
            }
            assertTrue(follower(), "a follower");
            List<String> said = fc();
            assertTrue(said.stream().anyMatch(s -> s.contains(" guided ")), "the follower flown by GUIDED targets: " + said);
        }

        /** What the phone told the FC from this time on. */
        List<String> since(long t) throws Exception {
            List<String> out = new ArrayList<>();
            for (String s : fc()) if (Long.parseLong(s.substring(0, s.indexOf(' '))) >= t) out.add(s);
            return out;
        }
    }

    static long when(List<String> said, String what) {
        for (String s : said) if (s.endsWith(" " + what)) return Long.parseLong(s.substring(0, s.indexOf(' ')));
        return -1;
    }

    /**
     * The group ends (DISBAND): its followers hold where they are, the PC says. A follower the pilot had flown before
     * the group found its pilot session's last packet a minute old - the phone's own link-loss rule took that for a
     * minute of silence and sent it straight home (Smart RTL), never braking. The silence counted from the DISBAND since:
     * LOITER after 1 s, Smart RTL after the rule's 20 s.
     * <p>
     * Q-29 (2026-11-25, the pilot: "Q-2's hold: LOITER until taken, home after 10 min or at low battery"): no Smart RTL at
     * 20 s any more. LOITER 1 s after the DISBAND (as the brake was), held - the map says UNATTENDED - and home by RTL
     * after 10 minutes.
     */
    @Test
    void aFollowerFlownBeforeTheGroupBrakesAtDisbandInsteadOfGoingStraightHome() throws Exception {
        Phone p = new Phone();
        p.flownThenFollower();
        long disband = 66_000, tenMin = UnattendedHold.HOME_AFTER_MS;
        p.at(disband);
        assertTrue(p.command(FleetCmd.disband(), 6000));
        for (long t = disband; t <= disband + tenMin + 5000; t += 100) {
            p.at(t);
            p.tick();
            if (t == disband + 30_000) assertEquals(FleetProtocol.Flight.UNATTENDED, p.call("unattendedFlags"), "held: UNATTENDED on the map");
        }
        assertFalse(p.follower());
        List<String> after = noSticks(p.since(disband));
        long loiter = when(after, "mode " + MODE_LOITER), home = when(after, "mode " + MODE_RTL);
        assertTrue(loiter >= disband + ArduLinkLossRule.BRAKE_AFTER_MS && loiter <= disband + ArduLinkLossRule.BRAKE_AFTER_MS + 200,
                "it brakes (LOITER) 1 s after the DISBAND: " + after);
        assertEquals(-1, when(after, "mode " + MODE_SMART_RTL), "no Smart RTL at 20 s: " + after);
        assertTrue(home >= disband + tenMin && home <= disband + tenMin + 200, "home by RTL after 10 minutes: " + after);
        assertEquals(FleetProtocol.Flight.UNATTENDED | FleetProtocol.Flight.SENT_HOME, p.call("unattendedFlags"), "SENT HOME on the map");
    }

    /**
     * Q-29 (2026-11-25): a follower let go holds until the low battery warning (2 s of it), then RTL - before, Smart RTL
     * 20 s after the DISBAND whatever its battery. And a pilot still takes it over as before: the pilot's session ends
     * the hold, and the phone sets no mode under the pilot.
     */
    @Test
    void aFollowerLetGoGoesHomeAtLowBatteryAndAPilotStillTakesItOver() throws Exception {
        Phone p = new Phone();
        p.flownThenFollower();
        long disband = 66_000, low = disband + 30_000;
        p.at(disband);
        assertTrue(p.command(FleetCmd.disband(), 6000));
        for (long t = disband; t <= disband + 40_000; t += 100) {
            p.at(t);
            if (t == low) p.call("batteryLow", true);
            p.tick();
        }
        List<String> after = noSticks(p.since(disband));
        long home = when(after, "mode " + MODE_RTL);
        assertEquals(-1, when(after, "mode " + MODE_SMART_RTL), "no Smart RTL: " + after);
        assertTrue(home >= low + UnattendedHold.LOW_BATTERY_MS && home <= low + UnattendedHold.LOW_BATTERY_MS + 200,
                "home by RTL at the low battery warning: " + after);

        Phone q = new Phone();
        q.flownThenFollower();
        q.at(disband);
        assertTrue(q.command(FleetCmd.disband(), 6000));
        long taken = disband + 5000;
        for (long t = disband; t <= disband + 60_000; t += 50) {
            q.at(t);
            if (t >= taken) q.pilotPacket(5000);
            if (t % 100 == 0) q.tick();
        }
        List<String> held = noSticks(q.since(disband));
        assertTrue(when(held, "mode " + MODE_LOITER) > 0, "held in LOITER first: " + held);
        assertEquals(List.of(), q.since(taken).stream().filter(s -> s.contains(" mode ")).toList(), "no mode under the pilot");
        assertEquals(0, q.call("unattendedFlags"), "attended again");
    }

    /** When the first GUIDED target went at or after this time (-1: none). */
    static long firstGuided(List<String> said, long from) {
        for (String s : said) {
            long at = Long.parseLong(s.substring(0, s.indexOf(' ')));
            if (at >= from && s.contains(" guided ")) return at;
        }
        return -1;
    }

    /**
     * Q-28 (2026-11-25, the pilot: "Respect avoidance"). In the lab a follower stopped by ArduPilot's collision avoidance
     * (LOITER, reason AVOIDANCE; AVD_F_ACTION 6 hover, AVD_F_RCVRY 1) was put back in GUIDED by its phone 75 ms later: the
     * group's target goes five times a second and took GUIDED back from any mode. Now it waits while ArduPilot's COLLISION
     * words say its avoidance holds the drone - also in the second before the first word naming the hover (ArduPilot
     * tells, then acts) - says so in its reports (AVOIDING), and follows again once ArduPilot resumes GUIDED.
     */
    @Test
    void aFollowerStoppedByArduPilotsAvoidanceIsNotPutBackInGuided() throws Exception {
        Phone p = new Phone();
        p.flownThenFollower();
        long t0 = 66_000, stop = t0 + 400, resumed = t0 + 5500, end = t0 + 8000;
        for (long t = t0; t <= end; t += 100) {
            p.at(t);
            if (t % 200 == 0) assertTrue(p.command(p.group(), 6000));
            if (t == t0) p.call("collision", FcOwnStop.ACTION_NONE, FcOwnStop.THREAT_LOW); // a drone near: told, no action
            if (t == stop) p.call("mode", MODE_LOITER); // the threat high: ArduPilot hovers (LOITER, reason AVOIDANCE)
            if (t > stop && t < resumed && (t - t0) % 1000 == 0) p.call("collision", FcOwnStop.ACTION_HOVER, FcOwnStop.THREAT_HIGH);
            if (t == resumed) p.call("mode", FcOwnStop.MODE_GUIDED); // the threat passed: back in GUIDED (AVD_F_RCVRY 1)
            p.tickStamped();
            if (t >= stop && t < resumed) assertEquals(MODE_LOITER, p.fcMode(), "ArduPilot's hover stands at +" + (t - t0) + " ms");
        }
        long back = firstGuided(p.since(stop), stop);
        assertTrue(back >= resumed && back <= resumed + 200, "the group's targets again once ArduPilot resumed GUIDED: " + back);
        List<FleetStatus> held = p.reportsBetween(stop, resumed), after = p.reportsBetween(resumed, end + 1);
        assertFalse(held.isEmpty() || after.isEmpty(), "reports both ways");
        assertTrue(held.stream().allMatch(s -> s.has(FleetStatus.AVOIDING)), "AVOIDING while ArduPilot's avoidance holds it");
        assertTrue(after.stream().noneMatch(s -> s.has(FleetStatus.AVOIDING)), "and not after");
    }

    /**
     * Q-28: the avoidance's words stop (the threat gone) and ArduPilot stays in LOITER (no recovery): the group's GUIDED
     * is taken back 3 s after the last word. A LOITER with no threat told at all is no avoidance: taken back at once, as
     * before.
     */
    @Test
    void guidedIsTakenBackOnceTheAvoidanceIsOverAndAtOnceWithoutAThreat() throws Exception {
        Phone p = new Phone();
        p.flownThenFollower();
        long t0 = 66_000, lastWord = t0 + 2000;
        for (long t = t0; t <= t0 + 8000; t += 100) {
            p.at(t);
            if (t % 200 == 0) assertTrue(p.command(p.group(), 6000));
            if (t == t0) p.call("mode", MODE_LOITER);
            if (t <= lastWord && (t - t0) % 1000 == 0) p.call("collision", FcOwnStop.ACTION_HOVER, FcOwnStop.THREAT_HIGH);
            p.tick();
        }
        long back = firstGuided(p.since(t0), t0);
        assertTrue(back > lastWord + FcOwnStop.COLLISION_FRESH_MS && back <= lastWord + FcOwnStop.COLLISION_FRESH_MS + 300,
                "taken back 3 s after the avoidance's last word: " + (back - lastWord));

        Phone q = new Phone();
        q.flownThenFollower();
        for (long t = t0; t <= t0 + 2000; t += 100) {
            q.at(t);
            if (t % 200 == 0) assertTrue(q.command(q.group(), 6000));
            if (t == t0) q.call("mode", MODE_LOITER); // no COLLISION: not ArduPilot's avoidance
            q.tick();
        }
        assertTrue(firstGuided(q.since(t0), t0) <= t0 + 200, "no threat told: GUIDED taken back at once");
    }

    /**
     * Q-28 (the pilot: "keep overriding LAND for drones not in the bottom row (nothing lands on drones below)"): ArduPilot's
     * own LAND (its 3 % battery failsafe) is kept for a follower in the bottom row - nothing is under it. Above the bottom
     * row the group's GUIDED is taken back, as before.
     */
    @Test
    void arduPilotsOwnLandIsKeptInTheBottomRowAndTakenBackAbove() throws Exception {
        for (boolean bottom : new boolean[]{true, false}) {
            Phone p = new Phone();
            if (bottom) p.orderFlags |= GroupOrder.FLAG_BOTTOM_ROW;
            p.flownThenFollower();
            long land = 66_000;
            for (long t = land; t <= land + 5000; t += 100) {
                p.at(t);
                if (t % 200 == 0) assertTrue(p.command(p.group(), 6000));
                if (t == land) p.call("mode", ArduLinkLossRule.MODE_LAND);
                p.tick();
            }
            long guided = firstGuided(p.since(land), land);
            if (bottom) {
                assertEquals(-1, guided, "bottom row: its FC's LAND kept");
                assertEquals(ArduLinkLossRule.MODE_LAND, p.fcMode());
            } else {
                assertTrue(guided >= land && guided <= land + 200, "above the bottom row: GUIDED taken back");
                assertEquals(FcOwnStop.MODE_GUIDED, p.fcMode());
            }
        }
    }

    /**
     * The hand-over (DISCARD LEAD, or a lead taken over): the PC sends the new lead DISBAND and LEAD, then the pilot's
     * Connect comes. Between the two the phone's link-loss rule read the old session's minute of silence and put the
     * new lead into RTL - the pilot took over a drone on its way home. Now nothing changes before the pilot is there.
     */
    @Test
    void theNewLeadIsNotSentHomeBeforeThePilotsSessionComes() throws Exception {
        Phone p = new Phone();
        p.flownThenFollower();
        long handOver = 66_000;
        p.at(handOver);
        assertTrue(p.command(FleetCmd.disband(), 6000));
        assertTrue(p.command(FleetCmd.lead(true, 0), 6000));
        for (long t = handOver; t < handOver + 800; t += 100) {
            p.at(t);
            p.tick();
        }
        p.at(handOver + 800);
        assertTrue(p.mayLead(), "the commander's Connect let in (FL-6)");
        for (long t = handOver + 800; t <= handOver + 10_000; t += 50) {
            p.at(t);
            p.pilotPacket(5001);
            if (t % 100 == 0) p.tick();
        }
        assertEquals(List.of(), p.since(handOver).stream().filter(s -> s.contains(" mode ")).toList(),
                "no mode set by the phone around the hand-over: the pilot gets the drone as it flies");
    }

    /**
     * The hand-over with its DISBAND lost (one UDP datagram): LEAD came, the pilot's Connect was let in - but the follower's
     * brain stayed under the pilot's session. When that session ended, the brain flew the drone back to its old cell
     * in the group by GUIDED, and the lead's own link-loss rule never ran. Now the hand-over taken ends the follower.
     */
    @Test
    void aHandOverWhoseDisbandWasLostEndsTheFollowerAllTheSame() throws Exception {
        Phone p = new Phone();
        p.flownThenFollower();
        long handOver = 66_000;
        p.at(handOver);
        assertTrue(p.command(FleetCmd.lead(true, 0), 6000)); // its DISBAND lost on the way
        p.at(handOver + 300);
        p.tick();
        assertTrue(p.mayLead(), "the commander's Connect let in (FL-6)");
        long last = handOver + 30_000;
        for (long t = handOver + 300; t <= last; t += 50) {
            p.at(t);
            p.pilotPacket(5001);
            if (t % 100 == 0) p.tick();
        }
        assertFalse(p.follower(), "the piloted lead is no follower (FL-7)");
        for (long t = last + 100; t <= last + 25_000; t += 100) { // the pilot's link lost: the session counts up 4 s more
            p.at(t);
            if (t >= last + 4000) p.sessionDown();
            p.tick();
        }
        List<String> after = p.since(last + 1);
        assertEquals(List.of(), after.stream().filter(s -> s.contains(" guided ")).toList(), "never back to its old cell");
        long loiter = when(after, "mode " + MODE_LOITER), home = when(after, "mode " + MODE_RTL);
        assertTrue(loiter >= last + ArduLinkLossRule.BRAKE_AFTER_MS && loiter <= last + ArduLinkLossRule.BRAKE_AFTER_MS + 200,
                "the lead's own rule: LOITER 1 s into the silence: " + after);
        assertTrue(home >= last + ArduLinkLossRule.HOME_AFTER_MS, "then RTL as a lead (AC-41) after 20 s: " + after);
    }

    /**
     * A keyed GROUP or EXIT cut short (a broken or other sender: the PC's are whole) was read out to the order's full
     * length from the phone's receive buffer - the rest of it the bytes of the datagram before. A drone on its own became
     * a follower and was sent a GUIDED target made of another packet's bytes. Now a short one is no order.
     */
    @Test
    void aShortGroupOrderIsNotFilledOutFromTheDatagramBeforeIt() throws Exception {
        Phone p = new Phone();
        p.at(1000);
        p.pilotPacket(5000);
        p.tick();
        p.sessionDown(); // the pilot flew it: its PC is the commander
        p.at(2000);
        // a long keyed datagram before it: TRACK (asks for reports), followed by what reads as a whole group order
        byte[] order = p.group(), track = order.clone();
        track[0] = FleetCmd.TRACK;
        assertTrue(p.command(track, 6000));
        p.at(2100);
        p.command(new byte[]{FleetCmd.GROUP, (byte) GroupOrder.VERSION}, 6000); // the short GROUP: its version byte only
        for (long t = 2100; t <= 3000; t += 100) {
            p.at(t);
            p.tick();
        }
        assertFalse(p.follower(), "a cut-short order is none");
        assertEquals(List.of(), p.since(2000).stream().filter(s -> s.contains(" guided ")).toList(), "no GUIDED target");
        // the same for an exit plan: a follower's RTL_ALT and rally point are never set from another packet's bytes
        assertNull(de.droiddrone.common.group.ExitPlan.decode(new byte[64], 0, de.droiddrone.common.group.ExitPlan.BYTES - 1));
    }

    /**
     * The pilot's link lost while ArduPilot already brings the drone home or down (the OSD's RTL or LAND, a failsafe of
     * its own): the rule rightly leaves the mode alone - but it also left the pilot's last stick frame on the FC, which
     * with RC_OVERRIDE_TIME -1 stays for good: ArduPilot's RTL takes the pilot's yaw, and LAND's repositioning
     * (LAND_REPOSITION) the roll and pitch - a yaw held as the link went spun it all the way home. And the phone stopped
     * being the FC's ground station 3 s in, so ArduPilot's GCS failsafe turned a LAND into an RTL. Now the four sticks
     * are centred as in every other loss (the switches as they were), and the mode is still never touched.
     */
    @Test
    void aLinkLostOnTheWayHomeOrDownCentresTheSticksAndLeavesTheMode() throws Exception {
        for (int mode : new int[]{MODE_RTL, ArduLinkLossRule.MODE_LAND, MODE_SMART_RTL}) {
            Phone p = new Phone();
            p.call("mode", mode);
            short[] frame = {1500, 1500, 1700, 1500, 2000, 1000, 1500, 1500}; // yaw held right as the link goes
            for (long t = 1000; t <= 2000; t += 50) {
                p.at(t);
                p.pilotPacket(5000);
                p.call("sticks", (Object) frame);
                if (t % 100 == 0) p.tick();
            }
            for (long t = 2100; t <= 12_000; t += 100) { // the session counts up 4 s; the commander's word 3 s more
                p.at(t);
                if (t >= 6000) p.sessionDown();
                p.tick();
            }
            List<String> after = p.since(2001);
            assertEquals(List.of(), after.stream().filter(s -> s.contains(" mode ")).toList(), "the mode left as it is (" + mode + ")");
            long centred = when(after, "sticks [1500, 1500, 1500, 1500, 2000, 1000, 1500, 1500]");
            assertTrue(centred >= 2000 + ArduLinkLossRule.BRAKE_AFTER_MS && centred <= 2000 + ArduLinkLossRule.BRAKE_AFTER_MS + 200,
                    "the sticks centred 1 s into the silence, switches kept (" + mode + "): " + after);
            assertTrue((Boolean) p.call("groundStation"), "still the FC's ground station: no GCS failsafe over its LAND (" + mode + ")");
        }
    }

    // ---- the launch on the phone's own LaunchRunner (SAFE TO AUTOLAUNCH, CALL RESERVE)

    static final double LAT = 59.9, LON = 10.7;

    static double eastOf(double lon, double m) {
        return lon + m / (111_320.0 * Math.cos(Math.toRadians(LAT)));
    }

    static byte[] launch(int markId, int callId) {
        de.droiddrone.common.launch.LaunchWire.Order o = new de.droiddrone.common.launch.LaunchWire.Order();
        o.kind = de.droiddrone.common.launch.LaunchWire.KIND_LAUNCH;
        o.markId = markId;
        o.callId = callId;
        o.approachHeightM = 60;
        o.floorM = 40;
        return FleetCmd.launch(de.droiddrone.common.launch.LaunchWire.encode(o));
    }

    /** What the phone told its commander of its launch, oldest first. */
    @SuppressWarnings("unchecked")
    static List<de.droiddrone.common.launch.LaunchWire.Status> statuses(Phone p) throws Exception {
        List<de.droiddrone.common.launch.LaunchWire.Status> out = new ArrayList<>();
        for (byte[] b : new ArrayList<>((List<byte[]>) p.call("toCommander"))) {
            if (b.length > 1 && b[0] == FleetCmd.LAUNCH_STATUS) out.add(de.droiddrone.common.launch.LaunchWire.decodeStatus(b, 1, b.length - 1));
        }
        return out;
    }

    static de.droiddrone.common.launch.LaunchWire.Status last(Phone p) throws Exception {
        List<de.droiddrone.common.launch.LaunchWire.Status> s = statuses(p);
        assertFalse(s.isEmpty(), "the phone answered");
        return s.get(s.size() - 1);
    }

    static String words(Phone p) throws Exception {
        StringBuilder b = new StringBuilder();
        for (de.droiddrone.common.launch.LaunchWire.Status s : statuses(p)) {
            b.append(de.droiddrone.common.launch.LaunchSequence.stateWord(s.state));
            if (s.reason != 0) b.append(" (").append(de.droiddrone.common.launch.LaunchSequence.reasonWord(s.reason)).append(')');
            b.append(", ");
        }
        return b.toString();
    }

    /**
     * SAFE TO AUTOLAUNCH and CALL RESERVE on the phone's own LaunchRunner: marked where it stands, called an hour later,
     * checked, beeped, armed, the take-off, the climb watched past the floor to its approach layer. When called, its GPS
     * reads 4 m off the mark - a fix's wander over the hours a reserve waits, well inside the check's 10 m (MOVED) - and
     * it climbs straight up. The climb's DRIFT (over 3 m: motors off at once, at any height up to the floor) was measured
     * from the mark: LAUNCH FAILED (DRIFT) as it lifted off. Now from where the climb began.
     */
    @Test
    void aReserveWhoseGpsWanderedSinceItsMarkClimbsToItsLayer() throws Exception {
        Phone p = new Phone();
        p.call("onTheGround");
        p.call("gps", LAT, LON);
        p.at(1000);
        p.tick();
        assertTrue(p.command(FleetCmd.mark(7, 40), 6000), "a disarmed drone takes its first commander's MARK");
        assertTrue(last(p).markValid, "SAFE TO AUTOLAUNCH");
        p.call("gps", LAT, eastOf(LON, 4)); // the same spot, its fix wandered
        for (long t = 1100; t < 5000; t += 100) {
            p.at(t);
            p.tick();
        }
        long called = 3_600_000;
        p.at(called);
        assertTrue(p.command(launch(7, 1), 6000));
        int state = -1;
        for (long t = called; t < called + 60_000; t += 100) {
            p.at(t);
            p.tick();
            state = (Integer) p.call("launchState");
            if (state == de.droiddrone.common.launch.LaunchSequence.ON_THE_WAY || state == de.droiddrone.common.launch.LaunchSequence.LAUNCH_FAILED) break;
        }
        assertEquals(de.droiddrone.common.launch.LaunchSequence.ON_THE_WAY, state, "up at its approach layer: " + words(p) + p.fc());
        assertTrue(last(p).passedFloor, "past the floor");
        assertTrue((Double) p.call("height") >= 59, "at 60 m");
        assertEquals(List.of(), p.fc().stream().filter(s -> s.endsWith("motors off")).toList(), "the motors never cut");
        assertTrue(p.fc().stream().anyMatch(s -> s.endsWith(" arm")) && p.fc().stream().anyMatch(s -> s.contains("takeoff 60")));
    }

    /**
     * Round 2 (2026-11-25, test day, AG-PHONE): a follower's mode changes went once. Cut off from the PC, its LOITER lost
     * on the USB left it in GUIDED; after its 2 min hold and its exit lane, an RTL lost (or refused) left it hovering at
     * the lane's end for good. Now asked again every 1.5 s until the FC shows it - and a mode ArduPilot chose itself
     * meanwhile (its battery's LAND) is not fought.
     */
    /** What the phone told the FC but sticks (they go ten times a second). */
    static List<String> noSticks(List<String> said) {
        return said.stream().filter(s -> !s.contains(" sticks ")).toList();
    }

    @Test
    void aFollowersModeChangeIsAskedAgainUntilTheFcShowsIt() throws Exception {
        Phone p = new Phone();
        p.call("flies");
        p.flownThenFollower();
        long cut = 66_000;
        p.at(cut);
        // its exit plan: a lane 100 m out, home by RTL 60 m up - the last word from the PC before it goes silent
        de.droiddrone.common.group.ExitPlan plan = new de.droiddrone.common.group.ExitPlan(0, 1, 100, 0, 60, LAT, LON, 160);
        assertTrue(p.command(FleetCmd.exit(plan.encode()), 6000));
        p.call("loseModes", 1); // the LOITER of its hold is lost
        long rtlLost = -1;
        for (long t = cut; t <= cut + 130_000; t += 100) {
            p.at(t);
            if (t == cut + 5000) p.call("loseModes", 1); // and the RTL at the lane's end, its next mode, too
            p.tick();
        }
        List<String> after = p.since(cut);
        long loiterLost = when(after, "mode " + MODE_LOITER + " lost"), loiter = when(after, "mode " + MODE_LOITER);
        assertTrue(loiterLost >= 0 && loiter >= loiterLost + 1500 && loiter <= loiterLost + 1700,
                "the hold's LOITER asked again 1.5 s after it was lost: " + noSticks(after));
        rtlLost = when(after, "mode " + MODE_RTL + " lost");
        long rtl = when(after, "mode " + MODE_RTL);
        assertTrue(rtlLost >= cut + 120_000, "its exit plan ran: " + noSticks(after));
        assertTrue(rtl >= rtlLost + 1500 && rtl <= rtlLost + 1700, "the RTL at the lane's end asked again: " + noSticks(after));
        assertEquals(MODE_RTL, p.call("fcMode"), "on its way home");
        assertEquals(1, after.stream().filter(s -> s.endsWith(" mode " + MODE_RTL)).count(), "and asked no more once shown");

        // ArduPilot's own LAND (its battery) while the follower's LOITER waits to be asked again: not fought
        Phone q = new Phone();
        q.flownThenFollower();
        q.at(cut);
        q.call("loseModes", 1);
        for (long t = cut; t <= cut + 10_000; t += 100) {
            q.at(t);
            if (t == cut + 1500) q.call("mode", ArduLinkLossRule.MODE_LAND);
            q.tick();
        }
        assertEquals(List.of(), q.since(cut).stream().filter(s -> s.endsWith(" mode " + MODE_LOITER)).toList(), "no LOITER over its LAND");
        assertEquals(ArduLinkLossRule.MODE_LAND, q.call("fcMode"));
    }

    /**
     * Round 2 (2026-11-25, test day, AG-PHONE): DISBAND and a GROUP order the PC sent just before it, arriving just
     * after it (UDP may reorder on 4G): the late order made the drone a follower again - its old cell, its hold, its
     * exit plan - though its group had ended. A GROUP within 1 s of a DISBAND is now taken as one of those; a new
     * group's orders after that are taken as before.
     */
    @Test
    void aGroupOrderArrivingJustAfterTheDisbandIsALateOne() throws Exception {
        Phone p = new Phone();
        p.flownThenFollower();
        long disband = 66_000;
        p.at(disband);
        assertTrue(p.command(FleetCmd.disband(), 6000));
        assertFalse(p.follower());
        p.at(disband + 150);
        p.command(p.group(), 6000); // sent before the DISBAND, here after it: a newer sequence than any taken
        p.tick();
        assertFalse(p.follower(), "a late order: no follower again");
        for (long t = disband + 200; t < disband + 1500; t += 100) {
            p.at(t);
            p.tick();
        }
        assertEquals(List.of(), p.since(disband + 1).stream().filter(s -> s.contains(" guided ")).toList(), "never back to its cell");
        p.at(disband + 1500);
        p.command(p.group(), 6000);
        assertTrue(p.follower(), "a new group's order, later: a follower again");
    }

    static final int MODE_AUTO_RTL = 27;

    /** What the phone told the FC but sticks and GUIDED targets: its modes. */
    static List<String> modes(List<String> said) {
        return said.stream().filter(s -> s.contains(" mode ")).toList();
    }

    /**
     * Q-62 (2026-11-25, the pilot: "Keep ArduPilot's RTL: it goes home; the group lets it go"). A follower's FC goes RTL
     * by itself (its fence, a failsafe) - the phone asked none: the group's next GUIDED target took it back within 200 ms,
     * and cut off, the follower's hold (LOITER) did. Now kept: RTL, Smart RTL, Auto RTL, and the LAND ArduPilot goes on
     * to from there, above the bottom row too - no GUIDED target and no mode from the follower, its PC heard or silent -
     * and its reports say OWN_WAY_HOME, so the PC can let it go.
     */
    @Test
    void arduPilotsOwnRtlUnderAFollowerIsKeptAndReported() throws Exception {
        for (int home : new int[]{MODE_RTL, MODE_SMART_RTL, MODE_AUTO_RTL}) {
            Phone p = new Phone();
            p.flownThenFollower();
            long t0 = 66_000, own = t0 + 1000, silent = own + 4000, land = own + 8000, end = own + 11_000;
            for (long t = t0; t <= end; t += 100) {
                p.at(t);
                if (t < silent && t % 200 == 0) assertTrue(p.command(p.group(), 6000));
                if (t == own) p.call("mode", home); // ArduPilot's own: the phone asked none
                if (t == land) p.call("mode", ArduLinkLossRule.MODE_LAND); // its battery's LAND on the way home
                p.tickStamped();
            }
            List<String> after = noSticks(p.since(own));
            assertEquals(List.of(), after, "nothing from the follower over ArduPilot's own way home (" + home + ")");
            assertEquals(ArduLinkLossRule.MODE_LAND, p.fcMode());
            List<FleetStatus> before = p.reportsBetween(t0, own), told = p.reportsBetween(own + 100, end + 1);
            assertFalse(before.isEmpty() || told.isEmpty(), "reports both ways");
            assertTrue(before.stream().noneMatch(s -> s.has(FleetStatus.OWN_WAY_HOME)), "not while it follows");
            assertTrue(told.stream().allMatch(s -> s.has(FleetStatus.OWN_WAY_HOME)), "OWN_WAY_HOME in every report (" + home + ")");
        }
    }

    /**
     * Q-62: an RTL the phone's PC asked (its command, MODE RTL) is no way home of ArduPilot's own: not reported as one, and
     * the group's GUIDED goes on as before. And the follower's own RTL at its exit lane's end is flown as before (the
     * exit test above): only a way home the phone didn't ask for is kept.
     */
    @Test
    void anRtlThePcAskedIsNotArduPilotsOwn() throws Exception {
        Phone p = new Phone();
        p.flownThenFollower();
        long t0 = 66_000;
        p.at(t0);
        assertTrue(p.command(FcCommand.mode(MODE_RTL), 6000));
        assertEquals(MODE_RTL, p.fcMode(), "the PC's RTL taken by the FC");
        for (long t = t0; t <= t0 + 2000; t += 100) {
            p.at(t);
            if (t % 200 == 0) assertTrue(p.command(p.group(), 6000));
            p.tickStamped();
        }
        assertTrue(firstGuided(p.since(t0), t0) >= 0, "the group's GUIDED, as before");
        assertTrue(p.reportsBetween(t0, t0 + 2001).stream().noneMatch(s -> s.has(FleetStatus.OWN_WAY_HOME)), "not ArduPilot's own");
    }

    static final int ON_THE_WAY = de.droiddrone.common.launch.LaunchSequence.ON_THE_WAY;

    /**
     * A reserve marked and called, up at its approach layer (ON THE WAY) at the time returned - its PC's word every
     * second meanwhile (TRACK), as the PC's are.
     */
    static long reserveOnItsWay(Phone p) throws Exception {
        p.call("onTheGround");
        p.call("gps", LAT, LON);
        p.at(1000);
        p.tick();
        assertTrue(p.command(FleetCmd.mark(7, 40), 6000));
        long called = 10_000;
        p.at(called);
        assertTrue(p.command(launch(7, 1), 6000));
        for (long t = called; t < called + 60_000; t += 100) {
            p.at(t);
            if (t % 1000 == 0) assertTrue(p.command(FleetCmd.track(15), 6000));
            p.tick();
            if ((Integer) p.call("launchState") == ON_THE_WAY) return t;
        }
        fail("never on its way: " + words(p));
        return -1;
    }

    /**
     * Q-63 (2026-11-25, the pilot: "Q-29's hold for them too (LOITER, home after 10 min or at low battery)"). A reserve
     * on its way to the group, let go by its PC: the group ended (DISBAND) - before the group took it, or in transit with
     * the group's orders - or its call given up with it flying (CANCEL). Before, the launch's own rule went on: LOITER 12 s
     * into the PC's silence, RTL at 2 min (and a cancel changed nothing). Now held as a follower let go: LOITER 1 s after
     * (it hovered in GUIDED), UNATTENDED on the map, home by RTL after 10 minutes.
     */
    @Test
    void aReserveLetGoOnItsWayIsHeldAsAFollowerLetGo() throws Exception {
        for (String how : List.of("DISBAND", "DISBAND IN TRANSIT", "CANCEL")) {
            Phone p = new Phone();
            long up = reserveOnItsWay(p), go = up + 3000, tenMin = UnattendedHold.HOME_AFTER_MS;
            for (long t = up + 100; t < go; t += 100) {
                p.at(t);
                if (how.equals("DISBAND IN TRANSIT") && t % 200 == 0) assertTrue(p.command(p.group(), 6000));
                else if (t % 1000 == 0) assertTrue(p.command(FleetCmd.track(15), 6000));
                p.tick();
            }
            if (how.equals("DISBAND IN TRANSIT")) {
                assertTrue(p.follower(), "the group took it");
                assertEquals(de.droiddrone.common.launch.LaunchSequence.IN_TRANSIT, p.call("launchState"));
            }
            p.at(go);
            assertTrue(p.command(how.equals("CANCEL") ? cancel(7, 1) : FleetCmd.disband(), 6000));
            for (long t = go; t <= go + tenMin + 5000; t += 100) {
                p.at(t);
                p.tick();
                if (t == go + 30_000) assertEquals(FleetProtocol.Flight.UNATTENDED, p.call("unattendedFlags"), "held: UNATTENDED (" + how + ")");
            }
            List<String> after = modes(p.since(go));
            long loiter = when(after, "mode " + MODE_LOITER), home = when(after, "mode " + MODE_RTL);
            assertTrue(loiter >= go + UnattendedHold.LET_GO_LOITER_MS && loiter <= go + UnattendedHold.LET_GO_LOITER_MS + 200,
                    "LOITER 1 s after it was let go (" + how + "): " + after);
            assertTrue(home >= go + tenMin && home <= go + tenMin + 200, "home by RTL after 10 minutes (" + how + "): " + after);
            assertEquals(List.of("mode " + MODE_LOITER, "mode " + MODE_RTL), after.stream().map(s -> s.substring(s.indexOf(' ') + 1)).toList(),
                    "nothing else (" + how + ")");
            int state = (Integer) p.call("launchState");
            assertTrue(state == ON_THE_WAY || state == de.droiddrone.common.launch.LaunchSequence.IN_TRANSIT,
                    "its launch's word left as it was (" + how + "): " + de.droiddrone.common.launch.LaunchSequence.stateWord(state));
            assertEquals(FleetProtocol.Flight.UNATTENDED | FleetProtocol.Flight.SENT_HOME, p.call("unattendedFlags"), "SENT HOME (" + how + ")");
        }
    }

    static byte[] cancel(int markId, int callId) {
        de.droiddrone.common.launch.LaunchWire.Order o = new de.droiddrone.common.launch.LaunchWire.Order();
        o.kind = de.droiddrone.common.launch.LaunchWire.KIND_CANCEL;
        o.markId = markId;
        o.callId = callId;
        return FleetCmd.launch(de.droiddrone.common.launch.LaunchWire.encode(o));
    }

    /**
     * Q-63: its call given up while it climbs (CANCEL) - the climb is the phone's own (AL-14): it goes on to its approach
     * layer, motors never cut, and the reserve is held from the top of it. A pilot's session ends the hold, as for a
     * follower: no mode under the pilot.
     */
    @Test
    void aReserveGivenUpInItsClimbIsHeldAtTheTopAndAPilotTakesItOver() throws Exception {
        Phone p = new Phone();
        p.call("onTheGround");
        p.call("gps", LAT, LON);
        p.at(1000);
        p.tick();
        assertTrue(p.command(FleetCmd.mark(7, 40), 6000));
        long called = 10_000, cancelled = -1, up = -1;
        p.at(called);
        assertTrue(p.command(launch(7, 1), 6000));
        for (long t = called; t < called + 60_000 && up < 0; t += 100) {
            p.at(t);
            int state = (Integer) p.call("launchState");
            if (cancelled < 0 && state == de.droiddrone.common.launch.LaunchSequence.CLIMBING && (Double) p.call("height") >= 20) {
                cancelled = t;
                assertTrue(p.command(cancel(7, 1), 6000));
            } else if (t % 1000 == 0) {
                assertTrue(p.command(FleetCmd.track(15), 6000));
            }
            p.tick();
            if ((Integer) p.call("launchState") == ON_THE_WAY) up = t;
        }
        assertTrue(cancelled > 0 && up > cancelled, "given up in its climb, then up at its layer: " + words(p));
        assertTrue((Double) p.call("height") >= 59, "the climb went on to 60 m");
        assertEquals(List.of(), p.fc().stream().filter(s -> s.endsWith("motors off")).toList(), "motors never cut");
        for (long t = up + 100; t <= up + 5000; t += 100) {
            p.at(t);
            p.tick();
        }
        long loiter = when(modes(p.since(up)), "mode " + MODE_LOITER);
        assertTrue(loiter >= up + UnattendedHold.LET_GO_LOITER_MS && loiter <= up + UnattendedHold.LET_GO_LOITER_MS + 300,
                "held from the top of its climb: " + modes(p.since(up)));
        assertEquals(FleetProtocol.Flight.UNATTENDED, p.call("unattendedFlags"));
        long taken = up + 6000;
        for (long t = taken; t <= taken + 30_000; t += 50) {
            p.at(t);
            p.pilotPacket(5000);
            if (t % 100 == 0) p.tick();
        }
        assertEquals(List.of(), modes(p.since(taken)), "no mode under the pilot");
        assertEquals(0, p.call("unattendedFlags"), "attended again");
    }

    /** The launch statuses the phone sent, with when (ms) each went. */
    @SuppressWarnings("unchecked")
    static List<long[]> statusTimes(Phone p) throws Exception {
        List<byte[]> sent = new ArrayList<>((List<byte[]>) p.call("toCommander"));
        List<Long> at = new ArrayList<>((List<Long>) p.call("toCommanderAt"));
        List<long[]> out = new ArrayList<>(); // {at, state, reason}
        for (int i = 0; i < sent.size(); i++) {
            byte[] b = sent.get(i);
            if (b.length < 2 || b[0] != FleetCmd.LAUNCH_STATUS) continue;
            de.droiddrone.common.launch.LaunchWire.Status s = de.droiddrone.common.launch.LaunchWire.decodeStatus(b, 1, b.length - 1);
            out.add(new long[]{at.get(i), s.state, s.reason});
        }
        return out;
    }

    /**
     * Round 2 (2026-11-25, test day, AG-PHONE): a launch's word went once, at each change - one datagram lost on 4G
     * and the PC never heard NOT LAUNCHED or LAUNCH FAILED, so it never called the next reserve (FA17), nor heard the
     * climb pass the floor (its column stays held). LaunchSequence said "also every second while a launch runs"; now it
     * is: every second while it runs, and for 10 s after it ended, then quiet.
     */
    @Test
    void aLaunchsWordIsSaidAgainWhileItRunsAndForAWhileAfter() throws Exception {
        Phone p = new Phone();
        p.call("onTheGround");
        p.call("gps", LAT, LON);
        p.at(1000);
        p.tick();
        assertTrue(p.command(FleetCmd.mark(7, 40), 6000));
        // called with 30 % left: CHECKING, then NOT LAUNCHED (LOW BATTERY)
        p.call("battery", 30.0);
        long called = 2000;
        p.at(called);
        assertTrue(p.command(launch(7, 1), 6000));
        for (long t = called; t <= called + 30_000; t += 100) {
            p.at(t);
            p.tick();
        }
        List<long[]> said = statusTimes(p);
        long end = -1;
        int ended = 0;
        for (long[] s : said) {
            if (s[1] != de.droiddrone.common.launch.LaunchSequence.NOT_LAUNCHED) continue;
            if (end < 0) end = s[0];
            ended++;
            assertTrue(s[0] <= end + de.droiddrone.common.launch.LaunchSequence.STATUS_TAIL_MS, "then quiet: " + (s[0] - end));
        }
        assertEquals("LOW BATTERY", de.droiddrone.common.launch.LaunchSequence.reasonWord(last(p).reason));
        assertTrue(ended >= 8, "NOT LAUNCHED said again for 10 s (a lost one is not the last): " + ended + " times");
        // and while it runs: the climb's word every second
        Phone c = new Phone();
        c.call("onTheGround");
        c.call("gps", LAT, LON);
        c.at(1000);
        c.tick();
        assertTrue(c.command(FleetCmd.mark(7, 40), 6000));
        c.at(called);
        assertTrue(c.command(launch(7, 1), 6000));
        for (long t = called; t <= called + 60_000; t += 100) {
            c.at(t);
            c.tick();
        }
        long climbing = statusTimes(c).stream().filter(s -> s[1] == de.droiddrone.common.launch.LaunchSequence.CLIMBING).count();
        assertTrue(climbing >= 8, "the 12 s climb told about every second: " + climbing);
        long[] lastOne = statusTimes(c).get(statusTimes(c).size() - 1);
        assertEquals(de.droiddrone.common.launch.LaunchSequence.ON_THE_WAY, lastOne[1], "holding at its layer: still said");
        assertTrue(lastOne[0] >= called + 59_000, "still said while it holds: " + lastOne[0]);
    }

    /** The marks the phone refuses, and says why: armed, no fix; moved since: cleared and told. */
    @Test
    void marksAreRefusedArmedOrWithoutAFixAndClearedWhenMoved() throws Exception {
        Phone p = new Phone();
        p.call("gps", LAT, LON);
        p.at(1000);
        p.pilotPacket(5000); // armed in the air, flown by its PC: that PC commands it
        p.tick();
        p.sessionDown();
        assertTrue(p.command(FleetCmd.mark(5, 40), 6000));
        assertFalse(last(p).markValid);
        assertEquals("ARMED", de.droiddrone.common.launch.LaunchSequence.reasonWord(last(p).reason));
        p.call("onTheGround");
        p.call("noFix");
        assertTrue(p.command(FleetCmd.mark(6, 40), 6000));
        assertFalse(last(p).markValid);
        assertEquals("NO GPS", de.droiddrone.common.launch.LaunchSequence.reasonWord(last(p).reason));
        p.call("gps", LAT, LON);
        assertTrue(p.command(FleetCmd.mark(8, 40), 6000));
        assertTrue(last(p).markValid);
        // carried 20 m away: the mark goes once it stays away for the hold (F-201: one reading is no move), and the PC hears it
        p.call("gps", LAT, eastOf(LON, 20));
        p.at(2000);
        p.tick();
        assertTrue(last(p).markValid, "one reading away: not yet");
        p.at(2000 + de.droiddrone.common.launch.LaunchMark.MOVED_HOLD_MS);
        p.tick();
        assertFalse(last(p).markValid);
        assertEquals(8, last(p).markId);
        assertEquals("MOVED", de.droiddrone.common.launch.LaunchSequence.reasonWord(last(p).reason));
        // and a call for it is not launched
        p.at(3000);
        assertTrue(p.command(launch(8, 2), 6000));
        assertEquals("NOT LAUNCHED (MARK GONE), ", words(p).substring(words(p).lastIndexOf("NOT LAUNCHED")));
        assertEquals(List.of(), p.fc().stream().filter(s -> s.endsWith(" arm")).toList(), "never armed");
    }

    /**
     * F-201 (2026-11-26, the SITL lab, MobileOscar 13:08): landed by RTL at its home, 801 m from the place the lab's
     * emulator gives the phone all day, and put to OVERWATCH (the FC's port let go: no fresh fix). Marked SAFE TO
     * AUTOLAUNCH 11 s later, its phone refused - "moved 801 m since its last fix", the phone's own position held against
     * the FC's - and again at every mark, 16 s apart. Now the phone's position is held against its own reading at the FC's
     * last fix: still there, the mark is taken at the FC's last fix; carried 100 m while it slept, it is refused (MOVED).
     */
    @Test
    void aSleepingReserveIsMarkedWhereItRestsAndRefusedOnlyWhenItsPhoneWasCarried() throws Exception {
        double home = eastOf(LON, 801); // where the FC landed it
        Phone p = new Phone();
        p.call("onTheGround");
        p.call("gps", LAT, home);
        p.call("phoneAt", LAT, LON, 3.0, 900L); // the emulator's own place, 801 m off the FC's fix
        p.at(1000);
        p.tick(); // awake, the FC's fix good: the phone's own reading is kept with it
        // overwatch: the port let go - the FC's last fix at 1000, none since
        p.call("power", 3);
        p.call("fcFixAt", 1000L);
        p.call("noFix");
        p.call("phoneAt", LAT, LON, 3.0, 12_000L); // the phone, still where it said it was
        p.at(12_000);
        assertTrue(p.command(FleetCmd.mark(41, 40), 6000));
        assertTrue(last(p).markValid, "taken at its last fix: " + words(p));
        assertTrue(((List<?>) p.call("said")).stream().anyMatch(s -> String.valueOf(s).contains("(asleep: its last fix)")));
        // carried 100 m while it slept: its own position says so - refused, and the PC hears why
        p.call("phoneAt", LAT + 100 / 111_195.0, LON, 3.0, 20_000L);
        p.at(20_000);
        assertTrue(p.command(FleetCmd.mark(42, 40), 6000));
        assertFalse(last(p).markValid);
        assertEquals(42, last(p).markId);
        assertEquals("MOVED", de.droiddrone.common.launch.LaunchSequence.reasonWord(last(p).reason));
    }

    // ---- the stand-ins (only what the phone's three files use of them; the FC a simple model of one)

    static final java.util.Map<String, String> STANDINS = new java.util.LinkedHashMap<>();

    static {
        STANDINS.put("android/os/SystemClock.java", """
                package android.os;

                public final class SystemClock {
                    public static volatile long now;

                    public static long elapsedRealtime() {
                        return now;
                    }
                }
                """);
        STANDINS.put("de/droiddrone/common/Logcat.java", """
                package de.droiddrone.common;

                public class Logcat {
                    public static final java.util.List<String> said = new java.util.ArrayList<>();

                    public static void log(String msg) {
                        said.add(msg);
                    }
                }
                """);
        STANDINS.put("android/content/Context.java", """
                package android.content;

                public class Context {
                    public static final int MODE_PRIVATE = 0;
                    public static final String SENSOR_SERVICE = "sensor";
                    private final java.util.Map<String, SharedPreferences> prefs = new java.util.HashMap<>();
                    private final android.hardware.SensorManager sensors = new android.hardware.SensorManager();

                    public SharedPreferences getSharedPreferences(String name, int mode) {
                        return prefs.computeIfAbsent(name, n -> new SharedPreferences.InMemory());
                    }

                    public Object getSystemService(String name) {
                        return SENSOR_SERVICE.equals(name) ? sensors : null;
                    }
                }
                """);
        STANDINS.put("android/content/SharedPreferences.java", """
                package android.content;

                public interface SharedPreferences {
                    int getInt(String key, int def);

                    long getLong(String key, long def);

                    boolean getBoolean(String key, boolean def);

                    Editor edit();

                    interface Editor {
                        Editor putInt(String key, int v);

                        Editor putLong(String key, long v);

                        Editor putBoolean(String key, boolean v);

                        Editor clear();

                        void apply();
                    }

                    final class InMemory implements SharedPreferences, Editor {
                        private final java.util.Map<String, Object> map = new java.util.HashMap<>();

                        public int getInt(String k, int d) {
                            Object v = map.get(k);
                            return v == null ? d : (Integer) v;
                        }

                        public long getLong(String k, long d) {
                            Object v = map.get(k);
                            return v == null ? d : (Long) v;
                        }

                        public boolean getBoolean(String k, boolean d) {
                            Object v = map.get(k);
                            return v == null ? d : (Boolean) v;
                        }

                        public Editor edit() {
                            return this;
                        }

                        public Editor putInt(String k, int v) {
                            map.put(k, v);
                            return this;
                        }

                        public Editor putLong(String k, long v) {
                            map.put(k, v);
                            return this;
                        }

                        public Editor putBoolean(String k, boolean v) {
                            map.put(k, v);
                            return this;
                        }

                        public Editor clear() {
                            map.clear();
                            return this;
                        }

                        public void apply() {
                        }
                    }
                }
                """);
        STANDINS.put("android/hardware/Sensor.java", """
                package android.hardware;

                public class Sensor {
                    public static final int TYPE_ACCELEROMETER = 1, TYPE_GYROSCOPE = 4;
                    private final int type;

                    public Sensor(int type) {
                        this.type = type;
                    }

                    public int getType() {
                        return type;
                    }
                }
                """);
        STANDINS.put("android/hardware/SensorEvent.java", """
                package android.hardware;

                public class SensorEvent {
                    public final float[] values;
                    public Sensor sensor;

                    public SensorEvent(Sensor sensor, float[] values) {
                        this.sensor = sensor;
                        this.values = values;
                    }
                }
                """);
        STANDINS.put("android/hardware/SensorEventListener.java", """
                package android.hardware;

                public interface SensorEventListener {
                    void onSensorChanged(SensorEvent event);

                    void onAccuracyChanged(Sensor sensor, int accuracy);
                }
                """);
        STANDINS.put("android/hardware/SensorManager.java", """
                package android.hardware;

                public class SensorManager {
                    public static final float GRAVITY_EARTH = 9.80665f;
                    static final java.util.List<SensorEventListener> listening = new java.util.ArrayList<>();
                    static final Sensor accel = new Sensor(Sensor.TYPE_ACCELEROMETER), gyro = new Sensor(Sensor.TYPE_GYROSCOPE);

                    public Sensor getDefaultSensor(int type) {
                        return type == Sensor.TYPE_ACCELEROMETER ? accel : gyro;
                    }

                    public boolean registerListener(SensorEventListener l, Sensor s, int periodUs) {
                        if (!listening.contains(l)) listening.add(l);
                        return true;
                    }

                    public void unregisterListener(SensorEventListener l) {
                        listening.remove(l);
                    }

                    /** The test's: the phone lies still (1 g, no turn). */
                    public static void still() {
                        for (SensorEventListener l : new java.util.ArrayList<>(listening)) {
                            l.onSensorChanged(new SensorEvent(accel, new float[]{0, 0, GRAVITY_EARTH}));
                            l.onSensorChanged(new SensorEvent(gyro, new float[]{0, 0, 0}));
                        }
                    }
                }
                """);
        STANDINS.put("android/media/ToneGenerator.java", """
                package android.media;

                public class ToneGenerator {
                    public static final int TONE_CDMA_ALERT_CALL_GUARD = 93;

                    public ToneGenerator(int stream, int volume) {
                    }

                    public boolean startTone(int tone, int ms) {
                        return true;
                    }

                    public void stopTone() {
                    }
                }
                """);
        STANDINS.put("android/media/AudioManager.java", """
                package android.media;

                public class AudioManager {
                    public static final int STREAM_ALARM = 4;
                }
                """);
        STANDINS.put("android/location/Location.java", """
                package android.location;

                public class Location {
                    private final double lat, lon;
                    private final float acc;
                    private final long atMs;

                    public Location(double lat, double lon, float acc, long atMs) {
                        this.lat = lat;
                        this.lon = lon;
                        this.acc = acc;
                        this.atMs = atMs;
                    }

                    public long getElapsedRealtimeNanos() {
                        return atMs * 1_000_000L;
                    }

                    public double getLatitude() {
                        return lat;
                    }

                    public double getLongitude() {
                        return lon;
                    }

                    public boolean hasAccuracy() {
                        return acc > 0;
                    }

                    public float getAccuracy() {
                        return acc;
                    }
                }
                """);
        // F-201: the phone's own position where the test puts it (the lab's emulator: one place all day)
        STANDINS.put("de/droiddrone/flight/PhoneLocation.java", """
                package de.droiddrone.flight;

                final class PhoneLocation {
                    static volatile android.location.Location now;

                    static android.location.Location last() {
                        return now;
                    }
                }
                """);
        STANDINS.put("de/droiddrone/flight/PowerMode.java", """
                package de.droiddrone.flight;

                final class PowerMode {
                    static final int NORMAL = 0, STANDBY = 1, DEEP_SLEEP = 2, OVERWATCH = 3;
                    static volatile int mode = NORMAL;

                    static int mode() {
                        return mode;
                    }

                    static void request(int m, int intervalMin, String from) {
                        Harness.fc("power " + m + " (" + from + ")");
                        mode = m;
                    }
                }
                """);
        STANDINS.put("de/droiddrone/flight/Udp.java", """
                package de.droiddrone.flight;

                final class Udp {
                    static final FleetRole fleet = new FleetRole();
                    final Mavlink mavlink = new Mavlink();
                    volatile boolean session;
                    volatile long pcHeardAt;
                    volatile java.net.InetSocketAddress pilot;
                    volatile short[] lastFrame;

                    Mavlink mavlinkOfRule() {
                        return mavlink;
                    }

                    boolean inSession() {
                        return session;
                    }

                    long pcHeardAt() {
                        return pcHeardAt;
                    }

                    short[] lastPilotFrame() {
                        return lastFrame;
                    }

                    java.net.InetSocketAddress pilotAddress() {
                        return pilot;
                    }

                    android.content.Context context() {
                        return Harness.context;
                    }

                    void sendTo(byte[] data, java.net.InetSocketAddress to) {
                        Harness.reports.add(data);
                    }

                    void sendToCommander(byte[] data) {
                        Harness.toCommander.add(data);
                        Harness.toCommanderAt.add(android.os.SystemClock.now);
                    }

                    static void setLead(boolean lead) {
                        ArduLinkLoss l = Harness.loss;
                        if (l != null) l.setLead(lead);
                    }
                }
                """);
        // an ArduPilot FC as the phone reads it: a 3D fix where the test puts it, level, the mode it was last told,
        // armed when told, a take-off climbing 0.5 m a tick (5 m/s) to its height
        STANDINS.put("de/droiddrone/flight/Mavlink.java", """
                package de.droiddrone.flight;

                public class Mavlink {
                    static final int COPTER_AUTO = 3, COPTER_LOITER = 5;
                    static final int COPTER_GUIDED = 4;
                    volatile boolean armed = true, gnss = true;
                    volatile int mode = 0;
                    volatile double lat = 59.9, lon = 10.7, battery = 80, relAlt = 20, velU = 0, climbTo = Double.NaN;

                    public void setRcChannelsOverride(short[] channels) {
                        Harness.fc("sticks " + java.util.Arrays.toString(channels));
                    }

                    public boolean armedNow(long nowMs) {
                        return armed;
                    }

                    boolean armedKnown(long nowMs) {
                        return true;
                    }

                    public int customModeNow() {
                        return mode;
                    }

                    public boolean gnssOk() {
                        return gnss;
                    }

                    /** Q-2 (the unattended hold's low battery): low when the test says so. */
                    volatile boolean low;

                    public boolean batteryLowNow() {
                        return low;
                    }

                    /** Q-28: ArduPilot's own stops as the real Mavlink keeps them - the mode its heartbeat shows, its COLLISION words. */
                    final de.droiddrone.common.group.FcOwnStop ownStop = new de.droiddrone.common.group.FcOwnStop();

                    boolean avoidingNow(long nowMs) {
                        return ownStop.avoiding(nowMs);
                    }

                    /** Q-62: ArduPilot's own way home, as the real Mavlink keeps it (every mode the phone sends is asked). */
                    boolean ownWayHomeNow() {
                        return ownStop.ownWayHome();
                    }

                    /** The FC's mode changes: its heartbeat says so. */
                    void fcMode(int m) {
                        mode = m;
                        ownStop.fcMode(m, android.os.SystemClock.now);
                    }

                    public boolean isArduPilot() {
                        return true;
                    }

                    public boolean adsbTraffic(de.droiddrone.common.group.Traffic t) {
                        return true;
                    }

                    public boolean command(de.droiddrone.common.FcCommand c) {
                        Harness.fc("command " + c.kind);
                        if (c.kind == de.droiddrone.common.FcCommand.MODE) setMode(c.mode); // as the real one: DO_SET_MODE
                        return true;
                    }

                    /** The next this many mode commands are lost on the way (the test's). */
                    volatile int lose;
                    /** GUIDED targets are reached at once (the test's: an exit lane flown). */
                    volatile boolean flies;

                    public void setMode(int customMode) {
                        ownStop.asked(customMode); // Q-62: the phone asked it, lost on the way or not
                        if (lose > 0) {
                            lose--;
                            Harness.fc("mode " + customMode + " lost");
                            return;
                        }
                        fcMode(customMode);
                        Harness.fc("mode " + customMode);
                    }

                    void fillStatus(de.droiddrone.common.FleetStatus s, long now) {
                        s.lat = lat;
                        s.lon = lon;
                    }

                    double latNow() {
                        return lat;
                    }

                    double lonNow() {
                        return lon;
                    }

                    double altAmslNow() {
                        return 100 + relAlt;
                    }

                    double batteryNow() {
                        return battery;
                    }

                    void guidedTarget(double lat, double lon, double altAmsl, double yawDeg, double velEast, double velNorth) {
                        if (mode != COPTER_GUIDED) ownStop.asked(COPTER_GUIDED); // the real one asks GUIDED first (setMode)
                        fcMode(COPTER_GUIDED);
                        if (flies) {
                            this.lat = lat;
                            this.lon = lon;
                        }
                        Harness.fc("guided " + lat + " " + lon + " " + altAmsl);
                    }

                    void guidedSpeed(double speedMs, boolean posOnly) {
                    }

                    void setRtlAltM(double relM) {
                    }

                    public void missionPart(byte[] d, int off, int len) {
                    }

                    void rallyPoint(double lat, double lon, double relAltM) {
                    }

                    double rollDeg() {
                        return 1;
                    }

                    double pitchDeg() {
                        return 1;
                    }

                    double headingDeg() {
                        return 90;
                    }

                    double heightAboveTakeoffM() {
                        return relAlt;
                    }

                    double velUp() {
                        return velU;
                    }

                    int throttlePercent() {
                        return armed ? 50 : 0;
                    }

                    boolean imuHealthy() {
                        return true;
                    }

                    boolean compassHealthy() {
                        return true;
                    }

                    boolean preArmOk() {
                        return true;
                    }

                    long fcDataAgeMs(long nowMs) {
                        return 0;
                    }

                    /** F-201: when the FC's last 3D fix came (-1: now, a fix every tick). */
                    volatile long fixAt = -1;

                    public long positionFixAtMs() {
                        return fixAt >= 0 ? fixAt : android.os.SystemClock.now;
                    }

                    public int fixLatE7() {
                        return (int) Math.round(lat * 1e7);
                    }

                    public int fixLonE7() {
                        return (int) Math.round(lon * 1e7);
                    }

                    void arm() {
                        armed = true;
                        Harness.fc("arm");
                    }

                    void forceDisarm() {
                        armed = false;
                        climbTo = Double.NaN;
                        velU = 0;
                        Harness.fc("motors off");
                    }

                    void takeoff(double heightM) {
                        climbTo = heightM;
                        Harness.fc("takeoff " + heightM);
                    }

                    void tick100(long now) {
                        if (armed && !Double.isNaN(climbTo) && relAlt < climbTo) {
                            relAlt = Math.min(climbTo, relAlt + 0.5);
                            velU = 5;
                        } else {
                            velU = 0;
                        }
                    }
                }
                """);
        // the test's door: the phone's receive thread (fleet commands, the hand-over's Connect) and its 10 Hz thread
        STANDINS.put("de/droiddrone/flight/Harness.java", """
                package de.droiddrone.flight;

                import de.droiddrone.common.FleetCmd;

                import java.net.InetAddress;
                import java.net.InetSocketAddress;
                import java.util.ArrayList;
                import java.util.List;

                public final class Harness {
                    static final List<String> fc = new ArrayList<>();
                    static final List<byte[]> toCommander = new ArrayList<>();
                    static final List<Long> toCommanderAt = new ArrayList<>();
                    static final List<byte[]> reports = new ArrayList<>();
                    static final android.content.Context context = new android.content.Context();
                    static final Udp udp = new Udp();
                    static ArduLinkLoss loss;
                    /** Udp's receive buffer: one array for every datagram, as the phone's (receiverBuf). */
                    static final byte[] buf = new byte[de.droiddrone.common.UdpCommon.packetLength];

                    static void fc(String what) {
                        fc.add(android.os.SystemClock.now + " " + what);
                    }

                    public static void start() {
                        loss = new ArduLinkLoss(() -> udp);
                    }

                    public static void at(long ms) {
                        android.os.SystemClock.now = ms;
                    }

                    public static void pilotPacket(String ip, int port) {
                        udp.session = true;
                        udp.pilot = new InetSocketAddress(ip, port);
                        udp.pcHeardAt = android.os.SystemClock.now;
                    }

                    public static void sessionDown() {
                        udp.session = false;
                    }

                    /** A stick frame of the pilot's, as Udp hands it to an ArduPilot FC (its lastPilotFrame). */
                    public static void sticks(short[] frame) {
                        udp.lastFrame = frame.clone();
                        udp.mavlink.setRcChannelsOverride(frame.clone());
                    }

                    public static void mode(int m) {
                        udp.mavlink.fcMode(m);
                    }

                    /** Q-28: a COLLISION from the FC - the action ArduPilot's avoidance took, the threat's level. */
                    public static void collision(int action, int level) {
                        udp.mavlink.ownStop.collision(action, level, android.os.SystemClock.now);
                    }

                    /** Q-29: the FC's pack at its low battery warning, or not. */
                    public static void batteryLow(boolean low) {
                        udp.mavlink.low = low;
                    }

                    /** Q-2 / Q-29: FleetProtocol.Flight's flags as the map hears them (UNATTENDED, SENT_HOME). */
                    public static int unattendedFlags() {
                        return loss.unattendedFlags();
                    }

                    /** The reports (FleetStatus) the phone sent its commander. */
                    public static List<byte[]> reports() {
                        return reports;
                    }

                    /** The phone keeps the FC's ground station heartbeat going now (Udp's setGcsAlive, its three reasons). */
                    public static boolean groundStation() {
                        long t = android.os.SystemClock.now, heard = udp.pcHeardAt;
                        return heard != 0 && t - heard <= 3000 || loss.running() || Udp.fleet.keepsGcsAlive(t);
                    }

                    /** The 10 Hz thread's tick (the phone lying still as far as its own sensors go). */
                    public static void tick() throws Exception {
                        android.hardware.SensorManager.still();
                        java.lang.reflect.Method t = ArduLinkLoss.class.getDeclaredMethod("tick");
                        t.setAccessible(true);
                        t.invoke(loss);
                    }

                    public static boolean command(byte[] datagram, String ip, int port) {
                        System.arraycopy(datagram, 0, buf, 0, datagram.length);
                        FleetCmd c = FleetCmd.read(buf, datagram.length);
                        if (c == null) return false;
                        boolean in = udp.session;
                        InetSocketAddress from = new InetSocketAddress(ip, port);
                        boolean fromPilot = in && udp.pilot != null && udp.pilot.getAddress().equals(from.getAddress());
                        return Udp.fleet.onCommand(udp, from, c, in, fromPilot, !udp.mavlink.armed, android.os.SystemClock.now);
                    }

                    public static boolean mayLead(String ip) throws Exception {
                        return Udp.fleet.mayLead(InetAddress.getByName(ip), android.os.SystemClock.now);
                    }

                    public static boolean follower() {
                        return Udp.fleet.isFollower();
                    }

                    public static List<String> fc() {
                        return fc;
                    }

                    public static List<byte[]> toCommander() {
                        return toCommander;
                    }

                    public static void onTheGround() {
                        udp.mavlink.armed = false;
                        udp.mavlink.relAlt = 0;
                    }

                    public static void gps(double lat, double lon) {
                        udp.mavlink.lat = lat;
                        udp.mavlink.lon = lon;
                        udp.mavlink.gnss = true;
                    }

                    public static void noFix() {
                        udp.mavlink.gnss = false;
                    }

                    /** F-201: the FC's last 3D fix came at ms (it stopped there: the port let go for a sleep). */
                    public static void fcFixAt(long ms) {
                        udp.mavlink.fixAt = ms;
                    }

                    /** F-201: the phone's own position, measured at ms (accuracy m). */
                    public static void phoneAt(double lat, double lon, double accM, long ms) {
                        PhoneLocation.now = new android.location.Location(lat, lon, (float) accM, ms);
                    }

                    /** The phone's power mode (PowerMode: 0 normal, 2 deep sleep, 3 overwatch). */
                    public static void power(int mode) {
                        PowerMode.mode = mode;
                    }

                    /** What the phone logged (Logcat). */
                    public static List<String> said() {
                        return de.droiddrone.common.Logcat.said;
                    }

                    public static void loseModes(int n) {
                        udp.mavlink.lose = n;
                    }

                    public static void flies() {
                        udp.mavlink.flies = true;
                    }

                    public static int fcMode() {
                        return udp.mavlink.mode;
                    }

                    public static void battery(double percent) {
                        udp.mavlink.battery = percent;
                    }

                    /** When each datagram to the commander went (SystemClock ms), in step with toCommander. */
                    public static List<Long> toCommanderAt() {
                        return toCommanderAt;
                    }

                    public static int launchState() {
                        return Udp.fleet.launch.state();
                    }

                    public static double height() {
                        return udp.mavlink.relAlt;
                    }
                }
                """);
    }
}
