package de.droiddrone.pc.sitl;

import de.droiddrone.common.group.GeoLocal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Fleet PRD RT-9 / A5 against real ArduPilot Copter (SITL, instances 10 and 11):
 * <ul>
 *   <li>a drone DISPATCHed over a hill the map knows (SITL's own ground is flat): its RTL_ALT on ArduPilot is the
 *   height the PC planned - the hill plus the route height - set by RETURN before it armed; at its slot an RTL climbs to
 *   it before it comes home;</li>
 *   <li>Drone setup's FS_EKF_ACTION is taken; with GNSS gone in flight ArduPilot holds its height (ALT_HOLD), it
 *   doesn't land.</li>
 * </ul>
 * Real time, a few minutes. gradlew fleetSitl.
 */
@Tag("ardusitl")
class SitlReturnTest {
    static final double LAT = 59.9, LON = 10.7, ALT = 100, HILL = 30;
    private ArduSitl sitl;
    private SitlFleetPhone phone;
    private de.droiddrone.pc.gui.FleetOpsAccess ops;
    private final List<String> log = new CopyOnWriteArrayList<>();

    @AfterEach
    void close() {
        if (ops != null) ops.close();
        if (phone != null) phone.close();
        if (sitl != null) sitl.close();
    }

    @Test
    void droneSetupsGnssLossHoldsItsHeight() throws Exception {
        Assumptions.assumeTrue(ArduSitl.installed(), "ArduPilot SITL not installed");
        // 2026-11-25 (test day): Copter's defaults need a fresh board - the eeprom kept the last run's FS_EKF_ACTION 2
        java.nio.file.Files.deleteIfExists(ArduSitl.home().resolve("run11").resolve("eeprom.bin"));
        sitl = ArduSitl.start(11, LAT, LON, ALT, 1);
        sitl.awaitReady(120_000);
        assertEquals(0, new de.droiddrone.pc.setup.ardu.ArduTools(sitl.fc).simpleAccelCal());
        Map<String, de.droiddrone.pc.setup.ardu.ArduPlan.Wanted> w = de.droiddrone.pc.setup.ardu.ArduPlan.wanted(
                de.droiddrone.pc.setup.ardu.ArduPlan.Choices.defaults(12));
        float want = w.get("FS_EKF_ACTION").value();
        assertEquals(1f, sitl.fc.readParam("FS_EKF_ACTION", 3000), "Copter's default: LAND");
        assertEquals(want, sitl.fc.setParam("FS_EKF_ACTION", want, 3000), "taken, read back");
        assertEquals(2f, want, "ALT_HOLD");
        phone = new SitlFleetPhone(sitl, "DD");
        sitl.awaitPreArm(120_000);
        phone.takeOff(30);
        long end = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < end && phone.fc.position()[3] < 28) Thread.sleep(250);
        phone.mode(SitlFleetPhone.LOITER);
        Thread.sleep(3000);
        String gps = Float.isNaN(sitl.fc.readParam("SIM_GPS1_ENABLE", 3000)) ? "SIM_GPS_DISABLE" : "SIM_GPS1_ENABLE";
        sitl.fc.setParam(gps, gps.equals("SIM_GPS_DISABLE") ? 1 : 0, 3000); // the GNSS gone
        end = System.currentTimeMillis() + 90_000;
        int mode = phone.fc.customMode();
        while (System.currentTimeMillis() < end && mode == SitlFleetPhone.LOITER) {
            Thread.sleep(250);
            mode = phone.fc.customMode();
        }
        double h = phone.fc.position()[3];
        assertEquals(SitlFleetPhone.ALT_HOLD, mode, "the EKF failsafe: ALT_HOLD, not LAND (9); ArduPilot said "
                + phone.texts.subList(Math.max(0, phone.texts.size() - 10), phone.texts.size()));
        Thread.sleep(5000);
        assertEquals(SitlFleetPhone.ALT_HOLD, phone.fc.customMode(), "still holding");
        assertTrue(phone.fc.armedFlag());
        assertEquals(h, phone.fc.position()[3], 6, "its height held");
        sitl.fc.setParam(gps, gps.equals("SIM_GPS_DISABLE") ? 0 : 1, 3000); // its GNSS back: the instance's eeprom as it was
    }

    /** In AUTO, within 80 m of the target, standing still: at its LOITER_UNLIM. */
    private boolean holding(double[] target) {
        double[] pos = phone.fc.position();
        if (pos == null || phone.fc.customMode() != 3) return false;
        return GeoLocal.distance(target[0], target[1], pos[0], pos[1]) < 80 && Math.hypot(pos[5], pos[6]) < 0.5;
    }
}
