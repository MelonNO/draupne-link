package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The lab again, 2026-11-25 13:20 (sleeper call, real ArduPilot and the real phone app): B took DEEP SLEEP (next check
 * 1:00), was called 2 s later - and its first check-in, and every one after, was answered "sleep on". A phone that has
 * just taken its sleep keeps reporting a few seconds: one of those reports came after the call, the window took it for
 * "awake", ended the call and dropped the sleep record. The exact timeline, with PowerController (the check-ins'
 * answers) and LaunchWake (the call) as the window wires them: the wake is certain at the first check-in after the call.
 */
class SleeperCallTimelineTest {
    private static final String NAME = "MobileBravo", IP = "127.0.0.101";
    private static final long T0 = 1_800_000_000_000L;
    private long wall = T0;
    private final LaunchWake calls = new LaunchWake();
    private final List<String> said = new ArrayList<>();
    private final PowerController power = new PowerController(new PowerController.Host() {
        public String nameAt(String ip) {
            return IP.equals(ip) ? NAME : null;
        }

        public boolean observed(String name) {
            return false;
        }

        public void observedCheckIn(String ip, String name) {
        }

        public boolean wakeFor(String name) { // as MainWindow's
            return calls.wanted(name, wall);
        }

        public void wokenFor(String ip, String name) {
            if (calls.answered(name, wall)) said.add(name + " checked in: woken for its launch.");
        }

        public void heardAwake(String name) {
            calls.heardAwake(name);
        }

        public void logLater(String line) {
            said.add(line);
        }

        public void saveAsleep(String saved) {
        }
    }, () -> wall);

    /** A sleep check-in: [0x6F][battery][charging][nextCheckMin][mV u16][owFlags][floorReason]. */
    private static byte[] hello(int battery, int nextCheckMin) {
        return new byte[]{0x6F, (byte) battery, 1, (byte) nextCheckMin, 0x0F, 0x3C, 0, 0};
    }

    /** The window's once-a-second fleet refresh for a called reserve whose fleet report came heardAgoMs ago. */
    private void fleetRefresh(long heardAgoMs) {
        if (heardAgoMs > FleetOps.REPORTING_MS) return; // reportingNow
        if (!calls.reportHeard(NAME, heardAgoMs, wall)) return;
        if (power.isAsleep(IP)) power.clear(IP);
    }

    @Test
    void theFirstCheckInAfterTheCallWakesIt() {
        power.setBuildOf(name -> PowerController.HELLO_TO_ALL_PC_BUILD); // pc.51 on: its hellos go to every PC
        power.remember(new PowerController.Asleep(NAME, IP, wall, 1)); // 13:20:12 took DEEP SLEEP, next check 1:00
        wall += 1_800;
        assertTrue(calls.call(NAME, wall)); // 13:20:14 CALLED: "woken at its next check-in, for its launch"
        for (int i = 0; i < 5; i++) { // its reports go on a few seconds after its sleep - after the call too
            wall += 500;
            fleetRefresh(100);
        }
        wall += 3_000;
        fleetRefresh(4_000); // quiet now
        assertNotNull(power.asleep(IP), "still filed asleep");
        assertTrue(calls.wanted(NAME, wall), "still called");
        wall = T0 + 60_000; // 13:21:14: its first check-in after the call
        assertEquals(Boolean.TRUE, power.checkIn(IP, hello(100, 1)), "woken: " + said);
        assertTrue(said.contains(NAME + " checked in: woken for its launch."), said.toString());
        wall += 1_500;
        fleetRefresh(200); // awake: its reports since its wake end the call
        assertFalse(calls.wanted(NAME, wall));
        assertNull(power.asleep(IP), "awake");
    }
}
