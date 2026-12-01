package de.droiddrone.pc.gui;

import de.droiddrone.pc.air.virt.VirtualCopter;
import de.droiddrone.pc.air.virt.VirtualFleetPhone;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-12-01 (Q-80, the pilot: "Ask first, then send it home (RTL) and mark it, as for the drone you fly"): OUT OF ACTION
 * on a drone in the air that isn't flown here. Before, it was marked at once and its DEEP SLEEP queued (taken only once it
 * landed) while it flew on. Now the window asks (FleetSendHome.question), FleetOps.sendHome lets the group go of it, tells
 * its phone it is in no group and sends RTL as a fleet command until its report shows RTL (SendHome.WAIT_MS at most); then
 * it is marked. Virtual fleet phones on loopback; real time.
 */
class OutOfActionInAirLoopbackTest {
    private final FleetLoopbackRig rig = new FleetLoopbackRig();

    @AfterEach
    void close() {
        rig.close();
    }

    @Test
    void theStepsAndTheQuestion() {
        assertEquals(FleetSendHome.Step.SHOWN, FleetSendHome.step(true, 200, 200));
        assertEquals(FleetSendHome.Step.WAIT, FleetSendHome.step(false, 500, 500));
        assertEquals(FleetSendHome.Step.AGAIN, FleetSendHome.step(false, 1000, 1000), "again once a second");
        assertEquals(FleetSendHome.Step.TIMED_OUT, FleetSendHome.step(false, de.droiddrone.pc.SendHome.WAIT_MS, 0),
                "up to 3 s, as for the drone flown here (Q-3)");
        assertEquals("MobileBravo is in the air.\nMark it OUT OF ACTION? It is sent home (RTL) first.", FleetSendHome.question("MobileBravo"));
    }

    /** An AUTOLAUNCH holder: in the air on its own - sent home, its RTL shown, then marked (then runs once). */
    @Test
    void aHolderInTheAirIsSentHomeThenMarked() throws Exception {
        VirtualFleetPhone r1 = rig.onTheGround("R1", -150, 60);
        rig.onTheGround("R2", 150, 60);
        rig.ops();
        rig.onSwing(() -> rig.ops.autolaunch("R1"));
        rig.until(() -> "HOLDING".equals(rig.state("R1")), 60_000, "R1 up and holding");
        assertTrue(rig.get(() -> rig.ops.inTheAirOnItsOwn("R1")), "in the air on its own");
        assertFalse(rig.get(() -> rig.ops.inTheAirOnItsOwn("R2")), "on the ground: marked as before, nothing asked");
        assertFalse(rig.get(() -> rig.ops.inTheAirOnItsOwn("Lead")), "the drone flown here: Q-3's own way");
        AtomicInteger marked = new AtomicInteger();
        assertTrue(rig.get(() -> rig.ops.sendHome("R1", marked::incrementAndGet)));
        rig.until(() -> marked.get() == 1, 5000, "marked once its RTL shows");
        assertEquals(VirtualCopter.Mode.RTL, r1.copter.mode(), "going home: " + rig.log);
        assertEquals(0, rig.count("OUT OF ACTION: R1 - RTL not shown"), "its RTL shown in time: " + rig.log);
        rig.ticks(3000);
        assertEquals(1, marked.get(), "marked once");
        assertEquals(VirtualCopter.Mode.RTL, r1.copter.mode(), "still going home - nothing took it back: " + rig.log);
    }

    /**
     * A follower: the group lets it go and its phone takes no GUIDED back over the RTL. Without the group's letting go its
     * brain's next GUIDED target would end the RTL within 200 ms.
     */
    @Test
    void aFollowerLeavesTheGroupAndGoesHome() throws Exception {
        rig.group();
        rig.ops();
        rig.form("F1", "F2");
        rig.until(() -> rig.ops.memberStateForTests("F1") == de.droiddrone.pc.air.GroupController.State.IN_CELL
                && rig.ops.memberStateForTests("F2") == de.droiddrone.pc.air.GroupController.State.IN_CELL, 30_000, "both in their cells");
        assertTrue(rig.get(() -> rig.ops.inTheAirOnItsOwn("F1")), "a follower is in the air on its own");
        AtomicInteger marked = new AtomicInteger();
        assertTrue(rig.get(() -> rig.ops.sendHome("F1", marked::incrementAndGet)));
        rig.until(() -> marked.get() == 1, 5000, "marked once its RTL shows");
        assertEquals(1, rig.count("OUT OF ACTION: F1 leaves the group."), rig.log.toString());
        rig.ticks(4000);
        assertNull(rig.ops.memberStateForTests("F1"), "no member any more: " + rig.log);
        assertEquals(VirtualCopter.Mode.RTL, rig.phones.get("F1").copter.mode(), "going home, not back in GUIDED: " + rig.log);
        assertNotNull(rig.ops.memberStateForTests("F2"), "the other follows on");
    }
}
