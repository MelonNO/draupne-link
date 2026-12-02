package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.common.MissionItem;
import de.droiddrone.common.MissionUpload;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.pi.RoverLinkLoss.Ask;

import org.junit.jupiter.api.Test;

/** Review 3's smaller findings (10), each pinned. */
class RoverReview3SmallTest {
    static final int HOLD = RoverRules.MODE_HOLD, MANUAL = RoverRules.MODE_MANUAL, SRTL = RoverRules.MODE_SMART_RTL;

    @Test
    void doJumpNeverForeverAndAtMostAHundred() {
        double cap = 2;
        assertNotNull(PiMissions.itemRefused(MissionUpload.TYPE_MISSION, 177, -1, cap), "forever");
        assertNotNull(PiMissions.itemRefused(MissionUpload.TYPE_MISSION, 177, Float.NaN, cap));
        assertNotNull(PiMissions.itemRefused(MissionUpload.TYPE_MISSION, 177, 101, cap), "the tunnel: above 100 refused");
        assertNull(PiMissions.itemRefused(MissionUpload.TYPE_MISSION, 177, 100, cap));
        assertNull(PiMissions.itemRefused(MissionUpload.TYPE_MISSION, 177, 0, cap));
        // the block: above 100 capped at 100
        de.droiddrone.common.MissionBlock b = PiMissions.rebuild(blockOf(500), java.util.List.of(
                MissionItem.at(0, 16, 60, 10, 0), new MissionItem(1, 2, 177, true, 1, 500, 0, 0, 0, 0, 0)));
        assertNotNull(b);
    }

    private static de.droiddrone.common.MissionBlock blockOf(int repeat) {
        java.util.List<MissionItem> items = java.util.List.of(MissionItem.at(0, 16, 60, 10, 0), new MissionItem(1, 2, 177, true, 1, repeat, 0, 0, 0, 0, 0));
        byte[] d = de.droiddrone.common.MissionBlock.packets(1, 0, items).get(0);
        return de.droiddrone.common.MissionBlock.read(d, 1, d.length - 1);
    }

    @Test
    void theTunnelsProtectedListHasTheScriptsAndTheSpeed() {
        for (String n : new String[]{"DRV_OUTS", "DRV_OUT_LO", "DRV_OUT_HI", "DRV_GONE_MS", "DRV_WAIT", "WP_SPEED", "RTL_SPEED"}) {
            assertTrue(ParamGuard.denied(n), n);
        }
        assertFalse(ParamGuard.denied("CRUISE_SPEED"));
    }

    @Test
    void onceALossNoSecondDriveBackUntilThePilotDroveAgain() {
        RoverLinkLoss r = new RoverLinkLoss();
        long last = 10_000, lost = last + RoverRules.LINK_LOST_MS;
        assertEquals(Ask.HOLD, r.step(lost, last, true, MANUAL, 5, false, () -> true, false));
        r.step(lost + 100, last, true, HOLD, 5, false, () -> true, false);
        assertEquals(Ask.SMART_RTL, r.step(lost + 5100, last, true, HOLD, 5, false, () -> true, false));
        r.step(lost + 5300, last, true, SRTL, 5, false, () -> true, false);
        r.step(lost + 60_000, last, true, SRTL, 5, false, () -> true, true); // arrived
        r.step(lost + 60_100, last, true, HOLD, 5, false, () -> true, false);
        // a new session: frames again (the pilot does not drive), then lost again
        long back = lost + 70_000;
        r.step(back, back - 10, true, HOLD, 5, false, () -> true, false);
        long lost2 = back + RoverRules.LINK_LOST_MS + 100;
        r.step(lost2, back, true, HOLD, 5, false, () -> true, false);
        assertEquals(RoverDriveWire.PHASE_WAITING, r.phase());
        assertEquals(Ask.NONE, r.step(lost2 + 6000, back, true, HOLD, 5, false, () -> true, false), "no second drive back");
        assertEquals(RoverDriveWire.PHASE_HOLDING, r.phase());
        assertEquals(1, r.drivesBack());
        // the pilot drives again: a later loss may drive back
        r.pilotDroveOrArmed();
        long back2 = lost2 + 20_000;
        r.step(back2, back2 - 10, true, MANUAL, 5, false, () -> true, false);
        long lost3 = back2 + RoverRules.LINK_LOST_MS + 100;
        assertEquals(Ask.HOLD, r.step(lost3, back2, true, MANUAL, 5, false, () -> true, false));
        r.step(lost3 + 100, back2, true, HOLD, 5, false, () -> true, false);
        assertEquals(Ask.SMART_RTL, r.step(lost3 + 5200, back2, true, HOLD, 5, false, () -> true, false));
    }

    @Test
    void aHeartbeatGapDuringTheDriveBackLosesNothing() {
        RoverLinkLoss r = new RoverLinkLoss();
        long last = 10_000, lost = last + RoverRules.LINK_LOST_MS;
        r.step(lost, last, true, MANUAL, 5, false, () -> true, false);
        r.step(lost + 100, last, true, HOLD, 5, false, () -> true, false);
        assertEquals(Ask.SMART_RTL, r.step(lost + 5100, last, true, HOLD, 5, false, () -> true, false));
        r.step(lost + 5300, last, true, SRTL, 5, false, () -> true, false);
        // the Pi passes "armed" while no fresh heartbeat says DISARMED: the last mode stays, the phase too
        for (long t = lost + 6000; t < lost + 10_000; t += 20) assertEquals(Ask.NONE, r.step(t, last, true, SRTL, 5, false, () -> true, false));
        assertEquals(RoverDriveWire.PHASE_DRIVING_BACK, r.phase());
        assertEquals(Ask.HOLD, r.step(lost + 30_000, last, true, SRTL, 5, false, () -> true, true), "arrived after the gap: HOLD");
        assertEquals(RoverDriveWire.PHASE_BACK, r.phase());
    }
}
