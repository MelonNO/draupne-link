package de.droiddrone.pc.sitl;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_attitude;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.PadMapper;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.rover.RoverBootWire;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.FcWires;
import de.droiddrone.rover.pi.RoverPi;
import de.droiddrone.testing.Waits;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 9, section B on ArduRover 4.7 (the simulator): a rover with the compass off and never levelled, standing still
 * facing 120 deg true. ROVER > BOOT's LEVEL and COMPASS asked from the PC (ControlLink, DriveInput's RoverSets) as the
 * ROVER tab asks them, run by the real Pi program on the simulator's SERIAL1 (LEVEL twice: the simple accelerometer
 * calibration first, ArduPilot's level the second time): afterwards the accelerometers calibrated,
 * the compass on with its offsets, the heading 120, ArduRover's own arming checks clean (SYS_STATUS' pre-arm bit and no
 * "PreArm:" text), and both refused while the rover is armed. What ArduRover answered goes to
 * %LOCALAPPDATA%\DraupneRover\round9\r1-sitl-boot.log. gradlew roverSitl --tests "*RoverBootSitlTest*" (instance:
 * DRAUPNE_SITL_INSTANCE, 36 by default).
 */
@Tag("roversitl")
class RoverBootSitlTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    static final int FACING = 120;
    @TempDir
    Path state;
    final List<String> log = new CopyOnWriteArrayList<>(), texts = new CopyOnWriteArrayList<>();
    volatile double yawDeg = Double.NaN;
    private final long t0 = System.currentTimeMillis();

    void say(String line) {
        String l = String.format("%6.1f s  %s", (System.currentTimeMillis() - t0) / 1000.0, line);
        log.add(l);
        System.out.println(l);
    }

    static int instance() {
        String n = System.getenv("DRAUPNE_SITL_INSTANCE");
        return n == null || n.isBlank() ? 36 : Integer.parseInt(n.trim());
    }

    /** The PreArm texts ArduRover says when its checks are run now (MAV_CMD_RUN_PREARM_CHECKS). */
    List<String> prearm(RoverSitl sitl) throws Exception {
        int from = texts.size();
        int r = sitl.fc.command(401, 0, 0, 0, 0, 0, 0, 0, 3000);
        Thread.sleep(1500);
        List<String> p = new ArrayList<>();
        for (String t : texts.subList(from, texts.size())) if (t.startsWith("PreArm")) p.add(t);
        say("RUN_PREARM_CHECKS -> " + r + ", pre-arm bit " + sitl.fc.preArmOk() + ", says " + p);
        return p;
    }

    String params(RoverSitl sitl, String... names) throws Exception {
        StringBuilder b = new StringBuilder();
        for (String n : names) b.append(n).append(' ').append(sitl.fc.readParam(n, 3000)).append("  ");
        return b.toString().trim();
    }

    static RoverBootWire.Boot boot(DriveInput drive) {
        RoverWire.State s = drive.freshState();
        return s == null ? null : RoverBootWire.Boot.decode(s.extra(RoverBootWire.EXTRA_ID));
    }

    /** One BOOT request as the ROVER tab sends it; its end as the Pi's boot state says it. */
    RoverBootWire.Boot ask(DriveInput drive, int item, int value, long ms) throws Exception {
        RoverBootWire.Boot before = boot(drive);
        int count = before == null ? 0 : before.count();
        drive.sets().request(item, value, MonoClock.ms());
        Waits.waitFor(() -> {
            RoverBootWire.Boot b = boot(drive);
            return b != null && b.count() > count && b.running() == RoverBootWire.JOB_NONE;
        }, ms, "the Pi's answer to ROVER_SET " + item, texts);
        RoverBootWire.Boot b = boot(drive);
        say("ROVER_SET " + item + " value " + value + " -> level " + b.levelResult() + ", compass " + b.compassResult() + ", flags "
                + Integer.toBinaryString(b.flags()) + ", said '" + b.said() + "'");
        return b;
    }

    @Test
    void neverLevelledCompassOff_levelThenCompassAtTheHeading_cleanChecks_refusedWhileArmed() throws Exception {
        Assumptions.assumeTrue(RoverSitl.installed(), "ArduRover SITL not installed");
        List<String> defaults = RoverSitlExperiments.with(RoverSitlExperiments.PIXHAWK, "COMPASS_USE 0", "COMPASS_USE2 0", "COMPASS_USE3 0");
        RoverPi pi = null;
        ControlLink pc = null;
        Thread pump = null;
        boolean[] pumping = {true};
        PadState[] pad = {PadState.rest()};
        try (RoverSitl sitl = RoverSitl.start(instance(), defaults, 1.0, List.of(), Map.of(), FACING)) {
            sitl.fc.onText(texts::add);
            sitl.fc.onText(t -> {
                if (t.contains("PreArm") || t.contains("alibrat") || t.contains("Mag") || t.contains("EKF") || t.contains("ompass")) say("ArduRover: " + t);
            });
            sitl.fc.onPacket((MAVLinkPacket p) -> {
                if (p.msgid == msg_attitude.MAVLINK_MSG_ID_ATTITUDE) yawDeg = (Math.toDegrees(new msg_attitude(p).yaw) + 360) % 360;
            });
            sitl.fc.stream(30, 5);
            // never levelled, the compass never calibrated: SITL writes its own offsets after the defaults file, so they
            // are written as stored values right after the start (RoverCompassExperiments.uncalibrate)
            for (String n : new String[]{"INS_ACCOFFS_X", "INS_ACCOFFS_Y", "INS_ACCOFFS_Z", "INS_ACC2OFFS_X", "INS_ACC2OFFS_Y", "INS_ACC2OFFS_Z",
                    "INS_ACC3OFFS_X", "INS_ACC3OFFS_Y", "INS_ACC3OFFS_Z", "COMPASS_OFS_X", "COMPASS_OFS_Y", "COMPASS_OFS_Z"})
                sitl.fc.setParam(n, 0f, 3000);
            say("start: facing " + FACING + " deg true; " + params(sitl, "COMPASS_USE", "COMPASS_USE2", "COMPASS_USE3", "INS_ACCOFFS_X", "COMPASS_OFS_X", "AHRS_TRIM_X"));

            // the Pi program on SERIAL1, the PC's link and its driving, the pad at rest 250 times a second
            PcConfig config = PcConfig.defaults();
            RoverPi.Options o = new RoverPi.Options();
            o.bind = LOOP;
            o.allowAnyNetwork = true;
            o.port = 0;
            o.key = config.getKey();
            o.stateDir = state;
            o.fc = "tcp:" + LOOP.getHostAddress() + ":" + RoverSitl.serial1Port(sitl.instance);
            o.outputs = null;
            pi = new RoverPi(o, FcWires.open(o.fc)).start();
            pc = new ControlLink(config, LOOP, pi.link().localPort(), 0);
            pc.start();
            ControlLink c = pc;
            Waits.waitFor(() -> c.getState() == ControlLink.State.READY && c.getFcInfo() != null, 20_000, "the PC's link READY", texts);
            DriveInput drive = new DriveInput(PcDrivingSitlTest.port(pc), DriveInput.Layout.DEFAULT, MonoClock::ms, pc::nextRoverSeq);
            pc.setRoverStateSink(drive::onRoverState);
            RoverPi pp = pi;
            Waits.waitFor(() -> pp.link().roverAware(), 8000, "the PC's own hello", texts);
            Waits.waitFor(() -> pp.sticks().mapKnown(), 10_000, "the stick map read from ArduRover", texts);
            PadMapper mapper = new PadMapper();
            pump = new Thread(() -> {
                while (pumping[0]) {
                    short[] f = drive.tick(mapper.next(pad[0], MonoClock.ms()));
                    if (f != null) c.sendRc(f);
                    try {
                        Thread.sleep(4);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }, "sitlBootPad");
            pump.setDaemon(true);
            pump.start();
            Waits.waitFor(() -> boot(drive) != null, 5000, "the Pi's boot state at the PC", texts);
            sitl.awaitReady(90_000);
            Thread.sleep(10_000); // the simulator's IMUs settled (the factory run: "LEVEL after the IMUs settle")
            RoverBootWire.Boot b = boot(drive);
            say("before: boot flags " + Integer.toBinaryString(b.flags()) + " (compass on " + b.has(RoverBootWire.COMPASS_ON) + ", calibrated "
                    + b.has(RoverBootWire.COMPASS_CALIBRATED) + ", accels calibrated " + b.has(RoverBootWire.ACCEL_CALIBRATED) + ", GPS fix "
                    + b.has(RoverBootWire.GPS_FIX) + "), heading " + String.format("%.1f", yawDeg));
            List<String> before = prearm(sitl);
            assertTrue(before.stream().anyMatch(t -> t.toLowerCase().contains("accel")), "never levelled: ArduRover says so " + before);
            assertFalse(b.has(RoverBootWire.COMPASS_ON), "the compass off");

            // LEVEL
            RoverBootWire.Boot lv = ask(drive, RoverBootWire.SET_LEVEL, 0, 60_000);
            say("after LEVEL: " + params(sitl, "INS_ACCOFFS_X", "INS_ACCOFFS_Y", "INS_ACCOFFS_Z", "AHRS_TRIM_X", "AHRS_TRIM_Y"));
            assertEquals(RoverBootWire.RESULT_DONE, lv.levelResult(), "LEVEL taken: " + lv.said());
            assertTrue(lv.has(RoverBootWire.LEVEL_WAS_ACCEL_CAL), "never calibrated: the simple accelerometer calibration");
            assertTrue(lv.has(RoverBootWire.ACCEL_CALIBRATED) && lv.has(RoverBootWire.ACCEL_OK), "the accelerometers calibrated, their check passes");
            assertNotEquals(0f, sitl.fc.readParam("INS_ACCOFFS_X", 3000), "offsets stored");

            // LEVEL again: the accelerometers calibrated now, so ArduPilot's level (the trim, param5 2), the offsets kept
            float offsX = sitl.fc.readParam("INS_ACCOFFS_X", 3000);
            RoverBootWire.Boot lv2 = ask(drive, RoverBootWire.SET_LEVEL, 0, 60_000);
            say("after LEVEL again: " + params(sitl, "INS_ACCOFFS_X", "AHRS_TRIM_X", "AHRS_TRIM_Y"));
            assertEquals(RoverBootWire.RESULT_DONE, lv2.levelResult(), "level taken: " + lv2.said());
            assertFalse(lv2.has(RoverBootWire.LEVEL_WAS_ACCEL_CAL), "calibrated: ArduPilot's level");
            assertEquals(offsX, sitl.fc.readParam("INS_ACCOFFS_X", 3000), 1e-9, "the accelerometers' offsets kept");

            // COMPASS at the heading the nose points to
            RoverBootWire.Boot cp = ask(drive, RoverBootWire.SET_COMPASS, FACING * 10, 60_000);
            say("after COMPASS: " + params(sitl, "COMPASS_USE", "COMPASS_OFS_X", "COMPASS_OFS_Y", "COMPASS_OFS_Z"));
            assertEquals(RoverBootWire.RESULT_DONE, cp.compassResult(), "COMPASS taken: " + cp.said());
            assertEquals(1f, sitl.fc.readParam("COMPASS_USE", 3000), "the compass on");
            assertTrue(cp.has(RoverBootWire.COMPASS_ON) && cp.has(RoverBootWire.COMPASS_CALIBRATED), "CALIBRATED");
            Thread.sleep(8000); // the EKF takes the compass's heading
            say("heading 8 s after: " + String.format("%.1f", yawDeg) + " (true " + FACING + ")");
            double off = Math.abs(((yawDeg - FACING) % 360 + 540) % 360 - 180);
            assertTrue(off < 10, "the heading right: " + yawDeg);

            // the arming checks clean
            assertTrue(sitl.awaitPreArm(30_000), "ArduRover's pre-arm bit set " + texts.subList(Math.max(0, texts.size() - 8), texts.size()));
            List<String> after = prearm(sitl);
            assertEquals(List.of(), after, "no PreArm complaint left");

            // armed by the pad, as the pilot does it: both refused, nothing sent to the Pixhawk
            Waits.waitFor(() -> {
                RoverDriveWire.State d = RoverDriveWire.State.of(drive.freshState());
                return d != null && d.has(RoverDriveWire.FLAG_POSITION_OK);
            }, 30_000, "the rover reports a position", texts);
            pad[0] = PadState.rest().press(PadState.MENU, true);
            Thread.sleep(1300);
            pad[0] = PadState.rest();
            Waits.waitFor(() -> sitl.fc.armedFlag(), 8000, "armed by the pad", texts);
            say("armed by the pad");
            int levelBefore = sitl.fc.readParam("INS_ACCOFFS_X", 3000) == 0 ? 0 : 1;
            drive.sets().request(RoverBootWire.SET_LEVEL, 0, MonoClock.ms());
            Waits.waitFor(() -> boot(drive).levelResult() == RoverBootWire.RESULT_REFUSED_ARMED, 5000, "LEVEL refused while armed", texts);
            Thread.sleep(2500); // RoverSets: one in flight at a time
            drive.sets().request(RoverBootWire.SET_COMPASS, 900, MonoClock.ms());
            Waits.waitFor(() -> boot(drive).compassResult() == RoverBootWire.RESULT_REFUSED_ARMED, 8000, "COMPASS refused while armed", texts);
            say("armed: LEVEL and COMPASS refused (REFUSED_ARMED); " + params(sitl, "COMPASS_OFS_X", "INS_ACCOFFS_X"));
            assertTrue(sitl.fc.armedFlag(), "still armed, nothing changed");
            assertEquals(1, levelBefore);
            sitl.fc.command(400, 0, 0, 0, 0, 0, 0, 0, 3000);
        } finally {
            pumping[0] = false;
            if (pump != null) pump.join(2000);
            if (pc != null) pc.close();
            if (pi != null) pi.close();
            Path out = Path.of(System.getenv("LOCALAPPDATA"), "DraupneRover", "round9");
            Files.createDirectories(out);
            Files.write(out.resolve("r1-sitl-boot.log"), log);
        }
    }
}
